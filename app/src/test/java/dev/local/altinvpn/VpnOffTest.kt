package dev.local.altinvpn

import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnOffTest : AppTest({ running = false }) {
    @Test
    fun subscriptionsAndProfilesWorkWithoutVpn() {
        await("VPN выключен")
        await("Выбранный профиль")
        shot("status-off")
        assertTrue("the status screen must not wake the core", daemon.requests.none { it.path.startsWith("/api/mihomo/") })

        open(Tab.Subscriptions)
        await("240 ms")
        shot("subscriptions-off")
        compose.onNodeWithText("Германия 1").performClick()
        awaitUntil { sent("PUT", FakeDaemon.SELECT).isNotEmpty() }
        assertEquals("""{"name":"Германия 1"}""", sent("PUT", FakeDaemon.SELECT).last().body)

        compose.onNodeWithContentDescription("Обновить").performClick()
        awaitUntil { sent("PUT", "/api/mihomo/providers/proxies/sub_a").isNotEmpty() }
        await("Подписки обновлены")

        compose.onNodeWithText("Пинг").performClick()
        await("190 ms")
        assertTrue("the VPN must stay off", sent("POST", "/api/toggle").isEmpty())
    }
}
