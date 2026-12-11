package io.github.nodyssey.ui.viewer

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.compose.setSingletonImageLoaderFactory
import coil3.getExtra
import coil3.intercept.Interceptor
import coil3.memory.MemoryCache
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import io.github.plaza.designsys.image.PreferDiskCache
import io.github.plaza.designsys.theme.PlazaTheme
import okio.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(DelicateCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h800dp-xhdpi")
class ImageViewerScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Before
    fun resetImageLoader() {
        SingletonImageLoader.reset()
    }

    @Test
    fun `viewer reuses memory placeholder and disk cache on open and bypasses disk shortcut on retry`() {
        val url = "https://img.example.invalid/photo.png"
        val requests = mutableListOf<ImageRequest>()
        val recorder =
            Interceptor { chain ->
                requests += chain.request
                ErrorResult(
                    image = null,
                    request = chain.request,
                    throwable = IOException("offline"),
                )
            }

        compose.setContent {
            setSingletonImageLoaderFactory { context ->
                ImageLoader.Builder(context).components { add(recorder) }.build()
            }
            PlazaTheme {
                ImageViewerScreen(
                    urls = listOf(url),
                    initialIndex = 0,
                    onClose = {},
                )
            }
        }
        compose.waitForIdle()

        assertEquals(1, requests.size)
        assertEquals(MemoryCache.Key(url), requests[0].placeholderMemoryCacheKey)
        assertTrue(requests[0].getExtra(PreferDiskCache))

        compose.onNodeWithText("重试").performClick()
        compose.waitForIdle()

        assertEquals(2, requests.size)
        assertEquals(MemoryCache.Key(url), requests[1].placeholderMemoryCacheKey)
        assertFalse(requests[1].getExtra(PreferDiskCache))
    }
}
