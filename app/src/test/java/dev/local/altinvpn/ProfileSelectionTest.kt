package dev.local.altinvpn

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Test

class ProfileSelectionTest : AppTest() {
    @Test
    fun picksAndClearsAProfile() {
        open(Tab.Subscriptions)
        await("240 ms")
        compose.onAllNodesWithText("DIRECT").assertCountEquals(0)

        compose.onNodeWithText("Германия 1").performClick()
        awaitUntil { sent("PUT", FakeDaemon.SELECT).size == 1 }
        assertEquals("""{"name":"Германия 1"}""", sent("PUT", FakeDaemon.SELECT).last().body)

        await("Снять выбор")
        compose.onNodeWithContentDescription("Снять выбор").performClick()
        awaitUntil { sent("PUT", FakeDaemon.SELECT).size == 2 }
        assertEquals("""{"name":"DIRECT"}""", sent("PUT", FakeDaemon.SELECT).last().body)

        open(Tab.Status)
        await("Профиль не выбран")
        shot("status-no-profile")
    }

    @Test
    fun pingsFromTheTopBar() {
        open(Tab.Subscriptions)
        await("240 ms")
        compose.onNodeWithText("Пинг").performClick()
        await("190 ms")
        await("71 ms")
    }
}
