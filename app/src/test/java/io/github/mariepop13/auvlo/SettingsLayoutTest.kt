package io.github.mariepop13.auvlo

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsLayoutTest {
    private fun rowWidth(available: Int) =
        available - 2 * pageSidePadding(available, PAGE_WIDTH_DP) - 2 * SETTINGS_GUTTER_DP

    @Test fun compactPagesKeepOnlyLocalGutters() {
        assertEquals(328, rowWidth(360))
        assertEquals(488, rowWidth(520))
    }

    @Test fun widerWindowsNeverShrinkSettingsRows() {
        for (width in 520..1440) assertEquals("width=$width", 488 + width % 2, rowWidth(width))
    }
}
