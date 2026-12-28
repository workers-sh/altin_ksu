package dev.local.altinvpn

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Answers with the JSON shapes produced by daemon/src/http_api.rs, on a free port so test classes run in parallel. */
class FakeDaemon : AutoCloseable {
    data class Request(val method: String, val path: String, val body: String)

    val requests = ConcurrentLinkedQueue<Request>()
    @Volatile var running = true
    @Volatile var config = CONFIG
    @Volatile var mode = """"mode":"force_on","reason":"manual_on""""
    @Volatile var connections = CONNECTIONS
    @Volatile var providers = PROVIDERS
    @Volatile var node = "🇫🇮 Finland"
    private val executor = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = this@FakeDaemon.executor
        createContext("/") { handle(it) }
        start()
    }

    init {
        AltinApi.baseUrl = "http://127.0.0.1:${server.address.port}"
    }

    override fun close() {
        server.stop(0)
        executor.shutdownNow()
    }

    private fun handle(ex: HttpExchange) {
        val path = ex.requestURI.rawPath
        val sent = ex.requestBody.readBytes().decodeToString()
        requests += Request(ex.requestMethod, path, sent)
        if (path == "/api/toggle") running = !running
        if (path == SELECT) node = Json.parseToJsonElement(sent).jsonObject.getValue("name").jsonPrimitive.content
        if (path == "/api/events") {
            ex.sendResponseHeaders(200, 0)
            runCatching {
                ex.responseBody.write("event: status\ndata: ${status()}\n\n".toByteArray())
                ex.responseBody.flush()
                Thread.sleep(60_000)
            }
            return
        }
        val body = when (path) {
            "/api/traffic" -> """{"up":48200,"down":2516582}"""
            "/api/backup" -> """{"format":"altin-vpn-backup","config":$config}"""
            "/api/connections" -> connections
            "/api/mihomo/group/Total%20Mode/delay" -> """{"🇫🇮 Finland":71,"Германия 1":190}"""
            "/api/mihomo/proxies" -> PROXIES.replace("NODE", node)
            "/api/mihomo/providers/proxies" -> providers
            "/api/subs/meta" -> """[{"id":"sub_a","updated_at":1798500000,"size_bytes":9000,"proxy_count":3}]"""
            "/api/apps" -> """[{"package":"dev.local.altinvpn","uid":10234},{"package":"ru.ozon.app.android","uid":10300}]"""
            "/api/logs" -> """{"daemon":[{"ts":1700000000,"level":"INFO","msg":"VPN STARTED"},{"ts":1700000100,"level":"WARN","msg":"Watchdog"}],"mihomo":"level=info msg=ok"}"""
            "/api/config/yaml" -> """{"custom_mode":false,"effective_yaml":"mixed-port: 7890\ntproxy-port: 1536\nmode: rule","generated_yaml":"","ru_bypass":true,"ru_domains":["ru","su","vk.com"],"custom_rules":[]}"""
            else -> status()
        }.toByteArray()
        ex.sendResponseHeaders(200, body.size.toLong())
        ex.responseBody.use { it.write(body) }
    }

    private fun status() = STATUS.replace(CONFIG, config).replace("NODE", node).let {
        if (running) it else it.replace("\"running\":true", "\"running\":false").replace("force_on", "force_off")
    }.replace(""""mode":"force_on","reason":"manual_on"""", mode)

    companion object {
        const val SELECT = "/api/mihomo/proxies/Total%20Mode"
        const val CONFIG = """{"auto_cellular":true,"auto_wifi":true,"mac_filter_enabled":true,"ssid_filter_enabled":false,"bypass_macs":["AA:BB:CC:DD:EE:FF"],"bypass_ssids":["Bob's WiFi"],"disable_ipv6":false,"share_hotspot":true,"excluded_apps":["ru.ozon.app.android"],"subscriptions":[{"id":"sub_a","name":"Main","url":"https://example.com/sub","enabled":true,"interval":21600,"user_agent":"UA"}],"ru_bypass":false,"custom_rules":[{"kind":"DOMAIN-SUFFIX","value":"2ip.io","target":"Total Mode","enabled":true}],"custom_yaml":null}"""
        const val STATUS = """{"running":true,"desired":true,"mode":"force_on","reason":"manual_on","uptime_sec":3725,"network":{"kind":"wifi","ssid":"HomeWiFi","bssid":"11:22:33:44:55:66","ip":"192.168.1.100","local_ips":["192.168.1.100"]},"mihomo_pid":18820,"mihomo_rss_kb":58060,"daemon_rss_kb":1126,"ip_rule_ok":true,"tproxy_ok":true,"active_node":"NODE","mihomo_version":"v1.19.36","last_error":"","config":$CONFIG,"seq":7}"""
        const val PROXIES = """{"proxies":{"Total Mode":{"name":"Total Mode","type":"Selector","now":"NODE","all":["DIRECT","🇫🇮 Finland","Германия 1"],"history":[]},"DIRECT":{"name":"DIRECT","type":"Direct","history":[]}}}"""
        const val PROVIDERS = """{"providers":{"sub_a":{"name":"sub_a","updatedAt":"2026-12-28T10:00:00Z","subscriptionInfo":{"Upload":1073741824,"Download":32212254720,"Total":107374182400,"Expire":1800000000},"proxies":[{"name":"🇫🇮 Finland","type":"Hysteria2","history":[{"time":"t","delay":64}]},{"name":"Германия 1","type":"Vless","history":[{"time":"t","delay":240}]}]}}}"""
        const val CONNECTIONS = """{"running":true,"downloadTotal":734003200,"uploadTotal":20971520,"connections":[{"id":"c1","metadata":{"network":"tcp","type":"TProxy","host":"youtube.com","destinationIP":"1.2.3.4","destinationPort":"443","uid":0},"upload":2048,"download":5242880,"start":"t","chains":["Finland","Total Mode"],"rule":"Match","rulePayload":"","altin_route":"vpn","altin_package":"dev.local.altinvpn","altin_uid":10234},{"id":"c2","metadata":{"network":"udp","type":"TProxy","host":"ya.ru","destinationIP":"5.6.7.8","destinationPort":"443"},"upload":100,"download":900,"chains":["DIRECT"],"rule":"DomainSuffix","rulePayload":"ru","altin_route":"direct","altin_package":""},{"id":"c3","metadata":{"network":"tcp","type":"TProxy","host":"github.com","destinationIP":"9.9.9.9","destinationPort":"443","sourceIP":"192.168.43.57"},"upload":10,"download":90,"chains":["DIRECT"],"rule":"Match","rulePayload":"","altin_route":"direct","altin_device":"192.168.43.57"}]}"""
    }
}
