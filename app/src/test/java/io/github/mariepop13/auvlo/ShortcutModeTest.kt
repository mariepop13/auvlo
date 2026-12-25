package io.github.mariepop13.auvlo

import org.junit.Assert.assertEquals
import org.junit.Test

class ShortcutModeTest {
    @Test fun existingTileDefaultsToVoice() {
        assertEquals(ShortcutMode.VOICE, ShortcutMode.resolve(true, null))
    }

    @Test fun tileModesDoNotChangeWidget() {
        for (mode in ShortcutMode.entries) {
            assertEquals(mode, ShortcutMode.resolve(true, mode.name))
            assertEquals(ShortcutMode.VOICE, ShortcutMode.resolve(false, mode.name))
        }
    }

    @Test fun invalidValueAsksInsteadOfOpeningMicrophone() {
        for (raw in listOf("", "voice", " TEXT ", "UNKNOWN"))
            assertEquals(ShortcutMode.ASK, ShortcutMode.resolve(true, raw))
    }
}
