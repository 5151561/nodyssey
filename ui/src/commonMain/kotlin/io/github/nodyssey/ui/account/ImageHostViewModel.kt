package io.github.nodyssey.ui.account

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.nodyssey.data.imagehost.ConfigProblem
import io.github.nodyssey.data.imagehost.CustomHostFields
import io.github.nodyssey.data.imagehost.HostedImage
import io.github.nodyssey.data.imagehost.ImageHostConfig
import io.github.nodyssey.data.imagehost.ImageHostEncryptionException
import io.github.nodyssey.data.imagehost.ImageHostError
import io.github.nodyssey.data.imagehost.ImageHostException
import io.github.nodyssey.data.imagehost.ImageHostProvider
import io.github.nodyssey.data.imagehost.ImageHostRepository
import io.github.nodyssey.data.imagehost.normalizedSiteUrl
import io.github.nodyssey.data.imagehost.sameImageHostOrigin
import io.github.nodyssey.di.AppContainer
import io.github.nodyssey.ui.resources.Res
import io.github.nodyssey.ui.resources.imagehost_deleted
import io.github.nodyssey.ui.resources.imagehost_key_cleared
import io.github.nodyssey.ui.resources.imagehost_key_not_stored
import io.github.nodyssey.ui.resources.imagehost_key_saved
import io.github.nodyssey.ui.resources.imagehost_storage_error
import io.github.plaza.core.runCatchingExceptCancellation
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Keep saved credentials separate from edits. Only reuse credentials on the saved origin. */
class ImageHostViewModel(
    private val repository: ImageHostRepository,
) : ViewModel() {
    private val _uiState = MutableStateFlow(ImageHostUiState())
    val uiState: StateFlow<ImageHostUiState> = _uiState.asStateFlow()

    private var refreshJob: Job? = null
    private var selectJob: Job? = null

    // A write can outlive a switch away from a host and back to it.
    private var stateGeneration: Long = 0L

    /** Bind the gallery to the saved endpoint and credential, independent of unsaved edits. */
    private var storedConfig = ImageHostConfig(ImageHostProvider.DEFAULT)

    init {
        observeSelection()
    }

    fun selectProvider(provider: ImageHostProvider) {
        val state = _uiState.value
        if (!state.isLoading && provider == state.provider) return
        beginLoading()
        observeSelection(provider)
    }

    private fun observeSelection(requested: ImageHostProvider? = null) {
        selectJob?.cancel()
        selectJob = viewModelScope.launch {
            if (requested != null) {
                runCatchingExceptCancellation { repository.select(requested) }.onFailure {
                    _uiState.update { it.copy(message = AccountMessage.Info(Res.string.imagehost_storage_error)) }
                }
            }
            // Re-subscribe after the write so A -> B -> A loads A even if the store conflates B.
            // Only observe selection changes: config emissions would overwrite unsaved edits.
            repository.selected.distinctUntilChanged().collectLatest { provider ->
                load(provider)
            }
        }
    }

    fun updateSiteUrl(value: String) = _uiState.update { state ->
        val clearSecrets = state.provider == ImageHostProvider.CUSTOM &&
            state.siteUrlInput.isNotBlank() && !sameImageHostOrigin(state.siteUrlInput, value)
        state.copy(
            siteUrlInput = value,
            custom = if (clearSecrets) state.custom.copy(headerValue = "", formFields = "") else state.custom,
            problem = null,
        )
    }

    fun updateToken(value: String) =
        _uiState.update { it.copy(tokenInput = value, problem = null) }

    fun updateCustom(transform: (CustomHostFields) -> CustomHostFields) =
        _uiState.update { it.copy(custom = transform(it.custom), problem = null) }

    fun toggleCustomFields() =
        _uiState.update { it.copy(customFieldsExpanded = !it.customFieldsExpanded) }

    fun save() {
        val state = _uiState.value
        if (state.busy) return
        val token = state.tokenInput.trim().ifBlank {
            if (!state.provider.needsSiteUrl || sameImageHostOrigin(storedConfig.siteUrl, state.siteUrlInput)) storedConfig.token else ""
        }
        val config = state.toConfig(token)
        val problem = config.problem()
        if (problem != null) {
            _uiState.update { it.copy(problem = problem) }
            return
        }
        writeSettings({ repository.save(config) }) {
            storedConfig = config
            _uiState.update {
                it.copy(
                    isSaving = false,
                    tokenInput = if (it.tokenInput == state.tokenInput) "" else it.tokenInput,
                    images = emptyList(),
                    connected = true,
                    message = AccountMessage.Info(Res.string.imagehost_key_saved),
                    credentialMask = config.secret.mask(),
                    siteUrlInput = if (it.siteUrlInput == state.siteUrlInput) config.siteUrl else it.siteUrlInput,
                    problem = null,
                )
            }
            refresh()
        }
    }

    fun requestDisconnect() = _uiState.update { it.copy(confirmingDisconnect = !it.busy) }

    fun dismissDisconnect() = _uiState.update { it.copy(confirmingDisconnect = false) }

    fun confirmDisconnect() {
        if (_uiState.value.busy || !_uiState.value.confirmingDisconnect) return
        val provider = _uiState.value.provider
        writeSettings({ repository.disconnect(provider) }) {
            storedConfig = ImageHostConfig(provider)
            val isCustom = provider == ImageHostProvider.CUSTOM
            _uiState.update {
                it.copy(
                    confirmingDisconnect = false,
                    isSaving = false,
                    connected = false,
                    credentialMask = null,
                    tokenInput = "",
                    siteUrlInput = if (isCustom) "" else it.siteUrlInput,
                    custom = if (isCustom) CustomHostFields() else it.custom,
                    images = emptyList(),
                    isLoadingImages = false,
                    imagesError = ImageHostError.NotConfigured,
                    message = AccountMessage.Info(Res.string.imagehost_key_cleared),
                )
            }
        }
    }

    private fun writeSettings(write: suspend () -> Unit, onSuccess: () -> Unit) {
        val generation = ++stateGeneration
        refreshJob?.cancel()
        _uiState.update {
            it.copy(isSaving = true, isLoadingImages = false, deleting = null, confirmingDisconnect = false)
        }
        viewModelScope.launch {
            val failure = runCatchingExceptCancellation { write() }.exceptionOrNull()
            if (generation != stateGeneration) return@launch
            if (failure == null) {
                onSuccess()
            } else {
                val message = if (failure is ImageHostEncryptionException) {
                    Res.string.imagehost_key_not_stored
                } else {
                    Res.string.imagehost_storage_error
                }
                _uiState.update { it.copy(isSaving = false, message = AccountMessage.Info(message)) }
            }
        }
    }

    fun refresh() {
        val state = _uiState.value
        if (state.busy || state.deleting != null) return
        val config = storedConfig
        val blocker = when {
            !config.provider.browsable -> ImageHostError.Unsupported
            !config.isConfigured -> ImageHostError.NotConfigured
            else -> null
        }
        if (blocker != null) {
            _uiState.update { it.copy(images = emptyList(), imagesError = blocker) }
            return
        }
        val generation = stateGeneration
        _uiState.update { it.copy(isLoadingImages = true, imagesError = null) }
        refreshJob = viewModelScope.launch {
            val result = runCatchingExceptCancellation { repository.images(config) }
            if (generation != stateGeneration) return@launch
            _uiState.update {
                it.copy(
                    isLoadingImages = false,
                    images = result.getOrDefault(it.images),
                    imagesError = result.exceptionOrNull()?.toImageHostError(),
                )
            }
        }
    }

    fun requestDelete(item: HostedImage) = _uiState.update {
        if (it.busy || item !in it.images) it else it.copy(deleting = item)
    }

    fun dismissDelete() = _uiState.update { it.copy(deleting = null) }

    fun confirmDelete() {
        val state = _uiState.value
        if (state.busy) return
        val target = state.deleting ?: return
        val config = storedConfig
        val generation = stateGeneration
        // A list fetched during deletion could put the deleted image back.
        _uiState.update { it.copy(deleting = null, isLoadingImages = true) }
        viewModelScope.launch {
            val failure = runCatchingExceptCancellation { repository.delete(config, target) }.exceptionOrNull()
            if (generation != stateGeneration) return@launch
            _uiState.update { current ->
                current.copy(
                    isLoadingImages = false,
                    images = if (failure == null) current.images.filterNot { it.id == target.id } else current.images,
                    message = AccountMessage.Info(failure?.toImageHostError()?.messageRes() ?: Res.string.imagehost_deleted),
                )
            }
        }
    }

    fun consumeMessage() = _uiState.update { it.copy(message = null) }

    private fun beginLoading() {
        stateGeneration++
        refreshJob?.cancel()
        _uiState.update { it.copy(isLoading = true, isSaving = false, confirmingDisconnect = false, deleting = null) }
    }

    private suspend fun load(provider: ImageHostProvider) {
        if (!_uiState.value.isLoading) beginLoading()
        val config = repository.config(provider).first()
        storedConfig = config
        _uiState.update {
            it.copy(
                isLoading = false,
                provider = provider,
                siteUrlInput = config.siteUrl,
                // Blank, always: switching to a host shows whether it is connected, never with what.
                tokenInput = "",
                connected = config.isConfigured,
                credentialMask = config.secret.mask(),
                custom = config.custom,
                problem = null,
                confirmingDisconnect = false,
                deleting = null,
                isLoadingImages = false,
                images = emptyList(),
                imagesError = null,
            )
        }
        refresh()
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { ImageHostViewModel(container.imageHostRepository) }
        }
    }
}

data class ImageHostUiState(
    val isLoading: Boolean = true,
    val isSaving: Boolean = false,
    val provider: ImageHostProvider = ImageHostProvider.DEFAULT,
    val siteUrlInput: String = "",
    val tokenInput: String = "",
    /** Whether what is *stored* for this host is complete enough to upload with. */
    val connected: Boolean = false,
    /** `cfbe……ac3f`, or null when this host holds no secret. Never the credential itself. */
    val credentialMask: String? = null,
    val custom: CustomHostFields = CustomHostFields(),
    /** The six extra fields only 自定义图床 has; collapsed until asked for. */
    val customFieldsExpanded: Boolean = false,
    /** Set when a save was refused, and cleared by the next keystroke. */
    val problem: ConfigProblem? = null,
    val confirmingDisconnect: Boolean = false,
    val isLoadingImages: Boolean = false,
    val images: List<HostedImage> = emptyList(),
    val imagesError: ImageHostError? = null,
    val deleting: HostedImage? = null,
    val message: AccountMessage? = null,
) {
    val busy: Boolean get() = isLoading || isSaving || isLoadingImages

    val totalBytes: Long get() = images.sumOf { it.sizeBytes }

    /**
     * The inputs as a configuration.
     *
     * [token] is passed in rather than read from [tokenInput] because the stored one is not on this
     * object — the screen must not be handed a live credential just so it can be validated.
     */
    internal fun toConfig(token: String) = ImageHostConfig(
        provider = provider,
        siteUrl = siteUrlInput.normalizedSiteUrl(),
        token = token,
        custom = custom,
    )
}

internal fun Throwable.toImageHostError(): ImageHostError =
    (this as? ImageHostException)?.error ?: ImageHostError.Network

/** Enough of the token to tell two of them apart, and far too little to use. */
private fun String.mask(): String? = when {
    isBlank() -> null
    length <= MASK_EDGE * 2 -> "*".repeat(length)
    else -> "${take(MASK_EDGE)}……${takeLast(MASK_EDGE)}"
}

private const val MASK_EDGE = 4
