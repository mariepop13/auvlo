package io.github.mariepop13.auvlo

internal enum class ShortcutMode(val label: Int) {
    VOICE(R.string.shortcut_voice),
    TEXT(R.string.shortcut_text),
    ASK(R.string.shortcut_ask);

    companion object {
        const val KEY = "quick_settings_mode"

        fun resolve(tile: Boolean, raw: String?): ShortcutMode {
            if (!tile || raw == null) return VOICE
            return entries.firstOrNull { it.name == raw } ?: ASK
        }
    }
}
