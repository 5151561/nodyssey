package io.github.nodyssey.benchmark

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/**
 * Walks the journey `app/src/main/baseline-prof.txt` is a record of.
 *
 * The output is *which methods ran*, so the journey covers the hottest paths every session hits:
 * cold launch to the drawn feed, scrolling the feed, opening a thread, scrolling its opening post
 * and replies (rich text, images, report cards), and returning to the feed. Everything on those
 * paths — the dependency graph, Room opening, paging, Compose measure-and-draw, rich content — gets
 * compiled ahead of time on install instead of being interpreted while the user scrolls.
 *
 * Run on a booted emulator (API 33+; profile capture from an unrooted shell starts there) against
 * the **nonMinified** variant — capturing from the R8 build records the names R8 invented for that
 * one build, and a committed profile has to speak source names:
 *
 *     ./gradlew :benchmark:connectedNonMinifiedAndroidTest \
 *         -Pandroid.testInstrumentationRunnerArguments.class=io.github.nodyssey.benchmark.StartupProfileGenerator
 *
 * then copy the pulled `*-baseline-prof.txt` from
 * `benchmark/build/outputs/connected_android_test_additional_output/` over
 * `app/src/main/baseline-prof.txt` and commit the diff. Regenerate when the startup or reading
 * paths change shape — a new screen on the launch journey, a swapped paging library, or a major
 * Compose/parser refactor.
 */
@RunWith(AndroidJUnit4::class)
class StartupProfileGenerator {
    @get:Rule
    val baselineProfileRule = BaselineProfileRule()

    @Test
    fun generate() {
        baselineProfileRule.collect(packageName = APP) {
            pressHome()
            startActivityAndWait()

            // Handle fresh-install onboarding if present, then wait for the feed tab bar.
            val firstFrame = device.wait(Until.findObject(By.pkg(APP).text(HOME_TAB_OR_SKIP)), LAUNCH_TIMEOUT_MS)
            if (firstFrame != null && SKIP_GUIDE.matcher(firstFrame.text).matches()) {
                firstFrame.click()
                device.wait(Until.hasObject(By.pkg(APP).text(HOME_TAB)), UI_TIMEOUT_MS)
            }

            // Exercise the feed's paging window and row composables.
            val feedList = device.wait(Until.findObject(By.pkg(APP).scrollable(true)), UI_TIMEOUT_MS)
            if (feedList != null) {
                feedList.setGestureMargin(device.displayWidth / 5)
                repeat(3) {
                    feedList.fling(Direction.DOWN)
                    device.waitForIdle()
                }
                feedList.fling(Direction.UP)
                device.waitForIdle()

                // Enter a thread from the feed to record PostDetailScreen, RichContent, and
                // comment-row composables in the baseline profile as well.
                val postRow = feedList.children.firstOrNull { it.isClickable }
                if (postRow != null) {
                    postRow.click()
                    device.wait(Until.hasObject(By.pkg(APP).text(REPLY_ACTION)), UI_TIMEOUT_MS)
                    val threadList = device.wait(Until.findObject(By.pkg(APP).scrollable(true)), UI_TIMEOUT_MS)
                    if (threadList != null) {
                        threadList.setGestureMargin(device.displayWidth / 5)
                        repeat(4) {
                            threadList.fling(Direction.DOWN)
                            device.waitForIdle()
                        }
                        threadList.fling(Direction.UP)
                        device.waitForIdle()
                    }
                    device.pressBack()
                    device.wait(Until.hasObject(By.pkg(APP).text(HOME_TAB)), UI_TIMEOUT_MS)
                }
            }
        }
    }

    private companion object {
        const val APP = "io.github.nodyssey"
        const val LAUNCH_TIMEOUT_MS = 30_000L
        const val UI_TIMEOUT_MS = 10_000L

        val HOME_TAB: Pattern = Pattern.compile("首页|首頁|Home")
        val SKIP_GUIDE: Pattern = Pattern.compile("跳过|略過|Skip")
        val HOME_TAB_OR_SKIP: Pattern = Pattern.compile("${HOME_TAB.pattern()}|${SKIP_GUIDE.pattern()}")
        val REPLY_ACTION: Pattern = Pattern.compile("回复|回覆|Reply")
    }
}
