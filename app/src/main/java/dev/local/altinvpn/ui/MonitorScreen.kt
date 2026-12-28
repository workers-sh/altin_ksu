package dev.local.altinvpn.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.local.altinvpn.AltinViewModel
import dev.local.altinvpn.ConnEntry
import dev.local.altinvpn.Connection
import dev.local.altinvpn.MAIN_GROUP
import dev.local.altinvpn.R
import dev.local.altinvpn.Status
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

@Composable
fun MonitorScreen(vm: AltinViewModel, status: Status) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        PrimaryTabRow(page) {
            listOf(stringResource(R.string.traffic), stringResource(R.string.daemon), "mihomo").forEachIndexed { i, title ->
                Tab(
                    selected = page == i,
                    onClick = { page = i },
                    text = { Text(title) },
                    unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (page == 0) TrafficPage(vm, status) else LogPage(vm, daemon = page == 1)
    }
}

@Composable
private fun TrafficPage(vm: AltinViewModel, status: Status) {
    var route by rememberSaveable { mutableStateOf("all") }
    var history by rememberSaveable { mutableStateOf(true) }
    var query by rememberSaveable { mutableStateOf("") }
    val needle = query.trim()
    val shown = vm.connHistory.filter { (conn, closedAt) ->
        (history || closedAt == null) &&
            (route == "all" || conn.route == route) &&
            (needle.isEmpty() || conn.matches(needle, vm.labels[conn.pkg]))
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = ScreenPadding,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Hint(
                "${stringResource(R.string.connections)}: ${vm.connections.connections.size}" +
                    " · ↓ ${formatBytes(vm.connections.downloadTotal)} · ↑ ${formatBytes(vm.connections.uploadTotal)}",
            )
        }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("all", "vpn", "direct", "reject").forEach { value ->
                    FilterChip(
                        route == value,
                        onClick = { route = value },
                        label = { Text(if (value == "all") stringResource(R.string.all) else value.uppercase()) },
                    )
                }
                FilterChip(history, onClick = { history = !history }, label = { Text(stringResource(R.string.history)) })
                FilterChip(
                    vm.monitorPaused,
                    onClick = { vm.monitorPaused = !vm.monitorPaused },
                    label = { Text(stringResource(R.string.pause)) },
                )
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    query,
                    onValueChange = { query = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text(stringResource(R.string.search_conn)) },
                    singleLine = true,
                    shape = MaterialTheme.shapes.large,
                )
                SoftButton(onClick = vm::flush) { Text(stringResource(R.string.flush)) }
            }
        }
        if (shown.isEmpty()) {
            item { Hint(stringResource(if (status.running) R.string.no_connections else R.string.vpn_off)) }
        }
        items(shown, key = { it.conn.id }) { ConnectionCard(vm, status, it) }
    }
}

private fun Connection.matches(needle: String, label: String?) = listOfNotNull(
    metadata.host, metadata.destinationIP, metadata.destinationPort, metadata.network, rule, rulePayload, pkg, device, label,
    chains.joinToString(" "),
).any { it.contains(needle, ignoreCase = true) }

@Composable
private fun ConnectionCard(vm: AltinViewModel, status: Status, entry: ConnEntry) {
    val conn = entry.conn
    val meta = conn.metadata
    val closed = entry.closedAt != null
    val signals = LocalSignals.current
    val isPackage = '.' in conn.pkg && '/' !in conn.pkg

    SectionCard(Modifier.alpha(if (closed) 0.6f else 1f)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (isPackage) AppIcon(conn.pkg, 32.dp)
            Column(Modifier.weight(1f)) {
                Text(
                    if (conn.device.isNotEmpty()) stringResource(R.string.hotspot_device, conn.device)
                    else vm.labels[conn.pkg] ?: conn.pkg.ifEmpty { conn.uid?.let { "UID $it" } ?: stringResource(R.string.system) },
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Hint(listOf(meta.network, meta.type).filter { it.isNotEmpty() }.joinToString(" · ").uppercase(), maxLines = 1)
            }
            Tag(
                conn.route.uppercase(),
                when (conn.route) {
                    "direct" -> signals.direct
                    "reject" -> MaterialTheme.colorScheme.error
                    else -> signals.ok
                },
            )
        }
        Column {
            Text("${meta.host.ifEmpty { meta.destinationIP }}:${meta.destinationPort}", style = MaterialTheme.typography.bodyMedium)
            Hint(
                listOfNotNull(
                    conn.rule + if (conn.rulePayload.isEmpty()) "" else " (${conn.rulePayload})",
                    conn.chains.firstOrNull(),
                    "↓ ${formatBytes(conn.download)} ↑ ${formatBytes(conn.upload)}",
                    if (closed) stringResource(R.string.closed) else null,
                ).joinToString(" · "),
            )
        }
        FlowRow {
            if (meta.host.any(Char::isLetter)) {
                if (conn.route == "direct") {
                    PlainButton(onClick = { vm.routeDomain(meta.host, MAIN_GROUP) }) { Text("+ VPN") }
                } else {
                    PlainButton(onClick = { vm.routeDomain(meta.host, "DIRECT") }) { Text("+ DIRECT") }
                }
            }
            if (isPackage && conn.pkg !in status.config.excludedApps) {
                PlainButton(onClick = {
                    vm.edit(R.string.msg_app_excluded) { it.copy(excludedApps = it.excludedApps + conn.pkg) }
                }) { Text(stringResource(R.string.exclude_app)) }
            }
            if (!closed) {
                PlainButton(onClick = { vm.closeConnection(conn.id) }) { Text(stringResource(R.string.close)) }
            }
        }
    }
}

@Composable
private fun LogPage(vm: AltinViewModel, daemon: Boolean) {
    LaunchedEffect(Unit) {
        while (true) {
            vm.refreshLogs()
            delay(2_000)
        }
    }
    val time = SimpleDateFormat("HH:mm:ss", Locale.ROOT)
    val lines = if (daemon) {
        vm.logs.daemon.asReversed().map { it.level to "${time.format(Date(it.ts * 1_000))}  ${it.msg}" }
    } else {
        vm.logs.mihomo.lines().asReversed().filter { it.isNotBlank() }.map { line ->
            val level = if ("level=error" in line) "ERROR" else if ("level=warning" in line) "WARN" else ""
            level to line
        }
    }
    LazyColumn(
        Modifier.fillMaxWidth(),
        contentPadding = ScreenPadding,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(lines) { (level, text) ->
            Text(
                text,
                color = when (level) {
                    "ERROR" -> MaterialTheme.colorScheme.error
                    "WARN" -> LocalSignals.current.warn
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
