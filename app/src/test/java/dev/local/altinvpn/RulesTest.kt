package dev.local.altinvpn

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import org.junit.Assert.assertEquals
import org.junit.Test

private val Many = List(7) { CustomRule("DOMAIN-SUFFIX", "site$it.com", "DIRECT") }

class RulesTest : AppTest({
    config = DaemonJson.encodeToString(DaemonJson.decodeFromString<AltinConfig>(FakeDaemon.CONFIG).copy(customRules = Many))
}) {
    @Test
    fun foldsLongListAndAddsThroughDropdowns() {
        open(Tab.Routes)
        await("Сайты")
        compose.onNodeWithText("Сайты").performClick()
        await("Показать все (7)")
        compose.onAllNodesWithText("site6.com").assertCountEquals(0)
        shot("routes-sites")
        compose.onNodeWithText("Показать все (7)").performScrollTo().performClick()
        await("site6.com")

        compose.onNodeWithText("Добавить").performScrollTo().performClick()
        await("Новое правило")
        compose.onNode(hasSetTextAction()).performTextInput("ads.example")
        shot("rule-dialog")
        compose.onAllNodesWithText("Домен и поддомены").onLast().performClick()
        await("DOMAIN-KEYWORD")
        shot("rule-dropdown")
        compose.onNodeWithText("Слово в домене").performClick()
        compose.onAllNodesWithText("Напрямую").onLast().performClick()
        await("Блокировать")
        compose.onNodeWithText("Блокировать").performClick()
        compose.onNodeWithText("Сохранить").performClick()

        awaitUntil { sent("PUT", "/api/config").isNotEmpty() }
        assertEquals(
            Many + CustomRule("DOMAIN-KEYWORD", "ads.example", "REJECT"),
            DaemonJson.decodeFromString<AltinConfig>(sent("PUT", "/api/config").first().body).customRules,
        )
    }
}
