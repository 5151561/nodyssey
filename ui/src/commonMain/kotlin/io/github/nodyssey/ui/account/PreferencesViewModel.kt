package io.github.nodyssey.ui.account

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.nodyssey.data.account.AccountSettingsRepository
import io.github.nodyssey.data.settings.OPTIONAL_HOME_BOARD_SLUGS
import io.github.nodyssey.data.settings.SettingsRepository
import io.github.nodyssey.di.AppContainer
import io.github.plaza.core.runCatchingExceptCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * State holder for 偏好与首页版块 (d6 5/5).
 *
 * Every row here is **Remote** (this account, server): 启用节日主题 and the three 首页版块 switches.
 * The account is the authority; DataStore only *mirrors* them so the feed and theme work offline. A
 * toggle writes the mirror first — the app must obey the user immediately — and then tells the
 * server, and says so when the server refuses.
 *
 * The site's own 自动夜间模式 and 夜间模式依据 are not here: they are a browser asking for a dark
 * theme, and 设置 · 主题 already decides that for this device.
 */
class PreferencesViewModel(
    private val settings: SettingsRepository,
    private val account: AccountSettingsRepository,
) : ViewModel() {
    private val remote = MutableStateFlow(RemotePreferencesState())

    val uiState: StateFlow<PreferencesUiState> =
        combine(settings.settings, remote) { values, remoteState ->
            PreferencesUiState(
                holidayTheme = values.holidayTheme,
                hiddenBoards = values.hiddenHomeBoards,
                message = remoteState.message,
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = PreferencesUiState(),
        )

    init {
        viewModelScope.launch {
            runCatchingExceptCancellation { account.remotePreferences() }
                .onSuccess { fetched ->
                    // The account answered, so its values win over whatever the mirror still holds
                    // from the last session — this is the sync-down half of the mirror contract.
                    if (!settings.setHolidayTheme(fetched.holidayTheme)) return@onSuccess
                    val mirrored = settings.settings.first().hiddenHomeBoards
                    OPTIONAL_HOME_BOARD_SLUGS.forEach { slug ->
                        val hidden = slug in fetched.hiddenBoards
                        if (hidden != (slug in mirrored) && !settings.setHomeBoardHidden(slug, hidden)) return@onSuccess
                    }
                }.onFailure { throwable ->
                    remote.update { it.copy(message = throwable.toAccountMessage()) }
                }
        }
    }

    fun setHolidayTheme(enabled: Boolean) {
        viewModelScope.launch {
            if (!settings.setHolidayTheme(enabled)) return@launch
            pushRemote { account.setHolidayTheme(enabled) }
        }
    }

    fun setBoardHidden(slug: String, hidden: Boolean) {
        if (slug !in OPTIONAL_HOME_BOARD_SLUGS) return
        viewModelScope.launch {
            if (!settings.setHomeBoardHidden(slug, hidden)) return@launch
            pushRemote { account.setHomeBoardHidden(slug, hidden) }
        }
    }

    fun consumeMessage() = remote.update { it.copy(message = null) }

    /**
     * The sync-up half of the mirror contract.
     *
     * A failure here is worth saying out loud rather than swallowing: the mirror already took the
     * change so the app obeys the user either way, but the account did not, and the next device they
     * sign in on will disagree with this one.
     */
    private suspend fun pushRemote(write: suspend () -> Unit) {
        runCatchingExceptCancellation { write() }
            .onFailure { throwable ->
                remote.update { it.copy(message = throwable.toAccountMessage()) }
            }
    }

    companion object {
        private const val STOP_TIMEOUT_MILLIS = 5_000L

        fun factory(container: AppContainer): ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    PreferencesViewModel(
                        settings = container.settingsRepository,
                        account = container.accountSettingsRepository,
                    )
                }
            }
    }
}

private data class RemotePreferencesState(
    val message: AccountMessage? = null,
)

data class PreferencesUiState(
    val holidayTheme: Boolean = false,
    val hiddenBoards: Set<String> = emptySet(),
    val message: AccountMessage? = null,
)
