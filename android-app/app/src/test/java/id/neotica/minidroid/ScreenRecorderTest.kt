package id.neotica.minidroid

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenRecorderTest {

    @Test
    fun computeVideoSizeUpscalesAndAlignsToMacroblock16() {
        // Sooner (320x240) -> 3x = 960x720
        assertEquals(960 to 720, ScreenRecorder.computeVideoSize(320, 240))
        // MiniWear / MiniWear 7.1 (320x320) -> 3x = 960x960
        assertEquals(960 to 960, ScreenRecorder.computeVideoSize(320, 320))
        // Classic phones & NeoticaOS 1.6 (320x480) -> 2x = 640x960
        assertEquals(640 to 960, ScreenRecorder.computeVideoSize(320, 480))
        // ICS (480x800) -> 1x = 480x800
        assertEquals(480 to 800, ScreenRecorder.computeVideoSize(480, 800))
        // Honeycomb (1024x600) -> 1x aligned to 16 = 1024x608
        assertEquals(1024 to 608, ScreenRecorder.computeVideoSize(1024, 600))

        // Every output dimension must be a positive multiple of 16
        for ((w, h) in listOf(320 to 240, 320 to 320, 320 to 480, 480 to 800, 1024 to 600, 17 to 19)) {
            val (ow, oh) = ScreenRecorder.computeVideoSize(w, h)
            assertTrue("Width $ow must be >= 64 and % 16 == 0", ow >= 64 && ow % 16 == 0)
            assertTrue("Height $oh must be >= 64 and % 16 == 0", oh >= 64 && oh % 16 == 0)
        }
    }

    @Test
    fun computeVideoBitrateStaysWithinReasonableBounds() {
        val small = ScreenRecorder.computeVideoBitrate(480, 800)
        val medium = ScreenRecorder.computeVideoBitrate(640, 960)
        val large = ScreenRecorder.computeVideoBitrate(1024, 608)
        assertTrue(small in 1_500_000..6_000_000)
        assertTrue(medium in 1_500_000..6_000_000)
        assertTrue(large in 1_500_000..6_000_000)
    }

    @Test
    fun formatElapsedAndBuildFileNameMatchConventions() {
        assertEquals("00:00", ScreenRecorder.formatElapsed(0L))
        assertEquals("00:09", ScreenRecorder.formatElapsed(9_500L))
        assertEquals("01:05", ScreenRecorder.formatElapsed(65_000L))
        assertEquals("1:02:03", ScreenRecorder.formatElapsed(3_723_000L))
        assertEquals("00:00", ScreenRecorder.formatElapsed(-100L))

        assertEquals("NeoticaOS_1.6_20261215_100000.mp4", ScreenRecorder.buildFileName("neoticaDonut", "20261215_100000"))
        assertEquals("NeoticaOS_2.2_20261215_100000.mp4", ScreenRecorder.buildFileName("neoticaFroyo", "20261215_100000"))
        assertEquals("MiniWear_20261215_100000.mp4", ScreenRecorder.buildFileName("wear", "20261215_100000"))
        assertEquals("MiniWear71_20261215_100000.mp4", ScreenRecorder.buildFileName("wear71", "20261215_100000"))
        assertEquals("MiniDroid_donut_20261215_100000.mp4", ScreenRecorder.buildFileName("donut", "20261215_100000"))
    }

    @Test
    fun pcmRingBufferHandlesSilencePaddingWrapAroundAndOverflow() {
        val ring = ScreenRecorder.PcmRingBuffer(capacityBytes = ScreenRecorder.AUDIO_CHUNK_BYTES * 2)
        val out = ByteArray(16)

        // Empty buffer fills with silence
        assertEquals(0, ring.readOrSilence(out, 16))
        assertArrayEquals(ByteArray(16), out)

        // Partial write pads remaining bytes with zeros
        val sample = byteArrayOf(1, 2, 3, 4, 5, 6)
        ring.write(sample, 0, sample.size)
        assertEquals(6, ring.available())
        val live = ring.readOrSilence(out, 10)
        assertEquals(6, live)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 0, 0, 0, 0), out.copyOf(10))
        assertEquals(0, ring.available())

        // Overflow drops oldest bytes and retains the most recent capacity bytes
        val cap = ScreenRecorder.AUDIO_CHUNK_BYTES * 2
        val big = ByteArray(cap + 12) { idx -> (idx % 251).toByte() }
        ring.write(big, 0, big.size)
        assertEquals(cap, ring.available())
        val drained = ByteArray(cap)
        assertEquals(cap, ring.readOrSilence(drained, cap))
        assertArrayEquals(big.copyOfRange(12, big.size), drained)
    }
}
