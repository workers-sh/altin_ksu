package dev.local.altinvpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import android.service.quicksettings.TileService
import androidx.annotation.StringRes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow

/** Last known VPN state shared by the tile, the Key Mapper receiver and notifications. Null = daemon offline. */
object StateNotifier {
    private const val CHANNEL = "altin_toggle_hud"
    private const val NOTIFICATION_ID = 77

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val running = MutableStateFlow<Boolean?>(null)

    private var lastNotified: Boolean? = null
    private var lastNotifiedAt = 0L

    suspend fun refresh() {
        running.value = runCatching { AltinApi.status().running }.getOrNull()
    }

    suspend fun toggleAndNotify(context: Context) {
        val now = runCatching { AltinApi.toggle().running }.getOrNull()
        running.value = now
        refreshTile(context)
        notify(context, now, if (now == true) "manual_on" else "manual_off")
    }

    fun refreshTile(context: Context) {
        runCatching {
            TileService.requestListeningState(context, ComponentName(context, AltinTileService::class.java))
        }
    }

    /** The daemon broadcasts the same change we just announced after a toggle, hence the dedupe window. */
    @Synchronized
    fun notify(context: Context, running: Boolean?, reason: String?) {
        val now = SystemClock.elapsedRealtime()
        if (running != null && running == lastNotified && now - lastNotifiedAt < 1_600) return
        lastNotified = running
        lastNotifiedAt = now

        val text = when (running) {
            null -> context.getString(R.string.status_offline)
            else -> listOfNotNull(
                context.getString(if (running) R.string.status_on else R.string.status_off),
                reason?.let(::reasonLabel)?.let(context::getString),
            ).joinToString(" · ")
        }

        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Altin", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            },
        )
        manager.cancel(NOTIFICATION_ID)
        manager.notify(
            NOTIFICATION_ID,
            Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_altin_tile)
                .setContentTitle(context.getString(R.string.app_name))
                .setContentText(text)
                .setTimeoutAfter(2_200)
                .setAutoCancel(true)
                .build(),
        )
    }
}

@StringRes
fun reasonLabel(reason: String): Int? = when (reason) {
    "cellular" -> R.string.reason_cellular
    "wifi_proxy" -> R.string.reason_wifi_proxy
    "wifi_bypass_mac" -> R.string.reason_wifi_bypass_mac
    "wifi_bypass_ssid" -> R.string.reason_wifi_bypass_ssid
    "wifi_auto_off" -> R.string.reason_wifi_auto_off
    "cellular_auto_off" -> R.string.reason_cellular_auto_off
    "manual_on" -> R.string.reason_manual_on
    "manual_off" -> R.string.reason_manual_off
    "no_network" -> R.string.reason_no_network
    "starting" -> R.string.reason_starting
    else -> null
}
