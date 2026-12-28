package dev.local.altinvpn

import org.junit.Test
import org.robolectric.annotation.Config

class DarkScreensTest : AppTest() {
    @Test
    @Config(qualifiers = "+night")
    fun tabs() = walkTabs("dark")
}
