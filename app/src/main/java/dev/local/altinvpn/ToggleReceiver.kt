package dev.local.altinvpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.launch

/** Key Mapper sends TOGGLE; altin-daemon sends STATE_CHANGED. */
class ToggleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        when (intent.action) {
            "dev.local.altinvpn.TOGGLE" -> async { StateNotifier.toggleAndNotify(app) }
            "dev.local.altinvpn.STATE_CHANGED" -> {
                val silent = intent.getBooleanExtra("silent", false)
                if (intent.hasExtra("running")) {
                    StateNotifier.running.value = intent.getBooleanExtra("running", false)
                    publish(app, silent, intent.getStringExtra("reason"))
                } else {
                    async {
                        StateNotifier.refresh()
                        publish(app, silent, null)
                    }
                }
            }
        }
    }

    private fun publish(app: Context, silent: Boolean, reason: String?) {
        StateNotifier.refreshTile(app)
        if (!silent) StateNotifier.notify(app, StateNotifier.running.value, reason)
    }

    private fun async(block: suspend () -> Unit) {
        val pending = goAsync()
        StateNotifier.scope.launch {
            try {
                block()
            } finally {
                pending.finish()
            }
        }
    }
}
