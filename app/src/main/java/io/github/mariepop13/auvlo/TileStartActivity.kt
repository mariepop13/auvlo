package io.github.mariepop13.auvlo

import android.content.Context
import android.content.Intent
import androidx.core.service.quicksettings.PendingIntentActivityWrapper

class TileStartActivity : MainActivity() {
    companion object {
        internal fun startAction(context: Context): PendingIntentActivityWrapper {
            val start = Intent(context, TileStartActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return PendingIntentActivityWrapper(context, 0, start, 0, /* isMutable = */ false)
        }
    }
}
