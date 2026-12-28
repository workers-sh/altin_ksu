package dev.local.altinvpn

import android.app.Application
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class Tab { Status, Subscriptions, Routes, Monitor, Settings }

data class AppEntry(val pkg: String, val label: String, val uid: Int)

data class ConnEntry(val conn: Connection, val closedAt: Long? = null)

class AltinViewModel(private val app: Application) : AndroidViewModel(app) {
    var status by mutableStateOf<Status?>(null)
        private set
    var offline by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var traffic by mutableStateOf(Traffic())
        private set
    var tab by mutableStateOf(Tab.Status)

    /** The subscription open in the editor; an empty id means a new one. */
    var editingSubscription by mutableStateOf<Subscription?>(null)

    /** Differs from the main group only with a hand-written config.yaml. */
    var group by mutableStateOf(MAIN_GROUP)

    var proxies by mutableStateOf<Map<String, Proxy>>(emptyMap())
        private set
    var providers by mutableStateOf<Map<String, Provider>>(emptyMap())
        private set
    var profilesError by mutableStateOf<String?>(null)
        private set
    val delays = mutableStateMapOf<String, Int>()
    val pinging = mutableStateMapOf<String, Unit>()

    var subsMeta by mutableStateOf<Map<String, SubMeta>>(emptyMap())
        private set
    var yaml by mutableStateOf<YamlInfo?>(null)
        private set
    var apps by mutableStateOf<List<AppEntry>>(emptyList())
        private set
    var labels by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    var connections by mutableStateOf(ConnectionsResponse())
        private set
    var connHistory by mutableStateOf<List<ConnEntry>>(emptyList())
        private set
    var monitorPaused by mutableStateOf(false)
    var logs by mutableStateOf(Logs())
        private set

    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages = messageChannel.receiveAsFlow()

    /** Serializes edits so two quick taps never overwrite each other's change. */
    private val configLock = Mutex()
    private var uptimeAnchor = 0L

    fun uptimeNow(): Long = (SystemClock.elapsedRealtime() - uptimeAnchor) / 1_000

    /** Runs while the UI is visible. */
    suspend fun observe() = coroutineScope {
        launch {
            while (true) {
                AltinApi.events().catch { offline = true }.collect(::accept)
                delay(2_000)
            }
        }
        launch {
            while (true) {
                traffic = if (status?.running == true) {
                    runCatchingApi { AltinApi.traffic() } ?: Traffic()
                } else {
                    Traffic()
                }
                delay(1_500)
            }
        }
        launch {
            while (true) {
                if (tab == Tab.Status || tab == Tab.Monitor) refreshConnections()
                delay(2_000)
            }
        }
    }

    private fun accept(next: Status) {
        offline = false
        uptimeAnchor = SystemClock.elapsedRealtime() - next.uptimeSec * 1_000
        status = next
        StateNotifier.running.value = next.running
    }

    // ---- control ----

    fun toggle() = action {
        busy = true
        try {
            accept(AltinApi.toggle())
        } finally {
            busy = false
        }
        StateNotifier.refreshTile(app)
    }

    fun resetAuto() = action { accept(AltinApi.resetAuto()) }

    fun restartCore() = action(R.string.msg_restarted) { accept(AltinApi.restartCore()) }

    fun flush() = action(R.string.msg_flushed) {
        AltinApi.flush()
        refreshConnections()
    }

    fun edit(@StringRes done: Int? = null, change: (AltinConfig) -> AltinConfig) = action(done) {
        applyEdit(change)
    }

    private suspend fun applyEdit(change: (AltinConfig) -> AltinConfig) = configLock.withLock {
        val current = status?.config ?: return@withLock
        accept(AltinApi.saveConfig(change(current)))
    }

    // ---- subscriptions and profiles ----

    /** Works with the VPN off too: the daemon starts the core for these requests. */
    suspend fun refreshProfiles() {
        profilesError = try {
            fetchProfiles()
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.message ?: e.javaClass.simpleName
        }
    }

    private suspend fun fetchProfiles() {
        subsMeta = AltinApi.subsMeta().associateBy { it.id }
        val groups = AltinApi.proxies()
        val fromProviders = runCatchingApi { AltinApi.providers() }.orEmpty()
        providers = fromProviders
        proxies = groups + fromProviders.values.flatMap { it.proxies }.associateBy { it.name }
        proxies.forEach { (name, proxy) -> proxy.history.lastOrNull()?.let { delays[name] = it.delay } }
    }

    fun selectNode(group: String, node: String) {
        val selector = when {
            proxies[group]?.type == "Selector" -> group
            node in proxies[MAIN_GROUP]?.all.orEmpty() -> MAIN_GROUP
            else -> return say(R.string.msg_auto_group)
        }
        action {
            AltinApi.selectNode(selector, node)
            proxies[selector]?.let { proxies = proxies + (selector to it.copy(now = node)) }
            if (selector == MAIN_GROUP) status = status?.copy(activeNode = node)
            runCatchingApi { AltinApi.flush() }
            fetchProfiles()
        }
    }

    fun clearProfile() {
        selectNode(MAIN_GROUP, DIRECT)
        say(R.string.msg_profile_cleared)
    }

    fun pingNode(node: String) = action {
        if (node in pinging) return@action
        pinging[node] = Unit
        try {
            val provider = providers.entries.firstOrNull { (_, p) -> p.proxies.any { it.name == node } }?.key
            val isGroup = proxies[node]?.all?.isNotEmpty() == true
            delays[node] = runCatchingApi {
                if (isGroup) AltinApi.pingGroup(node).values.filter { it > 0 }.minOrNull() ?: 0
                else AltinApi.pingNode(node, provider)
            } ?: 0
        } finally {
            pinging.remove(node)
        }
    }

    fun pingGroup(group: String) = action {
        if (group in pinging) return@action
        pinging[group] = Unit
        try {
            val result = AltinApi.pingGroup(group)
            proxies[group]?.all.orEmpty()
                .filter { it != DIRECT && it != "REJECT" }
                .forEach { delays[it] = result[it] ?: 0 }
        } finally {
            pinging.remove(group)
        }
    }

    fun setSubscriptionEnabled(id: String, on: Boolean) = edit { cfg ->
        cfg.copy(subscriptions = cfg.subscriptions.map { if (it.id == id) it.copy(enabled = on) else it })
    }

    fun refreshSubscriptions(ids: List<String>) {
        action(R.string.msg_subs_refreshed) {
            say(R.string.msg_subs_refreshing)
            // Refresh every one even if some fail, then report the first failure.
            val failure = ids.mapNotNull { id ->
                try {
                    AltinApi.refreshProvider(id)
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    e
                }
            }.firstOrNull()
            fetchProfiles()
            failure?.let { throw it }
        }
    }

    // ---- rules, YAML, backup ----

    fun loadYaml() = action { yaml = AltinApi.yaml() }

    fun editRules(change: (List<CustomRule>) -> List<CustomRule>) = action {
        applyEdit { it.copy(customRules = change(it.customRules)) }
        yaml = AltinApi.yaml()
    }

    fun setRuBypass(on: Boolean) = action {
        applyEdit { it.copy(ruBypass = on) }
        yaml = AltinApi.yaml()
    }

    /** Null resets to the generated config. [onDone] runs only when the daemon accepted it. */
    fun saveYaml(text: String?, onDone: () -> Unit) = action(R.string.msg_yaml_applied) {
        configLock.withLock {
            accept(AltinApi.saveYaml(if (text == null) YamlUpdate(reset = true) else YamlUpdate(yaml = text)))
        }
        yaml = AltinApi.yaml()
        onDone()
    }

    fun exportBackup(sink: suspend (String) -> Unit) = action { sink(AltinApi.backup()) }

    fun importBackup(json: String, onDone: () -> Unit) = action(R.string.msg_backup_applied) {
        configLock.withLock { accept(AltinApi.importBackup(json)) }
        onDone()
    }

    // ---- apps ----

    fun loadApps() = action {
        loadLabels()
        apps = AltinApi.packages()
            .map { AppEntry(it.name, labels[it.name] ?: it.name, it.uid) }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase() }
    }

    private suspend fun loadLabels() {
        if (labels.isNotEmpty()) return
        labels = withContext(Dispatchers.IO) {
            val pm = app.packageManager
            pm.getInstalledApplications(0).associate { it.packageName to pm.getApplicationLabel(it).toString() }
        }
    }

    // ---- monitor ----

    private suspend fun refreshConnections() {
        if (status?.running != true) {
            connections = ConnectionsResponse()
            connHistory = emptyList()
            return
        }
        if (monitorPaused) return
        loadLabels()
        val next = runCatchingApi { AltinApi.connections() } ?: return
        val active = next.connections.distinctBy { it.id }
        val activeIds = active.mapTo(HashSet()) { it.id }
        val now = System.currentTimeMillis()
        connections = next
        connHistory = active.map { ConnEntry(it) } + connHistory
            .filter { it.conn.id !in activeIds }
            .map { if (it.closedAt == null) it.copy(closedAt = now) else it }
            .sortedByDescending { it.closedAt }
            .take(40)
    }

    fun closeConnection(id: String) = action {
        AltinApi.closeConnection(id)
        refreshConnections()
    }

    fun routeDomain(host: String, target: String) = action(R.string.msg_rule_added) {
        applyEdit { cfg ->
            val others = cfg.customRules.filterNot { it.value.equals(host, ignoreCase = true) }
            cfg.copy(customRules = listOf(CustomRule("DOMAIN-SUFFIX", host, target)) + others)
        }
        AltinApi.flush()
    }

    suspend fun refreshLogs() {
        runCatchingApi { AltinApi.logs() }?.let { logs = it }
    }

    // ---- helpers ----

    fun say(@StringRes text: Int) {
        messageChannel.trySend(app.getString(text))
    }

    private fun action(@StringRes done: Int? = null, block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
                done?.let(::say)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messageChannel.trySend(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private suspend fun <T> runCatchingApi(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
