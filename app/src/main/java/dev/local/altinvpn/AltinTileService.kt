package dev.local.altinvpn

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class AltinTileService : TileService() {
    private var listening: CoroutineScope? = null

    override fun onStartListening() {
        super.onStartListening()
        listening?.cancel()
        listening = CoroutineScope(Job() + Dispatchers.Main).also { scope ->
            scope.launch { StateNotifier.running.collect(::render) }
            // SSE pushes the current status right after connecting, so no extra request is needed.
            scope.launch {
                while (isActive) {
                    AltinApi.events()
                        .catch { StateNotifier.refresh() }
                        .collect { StateNotifier.running.value = it.running }
                    delay(1_000)
                }
            }
        }
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        StateNotifier.scope.launch { StateNotifier.toggleAndNotify(applicationContext) }
    }

    private fun render(running: Boolean?) {
        val tile = qsTile ?: return
        tile.label = getString(R.string.app_name)
        tile.state = if (running == true) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = getString(
            when (running) {
                null -> R.string.status_offline
                true -> R.string.status_on
                false -> R.string.status_off
            },
        )
        tile.updateTile()
    }
}
