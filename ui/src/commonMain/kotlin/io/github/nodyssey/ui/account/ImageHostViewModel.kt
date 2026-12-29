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
import io.github.nodyssey.di.AppContainer
import io.github.nodyssey.ui.resources.Res
import io.github.nodyssey.ui.resources.imagehost_deleted
import io.github.nodyssey.ui.resources.imagehost_key_cleared
import io.github.nodyssey.ui.resources.imagehost_key_not_stored
import io.github.nodyssey.ui.resources.imagehost_key_saved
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

/**
 * State holder for 图床.
 *
 * The screen exists because NodeSeek has no image host of its own: the forum stores Markdown, and
 * every inline picture on it is a link to somewhere else. Which somewhere is the user's decision —
 * six of them are on offer, from the one the forum's own extension uses to a server they run
 * themselves — so this screen is a *connection*, not a preference. It says which host is selected,
 * takes the credential that host wants, and then shows what is stored on the other end, because a
 * connection nobody can see the far side of is just a checkmark.
 *
 * The token is never echoed back into the field after it is saved. [ImageHostUiState.credentialMask]
 * is what the screen shows; the real value stays in [storedConfig] here and in the settings store, so
 * a settings page left open on a desk does not display a working credential. Editing the address
 * without re-pasting the token is still allowed — an empty token field on save means "keep the one
 * you have", which is the only way that edit could work at all.
 */
class ImageHostViewModel(
    private val repository: ImageHostRepository,
) : ViewModel() {
    private val _uiState = MutableStateFlow(ImageHostUiState())
    val uiState: StateFlow<ImageHostUiState> = _uiState.asStateFlow()

    private var refreshJob: Job? = null
    private var selectJob: Job? = null
    private var pendingProvider: ImageHostProvider? = null

    /**
     * Monotonic generation incremented on every provider switch, save, or disconnect so late
     * completions from an earlier provider or superseded write never overwrite [storedConfig] or
     * [_uiState].
     */
    private var stateGeneration: Long = 0L

    /** Bind the gallery to the saved endpoint and credential, independent of unsaved edits. */
    private var storedConfig = ImageHostConfig(ImageHostProvider.DEFAULT)

    init {
        observeSelection()
    }

    fun selectProvider(provider: ImageHostProvider) {
        if (provider == (pendingProvider ?: _uiState.value.provider)) return
        pendingProvider = provider
        beginLoading()
        stateGeneration++
        refreshJob?.cancel()
        observeSelection(provider)
    }

    private fun observeSelection(requested: ImageHostProvider? = null) {
        selectJob?.cancel()
        selectJob = viewModelScope.launch {
            if (requested != null) repository.select(requested)
            // Re-subscribe after the write so A -> B -> A loads A even if the store conflates B.
            // Only observe selection changes: config emissions would overwrite unsaved edits.
            repository.selected.distinctUntilChanged().collectLatest { provider ->
                pendingProvider = provider
                load(provider)
                pendingProvider = null
            }
        }
    }

    fun updateSiteUrl(value: String) =
        _uiState.update { it.copy(siteUrlInput = value, problem = null) }

    fun updateToken(value: String) =
        _uiState.update { it.copy(tokenInput = value, problem = null) }

    fun updateCustom(transform: (CustomHostFields) -> CustomHostFields) =
        _uiState.update { it.copy(custom = transform(it.custom), problem = null) }

    fun toggleCustomFields() =
        _uiState.update { it.copy(customFieldsExpanded = !it.customFieldsExpanded) }

    fun save() {
        val state = _uiState.value
        if (state.isLoading || state.isSaving) return
        // A blank field means "unchanged", not "erase" — see the class comment. Clearing a
        // credential is what 断开 is for, and it asks first.
        val config = state.toConfig(token = state.tokenInput.trim().ifBlank { storedConfig.token })
        val problem = config.problem()
        if (problem != null) {
            _uiState.update { it.copy(problem = problem) }
            return
        }
        val generation = ++stateGeneration
        refreshJob?.cancel()
        _uiState.update { it.copy(isSaving = true, deleting = null, confirmingDisconnect = false) }
        viewModelScope.launch {
            try {
                repository.save(config)
            } catch (_: ImageHostEncryptionException) {
                if (isCurrentSelection(config.provider, generation)) {
                    _uiState.update {
                        it.copy(isSaving = false, isLoadingImages = false, message = AccountMessage.Info(Res.string.imagehost_key_not_stored))
                    }
                }
                return@launch
            }
            if (!isCurrentSelection(config.provider, generation)) return@launch
            storedConfig = config
            _uiState.update {
                it.copy(
                    isSaving = false,
                    tokenInput = if (it.tokenInput == state.tokenInput) "" else it.tokenInput,
                    images = emptyList(),
                    connected = true,
                    credentialMask = config.secret.mask(),
                    siteUrlInput = if (it.siteUrlInput == state.siteUrlInput) config.siteUrl else it.siteUrlInput,
                    problem = null,
                )
            }
            refreshFor(config.provider, generation, announceOnSuccess = true)
        }
    }

    fun requestDisconnect() = _uiState.update { it.copy(confirmingDisconnect = !it.isLoading && !it.isSaving) }

    fun dismissDisconnect() = _uiState.update { it.copy(confirmingDisconnect = false) }

    fun confirmDisconnect() {
        if (_uiState.value.isLoading || _uiState.value.isSaving || !_uiState.value.confirmingDisconnect) return
        val provider = _uiState.value.provider
        val generation = ++stateGeneration
        refreshJob?.cancel()
        _uiState.update { it.copy(confirmingDisconnect = false, deleting = null, isSaving = true) }
        viewModelScope.launch {
            repository.disconnect(provider)
            if (!isCurrentSelection(provider, generation)) return@launch
            storedConfig = ImageHostConfig(provider)
            val isCustom = provider == ImageHostProvider.CUSTOM
            _uiState.update {
                it.copy(
                    confirmingDisconnect = false,
                    isSaving = false,
                    connected = false,
                    credentialMask = null,
                    tokenInput = "",
                    // A custom host loses its whole record, so the fields on screen go with it —
                    // see [ImageHostSettings.disconnect]. Leaving the address and the paths sitting
                    // in the inputs of a host that no longer exists is how 断开 came to read as
                    // "nothing was deleted": the next 保存 would write the same host straight back.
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

    fun refresh(announceOnSuccess: Boolean = false) {
        if (_uiState.value.isLoading || _uiState.value.isSaving) return
        refreshFor(_uiState.value.provider, stateGeneration, announceOnSuccess)
    }

    private fun refreshFor(
        provider: ImageHostProvider,
        generation: Long,
        announceOnSuccess: Boolean = false,
    ) {
        val config = storedConfig
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            if (!isCurrentSelection(provider, generation)) return@launch
            val blocker = when {
                !config.provider.browsable -> ImageHostError.Unsupported
                !config.isConfigured -> ImageHostError.NotConfigured
                else -> null
            }
            if (blocker != null) {
                _uiState.update {
                    it.copy(
                        isLoadingImages = false,
                        images = emptyList(),
                        imagesError = blocker,
                        message = if (announceOnSuccess) {
                            AccountMessage.Info(Res.string.imagehost_key_saved)
                        } else {
                            it.message
                        },
                    )
                }
                return@launch
            }
            _uiState.update { it.copy(isLoadingImages = true, imagesError = null) }
            runCatchingExceptCancellation { repository.images(config) }
                .onSuccess { images ->
                    if (!isCurrentSelection(provider, generation)) return@launch
                    _uiState.update {
                        it.copy(
                            isLoadingImages = false,
                            images = images,
                            imagesError = null,
                            message = if (announceOnSuccess) {
                                AccountMessage.Info(Res.string.imagehost_key_saved)
                            } else {
                                it.message
                            },
                        )
                    }
                }.onFailure { throwable ->
                    if (!isCurrentSelection(provider, generation)) return@launch
                    _uiState.update {
                        it.copy(
                            isLoadingImages = false,
                            imagesError = throwable.toImageHostError(),
                            // The save itself did land even when the listing did not: half these
                            // hosts authenticate the two calls differently, and silence here would
                            // read as "the token was rejected".
                            message = if (announceOnSuccess) {
                                AccountMessage.Info(Res.string.imagehost_key_saved)
                            } else {
                                it.message
                            },
                        )
                    }
                }
        }
    }

    fun requestDelete(item: HostedImage) = _uiState.update { if (it.isLoading || it.isSaving || item !in it.images) it else it.copy(deleting = item) }

    fun dismissDelete() = _uiState.update { it.copy(deleting = null) }

    fun confirmDelete() {
        val state = _uiState.value
        if (state.isLoading || state.isSaving) return
        val target = state.deleting ?: return
        val config = storedConfig
        val provider = state.provider
        val generation = stateGeneration
        _uiState.update { it.copy(deleting = null) }
        viewModelScope.launch {
            runCatchingExceptCancellation { repository.delete(config, target) }
                .onSuccess {
                    if (!isCurrentSelection(provider, generation)) return@launch
                    _uiState.update { current ->
                        current.copy(
                            images = current.images.filterNot { it.id == target.id },
                            message = AccountMessage.Info(Res.string.imagehost_deleted),
                        )
                    }
                }.onFailure { throwable ->
                    if (!isCurrentSelection(provider, generation)) return@launch
                    _uiState.update {
                        it.copy(message = AccountMessage.Info(throwable.toImageHostError().messageRes()))
                    }
                }
        }
    }

    fun consumeMessage() = _uiState.update { it.copy(message = null) }

    private fun beginLoading() {
        _uiState.update { it.copy(isLoading = true, isSaving = false, confirmingDisconnect = false, deleting = null) }
    }

    private suspend fun load(provider: ImageHostProvider) {
        beginLoading()
        val generation = ++stateGeneration
        refreshJob?.cancel()
        val config = repository.config(provider).first()
        if (generation != stateGeneration) return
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
        refreshFor(provider, generation)
    }

    private fun isCurrentSelection(provider: ImageHostProvider, generation: Long): Boolean =
        generation == stateGeneration && _uiState.value.provider == provider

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
