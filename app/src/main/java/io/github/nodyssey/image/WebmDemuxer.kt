package io.github.nodyssey.image

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Kotlin EBML/WebM demuxer for animated video stickers (VP9/VP8 with optional Matroska
 * `BlockAdditions` alpha track).
 *
 * Android's `MediaExtractor` discards `BlockAdditions` (`0x75A1`), which strips the transparency
 * mask from WebM VP9+alpha stickers and leaves every sticker inside an opaque black box. Parsing
 * the tiny sticker container directly yields both the colour packet (`Block`) and the alpha plane
 * packet (`BlockAdditional`) so they can be decoded and fused into transparent `ARGB_8888` frames.
 */
internal object WebmDemuxer {
    private const val ID_EBML = 0x1A45DFA3L
    private const val ID_SEGMENT = 0x18538067L
    private const val ID_INFO = 0x1549A966L
    private const val ID_TIMECODE_SCALE = 0x2AD7B1L
    private const val ID_DURATION = 0x4489L
    private const val ID_TRACKS = 0x1654AE6BL
    private const val ID_TRACK_ENTRY = 0xAEL
    private const val ID_TRACK_NUMBER = 0xD7L
    private const val ID_TRACK_TYPE = 0x83L
    private const val ID_CODEC_ID = 0x86L
    private const val ID_VIDEO = 0xE0L
    private const val ID_PIXEL_WIDTH = 0xB0L
    private const val ID_PIXEL_HEIGHT = 0xBAL
    private const val ID_ALPHA_MODE = 0x53C0L
    private const val ID_CLUSTER = 0x1F43B675L
    private const val ID_CLUSTER_TIMESTAMP = 0xE7L
    private const val ID_BLOCK_GROUP = 0xA0L
    private const val ID_BLOCK = 0xA1L
    private const val ID_SIMPLE_BLOCK = 0xA3L
    private const val ID_BLOCK_DURATION = 0x9BL
    private const val ID_BLOCK_ADDITIONS = 0x75A1L
    private const val ID_BLOCK_MORE = 0xA6L
    private const val ID_BLOCK_ADD_ID = 0xEEL
    private const val ID_BLOCK_ADDITIONAL = 0xA5L

    private const val TRACK_TYPE_VIDEO = 1L
    private const val DEFAULT_TIMECODE_SCALE_NS = 1_000_000L
    private const val DEFAULT_FRAME_DURATION_MS = 83
    private const val MIN_FRAME_DURATION_MS = 16
    private const val MAX_FRAME_DURATION_MS = 2_000
    internal const val MAX_STICKER_DIMENSION = 512
    internal const val MAX_FRAMES = 180

    fun isEbmlHeader(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x1A.toByte() &&
            bytes[1] == 0x45.toByte() &&
            bytes[2] == 0xDF.toByte() &&
            bytes[3] == 0xA3.toByte()

    fun parse(bytes: ByteArray): WebmTrack? {
        if (!isEbmlHeader(bytes)) return null
        val state = ParseState()
        parseContainer(bytes, 0, bytes.size, state)
        val mime =
            when (state.codecId) {
                "V_VP9" -> "video/x-vnd.on2.vp9"
                "V_VP8" -> "video/x-vnd.on2.vp8"
                else -> return null
            }
        val width = state.width
        val height = state.height
        if (width !in 1..MAX_STICKER_DIMENSION || height !in 1..MAX_STICKER_DIMENSION) return null
        if (state.rawFrames.isEmpty()) return null

        val scaleMs = state.timecodeScaleNs.toDouble() / 1_000_000.0
        val totalDurationMs =
            if (state.durationUnits > 0.0) {
                (state.durationUnits * scaleMs).toLong()
            } else {
                0L
            }
        val raw = state.rawFrames
        val frames = ArrayList<WebmFrame>(raw.size)
        for (i in raw.indices) {
            val cur = raw[i]
            val ptsMs = (cur.timestampUnits * scaleMs).toLong()
            val explicitDuration = cur.durationUnits?.let { (it * scaleMs).toInt() }
            val nextPtsMs = if (i + 1 < raw.size) (raw[i + 1].timestampUnits * scaleMs).toLong() else null
            val durationMs =
                when {
                    explicitDuration != null && explicitDuration > 0 -> explicitDuration
                    nextPtsMs != null && nextPtsMs > ptsMs -> (nextPtsMs - ptsMs).toInt()
                    totalDurationMs > ptsMs -> (totalDurationMs - ptsMs).toInt()
                    frames.isNotEmpty() -> frames.last().durationMs
                    else -> DEFAULT_FRAME_DURATION_MS
                }.coerceIn(MIN_FRAME_DURATION_MS, MAX_FRAME_DURATION_MS)
            frames += WebmFrame(ptsMs = ptsMs, durationMs = durationMs, color = cur.color, alpha = cur.alpha)
        }
        return WebmTrack(
            mimeType = mime,
            width = width,
            height = height,
            hasAlpha = state.alphaMode == 1L && frames.any { it.alpha != null },
            frames = frames,
        )
    }

    /**
     * Reads the `color_range` bit from a VP9 Profile 0/1/2/3 keyframe uncompressed header.
     *
     * Returns `true` when the bitstream declares full-range (`0..255`), `false` for TV/limited
     * range (`16..235`) or when the packet is not a recognised VP9 keyframe.
     */
    fun isVp9FullRange(packet: ByteArray): Boolean {
        if (packet.size < 6) return false
        val reader = BitReader(packet)
        if (reader.readBits(2) != 2) return false // VP9 frame marker
        val profileLow = reader.readBit()
        val profileHigh = reader.readBit()
        val profile = profileLow + (profileHigh shl 1)
        if (profile == 3) reader.readBit() // reserved_zero
        val showExisting = reader.readBit()
        if (showExisting == 1) return false
        val frameType = reader.readBit()
        if (frameType != 0) return false // not a keyframe
        reader.readBit() // show_frame
        reader.readBit() // error_resilient_mode
        if (reader.readBits(8) != 0x49 || reader.readBits(8) != 0x83 || reader.readBits(8) != 0x42) return false
        if (profile >= 2) reader.readBit() // ten_or_twelve_bit
        val colorSpace = reader.readBits(3)
        if (colorSpace == 7) return true // CS_RGB is always full range
        return reader.readBit() == 1
    }

    private fun parseContainer(
        bytes: ByteArray,
        start: Int,
        end: Int,
        state: ParseState,
    ) {
        var pos = start
        while (pos < end) {
            val id = readVint(bytes, pos, end, maskLeading = false) ?: return
            pos = id.nextPos
            val size = readVint(bytes, pos, end, maskLeading = true) ?: return
            pos = size.nextPos
            val elemEnd =
                if (size.unknown) {
                    end
                } else {
                    val computed = pos.toLong() + size.value
                    if (computed > end.toLong()) end else computed.toInt()
                }
            if (elemEnd < pos) return

            when (id.value) {
                ID_EBML, ID_SEGMENT, ID_INFO, ID_TRACKS -> parseContainer(bytes, pos, elemEnd, state)
                ID_TIMECODE_SCALE -> state.timecodeScaleNs = readUInt(bytes, pos, elemEnd)
                ID_DURATION -> state.durationUnits = readFloat(bytes, pos, elemEnd)
                ID_TRACK_ENTRY -> parseTrackEntry(bytes, pos, elemEnd, state)
                ID_CLUSTER -> parseCluster(bytes, pos, elemEnd, state)
            }
            pos = elemEnd
        }
    }

    private fun parseTrackEntry(
        bytes: ByteArray,
        start: Int,
        end: Int,
        state: ParseState,
    ) {
        var trackNumber = 1L
        var trackType = 0L
        var codecId = ""
        var width = 0
        var height = 0
        var alphaMode = 0L

        var pos = start
        while (pos < end) {
            val id = readVint(bytes, pos, end, maskLeading = false) ?: return
            pos = id.nextPos
            val size = readVint(bytes, pos, end, maskLeading = true) ?: return
            pos = size.nextPos
            val elemEnd = if (size.unknown) end else minOf(end.toLong(), pos.toLong() + size.value).toInt()
            if (elemEnd < pos) return

            when (id.value) {
                ID_TRACK_NUMBER -> trackNumber = readUInt(bytes, pos, elemEnd)

                ID_TRACK_TYPE -> trackType = readUInt(bytes, pos, elemEnd)

                ID_CODEC_ID -> codecId = bytes.decodeToString(pos, elemEnd)

                ID_VIDEO -> {
                    var vPos = pos
                    while (vPos < elemEnd) {
                        val vid = readVint(bytes, vPos, elemEnd, maskLeading = false) ?: break
                        vPos = vid.nextPos
                        val vsize = readVint(bytes, vPos, elemEnd, maskLeading = true) ?: break
                        vPos = vsize.nextPos
                        val vEnd = if (vsize.unknown) elemEnd else minOf(elemEnd.toLong(), vPos.toLong() + vsize.value).toInt()
                        if (vEnd < vPos) break
                        when (vid.value) {
                            ID_PIXEL_WIDTH -> width = readUInt(bytes, vPos, vEnd).toInt()
                            ID_PIXEL_HEIGHT -> height = readUInt(bytes, vPos, vEnd).toInt()
                            ID_ALPHA_MODE -> alphaMode = readUInt(bytes, vPos, vEnd)
                        }
                        vPos = vEnd
                    }
                }
            }
            pos = elemEnd
        }

        if (trackType == TRACK_TYPE_VIDEO && state.videoTrackNumber == null) {
            state.videoTrackNumber = trackNumber
            state.codecId = codecId
            state.width = width
            state.height = height
            state.alphaMode = alphaMode
        }
    }

    private fun parseCluster(
        bytes: ByteArray,
        start: Int,
        end: Int,
        state: ParseState,
    ) {
        val targetTrack = state.videoTrackNumber ?: 1L
        var clusterTimestamp = 0L
        var pos = start
        while (pos < end && state.rawFrames.size < MAX_FRAMES) {
            val id = readVint(bytes, pos, end, maskLeading = false) ?: return
            pos = id.nextPos
            val size = readVint(bytes, pos, end, maskLeading = true) ?: return
            pos = size.nextPos
            val elemEnd = if (size.unknown) end else minOf(end.toLong(), pos.toLong() + size.value).toInt()
            if (elemEnd < pos) return

            when (id.value) {
                ID_CLUSTER_TIMESTAMP -> clusterTimestamp = readUInt(bytes, pos, elemEnd)

                ID_SIMPLE_BLOCK -> parseBlockPayload(bytes, pos, elemEnd, targetTrack, clusterTimestamp)?.let { (ts, payload) ->
                    state.rawFrames += RawFrame(timestampUnits = ts, durationUnits = null, color = payload, alpha = null)
                }

                ID_BLOCK_GROUP -> parseBlockGroup(bytes, pos, elemEnd, targetTrack, clusterTimestamp, state)
            }
            pos = elemEnd
        }
    }

    private fun parseBlockGroup(
        bytes: ByteArray,
        start: Int,
        end: Int,
        targetTrack: Long,
        clusterTimestamp: Long,
        state: ParseState,
    ) {
        var timestamp: Long? = null
        var duration: Long? = null
        var color: ByteArray? = null
        var alpha: ByteArray? = null

        var pos = start
        while (pos < end) {
            val id = readVint(bytes, pos, end, maskLeading = false) ?: break
            pos = id.nextPos
            val size = readVint(bytes, pos, end, maskLeading = true) ?: break
            pos = size.nextPos
            val elemEnd = if (size.unknown) end else minOf(end.toLong(), pos.toLong() + size.value).toInt()
            if (elemEnd < pos) break

            when (id.value) {
                ID_BLOCK -> {
                    parseBlockPayload(bytes, pos, elemEnd, targetTrack, clusterTimestamp)?.let { (ts, payload) ->
                        timestamp = ts
                        color = payload
                    }
                }

                ID_BLOCK_DURATION -> duration = readUInt(bytes, pos, elemEnd)

                ID_BLOCK_ADDITIONS -> {
                    alpha = parseBlockAdditionsAlpha(bytes, pos, elemEnd) ?: alpha
                }
            }
            pos = elemEnd
        }

        val ts = timestamp ?: return
        val payload = color ?: return
        state.rawFrames += RawFrame(timestampUnits = ts, durationUnits = duration, color = payload, alpha = alpha)
    }

    private fun parseBlockAdditionsAlpha(bytes: ByteArray, start: Int, end: Int): ByteArray? {
        var pos = start
        while (pos < end) {
            val id = readVint(bytes, pos, end, maskLeading = false) ?: break
            pos = id.nextPos
            val size = readVint(bytes, pos, end, maskLeading = true) ?: break
            pos = size.nextPos
            val elemEnd = if (size.unknown) end else minOf(end.toLong(), pos.toLong() + size.value).toInt()
            if (elemEnd < pos) break

            if (id.value == ID_BLOCK_MORE) {
                var addId = 1L
                var additional: ByteArray? = null
                var mPos = pos
                while (mPos < elemEnd) {
                    val mid = readVint(bytes, mPos, elemEnd, maskLeading = false) ?: break
                    mPos = mid.nextPos
                    val msize = readVint(bytes, mPos, elemEnd, maskLeading = true) ?: break
                    mPos = msize.nextPos
                    val mEnd = if (msize.unknown) elemEnd else minOf(elemEnd.toLong(), mPos.toLong() + msize.value).toInt()
                    if (mEnd < mPos) break
                    when (mid.value) {
                        ID_BLOCK_ADD_ID -> addId = readUInt(bytes, mPos, mEnd)
                        ID_BLOCK_ADDITIONAL -> additional = bytes.copyOfRange(mPos, mEnd)
                    }
                    mPos = mEnd
                }
                if (addId == 1L && additional != null) return additional
            }
            pos = elemEnd
        }
        return null
    }

    private fun parseBlockPayload(
        bytes: ByteArray,
        start: Int,
        end: Int,
        targetTrack: Long,
        clusterTimestamp: Long,
    ): Pair<Long, ByteArray>? {
        val track = readVint(bytes, start, end, maskLeading = true) ?: return null
        if (track.value != targetTrack) return null
        val headerEnd = track.nextPos + 3
        if (headerEnd >= end) return null
        val relTs = ((bytes[track.nextPos].toInt() shl 8) or (bytes[track.nextPos + 1].toInt() and 0xFF)).toShort().toLong()
        return (clusterTimestamp + relTs) to bytes.copyOfRange(headerEnd, end)
    }

    private fun readVint(bytes: ByteArray, pos: Int, end: Int, maskLeading: Boolean): Vint? {
        if (pos >= end) return null
        val first = bytes[pos].toInt() and 0xFF
        if (first == 0) return null
        var length = 1
        var mask = 0x80
        while (length <= 8 && (first and mask) == 0) {
            mask = mask shr 1
            length++
        }
        if (length > 8 || pos + length > end) return null
        var value = if (maskLeading) (first and (mask - 1)).toLong() else first.toLong()
        for (i in 1 until length) {
            value = (value shl 8) or (bytes[pos + i].toInt() and 0xFF).toLong()
        }
        val allOnes = if (length == 8) 0x00FF_FFFF_FFFF_FFFFL else (1L shl (7 * length)) - 1L
        return Vint(value = value, nextPos = pos + length, unknown = maskLeading && value == allOnes)
    }

    private fun readUInt(bytes: ByteArray, start: Int, end: Int): Long {
        var value = 0L
        for (i in start until end) {
            value = (value shl 8) or (bytes[i].toInt() and 0xFF).toLong()
        }
        return value
    }

    private fun readFloat(bytes: ByteArray, start: Int, end: Int): Double =
        when (end - start) {
            4 -> ByteBuffer.wrap(bytes, start, 4).order(ByteOrder.BIG_ENDIAN).float.toDouble()
            8 -> ByteBuffer.wrap(bytes, start, 8).order(ByteOrder.BIG_ENDIAN).double
            else -> 0.0
        }

    private class ParseState {
        var timecodeScaleNs: Long = DEFAULT_TIMECODE_SCALE_NS
        var durationUnits: Double = 0.0
        var videoTrackNumber: Long? = null
        var codecId: String = ""
        var width: Int = 0
        var height: Int = 0
        var alphaMode: Long = 0L
        val rawFrames = ArrayList<RawFrame>()
    }

    private class RawFrame(
        val timestampUnits: Long,
        val durationUnits: Long?,
        val color: ByteArray,
        val alpha: ByteArray?,
    )

    private class Vint(val value: Long, val nextPos: Int, val unknown: Boolean)

    private class BitReader(private val bytes: ByteArray) {
        private var bitPos = 0

        fun readBit(): Int {
            val idx = bitPos ushr 3
            if (idx >= bytes.size) return 0
            val shift = 7 - (bitPos and 7)
            bitPos++
            return (bytes[idx].toInt() ushr shift) and 1
        }

        fun readBits(count: Int): Int {
            var value = 0
            repeat(count) { value = (value shl 1) or readBit() }
            return value
        }
    }
}

internal data class WebmTrack(
    val mimeType: String,
    val width: Int,
    val height: Int,
    val hasAlpha: Boolean,
    val frames: List<WebmFrame>,
)

internal class WebmFrame(
    val ptsMs: Long,
    val durationMs: Int,
    val color: ByteArray,
    val alpha: ByteArray?,
)
