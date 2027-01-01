package io.github.nodyssey.image

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WebmDemuxerTest {
    @Test
    fun `isEbmlHeader matches EBML magic and rejects PNG or short buffers`() {
        assertTrue(WebmDemuxer.isEbmlHeader(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x01)))
        assertFalse(WebmDemuxer.isEbmlHeader(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)))
        assertFalse(WebmDemuxer.isEbmlHeader(byteArrayOf(0x1A, 0x45, 0xDF.toByte())))
    }

    @Test
    fun `parse extracts VP9 dimensions, frame timings, color and BlockAdditions alpha packets`() {
        val color0 = byteArrayOf(0x82.toByte(), 0x49, 0x83.toByte(), 0x42, 0x00, 0x01)
        val alpha0 = byteArrayOf(0x82.toByte(), 0x49, 0x83.toByte(), 0x42, 0x00, 0x02)
        val color1 = byteArrayOf(0x86.toByte(), 0x11, 0x22)
        val alpha1 = byteArrayOf(0x86.toByte(), 0x33, 0x44)

        val webm =
            buildSyntheticVp9AlphaWebm(
                width = 100,
                height = 100,
                durationMs = 166f,
                frames = listOf(
                    Triple(0, color0, alpha0),
                    Triple(83, color1, alpha1),
                ),
            )

        val track = WebmDemuxer.parse(webm)
        assertNotNull(track)
        track!!
        assertEquals("video/x-vnd.on2.vp9", track.mimeType)
        assertEquals(100, track.width)
        assertEquals(100, track.height)
        assertTrue(track.hasAlpha)
        assertEquals(2, track.frames.size)

        assertEquals(0L, track.frames[0].ptsMs)
        assertEquals(83, track.frames[0].durationMs)
        assertArrayEquals(color0, track.frames[0].color)
        assertArrayEquals(alpha0, track.frames[0].alpha)

        assertEquals(83L, track.frames[1].ptsMs)
        assertEquals(83, track.frames[1].durationMs)
        assertArrayEquals(color1, track.frames[1].color)
        assertArrayEquals(alpha1, track.frames[1].alpha)
    }

    @Test
    fun `parse rejects containers larger than sticker limit`() {
        val oversized =
            buildSyntheticVp9AlphaWebm(
                width = 1024,
                height = 1024,
                durationMs = 83f,
                frames = listOf(Triple(0, byteArrayOf(0x01, 0x02), null)),
            )
        assertNull(WebmDemuxer.parse(oversized))
    }

    @Test
    fun `isVp9FullRange distinguishes TV limited range from full range keyframes`() {
        // Profile 0 keyframe: frame_marker=2 (10), profile=0 (00), show_existing=0, keyframe=0,
        // show_frame=1, error_resilient=0 => 0x82; sync bytes 0x49 0x83 0x42;
        // color_space=1 (001) + color_range=0 => 0x20, color_range=1 => 0x30.
        val limitedKeyframe = byteArrayOf(0x82.toByte(), 0x49, 0x83.toByte(), 0x42, 0x20, 0x00)
        val fullKeyframe = byteArrayOf(0x82.toByte(), 0x49, 0x83.toByte(), 0x42, 0x30, 0x00)
        val interFrame = byteArrayOf(0x86.toByte(), 0x49, 0x83.toByte(), 0x42, 0x30, 0x00)

        assertFalse(WebmDemuxer.isVp9FullRange(limitedKeyframe))
        assertTrue(WebmDemuxer.isVp9FullRange(fullKeyframe))
        assertFalse(WebmDemuxer.isVp9FullRange(interFrame))
    }

    @Test
    fun `yuvPixelToArgb maps limited-range VP9 alpha 16 to transparent and 235 to opaque`() {
        val transparent =
            yuvPixelToArgb(
                y = 235,
                u = 128,
                v = 128,
                colorFullRange = false,
                alphaY = 16,
                alphaFullRange = false,
                hasAlpha = true,
            )
        assertEquals(0, transparent)

        val opaqueWhite =
            yuvPixelToArgb(
                y = 235,
                u = 128,
                v = 128,
                colorFullRange = false,
                alphaY = 235,
                alphaFullRange = false,
                hasAlpha = true,
            )
        assertEquals(0xFFFFFFFF.toInt(), opaqueWhite)

        val fullRangeHalf =
            yuvPixelToArgb(
                y = 0,
                u = 128,
                v = 128,
                colorFullRange = true,
                alphaY = 128,
                alphaFullRange = true,
                hasAlpha = true,
            )
        assertEquals(0x80000000.toInt(), fullRangeHalf)
    }

    private fun buildSyntheticVp9AlphaWebm(
        width: Int,
        height: Int,
        durationMs: Float,
        frames: List<Triple<Int, ByteArray, ByteArray?>>,
    ): ByteArray {
        val ebml = ebmlElement(0x1A45DFA3L, ebmlElement(0x4282L, "webm".toByteArray()))
        val durationBytes = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putFloat(durationMs).array()
        val info =
            ebmlElement(
                0x1549A966L,
                concat(
                    ebmlElement(0x2AD7B1L, uIntBytes(1_000_000L)),
                    ebmlElement(0x4489L, durationBytes),
                ),
            )
        val video =
            ebmlElement(
                0xE0L,
                concat(
                    ebmlElement(0xB0L, uIntBytes(width.toLong())),
                    ebmlElement(0xBAL, uIntBytes(height.toLong())),
                    ebmlElement(0x53C0L, uIntBytes(1L)),
                ),
            )
        val trackEntry =
            ebmlElement(
                0xAEL,
                concat(
                    ebmlElement(0xD7L, uIntBytes(1L)),
                    ebmlElement(0x83L, uIntBytes(1L)),
                    ebmlElement(0x86L, "V_VP9".toByteArray()),
                    video,
                ),
            )
        val tracks = ebmlElement(0x1654AE6BL, trackEntry)

        val clusterBody = ByteArrayOutputStream()
        clusterBody.write(ebmlElement(0xE7L, uIntBytes(0L)))
        for ((relTs, color, alpha) in frames) {
            val blockPayload = ByteArrayOutputStream()
            blockPayload.write(0x81) // track 1 as VINT
            blockPayload.write((relTs ushr 8) and 0xFF)
            blockPayload.write(relTs and 0xFF)
            blockPayload.write(0x00) // flags
            blockPayload.write(color)

            val groupBody = ByteArrayOutputStream()
            groupBody.write(ebmlElement(0xA1L, blockPayload.toByteArray()))
            if (alpha != null) {
                val blockMore =
                    ebmlElement(
                        0xA6L,
                        concat(
                            ebmlElement(0xEEL, uIntBytes(1L)),
                            ebmlElement(0xA5L, alpha),
                        ),
                    )
                groupBody.write(ebmlElement(0x75A1L, blockMore))
            }
            clusterBody.write(ebmlElement(0xA0L, groupBody.toByteArray()))
        }
        val cluster = ebmlElement(0x1F43B675L, clusterBody.toByteArray())
        val segment = ebmlElement(0x18538067L, concat(info, tracks, cluster))
        return concat(ebml, segment)
    }

    private fun ebmlElement(id: Long, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(encodeId(id))
        out.write(encodeVintSize(payload.size))
        out.write(payload)
        return out.toByteArray()
    }

    private fun encodeId(id: Long): ByteArray {
        val bytes = ArrayList<Byte>(4)
        var v = id
        while (v > 0) {
            bytes.add(0, (v and 0xFF).toByte())
            v = v ushr 8
        }
        return bytes.toByteArray()
    }

    private fun encodeVintSize(size: Int): ByteArray =
        when {
            size < 0x7F -> byteArrayOf((0x80 or size).toByte())
            size < 0x3FFF -> byteArrayOf((0x40 or (size ushr 8)).toByte(), (size and 0xFF).toByte())
            else -> error("Size too large for test helper: $size")
        }

    private fun uIntBytes(value: Long): ByteArray {
        if (value == 0L) return byteArrayOf(0)
        val bytes = ArrayList<Byte>(8)
        var v = value
        while (v > 0) {
            bytes.add(0, (v and 0xFF).toByte())
            v = v ushr 8
        }
        return bytes.toByteArray()
    }

    private fun concat(vararg chunks: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (chunk in chunks) out.write(chunk)
        return out.toByteArray()
    }
}
