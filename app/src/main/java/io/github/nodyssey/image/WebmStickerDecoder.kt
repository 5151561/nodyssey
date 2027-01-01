package io.github.nodyssey.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import android.util.LruCache
import androidx.core.graphics.createBitmap
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import okio.BufferedSource
import okio.IOException
import java.security.MessageDigest

/**
 * Coil [Decoder] for animated WebM VP9/VP8 stickers (including Matroska `BlockAdditions` alpha).
 *
 * NodeSeek serves its Fluent emoji pack (`:emoji00:`..`:emoji48:`) as 100×100 VP9 WebM files with
 * an embedded VP9 alpha channel. Decoding all frames once via Android's software VP9 `MediaCodec`,
 * releasing the codec immediately, and caching the immutable frame sequence in a bounded [LruCache]
 * lets dozens of animated stickers play smoothly in a scrolling thread with zero live hardware
 * decoders and crisp transparent edges.
 */
class WebmStickerDecoder(
    private val source: ImageSource,
) : Decoder {
    override suspend fun decode(): DecodeResult {
        val bytes = source.source().use { it.readByteArray() }
        val key = sha256Hex(bytes)
        val cached = sequenceCache.get(key)
        val sequence =
            if (cached != null) {
                cached
            } else {
                val track = WebmDemuxer.parse(bytes) ?: throw IOException("Unsupported or invalid WebM sticker")
                decodeTrack(track).also { sequenceCache.put(key, it) }
            }
        return DecodeResult(
            image = WebmAnimationDrawable(sequence).asImage(shareable = false),
            isSampled = false,
        )
    }

    class Factory : Decoder.Factory {
        override fun create(
            result: SourceFetchResult,
            options: Options,
            imageLoader: ImageLoader,
        ): Decoder? {
            val isWebm =
                result.mimeType.equals(MIME_WEBM, ignoreCase = true) ||
                    peekEbmlHeader(result.source.source())
            if (!isWebm) return null
            return WebmStickerDecoder(result.source)
        }
    }

    private companion object {
        const val MIME_WEBM = "video/webm"
        const val MAX_CACHE_BYTES = 32 * 1024 * 1024
        const val DECODE_TIMEOUT_US = 10_000L
        const val MAX_DECODE_WALL_MS = 5_000L

        val sequenceCache =
            object : LruCache<String, WebmFrameSequence>(MAX_CACHE_BYTES) {
                override fun sizeOf(key: String, value: WebmFrameSequence): Int = value.byteCount.coerceAtLeast(1)
            }

        fun peekEbmlHeader(source: BufferedSource): Boolean {
            val peek = source.peek()
            if (!peek.request(4)) return false
            val header = ByteArray(4)
            peek.readFully(header)
            return WebmDemuxer.isEbmlHeader(header)
        }

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        fun decodeTrack(track: WebmTrack): WebmFrameSequence {
            val colorFullRange = WebmDemuxer.isVp9FullRange(track.frames.first().color)
            val firstAlpha = track.frames.firstOrNull { it.alpha != null }?.alpha
            val alphaFullRange = firstAlpha != null && WebmDemuxer.isVp9FullRange(firstAlpha)

            // Decode alpha first into compact 1-byte-per-pixel luma arrays (~10 KB/frame) and
            // release that codec before opening the colour codec so only one MediaCodec is active.
            val alphaPlanes: List<ByteArray>? =
                if (track.hasAlpha) {
                    val alphaPackets = track.frames.mapNotNull { frame -> frame.alpha?.let { frame.ptsMs to it } }
                    decodeAlphaPlanes(track.mimeType, track.width, track.height, alphaPackets)
                } else {
                    null
                }

            val colorPackets = track.frames.map { it.ptsMs to it.color }
            val bitmaps =
                decodeColorBitmaps(
                    mime = track.mimeType,
                    width = track.width,
                    height = track.height,
                    packets = colorPackets,
                    colorFullRange = colorFullRange,
                    alphaPlanes = alphaPlanes,
                    alphaFullRange = alphaFullRange,
                )
            if (bitmaps.isEmpty()) throw IOException("WebM decoder produced no frames")

            val durations = IntArray(bitmaps.size) { index ->
                track.frames.getOrElse(index) { track.frames.last() }.durationMs
            }
            return WebmFrameSequence(
                width = track.width,
                height = track.height,
                frames = bitmaps,
                durationsMs = durations,
            )
        }

        fun decodeAlphaPlanes(
            mime: String,
            width: Int,
            height: Int,
            packets: List<Pair<Long, ByteArray>>,
        ): List<ByteArray> {
            val result = ArrayList<ByteArray>(packets.size)
            decodeStream(mime, width, height, packets) { image ->
                result += extractLumaPlane(image, width, height)
            }
            return result
        }

        fun decodeColorBitmaps(
            mime: String,
            width: Int,
            height: Int,
            packets: List<Pair<Long, ByteArray>>,
            colorFullRange: Boolean,
            alphaPlanes: List<ByteArray>?,
            alphaFullRange: Boolean,
        ): List<Bitmap> {
            val result = ArrayList<Bitmap>(packets.size)
            val pixels = IntArray(width * height)
            decodeStream(mime, width, height, packets) { image ->
                val alpha = alphaPlanes?.getOrNull(result.size) ?: alphaPlanes?.lastOrNull()
                yuvToArgbPixels(
                    image = image,
                    width = width,
                    height = height,
                    colorFullRange = colorFullRange,
                    alphaPlane = alpha,
                    alphaFullRange = alphaFullRange,
                    out = pixels,
                )
                val bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
                bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
                result += bitmap
            }
            return result
        }

        fun decodeStream(
            mime: String,
            width: Int,
            height: Int,
            packets: List<Pair<Long, ByteArray>>,
            onFrame: (Image) -> Unit,
        ) {
            val codec = createSoftwareDecoder(mime)
            try {
                val format = MediaFormat.createVideoFormat(mime, width, height)
                format.setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
                )
                codec.configure(format, null, null, 0)
                codec.start()

                val bufferInfo = MediaCodec.BufferInfo()
                var inputIndex = 0
                var inputEos = false
                var outputEos = false
                val deadline = SystemClock.uptimeMillis() + MAX_DECODE_WALL_MS

                while (!outputEos && SystemClock.uptimeMillis() < deadline) {
                    if (!inputEos) {
                        val inIdx = codec.dequeueInputBuffer(DECODE_TIMEOUT_US)
                        if (inIdx >= 0) {
                            val inputBuffer = codec.getInputBuffer(inIdx)
                            if (inputIndex < packets.size && inputBuffer != null) {
                                val (ptsMs, data) = packets[inputIndex++]
                                inputBuffer.clear()
                                if (data.size > inputBuffer.remaining()) {
                                    throw IOException("WebM frame packet exceeds decoder input buffer")
                                }
                                inputBuffer.put(data)
                                codec.queueInputBuffer(inIdx, 0, data.size, ptsMs * 1000L, 0)
                            } else {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEos = true
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, DECODE_TIMEOUT_US)
                    if (outIdx >= 0) {
                        try {
                            if (bufferInfo.size > 0) {
                                val outputImage = codec.getOutputImage(outIdx)
                                if (outputImage != null) {
                                    try {
                                        onFrame(outputImage)
                                    } finally {
                                        outputImage.close()
                                    }
                                }
                            }
                        } finally {
                            codec.releaseOutputBuffer(outIdx, false)
                        }
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputEos = true
                        }
                    }
                }
            } finally {
                runCatching { codec.stop() }
                runCatching { codec.release() }
            }
        }

        fun createSoftwareDecoder(mime: String): MediaCodec {
            val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            val softwareName =
                infos.firstOrNull { info ->
                    !info.isEncoder &&
                        info.supportedTypes.any { it.equals(mime, ignoreCase = true) } &&
                        isSoftwareCodec(info)
                }?.name
            return if (softwareName != null) {
                MediaCodec.createByCodecName(softwareName)
            } else {
                MediaCodec.createDecoderByType(mime)
            }
        }

        fun isSoftwareCodec(info: MediaCodecInfo): Boolean {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return info.isSoftwareOnly
            val lower = info.name.lowercase()
            return lower.startsWith("omx.google.") || lower.startsWith("c2.android.")
        }

        fun extractLumaPlane(image: Image, width: Int, height: Int): ByteArray {
            val crop = image.cropRect
            val yPlane = image.planes[0]
            val yBuf = yPlane.buffer
            val rowStride = yPlane.rowStride
            val pixelStride = yPlane.pixelStride
            val out = ByteArray(width * height)
            val copyW = minOf(width, crop.width())
            val copyH = minOf(height, crop.height())
            if (copyW < width || copyH < height) out.fill(0)
            for (y in 0 until copyH) {
                val srcRow = (crop.top + y) * rowStride + crop.left * pixelStride
                val dstRow = y * width
                for (x in 0 until copyW) {
                    out[dstRow + x] = yBuf.get(srcRow + x * pixelStride)
                }
            }
            return out
        }

        fun yuvToArgbPixels(
            image: Image,
            width: Int,
            height: Int,
            colorFullRange: Boolean,
            alphaPlane: ByteArray?,
            alphaFullRange: Boolean,
            out: IntArray,
        ) {
            val crop = image.cropRect
            val yPlane = image.planes[0]
            val uPlane = image.planes[1]
            val vPlane = image.planes[2]
            val yBuf = yPlane.buffer
            val uBuf = uPlane.buffer
            val vBuf = vPlane.buffer
            val yRowStride = yPlane.rowStride
            val yPixelStride = yPlane.pixelStride
            val uRowStride = uPlane.rowStride
            val uPixelStride = uPlane.pixelStride
            val vRowStride = vPlane.rowStride
            val vPixelStride = vPlane.pixelStride
            val copyW = minOf(width, crop.width())
            val copyH = minOf(height, crop.height())
            if (copyW < width || copyH < height) out.fill(0)

            for (row in 0 until copyH) {
                val srcY = crop.top + row
                val yRowOff = srcY * yRowStride + crop.left * yPixelStride
                val uvRow = srcY ushr 1
                val uRowOff = uvRow * uRowStride + (crop.left ushr 1) * uPixelStride
                val vRowOff = uvRow * vRowStride + (crop.left ushr 1) * vPixelStride
                val dstRow = row * width

                for (col in 0 until copyW) {
                    val yVal = yBuf.get(yRowOff + col * yPixelStride).toInt() and 0xFF
                    val uvCol = col ushr 1
                    val uVal = uBuf.get(uRowOff + uvCol * uPixelStride).toInt() and 0xFF
                    val vVal = vBuf.get(vRowOff + uvCol * vPixelStride).toInt() and 0xFF
                    val alphaRaw = if (alphaPlane != null) alphaPlane[dstRow + col].toInt() and 0xFF else 255
                    out[dstRow + col] =
                        yuvPixelToArgb(
                            y = yVal,
                            u = uVal,
                            v = vVal,
                            colorFullRange = colorFullRange,
                            alphaY = alphaRaw,
                            alphaFullRange = alphaFullRange,
                            hasAlpha = alphaPlane != null,
                        )
                }
            }
        }
    }
}

internal fun yuvPixelToArgb(
    y: Int,
    u: Int,
    v: Int,
    colorFullRange: Boolean,
    alphaY: Int,
    alphaFullRange: Boolean,
    hasAlpha: Boolean,
): Int {
    val a =
        when {
            !hasAlpha -> 255

            alphaFullRange -> alphaY.coerceIn(0, 255)

            // VP9 limited-range alpha encodes transparent as 16 and opaque as 235.
            else -> (((alphaY - 16) * 255 + 109) / 219).coerceIn(0, 255)
        }
    if (a == 0) return 0
    val d = u - 128
    val e = v - 128
    val r: Int
    val g: Int
    val b: Int
    if (colorFullRange) {
        r = (y + ((359 * e + 128) shr 8)).coerceIn(0, 255)
        g = (y - ((88 * d + 183 * e + 128) shr 8)).coerceIn(0, 255)
        b = (y + ((454 * d + 128) shr 8)).coerceIn(0, 255)
    } else {
        val c = y - 16
        r = ((298 * c + 409 * e + 128) shr 8).coerceIn(0, 255)
        g = ((298 * c - 100 * d - 208 * e + 128) shr 8).coerceIn(0, 255)
        b = ((298 * c + 516 * d + 128) shr 8).coerceIn(0, 255)
    }
    return (a shl 24) or (r shl 16) or (g shl 8) or b
}

internal class WebmFrameSequence(
    val width: Int,
    val height: Int,
    val frames: List<Bitmap>,
    val durationsMs: IntArray,
) {
    val byteCount: Int = frames.sumOf { it.allocationByteCount }
}

internal class WebmAnimationDrawable(
    private val sequence: WebmFrameSequence,
) : Drawable(),
    Animatable {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var frameIndex = 0
    private var running = false
    private val nextFrame =
        Runnable {
            if (!running) return@Runnable
            if (sequence.frames.size > 1) {
                frameIndex = (frameIndex + 1) % sequence.frames.size
                invalidateSelf()
                scheduleNext()
            }
        }

    override fun draw(canvas: Canvas) {
        val bitmap = sequence.frames.getOrNull(frameIndex) ?: return
        canvas.drawBitmap(bitmap, null, bounds, paint)
    }

    override fun start() {
        if (running || sequence.frames.size <= 1) return
        running = true
        scheduleNext()
    }

    override fun stop() {
        if (!running) return
        running = false
        unscheduleSelf(nextFrame)
    }

    override fun isRunning(): Boolean = running

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    override fun setFilterBitmap(filter: Boolean) {
        paint.isFilterBitmap = filter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getIntrinsicWidth(): Int = sequence.width

    override fun getIntrinsicHeight(): Int = sequence.height

    // Each `DrawablePainter` binds its own `Drawable.Callback`; returning a fresh wrapper around
    // the shared immutable `sequence` lets multiple identical stickers on screen animate together.
    override fun mutate(): Drawable = WebmAnimationDrawable(sequence)

    private fun scheduleNext() {
        val delayMs = sequence.durationsMs[frameIndex].coerceAtLeast(MIN_FRAME_DELAY_MS).toLong()
        scheduleSelf(nextFrame, SystemClock.uptimeMillis() + delayMs)
    }

    private companion object {
        const val MIN_FRAME_DELAY_MS = 16
    }
}
