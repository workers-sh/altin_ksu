package dev.local.altinvpn

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.graphics.drawable.toDrawable
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Takes the README screenshots with demo data: copy build/screens/readme-*.png to docs/assets. */
class ReadmeScreensTest : AppTest({
    mode = """"mode":"auto","reason":"wifi_proxy""""
    config = DaemonJson.encodeToString(DemoConfig)
    providers = DEMO_PROVIDERS
    connections = DEMO_CONNECTIONS
}) {
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-night-xhdpi")
    fun screens() {
        installApp("org.telegram.messenger", "Telegram", 0xFF2AABEE.toInt())
        installApp("com.google.android.youtube", "YouTube", 0xFFE53935.toInt())
        installApp("com.android.chrome", "Chrome", 0xFF43A047.toInt())

        await("Hysteria2 · 64 ms")
        await("VPN 2")
        shot("readme-status")
        open(Tab.Subscriptions)
        await("Netherlands")
        shot("readme-subscriptions")
        open(Tab.Monitor)
        await("Telegram")
        shot("readme-monitor")
        open(Tab.Routes)
        await(string(R.string.share_hotspot))
        shot("readme-routes")
        compose.onNodeWithText(string(R.string.sites)).performClick()
        await("adservice")
        shot("readme-rules")
        open(Tab.Settings)
        await("mixed-port")
        shot("readme-settings")
    }

    private fun string(id: Int) = compose.activity.getString(id)

    /** Real icons belong to their owners, so apps get a colored circle with a letter. */
    private fun installApp(name: String, label: String, color: Int) {
        val icon = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        with(Canvas(icon)) {
            drawCircle(48f, 48f, 48f, paint)
            paint.color = 0xFFFFFFFF.toInt()
            paint.textSize = 52f
            paint.textAlign = Paint.Align.CENTER
            drawText(label.take(1), 48f, 66f, paint)
        }
        val info = PackageInfo().apply {
            packageName = name
            applicationInfo = ApplicationInfo().apply {
                packageName = name
                nonLocalizedLabel = label
            }
        }
        shadowOf(compose.activity.packageManager).apply {
            installPackage(info)
            setApplicationIcon(name, icon.toDrawable(compose.activity.resources))
        }
    }
}

private val DemoConfig = DaemonJson.decodeFromString<AltinConfig>(FakeDaemon.CONFIG).copy(
    bypassSsids = listOf("HomeWiFi"),
    disableIpv6 = true,
    ruBypass = true,
    customRules = listOf(
        CustomRule("DOMAIN-SUFFIX", "github.com", MAIN_GROUP),
        CustomRule("DOMAIN-SUFFIX", "bank.example.com", "DIRECT"),
        CustomRule("DOMAIN-KEYWORD", "adservice", "REJECT"),
        CustomRule("IP-CIDR", "203.0.113.0/24", "DIRECT", enabled = false),
    ),
)

private fun profile(name: String, type: String, delay: Int) =
    """{"name":"$name","type":"$type","history":[{"time":"t","delay":$delay}]}"""

private val DEMO_PROVIDERS = """{"providers":{"sub_a":{"name":"sub_a","updatedAt":"2026-12-28T10:00:00Z",
    "subscriptionInfo":{"Upload":1073741824,"Download":32212254720,"Total":107374182400,"Expire":1800000000},"proxies":[
    ${profile("🇫🇮 Finland", "Hysteria2", 64)},${profile("🇩🇪 Germany", "Vless", 71)},${profile("🇳🇱 Netherlands", "Vless", 78)},
    ${profile("🇸🇪 Sweden", "Hysteria2", 83)},${profile("🇺🇸 United States", "Trojan", 186)},${profile("🇯🇵 Japan", "Vless", 262)}]}}}"""

private fun connection(id: Int, host: String, source: String, route: String, down: Long) =
    """{"id":"c$id","metadata":{"network":"tcp","type":"TProxy","host":"$host","destinationIP":"203.0.113.$id","destinationPort":"443"},
    "upload":20480,"download":$down,"chains":["${if (route == "vpn") "🇫🇮 Finland" else "DIRECT"}"],
    "rule":"${if (route == "vpn") "Match" else "DomainSuffix"}","altin_route":"$route",$source}"""

private val DEMO_CONNECTIONS = """{"running":true,"downloadTotal":734003200,"uploadTotal":20971520,"connections":[
    ${connection(1, "web.telegram.org", """"altin_package":"org.telegram.messenger"""", "vpn", 1_887_436)},
    ${connection(2, "www.youtube.com", """"altin_package":"com.google.android.youtube"""", "vpn", 48_234_496)},
    ${connection(3, "ya.ru", """"altin_device":"192.168.43.57"""", "direct", 92_160)},
    ${connection(4, "2gis.com", """"altin_package":"com.android.chrome"""", "direct", 310_272)}]}"""
