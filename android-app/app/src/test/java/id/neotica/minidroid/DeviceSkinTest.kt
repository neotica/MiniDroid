package id.neotica.minidroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceSkinTest {

    @Test
    fun findByIdFallsBackToNoneAndMigratesLegacyId() {
        assertEquals(DeviceSkins.NONE, DeviceSkins.findById(null))
        assertEquals(DeviceSkins.NONE, DeviceSkins.findById("unknown_skin"))
        assertEquals(DeviceSkins.HTC_DREAM_BLACK, DeviceSkins.findById("htc_dream_black"))
        assertEquals(DeviceSkins.HTC_DREAM_WHITE, DeviceSkins.findById("htc_dream_white"))
        assertEquals(DeviceSkins.HTC_DREAM_BLACK, DeviceSkins.findById("htc_g1"))
    }

    @Test
    fun compatibilityFiltersPortraitPhonesOnlyForHtcDream() {
        assertTrue(DeviceSkins.isCompatibleWithGuest(DeviceSkins.NONE, 320, 320, isCircular = true))
        for (skin in listOf(DeviceSkins.HTC_DREAM_BLACK, DeviceSkins.HTC_DREAM_WHITE)) {
            assertTrue(DeviceSkins.isCompatibleWithGuest(skin, 320, 480, isCircular = false))
            assertTrue(DeviceSkins.isCompatibleWithGuest(skin, 480, 800, isCircular = false))
            assertFalse(DeviceSkins.isCompatibleWithGuest(skin, 1024, 600, isCircular = false))
            assertFalse(DeviceSkins.isCompatibleWithGuest(skin, 320, 240, isCircular = false))
            assertFalse(DeviceSkins.isCompatibleWithGuest(skin, 320, 320, isCircular = true))
        }
    }

    @Test
    fun htcDreamGeometryAndNonOverlappingButtons() {
        for (dream in listOf(DeviceSkins.HTC_DREAM_BLACK, DeviceSkins.HTC_DREAM_WHITE)) {
            assertTrue(dream.assetPath?.startsWith("skins/") == true)
            assertEquals(320f, dream.screenRect.width, 0.01f)
            assertEquals(480f, dream.screenRect.height, 0.01f)
            assertTrue(dream.screenRect.left > 0f && dream.screenRect.right < dream.frameWidth)
            assertTrue(dream.screenRect.top > 0f && dream.screenRect.bottom < dream.frameHeight)
            assertEquals(6, dream.buttons.size)

            for (i in dream.buttons.indices) {
                val a = dream.buttons[i].rect
                assertTrue("Button ${dream.buttons[i].id} must lie below screen", a.top > dream.screenRect.bottom)
                assertTrue(
                    "Button ${dream.buttons[i].id} must lie inside frame",
                    a.left >= 0f && a.right <= dream.frameWidth && a.bottom <= dream.frameHeight
                )
                for (j in i + 1 until dream.buttons.size) {
                    val b = dream.buttons[j].rect
                    val overlaps = a.left < b.right && a.right > b.left && a.top < b.bottom && a.bottom > b.top
                    assertFalse("Buttons ${dream.buttons[i].id} and ${dream.buttons[j].id} overlap", overlaps)
                }
            }
        }
    }

    @Test
    fun hitTestMapsEachChinButtonAndIgnoresScreen() {
        for (dream in listOf(DeviceSkins.HTC_DREAM_BLACK, DeviceSkins.HTC_DREAM_WHITE)) {
            val frameRect = DeviceSkins.computeFrameRect(1080f, 1920f, dream, pad = 16f)
            assertTrue(frameRect.width > 0f && frameRect.height > 0f)

            val screenInView = DeviceSkins.mapSkinRectToView(dream, frameRect, dream.screenRect)
            assertNull(DeviceSkins.hitTestButton(dream, frameRect, screenInView.centerX, screenInView.centerY))

            for (btn in dream.buttons) {
                val btnInView = DeviceSkins.mapSkinRectToView(dream, frameRect, btn.rect)
                val hit = DeviceSkins.hitTestButton(dream, frameRect, btnInView.centerX, btnInView.centerY)
                assertEquals("Expected hit on ${btn.id} for ${dream.id}", btn.id, hit?.id)
            }
        }
    }
}
