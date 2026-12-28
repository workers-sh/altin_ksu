package dev.local.altinvpn.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.local.altinvpn.AltinConfig
import dev.local.altinvpn.AltinViewModel
import dev.local.altinvpn.DIRECT
import dev.local.altinvpn.R
import dev.local.altinvpn.Status
import dev.local.altinvpn.Tab
import dev.local.altinvpn.profileTitle
import dev.local.altinvpn.reasonLabel
import kotlinx.coroutines.delay

@Composable
fun StatusScreen(vm: AltinViewModel, status: Status) {
    // Type and latency of the active profile come from the profile list.
    LaunchedEffect(status.running, status.activeNode) { if (status.running) vm.refreshProfiles() }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(ScreenPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (vm.offline) ErrorCard(stringResource(R.string.daemon_offline))
        if (status.lastError.isNotEmpty()) ErrorCard(status.lastError)
        if (status.running && !(status.ipRuleOk && status.tproxyOk)) ErrorCard(stringResource(R.string.intercept_broken))
        ProfileCard(vm, status)
        Hero(vm, status)
        Stats(vm)
        QuickActions(vm, status)
        NetworkCard(vm, status)
    }
}

@Composable
private fun ProfileCard(vm: AltinViewModel, status: Status) {
    val scheme = MaterialTheme.colorScheme
    val node = status.activeNode
    val known = node.isNotEmpty() && node != DIRECT
    val missing = node == DIRECT || (node.isEmpty() && !status.running)
    val chosen = known && status.running
    val title = when {
        known -> profileTitle(node)
        status.config.isCustom -> stringResource(R.string.custom_config)
        missing -> stringResource(R.string.no_profile)
        else -> "…"
    }
    val hint = when {
        missing && status.running -> stringResource(R.string.traffic_direct)
        missing -> stringResource(R.string.tap_to_choose)
        else -> listOfNotNull(
            vm.proxies[node]?.type?.takeIf { it.isNotEmpty() },
            vm.delays[node]?.takeIf { it > 0 }?.let { "$it ms" },
        ).joinToString(" · ").ifEmpty { stringResource(R.string.tap_to_switch) }
    }
    Card(
        onClick = { vm.tab = Tab.Subscriptions },
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(
            containerColor = if (chosen) scheme.primaryContainer else scheme.surfaceContainer,
            contentColor = if (chosen) scheme.onPrimaryContainer else scheme.onSurface,
        ),
    ) {
        Row(
            Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FlagBadge(node.takeIf { known }, 52.dp)
            Column(Modifier.weight(1f)) {
                Text(stringResource(if (status.running) R.string.active_profile else R.string.selected_profile), style = MaterialTheme.typography.labelMedium)
                Text(
                    title,
                    color = if (missing && status.running) LocalSignals.current.warn else LocalContentColor.current,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(hint, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(painterResource(R.drawable.ic_chevron), contentDescription = null)
        }
    }
}

/** Every line keeps its place whether the VPN is on or off, so the card never changes size. */
@Composable
private fun Hero(vm: AltinViewModel, status: Status) {
    val signals = LocalSignals.current
    val on = status.running
    var uptime by remember { mutableLongStateOf(status.uptimeSec) }
    LaunchedEffect(on) {
        while (on) {
            uptime = vm.uptimeNow()
            delay(1_000)
        }
    }

    SectionCard(Modifier.testTag("hero")) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            PowerButton(on, vm.busy, vm::toggle)
            Text(
                stringResource(if (on) R.string.vpn_on else R.string.vpn_off),
                Modifier.padding(top = 12.dp),
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(
                if (on) formatUptime(uptime) else stringResource(R.string.traffic_direct),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                // Equal-width digits keep the ticking clock from shaking.
                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
            )
            Row(
                Modifier.heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (status.mode == "auto") {
                    Tag(
                        reasonLabel(status.reason)?.let { stringResource(it) } ?: status.reason,
                        if (on) signals.ok else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Tag(
                        stringResource(if (status.mode == "force_on") R.string.forced_on else R.string.forced_off),
                        signals.warn,
                    )
                    PlainButton(onClick = vm::resetAuto) { Text(stringResource(R.string.reset_auto)) }
                }
            }
        }
    }
}

@Composable
private fun PowerButton(on: Boolean, busy: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    // Circle when off, squircle when on: the state reads from the shape as well as the color.
    val corner by animateDpAsState(
        if (on) 34.dp else 56.dp,
        MaterialTheme.motionScheme.slowSpatialSpec(),
        label = "corner",
    )
    val container by animateColorAsState(if (on) scheme.primary else scheme.surfaceContainerHighest, label = "container")
    val content by animateColorAsState(if (on) scheme.onPrimary else scheme.onSurfaceVariant, label = "content")
    val description = stringResource(if (on) R.string.turn_off else R.string.turn_on)
    Surface(
        onClick = {
            haptics.performHapticFeedback(if (on) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn)
            onClick()
        },
        enabled = !busy,
        shape = RoundedCornerShape(corner.coerceAtLeast(0.dp)),
        color = container,
        contentColor = content,
        modifier = Modifier.size(112.dp).semantics { contentDescription = description },
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (busy) LoadingIndicator(Modifier.size(52.dp), color = content)
            else Icon(painterResource(R.drawable.ic_power), contentDescription = null, Modifier.size(48.dp))
        }
    }
}

@Composable
private fun Stats(vm: AltinViewModel) {
    val active = vm.connections.connections
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Stat(
            stringResource(R.string.speed),
            "↓ ${formatBytes(vm.traffic.down)}/s",
            "↑ ${formatBytes(vm.traffic.up)}/s",
            Modifier.weight(1f),
        ) { vm.tab = Tab.Monitor }
        Stat(
            stringResource(R.string.connections),
            active.size.toString(),
            "VPN ${active.count { it.route == "vpn" }} · DIRECT ${active.count { it.route == "direct" }}",
            Modifier.weight(1f),
        ) { vm.tab = Tab.Monitor }
    }
}

@Composable
private fun Stat(label: String, value: String, hint: String, modifier: Modifier, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = modifier,
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Hint(label, maxLines = 1)
            Text(value, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Hint(hint, maxLines = 1)
        }
    }
}

@Composable
private fun QuickActions(vm: AltinViewModel, status: Status) {
    val subs = status.config.subscriptions.filter { it.enabled }.map { it.id }
    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        QuickAction(R.drawable.ic_refresh, R.string.refresh_subs, subs.isNotEmpty()) {
            vm.refreshSubscriptions(subs)
        }
        QuickAction(R.drawable.ic_flush, R.string.flush_connections, status.running, vm::flush)
        QuickAction(R.drawable.ic_chip, R.string.restart_core, status.running, vm::restartCore)
    }
}

@Composable
private fun RowScope.QuickAction(icon: Int, label: Int, enabled: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.extraLarge,
        color = scheme.surfaceContainer,
        modifier = Modifier.weight(1f).fillMaxHeight(),
    ) {
        Column(
            Modifier.alpha(if (enabled) 1f else 0.4f).padding(horizontal = 8.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier.size(44.dp).background(scheme.secondaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) { Icon(painterResource(icon), contentDescription = null, tint = scheme.onSecondaryContainer) }
            Text(
                stringResource(label),
                style = MaterialTheme.typography.labelMedium,
                textAlign = TextAlign.Center,
                maxLines = 2,
            )
        }
    }
}

@Composable
private fun NetworkCard(vm: AltinViewModel, status: Status) {
    val net = status.network
    val cfg = status.config
    val signals = LocalSignals.current
    SectionCard(
        title = stringResource(R.string.current_network),
        trailing = {
            Tag(
                stringResource(
                    when (net.kind) {
                        "wifi" -> R.string.net_wifi
                        "cellular" -> R.string.net_cellular
                        else -> R.string.net_none
                    },
                ),
                signals.direct,
            )
        },
    ) {
        if (net.kind != "wifi") {
            Text(net.ip.ifEmpty { "—" }, style = MaterialTheme.typography.bodyLarge)
            return@SectionCard
        }
        Column {
            Text(net.ssid.ifEmpty { "Wi-Fi" }, style = MaterialTheme.typography.titleLarge)
            Hint(listOf(net.bssid, net.ip).filter { it.isNotEmpty() }.joinToString(" · "))
        }
        if (net.bssid.isNotEmpty()) {
            val bypassed = cfg.macFilterEnabled && cfg.bypassMacs.any { it.equals(net.bssid, true) }
            SwitchRow(stringResource(R.string.bypass_router), stringResource(R.string.bypass_router_desc), bypassed) { on ->
                vm.edit { it.withRouterBypass(net.bssid, on) }
            }
        }
        if (net.ssid.isNotEmpty()) {
            val bypassed = cfg.ssidFilterEnabled && cfg.bypassSsids.any { it.equals(net.ssid, true) }
            SwitchRow(stringResource(R.string.bypass_ssid), stringResource(R.string.bypass_ssid_desc), bypassed) { on ->
                vm.edit { it.withSsidBypass(net.ssid, on) }
            }
        }
    }
}

fun AltinConfig.withRouterBypass(mac: String, on: Boolean): AltinConfig {
    val others = bypassMacs.filterNot { it.equals(mac, ignoreCase = true) }
    return if (on) copy(bypassMacs = others + mac.uppercase(), macFilterEnabled = true) else copy(bypassMacs = others)
}

fun AltinConfig.withSsidBypass(ssid: String, on: Boolean): AltinConfig {
    val others = bypassSsids.filterNot { it.equals(ssid, ignoreCase = true) }
    return if (on) copy(bypassSsids = others + ssid, ssidFilterEnabled = true) else copy(bypassSsids = others)
}
