package io.github.plaza.designsys.theme

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import io.github.plaza.designsys.component.LayerCard
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Regression test for #150: a light-mode [LayerCard] inside a `LazyColumn` with very tall content
 * must render without allocating a full-size offscreen shadow bitmap (`Modifier.dropShadow`
 * previously allocated hundreds of MB and crashed Android's `RecordingCanvas`).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h800dp-xxhdpi")
class CardShadowTallContentTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `light mode card shadow renders a very tall lazy item without crashing`() {
        composeRule.setContent {
            PlazaTheme(darkTheme = false) {
                LazyColumn(Modifier.fillMaxSize()) {
                    item {
                        LayerCard(modifier = Modifier.fillMaxWidth()) {
                            Text("超长主楼顶部")
                            // 40,000dp × 360dp at xxhdpi ≈ 130MB as an Alpha8 bitmap, past RecordingCanvas's 100MB cap.
                            repeat(20) { Box(Modifier.fillMaxWidth().height(2_000.dp)) }
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithText("超长主楼顶部").assertIsDisplayed()
    }
}
