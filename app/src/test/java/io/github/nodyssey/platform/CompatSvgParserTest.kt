package io.github.nodyssey.platform

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import coil3.BitmapImage
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.size.Size
import coil3.svg.Svg
import coil3.svg.SvgDecoder
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.FileSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CompatSvgParserTest {
    /**
     * The regression this exists for, stated as the difference it makes: the same bytes that the
     * stock parser refuses parse fine through ours. A `Check.Place` report is a character grid, so
     * `ch` is on the root and on every row in the file, and AndroidSVG treats a unit it cannot name
     * as fatal — one attribute is enough to lose the whole picture.
     */
    @Test
    fun `a report the stock parser refuses parses through the compat one`() {
        val report = fixture("check-place-ip-report.svg")

        val stock = runCatching { Svg.Parser.DEFAULT.parse(Buffer().writeUtf8(report)) }
        assertTrue("The stock parser was expected to fail on `ch`", stock.isFailure)

        val svg = CompatSvgParser().parse(Buffer().writeUtf8(report))
        assertTrue("Rewritten document should have a width", svg.width > 0f)
    }

    /**
     * The height comes back exact because `47em` at the document's own `font-size: 14px` is 658px and
     * nothing about the font enters into it. The width is `74ch`, which does depend on the font being
     * measured, so it is only asserted to be in the neighbourhood of 74 characters.
     */
    @Test
    fun `the document keeps the size the report was laid out at`() {
        val svg = CompatSvgParser().parse(Buffer().writeUtf8(fixture("check-place-ip-report.svg")))

        assertEquals(658f, svg.height, 0.5f)
        assertTrue("Unexpected width ${svg.width}", svg.width in 500f..700f)
    }

    @Test
    fun `ch lengths become em, which AndroidSVG resolves against the document's own font size`() {
        val rewritten =
            rewriteForAndroidSvg(
                """<svg width="10ch" height="2em"><rect x="1.5ch" y="0em" width="6ch"/></svg>""",
                GridMetrics,
            )

        assertNotNull(rewritten)
        assertTrue(rewritten!!, rewritten.contains("""x="0.9em""""))
        assertTrue(rewritten, rewritten.contains("""width="3.6em""""))
    }

    /**
     * The root is the one place the rewrite has to commit to pixels: AndroidSVG answers -1 when asked
     * how wide a font-relative document is, and an SVG with neither an intrinsic size nor a viewBox
     * gives Coil nothing to scale.
     */
    @Test
    fun `the root gets an absolute size, taken from the stylesheet's font size`() {
        val rewritten =
            rewriteForAndroidSvg(
                """<svg width="10ch" height="2em"><style>* { font-size: 14px; }</style></svg>""",
                GridMetrics,
            )

        assertTrue(rewritten!!, rewritten.contains("""width="84px""""))
        assertTrue(rewritten, rewritten.contains("""height="28px""""))
    }

    /** A `ch` in what the report *says* is text, not a length. Rewriting it would corrupt the report. */
    @Test
    fun `ch in text content is left alone`() {
        val rewritten =
            rewriteForAndroidSvg(
                """<svg width="10ch"><text x="0ch"><tspan>disk 5ch queue</tspan></text></svg>""",
                GridMetrics,
            )

        assertTrue(rewritten!!, rewritten.contains("disk 5ch queue"))
        assertTrue(rewritten, rewritten.contains("""x="0em""""))
    }

    @Test
    fun `text is dropped to its centre only where the document asked for a central baseline`() {
        val centred =
            rewriteForAndroidSvg(
                """<svg width="1ch"><style>text { dominant-baseline: central; }</style><text y="1em">a</text></svg>""",
                GridMetrics,
            )
        assertTrue(centred!!, centred.contains("""<text dy="0.35em" y="1em">"""))

        val plain =
            rewriteForAndroidSvg(
                """<svg width="1ch"><text y="1em">a</text></svg>""",
                GridMetrics,
            )
        assertTrue(plain!!, plain.contains("""<text y="1em">"""))
    }

    /**
     * The report says it is 10 columns wide; drawn in a font where `#` takes two columns, its one
     * line needs 20. Sizing to the declaration would clip half the line off the right edge, which is
     * what 网络质量's Braille sparklines did.
     */
    @Test
    fun `the root widens to fit a line whose glyphs are wider than their columns`() {
        val rewritten =
            rewriteForAndroidSvg(
                """<svg width="10ch" height="2em"><style>* { font-size: 10px; }</style>""" +
                    """<text x="0ch"><tspan>##########</tspan></text></svg>""",
                WideGlyphMetrics,
            )

        assertTrue(rewritten!!, rewritten.contains("""width="200px""""))
        assertTrue("height must not follow the width", rewritten.contains("""height="20px""""))
    }

    /** Null means "this one is already fine" — the caller then hands the parser the original bytes. */
    @Test
    fun `an SVG AndroidSVG already understands is not rewritten`() {
        assertNull(
            rewriteForAndroidSvg(
                """<svg width="100" height="100" viewBox="0 0 100 100"><circle cx="50" cy="50" r="40"/></svg>""",
                GridMetrics,
            ),
        )
    }

    /**
     * Issue #149: decoding with `renderToBitmap = false` must return a true vector image keeping its
     * own intrinsic bounds instead of locking to whatever thumbnail or column box requested it first.
     */
    @Test
    fun `vector decoding keeps intrinsic dimensions regardless of request size`() = runTest {
        val markup =
            """<svg viewBox="0 0 200 100" width="100%" height="100%"><rect width="200" height="100" fill="#ff0000"/></svg>"""

        val thumbnail = decodeVector(markup, Size(64, 64))
        val wideColumn = decodeVector(markup, Size(1010, 2000))

        assertFalse("Vector SVG should not be marked sampled", thumbnail.isSampled)
        assertFalse("Vector SVG should not pre-rasterise to a bitmap", thumbnail.image is BitmapImage)
        assertEquals(200, thumbnail.image.width)
        assertEquals(100, thumbnail.image.height)
        assertEquals(200, wideColumn.image.width)
        assertEquals(100, wideColumn.image.height)
    }

    /**
     * Coil's stock `SvgImage` omits `RenderOptions.viewPort` when `renderToBitmap = false`, so
     * AndroidSVG sizes the document to the entire `RecordingCanvas` while Compose's `ImagePainter`
     * also scales by `drawSize / image.size`. Drawing onto a larger scaled canvas must stay confined
     * to the scaled image bounds `[0..200, 0..100]`, not spill into `[200..400, 100..200]`.
     */
    @Test
    fun `vector image renders inside its own bounds on a larger scaled canvas`() = runTest {
        val markup =
            """<svg viewBox="0 0 100 50">""" +
                """<rect x="0" y="0" width="50" height="50" fill="#ff0000"/>""" +
                """<rect x="50" y="0" width="50" height="50" fill="#0000ff"/>""" +
                """</svg>"""
        val decoded = decodeVector(markup, Size.ORIGINAL)
        val bitmap = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(2f, 2f)

        decoded.image.draw(canvas)

        assertEquals(Color.RED, bitmap.getPixel(50, 50))
        assertEquals(Color.BLUE, bitmap.getPixel(150, 50))
        assertEquals(Color.TRANSPARENT, bitmap.getPixel(300, 150))
    }

    @Test
    fun `system font resolver maps CSS generic keywords and leaves named fonts to fallback`() {
        val systemUi = SystemSvgFontResolver.resolveFont("system-ui", 400, "Normal")
        val boldApple = SystemSvgFontResolver.resolveFont("-apple-system", 700, "Normal")
        val uiMono = SystemSvgFontResolver.resolveFont("ui-monospace", 400, "Normal")
        val uiSerif = SystemSvgFontResolver.resolveFont("ui-serif", 400, "Normal")

        assertNotNull(systemUi)
        assertNotNull(boldApple)
        assertTrue("Expected bold weight to be preserved", boldApple!!.isBold)
        assertNotNull(uiMono)
        assertNotNull(uiSerif)
        // Named CJK/platform fonts must return null so stacks like `"PingFang SC", "Consolas", monospace`
        // keep walking to `monospace` instead of being hijacked into proportional sans-serif.
        assertNull(SystemSvgFontResolver.resolveFont("SimHei", 400, "Normal"))
        assertNull(SystemSvgFontResolver.resolveFont("PingFang SC", 400, "Normal"))
        assertNull(SystemSvgFontResolver.resolveFont("Microsoft YaHei", 400, "Normal"))
        assertNull(SystemSvgFontResolver.resolveFont("Noto Sans SC", 400, "Normal"))
        assertNull(SystemSvgFontResolver.resolveFont("Consolas", 400, "Normal"))
        assertNull(SystemSvgFontResolver.resolveFont("UnknownBrandFont", 400, "Normal"))
    }

    @Test
    fun `text documents get inferred generic fallbacks without overriding explicit generic stacks`() {
        val unstyled =
            rewriteForAndroidSvg(
                """<svg viewBox="0 0 100 50"><text font-weight="600">你好</text></svg>""",
                GridMetrics,
            )
        assertTrue(unstyled!!, unstyled.contains("""<svg font-family="system-ui" viewBox="0 0 100 50">"""))

        val customOnly =
            rewriteForAndroidSvg(
                """<svg viewBox="0 0 100 50"><style>text { font-family: "PingFang SC", "Microsoft YaHei"; }</style><text>hi</text></svg>""",
                GridMetrics,
            )
        assertTrue(customOnly!!, customOnly.contains("""font-family: "PingFang SC", "Microsoft YaHei", system-ui;"""))

        val monoWithoutGeneric =
            rewriteForAndroidSvg(
                """<svg viewBox="0 0 100 50"><style>text { font-family: "PingFang SC", "Consolas"; }</style><text>hi</text></svg>""",
                GridMetrics,
            )
        assertTrue(monoWithoutGeneric!!, monoWithoutGeneric.contains("""font-family: "PingFang SC", "Consolas", ui-monospace;"""))

        val explicitSerif =
            rewriteForAndroidSvg(
                """<svg viewBox="0 0 100 50"><style>text { font-family: Georgia, serif; }</style><text>hi</text></svg>""",
                GridMetrics,
            )
        assertTrue(explicitSerif!!, explicitSerif.contains("font-family: Georgia, serif;"))

        val checkPlaceMono =
            rewriteForAndroidSvg(
                """<svg viewBox="0 0 100 50"><style>* { font-family: "PingFang SC", SimHei, Consolas, monospace; }</style><text>hi</text></svg>""",
                GridMetrics,
            )
        assertTrue(checkPlaceMono!!, checkPlaceMono.contains("""font-family: "PingFang SC", SimHei, Consolas, monospace;"""))
    }

    @Test
    fun `css white-space pre adds xml space preserve so alignment spaces are not collapsed`() {
        val fromStylesheet =
            rewriteForAndroidSvg(
                """<svg viewBox="0 0 100 50"><style>text { white-space: pre; }</style><text>a    b</text></svg>""",
                GridMetrics,
            )
        assertTrue(fromStylesheet!!, fromStylesheet.contains("""xml:space="preserve""""))

        val fromInlineStyle =
            rewriteForAndroidSvg(
                """<svg viewBox="0 0 100 50"><text style="white-space: pre">a    b</text></svg>""",
                GridMetrics,
            )
        assertTrue(fromInlineStyle!!, fromInlineStyle.contains("""<text xml:space="preserve" style="white-space: pre">"""))

        val alreadyPreserved =
            rewriteForAndroidSvg(
                """<svg viewBox="0 0 100 50" xml:space="preserve"><style>text { white-space: pre; }</style><text>a    b</text></svg>""",
                GridMetrics,
            )
        assertEquals(1, Regex("""xml:space="preserve"""").findAll(alreadyPreserved!!).count())
    }

    @Test
    fun `inline dominant-baseline attribute shifts only that text element`() {
        val rewritten =
            rewriteForAndroidSvg(
                """<svg viewBox="0 0 100 50"><text dominant-baseline="middle" y="10">a</text><text y="20">b</text></svg>""",
                GridMetrics,
            )
        assertTrue(rewritten!!, rewritten.contains("""<text dy="0.35em" dominant-baseline="middle" y="10">a</text>"""))
        assertTrue(rewritten, rewritten.contains("""<text y="20">b</text>"""))
    }

    /**
     * AndroidSVG 1.4's `SVGParser.parseFont()` has an inverted condition bug that drops every CSS
     * `font:` shorthand (`font:15px "NQ Plex Mono", monospace`), leaving NodeQuality SVGs at 12px
     * proportional text instead of 15px monospace. Expanding `font:` into `font-size`/`font-family`
     * and stripping `@font-face` restores exact sizing and monospace alignment.
     */
    @Test
    fun `css font shorthand is expanded and at-font-face blocks are stripped`() {
        val markup =
            """<svg viewBox="0 0 676 1086"><style>""" +
                """@font-face{font-family:"NQ Plex Mono";src:url("data:font/woff2;base64,AAA") format("woff2")}""" +
                """svg{fill:#f8dcc0;font:15px "NQ Plex Mono","NQ Report Sans",monospace}""" +
                """text.b{font:italic bold 14px/1.5 "Inter",sans-serif}""" +
                """</style><text x="14" y="31">hello</text></svg>"""

        val rewritten = rewriteForAndroidSvg(markup, GridMetrics)

        assertNotNull(rewritten)
        assertFalse(rewritten!!, rewritten.contains("@font-face"))
        assertTrue(
            rewritten,
            rewritten.contains("""svg{fill:#f8dcc0;font-size:15px;font-family:"NQ Plex Mono","NQ Report Sans",monospace}"""),
        )
        assertTrue(
            rewritten,
            rewritten.contains("""text.b{font-style:italic;font-weight:bold;font-size:14px;font-family:"Inter",sans-serif}"""),
        )
    }

    @Test
    fun `textLength is emulated with a horizontal scale anchored at x when metrics differ`() {
        val markup =
            """<svg viewBox="0 0 676 100"><style>svg{font-size:15px}</style>""" +
                """<text x="14" y="31" textLength="90" lengthAdjust="spacingAndGlyphs">#####</text>""" +
                """<text x="14" y="60" textLength="45" lengthAdjust="spacingAndGlyphs">abcde</text></svg>"""

        val rewritten = rewriteForAndroidSvg(markup, WideGlyphMetrics)

        assertNotNull(rewritten)
        // `#####` measures 5 * 2 * 15 = 150px against target 90px -> scaleX = 0.6 anchored at x = 14.
        assertTrue(
            rewritten!!,
            rewritten.contains("""transform="translate(14,0) scale(0.6,1) translate(-14,0)""""),
        )
        // `abcde` measures 5 * 0.6 * 15 = 45px against target 45px -> untouched.
        assertTrue(rewritten, rewritten.contains("""<text x="14" y="60" textLength="45" lengthAdjust="spacingAndGlyphs">abcde</text>"""))
    }

    /**
     * AndroidSVG 1.4 calls `XmlPullParser.nextToken()` without handling `ENTITY_REF`, silently
     * dropping `&lt;`, `&amp;`, `&#43;`, etc. inside `<text>` / `<tspan>` content.
     */
    @Test
    fun `xml entities and numeric char refs in text nodes are resolved so AndroidSVG renders them`() =
        runTest {
            val markup =
                """<svg xmlns="http://www.w3.org/2000/svg" width="200" height="40">""" +
                    """<text x="10" y="25"><tspan data-q="a&amp;b">Disney&#43; &lt;&amp;&gt;</tspan><![CDATA[&amp;]]></text>""" +
                    """</svg>"""
            val rewritten = rewriteForAndroidSvg(markup, GridMetrics)

            assertNotNull(rewritten)
            assertTrue(
                rewritten!!,
                rewritten.contains("""<tspan data-q="a&amp;b">Disney+ <![CDATA[<]]><![CDATA[&]]>></tspan><![CDATA[&amp;]]>"""),
            )

            // Verify end-to-end against AndroidSVG: stock parser silently drops `&#43;` and `&lt;`
            // (rendering a blank bitmap), while CompatSvgParser draws the actual glyphs.
            val entityOnlySvg =
                """<svg xmlns="http://www.w3.org/2000/svg" width="120" height="40">""" +
                    """<text x="10" y="30" font-size="24" fill="#ffffff">&#43;&lt;&amp;</text>""" +
                    """</svg>"""
            val stockPixels = countNonTransparentPixels(decodeVector(entityOnlySvg, Size.ORIGINAL, Svg.Parser.DEFAULT).image)
            val compatPixels = countNonTransparentPixels(decodeVector(entityOnlySvg, Size.ORIGINAL, CompatSvgParser()).image)

            assertEquals("Stock AndroidSVG 1.4 was expected to drop ENTITY_REF tokens", 0, stockPixels)
            assertTrue("CompatSvgParser must render decoded entity glyphs (got $compatPixels px)", compatPixels > 50)
        }

    @Test
    fun `inline style font rules with xml entities and important remain valid xml`() =
        runTest {
            val markup =
                """<svg xmlns="http://www.w3.org/2000/svg" width="200" height="80">""" +
                    """<text x="10" y="25" style="font-family: &quot;PingFang SC&quot; !important; fill: #fff">你好</text>""" +
                    """<text x="10" y="55" style="font: bold 15px &quot;Consolas&quot; !important">code</text>""" +
                    """</svg>"""
            val rewritten = rewriteForAndroidSvg(markup, GridMetrics)

            assertNotNull(rewritten)
            assertTrue(
                rewritten!!,
                rewritten.contains("""style="font-family: &quot;PingFang SC&quot;, system-ui !important; fill: #fff""""),
            )
            assertTrue(
                rewritten,
                rewritten.contains(
                    """style="font-weight:bold !important;font-size:15px !important;font-family:&quot;Consolas&quot;, ui-monospace !important"""",
                ),
            )
            // Must parse cleanly through AndroidSVG without throwing an XML syntax error.
            val decoded = decodeVector(markup, Size.ORIGINAL)
            assertEquals(200, decoded.image.width)
        }

    @Test
    fun `self-closing text elements are not matched or corrupted by text rewrites`() =
        runTest {
            val markup =
                """<svg xmlns="http://www.w3.org/2000/svg" width="200" height="80">""" +
                    """<style>svg{font-size:15px}</style>""" +
                    """<text x="10" y="20" textLength="40"/>""" +
                    """<text x="14" y="50" textLength="90">#####</text>""" +
                    """</svg>"""
            val rewritten = rewriteForAndroidSvg(markup, WideGlyphMetrics)

            assertNotNull(rewritten)
            assertTrue(rewritten!!, rewritten.contains("""<text x="10" y="20" textLength="40"/>"""))
            assertTrue(
                rewritten,
                rewritten.contains("""<text x="14" y="50" textLength="90" transform="translate(14,0) scale(0.6,1) translate(-14,0)">#####</text>"""),
            )
            val decoded = decodeVector(markup, Size.ORIGINAL)
            assertEquals(200, decoded.image.width)
        }

    @Test
    fun `textLength respects root vs class font-size, inline style, whitespace collapse, and resolved font style`() {
        val calls = mutableListOf<Triple<String, Float, Pair<SvgFontFamily, Boolean>>>()
        val recordingMetrics =
            object : SvgTextMetrics {
                override val chWidthEm = 0.6f
                override val centralBaselineDyEm = 0.35f

                override fun widthOf(
                    text: String,
                    fontSizePx: Float,
                    fontFamily: SvgFontFamily,
                    bold: Boolean,
                    italic: Boolean,
                ): Float {
                    calls += Triple(text, fontSizePx, fontFamily to bold)
                    val factor = if (fontFamily == SvgFontFamily.SANS_SERIF) 0.5f else 0.6f
                    val weightBoost = if (bold) 1.1f else 1f
                    return text.length * factor * weightBoost * fontSizePx
                }
            }

        val markup =
            """<svg viewBox="0 0 300 100"><style>""" +
                """.small{font-size:10px}.sans{font-family:sans-serif}svg{font-size:15px;font-family:monospace}""" +
                """</style>""" +
                """<text x="0" y="20" textLength="45">
                    abcde
                </text>""" +
                """<text x="0" y="50" class="sans" font-weight="bold" style="font-size: 20px" textLength="55">abcde</text>""" +
                """</svg>"""

        val rewritten = rewriteForAndroidSvg(markup, recordingMetrics)

        assertNotNull(rewritten)
        assertEquals(2, calls.size)
        // First <text>: uses `svg` 15px (not `.small` 10px), collapses formatting indentation to `"abcde"`, monospace regular.
        assertEquals(Triple("abcde", 15f, SvgFontFamily.MONOSPACE to false), calls[0])
        // Second <text>: uses inline `font-size: 20px`, class `.sans` -> SANS_SERIF, bold = true.
        assertEquals(Triple("abcde", 20f, SvgFontFamily.SANS_SERIF to true), calls[1])
        // Both match their targetLength exactly (`5*0.6*15=45`, `5*0.5*1.1*20=55`), so neither is over-compressed.
        assertFalse(rewritten!!, rewritten.contains("transform="))
    }

    @Test
    fun `class-scoped white-space pre preserves whitespace only on matching elements`() {
        val markup =
            """<svg viewBox="0 0 200 60"><style>.pre { white-space: pre; }</style>""" +
                """<text class="pre">a   b</text><text>c   d</text></svg>"""
        val rewritten = rewriteForAndroidSvg(markup, GridMetrics)

        assertNotNull(rewritten)
        assertFalse(rewritten!!, rewritten.contains("""<svg font-family="system-ui" xml:space="preserve""""))
        assertTrue(rewritten, rewritten.contains("""<text xml:space="preserve" class="pre">a   b</text>"""))
        assertTrue(rewritten, rewritten.contains("""<text>c   d</text>"""))
    }

    @Test
    fun `adaptive decoder rasterises small fixed-size SVGs to bitmaps and keeps large SVGs as vectors`() =
        runTest {
            val markup =
                """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100">""" +
                    """<circle cx="50" cy="50" r="40" fill="#5B8DEF"/></svg>"""
            val factory = AdaptiveSvgDecoderFactory()
            val context = ApplicationProvider.getApplicationContext<android.content.Context>()
            val loader = ImageLoader(context)

            fun fetchResult() =
                SourceFetchResult(
                    source = ImageSource(source = Buffer().writeUtf8(markup), fileSystem = FileSystem.SYSTEM),
                    mimeType = "image/svg+xml",
                    dataSource = DataSource.MEMORY,
                )

            val avatar =
                requireNotNull(
                    factory.create(fetchResult(), Options(context = context, size = Size(60, 60)), loader)?.decode(),
                )
            assertTrue("Small avatar target must rasterise to BitmapImage", avatar.image is coil3.BitmapImage)
            assertEquals(60, avatar.image.width)
            assertEquals(60, avatar.image.height)

            val report =
                requireNotNull(
                    factory.create(fetchResult(), Options(context = context, size = Size.ORIGINAL), loader)?.decode(),
                )
            assertTrue("Original-size SVG must stay VectorSvgImage for sharp zoom", report.image is VectorSvgImage)
        }

    private suspend fun decodeVector(
        markup: String,
        size: Size,
        parser: Svg.Parser = CompatSvgParser(),
    ) = requireNotNull(
        SvgDecoder
            .Factory(parser = parser, renderToBitmap = false)
            .create(
                result =
                SourceFetchResult(
                    source = ImageSource(source = Buffer().writeUtf8(markup), fileSystem = FileSystem.SYSTEM),
                    mimeType = "image/svg+xml",
                    dataSource = DataSource.MEMORY,
                ),
                options = Options(context = ApplicationProvider.getApplicationContext(), size = size),
                imageLoader = ImageLoader(ApplicationProvider.getApplicationContext()),
            )?.decode(),
    )

    private fun countNonTransparentPixels(image: coil3.Image): Int {
        val bitmap = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
        image.draw(Canvas(bitmap))
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return pixels.count { Color.alpha(it) > 0 }
    }

    /** A font in which the grid is exactly a grid: every character one `ch` wide. */
    private object GridMetrics : SvgTextMetrics {
        override val chWidthEm = 0.6f
        override val centralBaselineDyEm = 0.35f

        override fun widthOf(
            text: String,
            fontSizePx: Float,
            fontFamily: SvgFontFamily,
            bold: Boolean,
            italic: Boolean,
        ) = text.length * chWidthEm * fontSizePx
    }

    /** A font where one glyph is wider than its column — Braille and box drawing on Android. */
    private object WideGlyphMetrics : SvgTextMetrics {
        override val chWidthEm = GridMetrics.chWidthEm
        override val centralBaselineDyEm = GridMetrics.centralBaselineDyEm

        override fun widthOf(
            text: String,
            fontSizePx: Float,
            fontFamily: SvgFontFamily,
            bold: Boolean,
            italic: Boolean,
        ) = text.sumOf { if (it == '#') 2.0 else chWidthEm.toDouble() }.toFloat() * fontSizePx
    }

    private fun fixture(name: String): String =
        requireNotNull(javaClass.classLoader?.getResourceAsStream("fixtures/$name")) {
            "Missing fixture: $name"
        }.bufferedReader().use { it.readText() }
}
