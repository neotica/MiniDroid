package id.neotica.minidroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceSkinTest {

    @Test
    fun findByIdFallsBackToNone() {
        assertEquals(DeviceSkins.NONE, DeviceSkins.findById(null))
        assertEquals(DeviceSkins.NONE, DeviceSkins.findById("unknown_skin"))
        assertEquals(DeviceSkins.HTC_G1, DeviceSkins.findById("htc_g1"))
    }

    @Test
    fun compatibilityFiltersPortraitPhonesOnlyForHtcG1() {
        assertTrue(DeviceSkins.isCompatibleWithGuest(DeviceSkins.NONE, 320, 320, isCircular = true))
        assertTrue(DeviceSkins.isCompatibleWithGuest(DeviceSkins.HTC_G1, 320, 480, isCircular = false))
        assertTrue(DeviceSkins.isCompatibleWithGuest(DeviceSkins.HTC_G1, 480, 800, isCircular = false))
        assertFalse(DeviceSkins.isCompatibleWithGuest(DeviceSkins.HTC_G1, 1024, 600, isCircular = false))
        assertFalse(DeviceSkins.isCompatibleWithGuest(DeviceSkins.HTC_G1, 320, 240, isCircular = false))
        assertFalse(DeviceSkins.isCompatibleWithGuest(DeviceSkins.HTC_G1, 320, 320, isCircular = true))
    }

    @Test
    fun htcG1GeometryAndNonOverlappingButtons() {
        val g1 = DeviceSkins.HTC_G1
        assertEquals(320f, g1.screenRect.width, 0.01f)
        assertEquals(480f, g1.screenRect.height, 0.01f)
        assertTrue(g1.screenRect.left > 0f && g1.screenRect.right < g1.frameWidth)
        assertTrue(g1.screenRect.top > 0f && g1.screenRect.bottom < g1.frameHeight)
        assertEquals(5, g1.buttons.size)

        for (i in g1.buttons.indices) {
            val a = g1.buttons[i].rect
            assertTrue("Button ${g1.buttons[i].id} must lie below screen", a.top > g1.screenRect.bottom)
            assertTrue("Button ${g1.buttons[i].id} must lie inside frame", a.left >= 0f && a.right <= g1.frameWidth && a.bottom <= g1.frameHeight)
            for (j in i + 1 until g1.buttons.size) {
                val b = g1.buttons[j].rect
                val overlaps = a.left < b.right && a.right > b.left && a.top < b.bottom && a.bottom > b.top
                assertFalse("Buttons ${g1.buttons[i].id} and ${g1.buttons[j].id} overlap", overlaps)
            }
        }
    }

    @Test
    fun hitTestMapsEachChinButtonAndIgnoresScreen() {
        val g1 = DeviceSkins.HTC_G1
        val frameRect = DeviceSkins.computeFrameRect(1080f, 1920f, g1, pad = 16f)
        assertTrue(frameRect.width > 0f && frameRect.height > 0f)

        val screenInView = DeviceSkins.mapSkinRectToView(g1, frameRect, g1.screenRect)
        assertNull(DeviceSkins.hitTestButton(g1, frameRect, screenInView.centerX, screenInView.centerY))

        for (btn in g1.buttons) {
            val btnInView = DeviceSkins.mapSkinRectToView(g1, frameRect, btn.rect)
            val hit = DeviceSkins.hitTestButton(g1, frameRect, btnInView.centerX, btnInView.centerY)
            assertEquals("Expected hit on ${btn.id}", btn.id, hit?.id)
        }
    }
}
