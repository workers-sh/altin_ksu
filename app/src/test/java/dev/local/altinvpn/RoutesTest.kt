package dev.local.altinvpn

import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Test

private val Config = DaemonJson.decodeFromString<AltinConfig>(FakeDaemon.CONFIG)

class RoutesTest : AppTest() {
    @Test
    fun removesSsidWithApostrophe() {
        open(Tab.Routes)
        await("Имена Wi-Fi")
        compose.onNodeWithText("Имена Wi-Fi").performClick()
        await("Удалить Bob's WiFi")
        shot("routes-wifi-sheet")
        compose.onNodeWithContentDescription("Удалить Bob's WiFi").performClick()
        awaitUntil { sent("PUT", "/api/config").isNotEmpty() }
        assertEquals(
            Config.copy(bypassSsids = emptyList()),
            DaemonJson.decodeFromString<AltinConfig>(sent("PUT", "/api/config").first().body),
        )
    }

    @Test
    fun hotspotIsSharedUntilTurnedOff() {
        open(Tab.Routes)
        await("VPN для хотспота")
        compose.onNodeWithText("VPN для хотспота").performClick()
        awaitUntil { sent("PUT", "/api/config").isNotEmpty() }
        assertEquals(
            Config.copy(shareHotspot = false),
            DaemonJson.decodeFromString<AltinConfig>(sent("PUT", "/api/config").first().body),
        )
        open(Tab.Monitor)
        await("Хотспот · 192.168.43.57")
    }

    @Test
    fun apps() {
        open(Tab.Routes)
        await("Включать автоматически")
        compose.onNodeWithText("Приложения").performClick()
        await("ru.ozon.app.android")
        shot("routes-apps")
    }
}
