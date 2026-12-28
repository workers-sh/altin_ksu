@file:OptIn(ExperimentalSerializationApi::class)

package dev.local.altinvpn

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNamingStrategy

/** altin-daemon speaks snake_case. */
val DaemonJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    coerceInputValues = true
    namingStrategy = JsonNamingStrategy.SnakeCase
}

/** The mihomo controller (proxied under /api/mihomo) keeps its own field names. */
val MihomoJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    isLenient = true
}

const val MAIN_GROUP = "Total Mode"

/** What [MAIN_GROUP] uses while no profile is chosen. */
const val DIRECT = "DIRECT"
const val DEFAULT_USER_AGENT = "ClashMetaForAndroid/2.11.2.Meta"

@Serializable
data class Network(
    val kind: String = "none",
    val ssid: String = "",
    val bssid: String = "",
    val ip: String = "",
)

@Serializable
data class CustomRule(
    val kind: String,
    val value: String,
    val target: String,
    val enabled: Boolean = true,
)

@Serializable
data class Subscription(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean = true,
    val interval: Long = 43_200,
    val userAgent: String = DEFAULT_USER_AGENT,
)

@Serializable
data class AltinConfig(
    val autoCellular: Boolean = true,
    val autoWifi: Boolean = true,
    val macFilterEnabled: Boolean = true,
    val ssidFilterEnabled: Boolean = false,
    val bypassMacs: List<String> = emptyList(),
    val bypassSsids: List<String> = emptyList(),
    // SerialName is explicit: the naming strategy must not guess where the digit splits.
    @SerialName("disable_ipv6") val disableIpv6: Boolean = true,
    val shareHotspot: Boolean = true,
    val excludedApps: List<String> = emptyList(),
    val subscriptions: List<Subscription> = emptyList(),
    val ruBypass: Boolean = true,
    val customRules: List<CustomRule> = emptyList(),
    val customYaml: String? = null,
) {
    val isCustom get() = !customYaml.isNullOrBlank()
}

@Serializable
data class Status(
    val running: Boolean = false,
    val mode: String = "auto",
    val reason: String = "",
    val uptimeSec: Long = 0,
    val network: Network = Network(),
    val mihomoPid: Long? = null,
    val mihomoRssKb: Long = 0,
    val daemonRssKb: Long = 0,
    val ipRuleOk: Boolean = false,
    val tproxyOk: Boolean = false,
    val activeNode: String = "",
    val mihomoVersion: String = "",
    val lastError: String = "",
    val config: AltinConfig = AltinConfig(),
)

@Serializable
data class Traffic(val up: Long = 0, val down: Long = 0)

@Serializable
data class SubMeta(val id: String, val updatedAt: Long = 0, val proxyCount: Int = 0)

@Serializable
data class YamlInfo(
    val customMode: Boolean = false,
    val effectiveYaml: String = "",
    val ruDomains: List<String> = emptyList(),
)

@Serializable
data class YamlUpdate(val yaml: String? = null, val reset: Boolean = false)

@Serializable
data class InstalledPackage(@SerialName("package") val name: String, val uid: Int)

@Serializable
data class Backup(val config: AltinConfig? = null, val selectedNode: String? = null)

@Serializable
data class DaemonLog(val ts: Long = 0, val level: String = "", val msg: String = "")

@Serializable
data class Logs(val daemon: List<DaemonLog> = emptyList(), val mihomo: String = "")

// ---- mihomo ----

@Serializable
data class DelaySample(val delay: Int = 0)

@Serializable
data class Proxy(
    val name: String = "",
    val type: String = "",
    val now: String = "",
    val all: List<String> = emptyList(),
    val history: List<DelaySample> = emptyList(),
)

@Serializable
data class ProxiesResponse(val proxies: Map<String, Proxy> = emptyMap())

@Serializable
data class SubscriptionInfo(
    @SerialName("Upload") val upload: Long = 0,
    @SerialName("Download") val download: Long = 0,
    @SerialName("Total") val total: Long = 0,
    @SerialName("Expire") val expire: Long = 0,
)

@Serializable
data class Provider(
    val proxies: List<Proxy> = emptyList(),
    val subscriptionInfo: SubscriptionInfo? = null,
)

@Serializable
data class ProvidersResponse(val providers: Map<String, Provider> = emptyMap())

@Serializable
data class ConnMeta(
    val network: String = "",
    val type: String = "",
    val host: String = "",
    val destinationIP: String = "",
    val destinationPort: String = "",
)

@Serializable
data class Connection(
    val id: String,
    val metadata: ConnMeta = ConnMeta(),
    val upload: Long = 0,
    val download: Long = 0,
    val chains: List<String> = emptyList(),
    val rule: String = "",
    val rulePayload: String = "",
    @SerialName("altin_route") val route: String = "vpn",
    @SerialName("altin_package") val pkg: String = "",
    @SerialName("altin_uid") val uid: Int? = null,
    /** Address of a device connected to the phone's hotspot, empty for apps on the phone. */
    @SerialName("altin_device") val device: String = "",
)

@Serializable
data class ConnectionsResponse(
    val connections: List<Connection> = emptyList(),
    val downloadTotal: Long = 0,
    val uploadTotal: Long = 0,
)
