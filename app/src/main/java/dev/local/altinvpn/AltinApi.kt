package dev.local.altinvpn

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Client for altin-daemon on localhost. The app itself never needs root. */
object AltinApi {
    /** Tests point this at a fake daemon. */
    internal var baseUrl = "http://127.0.0.1:9099"
    private const val PING_URL = "https://www.gstatic.com/generate_204"

    suspend fun status(): Status = daemon("GET", "/api/status")
    suspend fun toggle(): Status = daemon("POST", "/api/toggle")
    suspend fun resetAuto(): Status = daemon("POST", "/api/auto")
    suspend fun restartCore(): Status = daemon("POST", "/api/restart")
    suspend fun traffic(): Traffic = daemon("GET", "/api/traffic")
    suspend fun logs(): Logs = daemon("GET", "/api/logs")
    suspend fun packages(): List<InstalledPackage> = daemon("GET", "/api/apps")
    suspend fun subsMeta(): List<SubMeta> = daemon("GET", "/api/subs/meta")
    suspend fun yaml(): YamlInfo = daemon("GET", "/api/config/yaml")
    suspend fun flush() { call("POST", "/api/flush") }
    suspend fun backup(): String = call("GET", "/api/backup")
    suspend fun importBackup(json: String): Status = daemon("POST", "/api/backup/import", json)

    suspend fun saveConfig(config: AltinConfig): Status =
        daemon("PUT", "/api/config", DaemonJson.encodeToString(config))

    suspend fun saveYaml(update: YamlUpdate): Status =
        daemon("POST", "/api/config/yaml", DaemonJson.encodeToString(update))

    suspend fun connections(): ConnectionsResponse =
        MihomoJson.decodeFromString(call("GET", "/api/connections"))

    suspend fun proxies(): Map<String, Proxy> =
        MihomoJson.decodeFromString<ProxiesResponse>(call("GET", "/api/mihomo/proxies")).proxies

    suspend fun providers(): Map<String, Provider> =
        MihomoJson.decodeFromString<ProvidersResponse>(call("GET", "/api/mihomo/providers/proxies")).providers

    suspend fun selectNode(group: String, node: String) {
        call("PUT", "/api/mihomo/proxies/${enc(group)}", MihomoJson.encodeToString(mapOf("name" to node)))
    }

    suspend fun refreshProvider(id: String) { call("PUT", "/api/mihomo/providers/proxies/${enc(id)}") }

    suspend fun closeConnection(id: String) { call("DELETE", "/api/mihomo/connections/${enc(id)}") }

    /** Delay in ms for every node that answered. */
    suspend fun pingGroup(group: String): Map<String, Int> =
        MihomoJson.decodeFromString(call("GET", "/api/mihomo/group/${enc(group)}/delay?$pingQuery"))

    suspend fun pingNode(node: String, provider: String?): Int {
        val path = if (provider != null) {
            "/api/mihomo/providers/proxies/${enc(provider)}/${enc(node)}/healthcheck?$pingQuery"
        } else {
            "/api/mihomo/proxies/${enc(node)}/delay?$pingQuery"
        }
        return MihomoJson.decodeFromString<DelaySample>(call("GET", path)).delay
    }

    /** Live status over SSE. Completes with an error when the daemon goes away. */
    fun events(): Flow<Status> = callbackFlow {
        val conn = open("GET", "/api/events", connectMs = 1_500, readMs = 25_000)
        thread(name = "altin-sse", isDaemon = true) {
            val failure = runCatching {
                conn.inputStream.bufferedReader().useLines { lines ->
                    lines.filter { it.startsWith("data:") }.forEach {
                        trySend(DaemonJson.decodeFromString<Status>(it.removePrefix("data:").trim()))
                    }
                }
            }.exceptionOrNull()
            close(failure ?: IOException("Daemon closed the event stream"))
        }
        awaitClose { conn.disconnect() }
    }

    private val pingQuery = "url=${enc(PING_URL)}&timeout=5000"

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private suspend inline fun <reified T> daemon(method: String, path: String, body: String? = null): T =
        DaemonJson.decodeFromString(call(method, path, body))

    private suspend fun call(method: String, path: String, body: String? = null): String =
        withContext(Dispatchers.IO) {
            val conn = open(method, path, connectMs = 1_500, readMs = 20_000)
            try {
                if (method != "GET") {
                    val bytes = body.orEmpty().toByteArray()
                    if (bytes.isNotEmpty()) conn.setRequestProperty("Content-Type", "application/json")
                    if (method != "DELETE") {
                        conn.doOutput = true
                        conn.setFixedLengthStreamingMode(bytes.size)
                        conn.outputStream.use { it.write(bytes) }
                    }
                }
                val ok = conn.responseCode in 200..299
                val text = (if (ok) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (!ok) throw IOException(errorText(text) ?: "HTTP ${conn.responseCode}")
                text
            } finally {
                conn.disconnect()
            }
        }

    private fun errorText(body: String): String? = runCatching {
        val obj = MihomoJson.parseToJsonElement(body).jsonObject
        (obj["error"] ?: obj["message"])?.jsonPrimitive?.content
    }.getOrNull()

    private fun open(method: String, path: String, connectMs: Int, readMs: Int) =
        (URL(baseUrl + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = connectMs
            readTimeout = readMs
            useCaches = false
        }
}
