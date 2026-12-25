package io.github.mariepop13.auvlo

import android.view.WindowManager.LayoutParams
import io.github.mariepop13.auvlo.skydive.TextWindow
import io.github.mariepop13.auvlo.skydive.dictationInsertion
import io.github.mariepop13.auvlo.skydive.positionTextPanel
import io.github.mariepop13.auvlo.skydive.visibleRayOffset
import io.github.mariepop13.auvlo.skydive.dockedKeyboardInset
import io.github.mariepop13.auvlo.skydive.sendOnEnter
import org.junit.Assert.*
import org.junit.Test

class TextModeTest {
    @Test fun onlyTheIconWindowIsCapturable() {
        assertEquals(0, TextWindow.RAY.flags and LayoutParams.FLAG_SECURE)
        assertTrue(TextWindow.RAY.flags and LayoutParams.FLAG_NOT_FOCUSABLE != 0)
        for (window in TextWindow.entries.filterNot { it == TextWindow.RAY }) {
            assertTrue(window.flags and LayoutParams.FLAG_SECURE != 0)
        }
    }

    @Test fun privateWindowProtectionIsIndependentOfRayVisibility() {
        val ray = TextWindow.RAY
        val panel = TextWindow.PRIVATE_PANEL
        assertTrue(panel.flags and LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH != 0)
        assertEquals(0, panel.flags and LayoutParams.FLAG_NOT_FOCUSABLE)
        val attached = mutableSetOf(ray)
        repeat(3) {
            attached.add(panel)
            assertTrue(attached.any { it.flags and LayoutParams.FLAG_SECURE != 0 })
            attached.remove(panel)
            assertEquals(ray, attached.single())
            assertEquals(0, attached.single().flags and LayoutParams.FLAG_SECURE)
        }
    }

    @Test fun enterOnlySendsOnceWhenEnabled() {
        assertTrue(sendOnEnter(true, false, 0, true))
        assertFalse(sendOnEnter(false, false, 0, true))
        assertFalse(sendOnEnter(true, true, 0, true))
        assertFalse(sendOnEnter(true, false, 1, true))
        assertFalse(sendOnEnter(true, false, 0, false))
    }

    @Test fun keyboardMovesOnlyObstructedRayAndRestoresAnchor() {
        for (width in listOf(320, 700)) {
            val anchor = 690f / (800 - 54)
            val unobstructed = 100f / (800 - 54)
            for (bottom in listOf(748, 620, 438, 320, 748)) {
                val y = visibleRayOffset(anchor, 800, 24, bottom, 54)
                assertEquals(minOf(690, bottom - 54), y)
                assertEquals(100, visibleRayOffset(unobstructed, 800, 24, bottom, 54))
                val panel = positionTextPanel(width, bottom - 24, 12, y - 24, 54, minOf(310, width - 12), 86, 6)
                assertTrue(panel.y >= 0 && panel.y + 86 + 24 <= bottom)
            }
        }
    }

    @Test fun dictationPreservesSurroundingText() {
        assertEquals(" matin ", dictationInsertion("BonMarie", 3, 3, "matin"))
        assertEquals("ça va", dictationInsertion("Bonjour !", 0, 7, "ça va"))
        assertEquals(" < 10 $", dictationInsertion("Budget", 6, 6, "< 10 $"))
        assertNull(dictationInsertion("a".repeat(8192), 0, 0, "one"))
        assertNull(dictationInsertion("abc", 1, 4, "z"))
    }

    @Test fun editorFollowsRayWithinVisibleFoldBounds() {
        for (width in listOf(320, 360, 700)) for (height in listOf(310, 800, 862)) {
            val w = minOf(width - 12, 310)
            for (x in listOf(0, (width - 54) / 2, width - 54))
                for (y in listOf(0, (height - 54) / 2, height - 54)) {
                    val p = positionTextPanel(width, height, x, y, 54, w, 86, 6)
                    assertTrue(p.x in 0..width-w && p.y in 0..height-86)
                    assertTrue(p.x+w <= x || p.x >= x+54 || p.y+86 <= y || p.y >= y+54)
                }
        }
    }

    @Test fun rayAndComposerFollowTheSameAnchorAcrossFoldTransitions() {
        // Representative Android bounds and insets at one density unit per test pixel.
        val displays = listOf(360 to 820, 700 to 584, 360 to 820)
        for ((width, height) in displays) {
            val horizontalInset = if (width == 700) 24 else 0
            val panelWidth = minOf(310, width - 2 * horizontalInset - 12)
            for (imeHeight in listOf(0, 245, 0)) {
                val bottom = height - maxOf(24, imeHeight)
                val x = visibleRayOffset(.9f, width, horizontalInset, width - horizontalInset, 54)
                val y = visibleRayOffset(.92f, height, 24, bottom, 54)
                assertTrue(x in horizontalInset..width - horizontalInset - 54)
                assertTrue(y in 24..bottom - 54)

                val panel = positionTextPanel(width - 2 * horizontalInset, bottom - 24,
                    x - horizontalInset, y - 24, 54, panelWidth, 86, 6)
                assertTrue(panel.x in 0..width - 2 * horizontalInset - panelWidth)
                assertTrue(panel.y in 0..bottom - 24 - 86)
            }
        }
    }

    @Test fun staleKeyboardFromThePreviousDisplayIsIgnored() {
        assertEquals(280, dockedKeyboardInset(540, 820, 820, 24))
        assertEquals(0, dockedKeyboardInset(540, 820, 584, 24))
        assertEquals(240, dockedKeyboardInset(344, 560, 584, 24))
        assertEquals(0, dockedKeyboardInset(344, 560, 820, 24))
    }
}
