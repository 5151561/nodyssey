package io.github.nodyssey.platform

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Picture
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import coil3.Image
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.decode.Decoder
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.size.Dimension
import coil3.svg.Svg
import coil3.svg.SvgDecoder
import coil3.svg.css
import com.caverock.androidsvg.RenderOptions
import com.caverock.androidsvg.SVG
import com.caverock.androidsvg.SVGExternalFileResolver
import okio.Buffer
import okio.BufferedSource
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Teaches Coil's SVG decoder the five things AndroidSVG never learned, and keeps every decoded SVG
 * as a true vector [Picture] rather than a fixed-size bitmap.
 *
 * Coil renders SVG through AndroidSVG 1.4, which is an SVG 1.1 renderer. The gaps below broke a
 * whole genre of NodeSeek attachments — `Check.Place` reports, `NodeQuality`/`TcpQuality` cards,
 * and modern web SVGs:
 *
 *  * **The CSS `ch` unit does not exist.** `SVG.Unit` is `px|em|ex|in|cm|mm|pt|pc|percent`, and a
 *    length it cannot name is fatal, not ignored: the parser throws `SVGParseException: Invalid
 *    length unit specifier`, so a single `width="74ch"` on the root loses the entire image. `ch` is
 *    on every rect and every text run in these files, so all of them failed to load. See post-881800.
 *
 *  * **`dominant-baseline` is not implemented** — it is absent from the parser's attribute enum, so
 *    the declaration is dropped. Reports centre each row's text in its coloured cell with
 *    `dominant-baseline: central` (or `dominant-baseline="middle"` as an XML attribute); without it
 *    every line is drawn a third of a line high and the ANSI background bars sit under the wrong text.
 *
 *  * **CSS `white-space: pre` is ignored.** AndroidSVG honours XML `xml:space="preserve"` but drops
 *    CSS `white-space: pre` / `pre-wrap`, collapsing runs of alignment spaces in character-grid
 *    reports to a single space.
 *
 *  * **A character grid is not a grid in Android's fonts.** The document says its widest line is N
 *    characters and sizes itself `Nch`, which holds in a terminal and in a browser. Android draws
 *    each glyph from whichever fallback font has it, and those disagree with `monospace`: at 14px
 *    where `0` advances 8px, Braille (`⣿`, the sparkline bars in 网络质量) and box drawing advance
 *    10px and `⋮` advances 3px. Lines built from them run past the right edge of the document and
 *    are clipped away. [rewriteForAndroidSvg] therefore sizes the root to the widest line as
 *    *drawn*, never narrower than declared.
 *
 *  * **Modern CSS font stacks fall back to `Typeface.SERIF`.** AndroidSVG's `checkGenericFont`
 *    recognises only lowercase `serif`, `sans-serif`, `monospace`, `cursive`, and `fantasy`; modern
 *    stacks (`system-ui`, `-apple-system`, `ui-monospace`) and any `<text>` carrying `font-weight`
 *    or `font-style` with no `font-family` all fall through to `Typeface.SERIF`. [SystemSvgFontResolver]
 *    resolves only CSS generic/system keywords (leaving named CJK/platform fonts like `SimHei`,
 *    `PingFang SC`, or `Microsoft YaHei` to return null so monospace stacks keep walking down to
 *    `monospace` instead of being hijacked into proportional sans-serif!), while
 *    [rewriteForAndroidSvg] appends an appropriate generic fallback to stacks that omit one.
 *
 *  * **XML entity and numeric character references in text nodes are dropped.** AndroidSVG 1.4 drives
 *    `XmlPullParser` with `nextToken()`, which emits `ENTITY_REF` for `&lt;`, `&gt;`, `&amp;`,
 *    `&quot;`, `&apos;`, and numeric references like `&#43;`, yet its `switch` omits `ENTITY_REF`
 *    entirely — silently deleting `+` from `Disney&#43;`, `<` from `bash &lt;(curl ...)`, and
 *    separators in mail-connectivity rows, shifting the rest of the line left. [rewriteForAndroidSvg]
 *    decodes safe character references directly and wraps XML-special decoded characters (`<`, `&`)
 *    in `<![CDATA[...]]>`, which AndroidSVG's `CDSECT` branch appends directly into the text run.
 *
 *  * **Coil's `SvgImage` omits `RenderOptions.viewPort` when `renderToBitmap = false`.** Calling
 *    `SVG.renderToCanvas(canvas, renderOptions)` with no explicit viewport makes AndroidSVG size the
 *    root to `canvas.width × canvas.height` (the whole window's `RecordingCanvas`) while Compose's
 *    `ImagePainter` also scales the canvas by `drawSize / image.size`. [VectorSvg] instead records a
 *    vector [Picture] at the document's own intrinsic bounds on Coil's decode thread — immutable,
 *    viewport-bounded, cheap to draw on the main thread, and re-rasterised sharply by Skia at any
 *    screen density or viewer zoom level.
 */
@OptIn(ExperimentalCoilApi::class)
class CompatSvgParser(
    private val delegate: Svg.Parser = VectorSvgParser,
) : Svg.Parser {
    override fun parse(source: BufferedSource): Svg {
        SystemSvgFontResolver.ensureRegistered()
        val bytes = source.readByteString()
        val original = { delegate.parse(Buffer().write(bytes)) }
        // `readByteString` then `utf8()` rather than `readUtf8()` so that a document this rewrite
        // declines still reaches the parser as the bytes that arrived. An SVG announcing some other
        // encoding is one we decline: rewriting it means decoding it, and guessing an encoding to
        // fix a layout quirk would trade a fixable image for a mojibake one.
        val text = bytes.utf8()
        if (declaresNonUtf8Encoding(text)) return original()
        val rewritten = rewriteForAndroidSvg(text, PaintMetrics) ?: return original()
        return delegate.parse(Buffer().writeUtf8(rewritten))
    }

    /**
     * The font AndroidSVG will actually draw with, asked directly.
     *
     * Measuring rather than assuming also means [widthOf] sees the same fallback fonts the renderer
     * will reach for, which is the whole point: a glyph `monospace` does not carry is exactly where
     * the character grid stops being one.
     */
    private object PaintMetrics : SvgTextMetrics {
        private const val MEASURE_TEXT_SIZE = 100f

        private val paintLocal =
            object : ThreadLocal<Paint>() {
                override fun initialValue(): Paint =
                    Paint().apply {
                        // Match AndroidSVG's `SVGAndroidRenderer.RendererState` paint configuration so
                        // `textLength` scaling and width estimates agree with the unhinted linear
                        // advances AndroidSVG actually draws with.
                        flags = Paint.ANTI_ALIAS_FLAG or Paint.LINEAR_TEXT_FLAG or Paint.SUBPIXEL_TEXT_FLAG
                        hinting = Paint.HINTING_OFF
                        typeface = Typeface.MONOSPACE
                        textSize = MEASURE_TEXT_SIZE
                    }
            }

        private fun paintFor(
            fontFamily: SvgFontFamily = SvgFontFamily.MONOSPACE,
            bold: Boolean = false,
            italic: Boolean = false,
        ): Paint =
            paintLocal.get()!!.apply {
                typeface =
                    SystemSvgFontResolver.resolveFont(
                        fontFamily = fontFamily.cssKeyword,
                        fontWeight = if (bold) 700 else 400,
                        fontStyle = if (italic) "Italic" else "Normal",
                    ) ?: Typeface.MONOSPACE
            }

        override val chWidthEm: Float get() = paintFor().measureText("0") / MEASURE_TEXT_SIZE

        override val centralBaselineDyEm: Float
            get() = paintFor().fontMetrics.let { -(it.ascent + it.descent) / 2f } / MEASURE_TEXT_SIZE

        /**
         * Measured at [MEASURE_TEXT_SIZE] and scaled down rather than measured at [fontSizePx]:
         * glyph advances are hinted to whole pixels at small sizes, and rounding every character up
         * or down would put the answer several characters out over an 80-column line.
         */
        override fun widthOf(
            text: String,
            fontSizePx: Float,
            fontFamily: SvgFontFamily,
            bold: Boolean,
            italic: Boolean,
        ): Float = paintFor(fontFamily, bold, italic).measureText(text) / MEASURE_TEXT_SIZE * fontSizePx
    }

    private companion object {
        private val XML_ENCODING = Regex("""<\?xml[^>]*\bencoding\s*=\s*["']([^"']+)["']""")

        private const val XML_DECLARATION_SEARCH_LENGTH = 200

        fun declaresNonUtf8Encoding(text: String): Boolean =
            XML_ENCODING
                .find(text.take(XML_DECLARATION_SEARCH_LENGTH))
                ?.groupValues
                ?.get(1)
                ?.let { !it.equals("utf-8", ignoreCase = true) && !it.equals("utf8", ignoreCase = true) }
                ?: false
    }
}

/**
 * Selects between bitmap-rasterised and vector-Picture SVG decoding based on the target size.
 *
 * Fixed-size thumbnails such as list avatars (`<= 256px`) are rasterised once on Coil's decode
 * thread (`renderToBitmap = true`) so scrolling a `LazyColumn` draws a single cached GPU texture
 * per avatar instead of re-tessellating every SVG path on `RenderThread` at 120Hz. Larger SVGs
 * (inline reports and `Size.ORIGINAL` viewer loads) stay as vector [Picture]s via [VectorSvgParser]
 * so zooming remains sharp at every scale.
 */
@OptIn(ExperimentalCoilApi::class)
class AdaptiveSvgDecoderFactory(
    private val maxRasterSizePx: Int = DEFAULT_MAX_RASTER_SVG_PX,
) : Decoder.Factory {
    private val rasterFactory =
        SvgDecoder.Factory(
            parser = CompatSvgParser(delegate = Svg.Parser.DEFAULT),
            renderToBitmap = true,
        )
    private val vectorFactory =
        SvgDecoder.Factory(
            parser = CompatSvgParser(delegate = VectorSvgParser),
            renderToBitmap = false,
        )

    override fun create(
        result: SourceFetchResult,
        options: Options,
        imageLoader: ImageLoader,
    ): Decoder? {
        val factory = if (shouldRasterize(options)) rasterFactory else vectorFactory
        return factory.create(result, options, imageLoader)
    }

    private fun shouldRasterize(options: Options): Boolean {
        val width = (options.size.width as? Dimension.Pixels)?.px ?: return false
        val height = (options.size.height as? Dimension.Pixels)?.px ?: return false
        return width <= maxRasterSizePx && height <= maxRasterSizePx
    }

    private companion object {
        const val DEFAULT_MAX_RASTER_SVG_PX = 256
    }
}

/**
 * Parses an SVG into [VectorSvg], whose [asImage] returns a viewport-bounded vector [Picture]
 * instead of Coil's built-in `SvgImage` (which leaves `RenderOptions.viewPort` unset and therefore
 * draws at full window canvas size whenever `renderToBitmap = false`).
 */
@OptIn(ExperimentalCoilApi::class)
internal object VectorSvgParser : Svg.Parser {
    override fun parse(source: BufferedSource): Svg = VectorSvg(SVG.getFromInputStream(source.inputStream()))
}

@OptIn(ExperimentalCoilApi::class)
private class VectorSvg(
    private val svg: SVG,
) : Svg {
    // Captured before Coil's `SvgDecoder` overwrites `width` and `height` to `"100%"`, so the
    // resulting vector image always keeps the document's own intrinsic size instead of adopting
    // whatever thumbnail or column box happened to decode it first.
    private val declaredWidth: Float = svg.documentWidth
    private val declaredHeight: Float = svg.documentHeight
    private val declaredViewBox: RectF? = svg.documentViewBox?.let(::RectF)
    private var renderOptions: RenderOptions? = null

    override var viewBox: Svg.ViewBox?
        get() = svg.documentViewBox?.let { Svg.ViewBox(it.left, it.top, it.right, it.bottom) }
        set(value) {
            if (value == null) throw UnsupportedOperationException()
            svg.setDocumentViewBox(value.left, value.top, value.right - value.left, value.bottom - value.top)
        }

    override val width: Float
        get() = svg.documentWidth

    override val height: Float
        get() = svg.documentHeight

    override fun width(value: String) {
        svg.setDocumentWidth(value)
    }

    override fun height(value: String) {
        svg.setDocumentHeight(value)
    }

    override fun options(options: Options) {
        options.css?.let { css ->
            renderOptions = RenderOptions().css(css)
        }
    }

    override fun asImage(width: Int, height: Int): Image {
        val (intrinsicWidth, intrinsicHeight) = intrinsicDimensions(fallbackWidth = width, fallbackHeight = height)
        val picture = svg.renderToPicture(intrinsicWidth, intrinsicHeight, renderOptions)
        return VectorSvgImage(picture = picture, width = intrinsicWidth, height = intrinsicHeight)
    }

    private fun intrinsicDimensions(fallbackWidth: Int, fallbackHeight: Int): Pair<Int, Int> {
        val w: Float
        val h: Float
        when {
            declaredWidth > 0f && declaredHeight > 0f -> {
                w = declaredWidth
                h = declaredHeight
            }

            declaredViewBox != null && declaredViewBox.width() > 0f && declaredViewBox.height() > 0f -> {
                w = declaredViewBox.width()
                h = declaredViewBox.height()
            }

            else -> {
                return fallbackWidth.coerceAtLeast(1) to fallbackHeight.coerceAtLeast(1)
            }
        }
        return w.roundToInt().coerceAtLeast(1) to h.roundToInt().coerceAtLeast(1)
    }
}

/**
 * A Coil [Image] backed by an immutable Android [Picture] (Skia vector display list).
 *
 * Recording happens once on Coil's background decode thread with an explicit viewport matching
 * [width] × [height]. At draw time Compose scales the canvas to the target bounds (and applies any
 * viewer zoom transform) and replays vector paths and glyphs directly on the GPU canvas without an
 * intermediate fixed-size bitmap.
 */
internal class VectorSvgImage(
    private val picture: Picture,
    override val width: Int,
    override val height: Int,
) : Image {
    override val size: Long = VECTOR_IMAGE_ESTIMATED_BYTES

    override val shareable: Boolean = true

    override fun draw(canvas: Canvas) {
        canvas.drawPicture(picture)
    }

    private companion object {
        // Matches Coil's own `SvgImage.size`: lightweight vector commands rather than a pixel buffer.
        const val VECTOR_IMAGE_ESTIMATED_BYTES = 2048L
    }
}

/**
 * Resolves modern CSS generic/system font keywords to the device's system typefaces instead of
 * letting AndroidSVG fall through every unrecognised name to `Typeface.SERIF`.
 *
 * Deliberately resolves ONLY CSS generic keywords (`system-ui`, `-apple-system`, `ui-monospace`,
 * `ui-serif`, etc.) and returns null for all named fonts (`SimHei`, `PingFang SC`, `Microsoft YaHei`,
 * `Noto Sans SC`, `Consolas`, etc.). Terminal reports routinely list CJK fonts *before* `monospace`
 * (`"PingFang SC", "Microsoft YaHei", "Consolas", monospace`): returning a proportional typeface
 * for those named CJK fonts short-circuits AndroidSVG's single-typeface loop and destroys monospace
 * column alignment. Stacks without any generic keyword receive an inferred fallback keyword from
 * [rewriteForAndroidSvg] instead.
 */
internal object SystemSvgFontResolver : SVGExternalFileResolver() {
    private val registered = AtomicBoolean(false)

    // AndroidSVG does not cache `Typeface` instances returned by `resolveFont`.
    private val cache = ConcurrentHashMap<TypefaceKey, Typeface>()

    fun ensureRegistered() {
        if (registered.compareAndSet(false, true)) {
            SVG.registerExternalFileResolver(this)
        }
    }

    override fun resolveFont(fontFamily: String?, fontWeight: Int, fontStyle: String?): Typeface? {
        val family = fontFamily?.trim()?.lowercase(Locale.ROOT) ?: return null
        val group =
            when (family) {
                in SYSTEM_UI_KEYWORDS -> FontGroup.SYSTEM_DEFAULT
                in MONOSPACE_KEYWORDS -> FontGroup.MONOSPACE
                in SERIF_KEYWORDS -> FontGroup.SERIF
                else -> return null
            }
        val italic =
            fontStyle.equals("Italic", ignoreCase = true) ||
                fontStyle.equals("Oblique", ignoreCase = true)
        val normalizedWeight = fontWeight.coerceIn(1, 1000)
        return cache.computeIfAbsent(TypefaceKey(group, normalizedWeight, italic)) { key ->
            val base =
                when (key.group) {
                    FontGroup.SYSTEM_DEFAULT -> Typeface.DEFAULT
                    FontGroup.MONOSPACE -> Typeface.MONOSPACE
                    FontGroup.SERIF -> Typeface.SERIF
                }
            if (key.group == FontGroup.SYSTEM_DEFAULT && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                Typeface.create(base, key.weight, key.italic)
            } else {
                val style =
                    when {
                        key.weight > BOLD_WEIGHT_THRESHOLD && key.italic -> Typeface.BOLD_ITALIC
                        key.weight > BOLD_WEIGHT_THRESHOLD -> Typeface.BOLD
                        key.italic -> Typeface.ITALIC
                        else -> Typeface.NORMAL
                    }
                if (style == Typeface.NORMAL) base else Typeface.create(base, style)
            }
        }
    }

    private enum class FontGroup { SYSTEM_DEFAULT, MONOSPACE, SERIF }

    private data class TypefaceKey(
        val group: FontGroup,
        val weight: Int,
        val italic: Boolean,
    )

    private const val BOLD_WEIGHT_THRESHOLD = 500

    private val SYSTEM_UI_KEYWORDS =
        setOf(
            "system-ui",
            "-apple-system",
            "blinkmacsystemfont",
            "ui-sans-serif",
            "ui-rounded",
            "sans-serif",
        )

    private val MONOSPACE_KEYWORDS =
        setOf(
            "ui-monospace",
            "monospace",
        )

    private val SERIF_KEYWORDS =
        setOf(
            "ui-serif",
            "serif",
        )
}

internal enum class SvgFontFamily(val cssKeyword: String) {
    MONOSPACE("monospace"),
    SANS_SERIF("system-ui"),
    SERIF("serif"),
}

/** What the rewrite needs to know about the font the document will be drawn in. */
internal interface SvgTextMetrics {
    /** The advance of `0`, in em — CSS's definition of `1ch`. */
    val chWidthEm: Float

    /** How far to drop a baseline to centre its line on a given y, in em. */
    val centralBaselineDyEm: Float

    /** The width [text] will occupy when drawn at [fontSizePx], in px. */
    fun widthOf(
        text: String,
        fontSizePx: Float,
        fontFamily: SvgFontFamily = SvgFontFamily.MONOSPACE,
        bold: Boolean = false,
        italic: Boolean = false,
    ): Float
}

/**
 * Rewrites [svg] into the subset of SVG that AndroidSVG understands, or returns null when it already
 * is — a null means "nothing here needs me", and the caller passes the original bytes through.
 */
internal fun rewriteForAndroidSvg(svg: String, metrics: SvgTextMetrics): String? {
    var out = svg

    // Strip `@font-face { ... }` blocks inside `<style>` — AndroidSVG 1.4 ignores `@font-face`
    // anyway, and embedded WOFF2 base64 payloads can be hundreds of kilobytes containing their own
    // `font-family:` declarations that must not be rewritten as element rules.
    if (out.contains("@font-face", ignoreCase = true) && out.contains("<style", ignoreCase = true)) {
        out =
            STYLE_BLOCK.replace(out) { style ->
                style.groupValues[1] + AT_FONT_FACE.replace(style.groupValues[2], "") + style.groupValues[3]
            }
    }

    // AndroidSVG 1.4's `SVGParser.parseFont()` has an inverted condition bug (`if (!systemFonts.contains) return;`)
    // that silently drops EVERY CSS `font:` shorthand (`font: 15px "NQ Plex Mono", monospace`).
    // Expand `font:` shorthands into explicit `font-style`/`font-weight`/`font-size`/`font-family`
    // declarations before the rest of the rewrites read `font-size` and `font-family`.
    if (out.contains("font", ignoreCase = true)) {
        out = expandFontShorthands(out)
    }

    // `ch` becomes `em` rather than `px` on purpose: em is the one font-relative unit AndroidSVG
    // resolves itself, so the rewrite stays correct whatever font-size the document's CSS turns out
    // to set, and it never has to guess one. Only inside tags — a `<tspan>` may legitimately contain
    // the text "5ch", and mangling what a report says is worse than not drawing it.
    if (out.contains("ch")) {
        out =
            TAG.replace(out) { tag ->
                val raw = tag.value
                if (!raw.contains("ch")) {
                    raw
                } else {
                    CH_LENGTH.replace(raw) { length ->
                        val value = length.groupValues[1].toFloatOrNull() ?: return@replace length.value
                        "${(value * metrics.chWidthEm).svgNumber()}em"
                    }
                }
            }
    }

    // The root's own size is the one place the rewrite has to commit to pixels: AndroidSVG reports
    // `getDocumentWidth() == -1` for any font-relative root size, and an SVG with no intrinsic size
    // and no viewBox leaves Coil nothing to scale to. Width is also where the grid has to be made
    // honest — see the class comment — so it is the wider of what the document declares and what its
    // longest line will actually draw as. Everything inside stays relative and stays put.
    if (out.contains("em\"")) {
        ROOT_TAG.find(out)?.let { root ->
            if (ROOT_SIZE.containsMatchIn(root.value)) {
                val fontSize = resolveBaseFontSize(out)
                val drawnWidth = widestDrawnLine(out, metrics, fontSize)
                val absolute =
                    ROOT_SIZE.replace(root.value) { size ->
                        val declared = size.groupValues[2].toFloatOrNull()?.times(fontSize) ?: return@replace size.value
                        val px = if (size.groupValues[1] == "width") maxOf(declared, drawnWidth) else declared
                        """${size.groupValues[1]}="${px.svgNumber()}px""""
                    }
                out = out.replaceRange(root.range, absolute)
            }
        }
    }

    // Emulating `dominant-baseline: central|middle` with an explicit `dy`. A stylesheet rule shifts
    // every `<text>` lacking `dy=`; an inline attribute or inline style shifts only that `<text>`.
    if (out.contains("dominant-baseline", ignoreCase = true)) {
        val dyEm = "${metrics.centralBaselineDyEm.svgNumber()}em"
        val stylesheetHasCentralBaseline =
            out.contains("<style", ignoreCase = true) &&
                STYLE_BLOCK.findAll(out).any { CENTRAL_BASELINE_CSS.containsMatchIn(it.groupValues[2]) }
        out =
            if (stylesheetHasCentralBaseline) {
                TEXT_WITHOUT_DY.replace(out) { """<text dy="$dyEm"""" }
            } else {
                TEXT_OPEN_TAG.replace(out) { tag ->
                    val raw = tag.value
                    if (!raw.contains("dominant-baseline", ignoreCase = true)) return@replace raw
                    val wantsCentral =
                        CENTRAL_BASELINE_ATTR.containsMatchIn(raw) || CENTRAL_BASELINE_CSS.containsMatchIn(raw)
                    if (wantsCentral && !DY_ATTR.containsMatchIn(raw)) {
                        raw.replaceFirst(TEXT_OPEN_PREFIX, """$1 dy="$dyEm"""")
                    } else {
                        raw
                    }
                }
            }
    }

    // AndroidSVG ignores CSS `white-space: pre` / `pre-wrap` and collapses runs of spaces unless
    // `xml:space="preserve"` is present. Mirror stylesheet rules onto `<svg>` and inline styles onto
    // their own element so character-grid spacing matches the browser.
    if (out.contains("white-space", ignoreCase = true)) {
        out = preservePreformattedWhitespace(out)
    }

    val hasTextElement = HAS_TEXT_ELEMENT.containsMatchIn(out)

    // AndroidSVG falls back to `Typeface.SERIF` whenever `font-family` is unset on a styled `<text>`
    // (e.g. `<text font-weight="600">`) or when every named family in a stack fails to resolve.
    // Gated on text elements so pure-shape SVGs still take the untouched zero-allocation path.
    if (hasTextElement) {
        out = applySystemFontFallback(out)
    }

    // AndroidSVG 1.4 does not implement SVG `textLength` / `lengthAdjust`. When a `<text>` pins its
    // exact horizontal span (e.g. NodeQuality character-grid reports), emulate `spacingAndGlyphs`
    // with a horizontal scale anchored at `x` whenever the system font's measured advance differs.
    if (out.contains("textLength", ignoreCase = true) && TEXT_LENGTH_ATTR.containsMatchIn(out)) {
        out = applyTextLengthScaling(out, metrics)
    }

    // AndroidSVG 1.4 uses `XmlPullParser.nextToken()` without handling `ENTITY_REF`, silently
    // dropping every `&lt;`, `&amp;`, `&#43;`, etc. inside `<text>` / `<tspan>` content.
    if ('&' in out && hasTextElement) {
        out = resolveTextEntitiesForAndroidSvg(out)
    }

    return out.takeIf { it != svg }
}

private fun expandFontShorthands(svg: String): String {
    var out = svg
    if (out.contains("<style", ignoreCase = true)) {
        out =
            STYLE_BLOCK.replace(out) { style ->
                val css = style.groupValues[2]
                if (!css.contains("font", ignoreCase = true)) {
                    style.value
                } else {
                    style.groupValues[1] + expandCssFontShorthands(css) + style.groupValues[3]
                }
            }
    }
    if (out.contains("style", ignoreCase = true)) {
        out =
            TAG.replace(out) { tag ->
                var rewritten = tag.value
                if (!rewritten.contains("font", ignoreCase = true) || !rewritten.contains("style", ignoreCase = true)) {
                    return@replace rewritten
                }
                rewritten =
                    STYLE_ATTR_DQ.replace(rewritten) { m ->
                        m.groupValues[1] + expandCssFontShorthands(m.groupValues[2]) + m.groupValues[3]
                    }
                rewritten =
                    STYLE_ATTR_SQ.replace(rewritten) { m ->
                        m.groupValues[1] + expandCssFontShorthands(m.groupValues[2]) + m.groupValues[3]
                    }
                rewritten
            }
    }
    return out
}

private fun expandCssFontShorthands(css: String): String =
    CSS_FONT_SHORTHAND.replace(css) { match ->
        val expanded = parseFontShorthand(match.groupValues[1]) ?: return@replace match.value
        expanded
    }

private fun parseFontShorthand(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val importantMatch = CSS_IMPORTANT.find(trimmed)
    val core = if (importantMatch != null) trimmed.substring(0, importantMatch.range.first).trimEnd() else trimmed
    val importantSuffix = if (importantMatch != null) " !important" else ""
    val sizeMatch = FONT_SHORTHAND_SIZE.find(core) ?: return null
    val prefix = core.substring(0, sizeMatch.range.first).trim()
    val family = core.substring(sizeMatch.range.last + 1).trim()
    if (family.isEmpty()) return null

    var fontStyle: String? = null
    var fontWeight: String? = null
    if (prefix.isNotEmpty()) {
        for (token in prefix.split(WHITESPACE)) {
            val lower = token.lowercase(Locale.ROOT)
            when {
                lower == "italic" || lower == "oblique" -> fontStyle = lower

                lower == "bold" || lower == "bolder" || lower == "lighter" || lower in NUMERIC_FONT_WEIGHTS ->
                    fontWeight = lower

                lower == "normal" || lower == "small-caps" -> Unit

                else -> return null
            }
        }
    }

    val fontSize = sizeMatch.groupValues[1]
    return buildList {
        if (fontStyle != null) add("font-style:$fontStyle$importantSuffix")
        if (fontWeight != null) add("font-weight:$fontWeight$importantSuffix")
        add("font-size:$fontSize$importantSuffix")
        add("font-family:$family$importantSuffix")
    }.joinToString(";")
}

private fun applyTextLengthScaling(svg: String, metrics: SvgTextMetrics): String {
    val baseFontSize = resolveBaseFontSize(svg)
    val baseFontFamily = resolveBaseFontFamily(svg)
    val rootPreservesSpace = ROOT_TAG.find(svg)?.value?.let { XML_SPACE_PRESERVE.containsMatchIn(it) } == true
    val classFontFamilies = collectClassFontFamilies(svg)
    return TEXT_ELEMENT.replace(svg) { match ->
        val attrs = match.groupValues[1]
        val body = match.groupValues[2]
        val targetLength = TEXT_LENGTH_VALUE.find(attrs)?.groupValues?.get(1)?.toFloatOrNull() ?: return@replace match.value
        if (targetLength <= 0f) return@replace match.value
        if (TRANSFORM_ATTR.containsMatchIn(attrs) || NON_START_ANCHOR_ATTR.containsMatchIn(attrs)) {
            return@replace match.value
        }
        val x = X_IN_PX.find(attrs)?.groupValues?.get(1)?.toFloatOrNull() ?: 0f
        val preservesSpace =
            when {
                XML_SPACE_PRESERVE.containsMatchIn(attrs) -> true
                XML_SPACE_DEFAULT.containsMatchIn(attrs) -> false
                else -> rootPreservesSpace
            }
        val text = drawnText(body, preserveSpace = preservesSpace)
        if (text.isEmpty()) return@replace match.value
        val inlineStyle = extractInlineStyle(attrs)
        val elementFontSize =
            inlineStyle?.let { CSS_FONT_SIZE.find(it)?.groupValues?.get(1)?.toFloatOrNull() }
                ?: FONT_SIZE_ATTR.find(attrs)?.groupValues?.get(1)?.toFloatOrNull()
                ?: baseFontSize
        val elementFontFamily =
            inlineStyle?.let { CSS_FONT_FAMILY.find(it)?.groupValues?.get(2)?.let(::classifyFontFamily) }
                ?: extractFontFamilyAttr(attrs)?.let(::classifyFontFamily)
                ?: extractClasses(attrs).firstNotNullOfOrNull { classFontFamilies[it] }
                ?: baseFontFamily
        val bold = isBoldText(attrs, inlineStyle)
        val italic = isItalicText(attrs, inlineStyle)
        val measured =
            metrics.widthOf(
                text = text,
                fontSizePx = elementFontSize,
                fontFamily = elementFontFamily,
                bold = bold,
                italic = italic,
            )
        if (measured <= 0f) return@replace match.value
        val scaleX = targetLength / measured
        if (scaleX !in MIN_TEXT_LENGTH_SCALE..MAX_TEXT_LENGTH_SCALE || kotlin.math.abs(scaleX - 1f) <= TEXT_LENGTH_TOLERANCE) {
            return@replace match.value
        }
        val transform =
            if (x == 0f) {
                """scale(${scaleX.svgNumber()},1)"""
            } else {
                """translate(${x.svgNumber()},0) scale(${scaleX.svgNumber()},1) translate(${(-x).svgNumber()},0)"""
            }
        """<text$attrs transform="$transform">$body</text>"""
    }
}

private fun resolveBaseFontSize(svg: String): Float {
    var rootScoped: Float? = null
    for (style in STYLE_BLOCK.findAll(svg)) {
        for (rule in CSS_RULE.findAll(style.groupValues[2])) {
            if (targetsGlobalText(rule.groupValues[1])) {
                CSS_FONT_SIZE.find(rule.groupValues[2])?.groupValues?.get(1)?.toFloatOrNull()?.let {
                    rootScoped = it
                }
            }
        }
    }
    if (rootScoped != null) return rootScoped
    ROOT_TAG.find(svg)?.value?.let { root ->
        extractInlineStyle(root)?.let { CSS_FONT_SIZE.find(it)?.groupValues?.get(1)?.toFloatOrNull() }?.let { return it }
        FONT_SIZE_ATTR.find(root)?.groupValues?.get(1)?.toFloatOrNull()?.let { return it }
    }
    return DEFAULT_FONT_SIZE_PX
}

private fun resolveBaseFontFamily(svg: String): SvgFontFamily {
    var rootScoped: SvgFontFamily? = null
    for (style in STYLE_BLOCK.findAll(svg)) {
        for (rule in CSS_RULE.findAll(style.groupValues[2])) {
            if (targetsGlobalText(rule.groupValues[1])) {
                CSS_FONT_FAMILY.find(rule.groupValues[2])?.groupValues?.get(2)?.let {
                    rootScoped = classifyFontFamily(it)
                }
            }
        }
    }
    if (rootScoped != null) return rootScoped
    ROOT_TAG.find(svg)?.value?.let { root ->
        extractInlineStyle(root)?.let { CSS_FONT_FAMILY.find(it)?.groupValues?.get(2) }?.let { return classifyFontFamily(it) }
        extractFontFamilyAttr(root)?.let { return classifyFontFamily(it) }
    }
    return SvgFontFamily.MONOSPACE
}

private fun collectClassFontFamilies(svg: String): Map<String, SvgFontFamily> {
    val result = mutableMapOf<String, SvgFontFamily>()
    for (style in STYLE_BLOCK.findAll(svg)) {
        for (rule in CSS_RULE.findAll(style.groupValues[2])) {
            val familyValue = CSS_FONT_FAMILY.find(rule.groupValues[2])?.groupValues?.get(2) ?: continue
            val classified = classifyFontFamily(familyValue)
            for (selector in rule.groupValues[1].split(',')) {
                val classMatch = SIMPLE_CLASS_SELECTOR.matchEntire(selector.trim()) ?: continue
                result[classMatch.groupValues[1]] = classified
            }
        }
    }
    return result
}

private fun targetsGlobalText(selectorList: String): Boolean =
    selectorList.split(',').any { selector ->
        val normalized = selector.trim().lowercase(Locale.ROOT)
        normalized == "svg" || normalized == "*" || normalized == "text"
    }

private fun extractInlineStyle(attrs: String): String? =
    STYLE_ATTR_DQ.find(attrs)?.groupValues?.get(2) ?: STYLE_ATTR_SQ.find(attrs)?.groupValues?.get(2)

private fun extractFontFamilyAttr(attrs: String): String? =
    ATTR_FONT_FAMILY_DQ.find(attrs)?.groupValues?.get(2) ?: ATTR_FONT_FAMILY_SQ.find(attrs)?.groupValues?.get(2)

private fun extractClasses(attrs: String): List<String> {
    val raw = CLASS_ATTR_DQ.find(attrs)?.groupValues?.get(1) ?: CLASS_ATTR_SQ.find(attrs)?.groupValues?.get(1) ?: return emptyList()
    return raw.trim().split(WHITESPACE).filter { it.isNotEmpty() }
}

private fun isBoldText(attrs: String, inlineStyle: String?): Boolean {
    val raw =
        inlineStyle?.let { CSS_FONT_WEIGHT.find(it)?.groupValues?.get(1) }
            ?: FONT_WEIGHT_ATTR.find(attrs)?.groupValues?.get(1)
            ?: return false
    val lower = raw.trim().lowercase(Locale.ROOT)
    if (lower == "bold" || lower == "bolder") return true
    return lower.toIntOrNull()?.let { it > BOLD_WEIGHT_LIMIT } == true
}

private fun isItalicText(attrs: String, inlineStyle: String?): Boolean {
    val raw =
        inlineStyle?.let { CSS_FONT_STYLE.find(it)?.groupValues?.get(1) }
            ?: FONT_STYLE_ATTR.find(attrs)?.groupValues?.get(1)
            ?: return false
    val lower = raw.trim().lowercase(Locale.ROOT)
    return lower == "italic" || lower == "oblique"
}

private fun classifyFontFamily(value: String): SvgFontFamily {
    val core = CSS_IMPORTANT.replace(value, "").trim()
    val families =
        core
            .split(',')
            .map { decodeXmlEntities(it).trim().trim('"', '\'').lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
    for (family in families) {
        when (family) {
            "monospace", "ui-monospace" -> return SvgFontFamily.MONOSPACE

            "serif", "ui-serif" -> return SvgFontFamily.SERIF

            "sans-serif", "system-ui", "-apple-system", "blinkmacsystemfont", "ui-sans-serif", "ui-rounded" ->
                return SvgFontFamily.SANS_SERIF
        }
    }
    return when {
        families.any(::isMonospaceFamilyName) -> SvgFontFamily.MONOSPACE
        families.any(::isSerifFamilyName) -> SvgFontFamily.SERIF
        else -> SvgFontFamily.SANS_SERIF
    }
}

private fun preservePreformattedWhitespace(svg: String): String {
    var out = svg
    var globalPre = false
    val preClasses = mutableSetOf<String>()
    for (style in STYLE_BLOCK.findAll(out)) {
        for (rule in CSS_RULE.findAll(style.groupValues[2])) {
            if (!WHITE_SPACE_PRE_CSS.containsMatchIn(rule.groupValues[2])) continue
            val selectors = rule.groupValues[1]
            if (targetsGlobalText(selectors)) {
                globalPre = true
            } else {
                for (selector in selectors.split(',')) {
                    SIMPLE_CLASS_SELECTOR.matchEntire(selector.trim())?.let {
                        preClasses += it.groupValues[1]
                    }
                }
            }
        }
    }
    if (globalPre) {
        ROOT_TAG.find(out)?.let { root ->
            if (!XML_SPACE_ATTR.containsMatchIn(root.value)) {
                val preserved = root.value.replaceFirst(SVG_OPEN_PREFIX, """$1 xml:space="preserve"""")
                out = out.replaceRange(root.range, preserved)
            }
        }
    } else if (preClasses.isNotEmpty() || WHITE_SPACE_PRE_CSS.containsMatchIn(out)) {
        out =
            TAG.replace(out) { tag ->
                val raw = tag.value
                val matchesInline = WHITE_SPACE_PRE_CSS.containsMatchIn(raw)
                val matchesClass = preClasses.isNotEmpty() && extractClasses(raw).any { it in preClasses }
                if ((matchesInline || matchesClass) && !XML_SPACE_ATTR.containsMatchIn(raw)) {
                    raw.replaceFirst(TAG_NAME_PREFIX, """$1 xml:space="preserve"""")
                } else {
                    raw
                }
            }
    }
    return out
}

private fun applySystemFontFallback(svg: String): String {
    var out = svg

    // Lowest-specificity default on `<svg>` so any `<style>` rule, inline style, or child
    // `font-family` attribute wins, while `<text font-weight="bold">` without a `font-family`
    // inherits `system-ui` instead of AndroidSVG's hardcoded `serif`.
    ROOT_TAG.find(out)?.let { root ->
        if (!FONT_FAMILY_ATTR.containsMatchIn(root.value)) {
            val withDefaultFont = root.value.replaceFirst(SVG_OPEN_PREFIX, """$1 font-family="system-ui"""")
            out = out.replaceRange(root.range, withDefaultFont)
        }
    }

    if (!out.contains("font-family", ignoreCase = true)) return out

    // Append an inferred generic fallback to any `font-family` list inside `<style>` that has none.
    if (out.contains("<style", ignoreCase = true)) {
        out =
            STYLE_BLOCK.replace(out) { style ->
                val css = style.groupValues[2]
                if (!css.contains("font-family", ignoreCase = true)) {
                    style.value
                } else {
                    style.groupValues[1] + rewriteCssFontFamilies(css) + style.groupValues[3]
                }
            }
    }

    // Same for `font-family="..."` and `style="... font-family: ..."` attributes on elements.
    out =
        TAG.replace(out) { tag ->
            var rewritten = tag.value
            if (!rewritten.contains("font-family", ignoreCase = true)) return@replace rewritten
            rewritten =
                ATTR_FONT_FAMILY_DQ.replace(rewritten) { m ->
                    m.groupValues[1] + ensureGenericFontFallback(m.groupValues[2]) + m.groupValues[3]
                }
            rewritten =
                ATTR_FONT_FAMILY_SQ.replace(rewritten) { m ->
                    m.groupValues[1] + ensureGenericFontFallback(m.groupValues[2]) + m.groupValues[3]
                }
            rewritten =
                STYLE_ATTR_DQ.replace(rewritten) { m ->
                    m.groupValues[1] + rewriteCssFontFamilies(m.groupValues[2]) + m.groupValues[3]
                }
            rewritten =
                STYLE_ATTR_SQ.replace(rewritten) { m ->
                    m.groupValues[1] + rewriteCssFontFamilies(m.groupValues[2]) + m.groupValues[3]
                }
            rewritten
        }

    return out
}

private fun rewriteCssFontFamilies(css: String): String =
    CSS_FONT_FAMILY.replace(css) { m ->
        m.groupValues[1] + ensureGenericFontFallback(m.groupValues[2])
    }

private fun ensureGenericFontFallback(value: String): String {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return value
    val importantMatch = CSS_IMPORTANT.find(value)
    val core = if (importantMatch != null) value.substring(0, importantMatch.range.first).trimEnd() else value.trimEnd()
    val importantSuffix = if (importantMatch != null) " !important" else ""
    val families =
        core
            .split(',')
            .map { decodeXmlEntities(it).trim().trim('"', '\'').lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
    if (families.any { it in GENERIC_FONT_FAMILIES }) return value
    val fallback =
        when {
            families.any(::isMonospaceFamilyName) -> "ui-monospace"
            families.any(::isSerifFamilyName) -> "ui-serif"
            else -> "system-ui"
        }
    return "$core, $fallback$importantSuffix"
}

private fun isMonospaceFamilyName(name: String): Boolean =
    "mono" in name ||
        "code" in name ||
        name in MONOSPACE_FAMILY_HINTS

private fun isSerifFamilyName(name: String): Boolean =
    "serif" in name ||
        "song" in name ||
        name in SERIF_FAMILY_HINTS

/**
 * Rewrites XML entity and numeric character references inside `<text>...</text>` character data so
 * AndroidSVG 1.4 does not drop them. Existing `<![CDATA[...]]>`, XML comments, and child tags
 * (whose attribute values `XmlPullParser` already decodes) are passed through untouched.
 */
private fun resolveTextEntitiesForAndroidSvg(svg: String): String =
    TEXT_ELEMENT.replace(svg) { match ->
        val attrs = match.groupValues[1]
        val body = match.groupValues[2]
        if ('&' !in body) return@replace match.value
        val rewrittenBody = rewriteTextBodyEntities(body)
        if (rewrittenBody == body) match.value else "<text$attrs>$rewrittenBody</text>"
    }

private fun rewriteTextBodyEntities(body: String): String {
    val result = StringBuilder(body.length)
    var cursor = 0
    for (token in TEXT_BODY_NON_TEXT_TOKEN.findAll(body)) {
        if (token.range.first > cursor) {
            appendDecodedXmlText(result, body.substring(cursor, token.range.first))
        }
        result.append(token.value)
        cursor = token.range.last + 1
    }
    if (cursor < body.length) {
        appendDecodedXmlText(result, body.substring(cursor))
    }
    return result.toString()
}

private fun appendDecodedXmlText(out: StringBuilder, text: String) {
    if ('&' !in text) {
        out.append(text)
        return
    }
    var cursor = 0
    for (match in ENTITY.findAll(text)) {
        if (match.range.first > cursor) {
            out.append(text, cursor, match.range.first)
        }
        val decoded = decodeXmlEntity(match.groupValues[1])
        when {
            decoded == null -> out.append(match.value)

            decoded == "<" || decoded == "&" || (decoded == ">" && out.endsWith("]]")) -> {
                out.append("<![CDATA[").append(decoded).append("]]>")
            }

            else -> out.append(decoded)
        }
        cursor = match.range.last + 1
    }
    if (cursor < text.length) {
        out.append(text, cursor, text.length)
    }
}

private fun decodeXmlEntity(body: String): String? {
    val codePoint =
        when {
            body.startsWith("#x") || body.startsWith("#X") -> body.drop(2).toIntOrNull(16)
            body.startsWith("#") -> body.drop(1).toIntOrNull()
            else -> return NAMED_ENTITIES[body]
        } ?: return null
    if (!isValidXml10CodePoint(codePoint)) return null
    return String(Character.toChars(codePoint))
}

private fun isValidXml10CodePoint(cp: Int): Boolean =
    cp == 0x9 ||
        cp == 0xA ||
        cp == 0xD ||
        cp in 0x20..0xD7FF ||
        cp in 0xE000..0xFFFD ||
        cp in 0x10000..0x10FFFF

/** How far right the longest line reaches once drawn, in px. Lengths here are already in em. */
private fun widestDrawnLine(svg: String, metrics: SvgTextMetrics, fontSizePx: Float): Float =
    TEXT_ELEMENT
        .findAll(svg)
        .maxOfOrNull { line ->
            val start = X_IN_EM.find(line.groupValues[1])?.groupValues?.get(1)?.toFloatOrNull() ?: 0f
            start * fontSizePx + metrics.widthOf(drawnText(line.groupValues[2], preserveSpace = true), fontSizePx)
        } ?: 0f

/**
 * The characters a `<text>` puts on screen: its `<tspan>` markup removed, its entities resolved,
 * and its XML whitespace normalised according to [preserveSpace].
 *
 * Numeric references matter as much as named ones — these reports separate the mail providers they
 * tested with `&#43;`, and measuring that as five characters rather than one made a 73-column line
 * come out 30 columns too wide, which would have padded the document with empty space.
 */
private fun drawnText(markup: String, preserveSpace: Boolean = true): String {
    val decoded = decodeXmlEntities(markup.replace(TAG, ""))
    return if (preserveSpace) {
        decoded.replace(PRESERVE_SPACE_NEWLINE_OR_TAB, " ")
    } else {
        decoded
            .replace("\r", "")
            .replace("\n", "")
            .replace('\t', ' ')
            .replace(MULTI_SPACE, " ")
            .trim(' ')
    }
}

private fun decodeXmlEntities(text: String): String =
    if ('&' !in text) {
        text
    } else {
        ENTITY.replace(text) { entity ->
            decodeXmlEntity(entity.groupValues[1]) ?: entity.value
        }
    }

private val ENTITY = Regex("""&(#[xX]?[0-9a-fA-F]+|[a-zA-Z]+);""")

private val NAMED_ENTITIES =
    mapOf("lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "amp" to "&")

/**
 * A length the SVG grammar accepts and a reader can still recognise: `Float.toString` would put
 * `0.90000004` in the file. `Locale.ROOT` because a decimal comma is not a number here.
 */
private fun Float.svgNumber(): String {
    if (isFinite() && this > -1_000_000_000f && this < 1_000_000_000f) {
        val scaled = kotlin.math.round(this.toDouble() * 10_000.0).toLong()
        if (scaled == 0L) return "0"
        val negative = scaled < 0L
        val absScaled = if (negative) -scaled else scaled
        val whole = absScaled / 10_000L
        var frac = (absScaled % 10_000L).toInt()
        if (frac == 0) return if (negative) "-$whole" else whole.toString()
        var digits = 4
        while (frac % 10 == 0) {
            frac /= 10
            digits--
        }
        return buildString(16) {
            if (negative) append('-')
            append(whole)
            append('.')
            val fracStr = frac.toString()
            repeat(digits - fracStr.length) { append('0') }
            append(fracStr)
        }
    }
    return "%.4f".format(Locale.ROOT, this).trimEnd('0').trimEnd('.')
}

private val TAG = Regex("""<[a-zA-Z/][^>]*>""")
private val TAG_NAME_PREFIX = Regex("""^(<[a-zA-Z][a-zA-Z0-9:_-]*)\b""")
private val CH_LENGTH = Regex("""(-?[0-9]*\.?[0-9]+)ch(?=["';\s)])""")
private val ROOT_TAG = Regex("""<svg\b[^>]*>""", RegexOption.IGNORE_CASE)
private val SVG_OPEN_PREFIX = Regex("""^(<svg)\b""", RegexOption.IGNORE_CASE)
private val ROOT_SIZE = Regex("""\b(width|height)="([0-9.]+)em"""")
private val CSS_FONT_SIZE = Regex("""font-size\s*:\s*([0-9.]+)px""")
private val CENTRAL_BASELINE_CSS = Regex("""dominant-baseline\s*:\s*(central|middle)\b""", RegexOption.IGNORE_CASE)
private val CENTRAL_BASELINE_ATTR = Regex("""\bdominant-baseline\s*=\s*["'](central|middle)["']""", RegexOption.IGNORE_CASE)
private val DY_ATTR = Regex("""\bdy\s*=""", RegexOption.IGNORE_CASE)
private val TEXT_WITHOUT_DY = Regex("""<text\b(?![^>]*\bdy=)""")
private val TEXT_OPEN_TAG = Regex("""<text\b[^>]*>""", RegexOption.IGNORE_CASE)
private val TEXT_OPEN_PREFIX = Regex("""^(<text)\b""", RegexOption.IGNORE_CASE)
private val TEXT_ELEMENT =
    Regex("""<text\b([^>]*?)(?<!/)>(.*?)</text>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val TEXT_BODY_NON_TEXT_TOKEN =
    Regex("""<!\[CDATA\[.*?]]>|<![-]{2}.*?[-]{2}>|<[a-zA-Z/][^>]*>""", RegexOption.DOT_MATCHES_ALL)
private val X_IN_EM = Regex("""\bx="(-?[0-9.]+)em"""")
private val HAS_TEXT_ELEMENT = Regex("""<(?:text|tspan)\b""", RegexOption.IGNORE_CASE)
private val WHITE_SPACE_PRE_CSS = Regex("""white-space\s*:\s*pre(?:-wrap)?\b""", RegexOption.IGNORE_CASE)
private val XML_SPACE_ATTR = Regex("""\bxml:space\s*=""", RegexOption.IGNORE_CASE)
private val XML_SPACE_PRESERVE = Regex("""\bxml:space\s*=\s*["']preserve["']""", RegexOption.IGNORE_CASE)
private val XML_SPACE_DEFAULT = Regex("""\bxml:space\s*=\s*["']default["']""", RegexOption.IGNORE_CASE)
private val FONT_FAMILY_ATTR = Regex("""\bfont-family\s*=""", RegexOption.IGNORE_CASE)
private val STYLE_BLOCK = Regex("""(<style\b[^>]*>)(.*?)(</style>)""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val AT_FONT_FACE = Regex("""@font-face\s*\{[^}]*\}""", RegexOption.IGNORE_CASE)
private val CSS_RULE = Regex("""([^{}]+)\{([^{}]*)\}""")
private val SIMPLE_CLASS_SELECTOR = Regex("""^(?:text|tspan|g|svg)?\.([a-zA-Z0-9_-]+)$""", RegexOption.IGNORE_CASE)
private val CSS_IMPORTANT = Regex("""\s*!important\s*$""", RegexOption.IGNORE_CASE)
private val CSS_FONT_SHORTHAND =
    Regex("""(?<![a-zA-Z0-9_-])font\s*:\s*((?:&(?:#[xX]?[0-9a-fA-F]+|[a-zA-Z]+);|[^;{}])+)""", RegexOption.IGNORE_CASE)
private val FONT_SHORTHAND_SIZE =
    Regex("""(?<![a-zA-Z0-9_.-])([0-9]*\.?[0-9]+(?:px|pt|em|ex|rem|ch|%|cm|mm|in|pc))(?:/[^\s]+)?(?=\s)""", RegexOption.IGNORE_CASE)
private val WHITESPACE = Regex("""\s+""")
private val PRESERVE_SPACE_NEWLINE_OR_TAB = Regex("""[\r\n\t]""")
private val MULTI_SPACE = Regex(""" {2,}""")
private val NUMERIC_FONT_WEIGHTS = setOf("100", "200", "300", "400", "500", "600", "700", "800", "900")
private val TEXT_LENGTH_ATTR = Regex("""\btextLength\s*=""", RegexOption.IGNORE_CASE)
private val TEXT_LENGTH_VALUE = Regex("""\btextLength\s*=\s*["']([0-9.]+)(?:px)?["']""", RegexOption.IGNORE_CASE)
private val TRANSFORM_ATTR = Regex("""\btransform\s*=""", RegexOption.IGNORE_CASE)
private val NON_START_ANCHOR_ATTR = Regex("""\btext-anchor\s*=\s*["'](middle|end)["']""", RegexOption.IGNORE_CASE)
private val X_IN_PX = Regex("""\bx\s*=\s*["'](-?[0-9.]+)(?:px)?["']""", RegexOption.IGNORE_CASE)
private val FONT_SIZE_ATTR = Regex("""\bfont-size\s*=\s*["']([0-9.]+)(?:px)?["']""", RegexOption.IGNORE_CASE)
private val FONT_WEIGHT_ATTR = Regex("""\bfont-weight\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
private val CSS_FONT_WEIGHT = Regex("""\bfont-weight\s*:\s*([^;{}]+)""", RegexOption.IGNORE_CASE)
private val FONT_STYLE_ATTR = Regex("""\bfont-style\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
private val CSS_FONT_STYLE = Regex("""\bfont-style\s*:\s*([^;{}]+)""", RegexOption.IGNORE_CASE)
private val CLASS_ATTR_DQ = Regex("""\bclass\s*=\s*"([^"]+)"""", RegexOption.IGNORE_CASE)
private val CLASS_ATTR_SQ = Regex("""\bclass\s*=\s*'([^']+)'""", RegexOption.IGNORE_CASE)
private const val BOLD_WEIGHT_LIMIT = 500
private const val MIN_TEXT_LENGTH_SCALE = 0.25f
private const val MAX_TEXT_LENGTH_SCALE = 4f
private const val TEXT_LENGTH_TOLERANCE = 0.002f
private val CSS_FONT_FAMILY =
    Regex("""(\bfont-family\s*:\s*)((?:&(?:#[xX]?[0-9a-fA-F]+|[a-zA-Z]+);|[^;{}])+)""", RegexOption.IGNORE_CASE)
private val ATTR_FONT_FAMILY_DQ = Regex("""(\bfont-family\s*=\s*")([^"]+)(")""", RegexOption.IGNORE_CASE)
private val ATTR_FONT_FAMILY_SQ = Regex("""(\bfont-family\s*=\s*')([^']+)(')""", RegexOption.IGNORE_CASE)
private val STYLE_ATTR_DQ = Regex("""(\bstyle\s*=\s*")([^"]+)(")""", RegexOption.IGNORE_CASE)
private val STYLE_ATTR_SQ = Regex("""(\bstyle\s*=\s*')([^']+)(')""", RegexOption.IGNORE_CASE)

private val GENERIC_FONT_FAMILIES =
    setOf(
        "serif",
        "sans-serif",
        "monospace",
        "cursive",
        "fantasy",
        "system-ui",
        "-apple-system",
        "blinkmacsystemfont",
        "ui-sans-serif",
        "ui-monospace",
        "ui-serif",
        "ui-rounded",
    )

private val MONOSPACE_FAMILY_HINTS =
    setOf(
        "consolas",
        "menlo",
        "monaco",
        "courier",
        "courier new",
        "cascadia",
        "inconsolata",
        "hack",
    )

private val SERIF_FAMILY_HINTS =
    setOf(
        "georgia",
        "times",
        "times new roman",
        "simsun",
    )

/** CSS's initial `font-size`, used only when the document sets none of its own. */
private const val DEFAULT_FONT_SIZE_PX = 16f
