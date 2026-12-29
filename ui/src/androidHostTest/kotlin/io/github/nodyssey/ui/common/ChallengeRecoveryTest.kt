package io.github.nodyssey.ui.common

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import io.github.nodyssey.core.NodeSeekSite
import io.github.nodyssey.data.session.SessionState
import io.github.plaza.core.AppClock
import io.github.plaza.core.net.SiteError
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ChallengeRecoveryTest {
    @get:Rule
    val compose = createComposeRule()

    private val session = MutableStateFlow(SessionState(hasClearance = true))
    private val opened = mutableListOf<String>()
    private var now = 0L
    private val recovery = ChallengeRecovery(session, AppClock { now }) { opened.add(it) }
    private val url = NodeSeekSite.BASE_URL + "/post-42-1"

    @Test
    fun `concurrent failures share verification and cancelling a long challenge starts a fresh cooldown`() {
        recovery.request(url)
        recovery.request(NodeSeekSite.BASE_URL)
        now += 60_000
        recovery.closed()
        recovery.request(url)
        assertEquals(listOf(url), opened)
        recovery.request(url, manual = true)
        now += 31_000
        recovery.request(NodeSeekSite.BASE_URL + ".example.org/")
        recovery.request(NodeSeekSite.BASE_URL)
        assertEquals(listOf(url, url, NodeSeekSite.BASE_URL), opened)
    }

    @Test
    fun `restored reads wait for late cookie publication and retry only once per clearance`() {
        var visible by mutableStateOf(true)
        var retries = 0
        compose.setContent {
            val holder = rememberSaveableStateHolder()
            CompositionLocalProvider(LocalChallengeRecovery provides recovery) {
                if (visible) {
                    holder.SaveableStateProvider("reader") {
                        rememberChallengeAction(SiteError.Cloudflare(url), {}) { retries++ }
                        rememberChallengeAction(SiteError.Cloudflare(NodeSeekSite.BASE_URL), {}, retry = null)
                    }
                }
            }
        }
        compose.runOnIdle { visible = false }
        compose.runOnIdle {
            now += 60_000
            visible = true
        }
        compose.runOnIdle { session.value = session.value.copy(generation = 1) }
        compose.runOnIdle {
            assertEquals(listOf(url), opened)
            assertEquals(0, retries)
            session.value = session.value.copy(generation = 2, clearanceGeneration = 2)
        }
        compose.runOnIdle { session.value = session.value.copy(generation = 3) }
        compose.runOnIdle { assertEquals(1, retries) }
    }
}
