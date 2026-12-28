package dev.local.altinvpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProfilesTest {
    @Test
    fun findsTheCountry() {
        mapOf(
            "🇫🇮 Finland" to "🇫🇮",
            "Германия 1" to "🇩🇪",
            "vless-Netherlands_02" to "🇳🇱",
            "NL-1" to "🇳🇱",
            "США | быстрый" to "🇺🇸",
            "Romania" to "🇷🇴",
            "Nigeria" to "🇳🇬",
        ).forEach { (name, flag) -> assertEquals(name, flag, countryFlag(name)) }
    }

    @Test
    fun doesNotInventACountry() {
        listOf("AI fast", "Auto", "node-17", "Premium").forEach { assertNull(it, countryFlag(it)) }
    }

    @Test
    fun titleDropsOnlyTheFlag() {
        assertEquals("Finland", profileTitle("🇫🇮 Finland"))
        assertEquals("Германия 1", profileTitle("Германия 1"))
        assertEquals("🇫🇮", profileTitle("🇫🇮"))
    }
}
