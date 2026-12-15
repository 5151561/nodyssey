package io.github.nodyssey.ui.common

import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BottomPullToRefreshTest {
    @Test
    fun `a fling inside the list neither moves the indicator nor waits for it to retract`() = runTest {
        val state = Indicator()
        val connection = BottomPullToRefreshConnection(this, state)
        connection.onPostScroll(Offset(0f, -20f), Offset.Zero, NestedScrollSource.UserInput)
        runCurrent()

        assertEquals(Velocity.Zero, connection.onPreFling(Velocity(0f, -80f)))
        assertEquals(0, state.snaps)
        assertEquals(0, state.retractions)
    }

    @Test
    fun `reversing before the first snap lands still clears the indicator`() = runTest {
        val state = Indicator()
        val connection = BottomPullToRefreshConnection(this, state)
        connection.onPostScroll(Offset.Zero, Offset(0f, -12f), NestedScrollSource.UserInput)
        yield() // The indicator has accepted a nonzero target but has not applied it yet.
        assertEquals(1, state.snaps)
        assertEquals(0f, state.distanceFraction, 0f)

        val reverse = Offset(0f, 12f)
        assertEquals(reverse, connection.onPreScroll(reverse, NestedScrollSource.UserInput))
        connection.onPostScroll(Offset.Zero, Offset.Zero, NestedScrollSource.UserInput)
        runCurrent()

        assertEquals(0f, state.distanceFraction, 0f)
        assertEquals(Velocity.Zero, connection.onPreFling(Velocity(0f, -80f)))
    }

    @Test
    fun `only a pull past the threshold refreshes and repeat releases leave the list alone`() = runTest {
        val state = Indicator()
        val connection = BottomPullToRefreshConnection(this, state)
        connection.thresholdPx = 10f
        var refreshes = 0
        connection.onRefresh = { refreshes++ }
        val velocity = Velocity(0f, -80f)

        connection.onPostScroll(Offset.Zero, Offset(0f, -20f), NestedScrollSource.UserInput)
        runCurrent()
        assertEquals(velocity, connection.onPreFling(velocity))
        assertEquals(0, refreshes)
        assertEquals(0f, state.distanceFraction, 0f)

        connection.onPostScroll(Offset.Zero, Offset(0f, -21f), NestedScrollSource.UserInput)
        runCurrent()
        assertEquals(velocity, connection.onPreFling(velocity))
        assertEquals(Velocity.Zero, connection.onPreFling(velocity))
        assertEquals(1, refreshes)
        assertEquals(2, state.retractions)
    }

    private class Indicator : PullToRefreshState {
        override var distanceFraction = 0f
        override val isAnimating = false
        var snaps = 0
        var retractions = 0

        override suspend fun snapTo(targetValue: Float) {
            snaps++
            yield()
            distanceFraction = targetValue
        }

        override suspend fun animateToHidden() {
            retractions++
            distanceFraction = 0f
        }

        override suspend fun animateToThreshold() {
            distanceFraction = 1f
        }
    }
}
