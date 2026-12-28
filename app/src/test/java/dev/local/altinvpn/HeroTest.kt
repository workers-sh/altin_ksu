package dev.local.altinvpn

import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Test

class HeroTest : AppTest() {
    @Test
    fun keepsItsSizeWhenToggled() {
        await("01:02:")
        val on = compose.onNodeWithTag("hero").fetchSemanticsNode().size
        compose.onNodeWithContentDescription("Выключить").performClick()
        await("VPN выключен")
        assertEquals(on, compose.onNodeWithTag("hero").fetchSemanticsNode().size)
    }
}
