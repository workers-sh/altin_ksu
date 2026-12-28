package dev.local.altinvpn

import org.junit.Test
import org.robolectric.annotation.Config

class LightScreensTest : AppTest() {
    @Test
    fun tabs() = walkTabs("light")

    @Test
    @Config(qualifiers = "ru-w360dp-h740dp-xhdpi")
    fun narrow() {
        await("Hysteria2 · 64 ms")
        shot("status-narrow")
        open(Tab.Subscriptions)
        await("240 ms")
        shot("subscriptions-narrow")
        open(Tab.Settings)
        await("mixed-port")
        shot("settings-narrow")
    }
}
