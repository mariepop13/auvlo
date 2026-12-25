package io.github.mariepop13.auvlo

import android.content.Context
import androidx.core.content.edit

internal enum class DeviceControls(val label: Int) {
    ALWAYS(R.string.controls_always),
    ASK(R.string.controls_ask),
    NEVER(R.string.controls_never);

    fun permits(approved: Boolean, reviewed: String?, current: String?): Boolean =
        approved && this != NEVER && reviewed != null && reviewed == current

    fun save(context: Context, account: String) {
        context.getSharedPreferences("device_controls", Context.MODE_PRIVATE).edit {
            putString(account, name)
        }
    }

    companion object {
        const val EXTRA_SCOPE = "io.github.mariepop13.auvlo.controls_scope"
        const val EXTRA_POLICY = "io.github.mariepop13.auvlo.controls_policy"

        fun parse(value: String?) = entries.firstOrNull { it.name == value } ?: ASK

        fun read(context: Context, account: String?): DeviceControls {
            if (account == null) return NEVER
            return parse(context.getSharedPreferences("device_controls", Context.MODE_PRIVATE)
                .getString(account, null))
        }
    }
}
