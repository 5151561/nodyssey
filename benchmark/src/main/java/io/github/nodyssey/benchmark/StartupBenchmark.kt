package io.github.nodyssey.benchmark

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/**
 * Cold start and scroll frame-timing benchmarks, measured against `:app`'s R8 `minified` build.
 *
 * Cold start runs twice: as a fresh sideload (no profile, JIT only) and as an install with the
 * committed baseline profile. The *gap* between the two is the number that matters — it is what
 * `baseline-prof.txt` buys, measured on the same device in the same run. Scroll frame-timing runs
 * with [FrameTimingMetric] and captures Perfetto traces (`*.perfetto-trace`) for inspecting
 * `Choreographer#doFrame` hotspots over 8ms/16ms.
 *
 * On demand, not CI: `./gradlew :benchmark:connectedMinifiedAndroidTest
 * -Pandroid.testInstrumentationRunnerArguments.class=io.github.nodyssey.benchmark.StartupBenchmark`
 * — results land in the module's build outputs as JSON and Perfetto traces alongside logcat's
 * `Benchmark` lines.
 */
@RunWith(AndroidJUnit4::class)
class StartupBenchmark {
    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    @Test
    fun coldStartWithoutProfile() = measureColdStart(CompilationMode.None())

    @Test
    fun coldStartWithBaselineProfile() =
        measureColdStart(
            CompilationMode.Partial(baselineProfileMode = BaselineProfileMode.Require),
        )

    @Test
    fun scrollFeedAndThreadWithBaselineProfile() {
        benchmarkRule.measureRepeated(
            packageName = APP,
            metrics = listOf(FrameTimingMetric()),
            compilationMode = CompilationMode.Partial(baselineProfileMode = BaselineProfileMode.Require),
            startupMode = StartupMode.WARM,
            iterations = 3,
            setupBlock = {
                pressHome()
                startActivityAndWait()
                val firstFrame = device.wait(Until.findObject(By.pkg(APP).text(HOME_TAB_OR_SKIP)), LAUNCH_TIMEOUT_MS)
                if (firstFrame != null && SKIP_GUIDE.matcher(firstFrame.text).matches()) {
                    firstFrame.click()
                    device.wait(Until.hasObject(By.pkg(APP).text(HOME_TAB)), UI_TIMEOUT_MS)
                }
            },
        ) {
            val feedList = device.wait(Until.findObject(By.pkg(APP).scrollable(true)), UI_TIMEOUT_MS)
            if (feedList != null) {
                feedList.setGestureMargin(device.displayWidth / 5)
                repeat(3) {
                    feedList.fling(Direction.DOWN)
                    device.waitForIdle()
                }
                feedList.fling(Direction.UP)
                device.waitForIdle()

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
                    }
                    device.pressBack()
                    device.wait(Until.hasObject(By.pkg(APP).text(HOME_TAB)), UI_TIMEOUT_MS)
                }
            }
        }
    }

    private fun measureColdStart(compilation: CompilationMode) {
        benchmarkRule.measureRepeated(
            packageName = APP,
            metrics = listOf(StartupTimingMetric()),
            compilationMode = compilation,
            startupMode = StartupMode.COLD,
            iterations = 5,
        ) {
            pressHome()
            startActivityAndWait()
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
