package dev.local.altinvpn.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.local.altinvpn.AltinConfig
import dev.local.altinvpn.AltinViewModel
import dev.local.altinvpn.AppEntry
import dev.local.altinvpn.CustomRule
import dev.local.altinvpn.MAIN_GROUP
import dev.local.altinvpn.R
import dev.local.altinvpn.Status
import dev.local.altinvpn.Tab

private val MacPattern = Regex("([0-9A-F]{2}:){5}[0-9A-F]{2}")

@Composable
fun RoutesScreen(vm: AltinViewModel, status: Status) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize().imePadding()) {
        PrimaryTabRow(page) {
            listOf(R.string.networks, R.string.apps, R.string.sites).forEachIndexed { i, title ->
                Tab(
                    selected = page == i,
                    onClick = { page = i },
                    text = { Text(stringResource(title), maxLines = 1) },
                    unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        when (page) {
            0 -> NetworksPage(vm, status)
            1 -> AppsPage(vm, status.config)
            else -> SitesPage(vm, status.config)
        }
    }
}

@Composable
private fun NetworksPage(vm: AltinViewModel, status: Status) {
    val cfg = status.config
    val net = status.network
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(ScreenPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionCard(title = stringResource(R.string.automation)) {
            SwitchRow(stringResource(R.string.auto_cellular), stringResource(R.string.auto_cellular_desc), cfg.autoCellular) { on ->
                vm.edit { it.copy(autoCellular = on) }
            }
            SwitchRow(stringResource(R.string.auto_wifi), stringResource(R.string.auto_wifi_desc), cfg.autoWifi) { on ->
                vm.edit { it.copy(autoWifi = on) }
            }
        }
        SectionCard {
            SwitchRow(stringResource(R.string.share_hotspot), stringResource(R.string.share_hotspot_desc), cfg.shareHotspot) { on ->
                vm.edit { it.copy(shareHotspot = on) }
            }
        }
        SectionCard(title = stringResource(R.string.networks_without_vpn)) {
            BypassRow(R.string.mac_filter, cfg.bypassMacs.size, cfg.macFilterEnabled, onOpen = { sheet = "mac" }) { on ->
                vm.edit { it.copy(macFilterEnabled = on) }
            }
            BypassRow(R.string.ssid_filter, cfg.bypassSsids.size, cfg.ssidFilterEnabled, onOpen = { sheet = "ssid" }) { on ->
                vm.edit { it.copy(ssidFilterEnabled = on) }
            }
        }
    }

    when (sheet) {
        "mac" -> BypassSheet(
            title = R.string.mac_filter,
            description = R.string.mac_filter_desc,
            values = cfg.bypassMacs,
            current = net.bssid,
            placeholder = "AA:BB:CC:DD:EE:FF",
            isValid = { MacPattern.matches(it.uppercase()) },
            onDismiss = { sheet = null },
        ) { mac, on -> vm.edit { it.withRouterBypass(mac, on) } }
        "ssid" -> BypassSheet(
            title = R.string.ssid_filter,
            description = R.string.ssid_filter_desc,
            values = cfg.bypassSsids,
            current = net.ssid,
            placeholder = "MyHomeWiFi",
            isValid = { true },
            onDismiss = { sheet = null },
        ) { ssid, on -> vm.edit { it.withSsidBypass(ssid, on) } }
    }
}

/** Tapping the text opens the list, the switch turns the whole filter on or off. */
@Composable
private fun BypassRow(title: Int, count: Int, checked: Boolean, onOpen: () -> Unit, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f).clickable(onClick = onOpen).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(title), style = MaterialTheme.typography.bodyLarge)
                Hint(if (count == 0) stringResource(R.string.list_empty) else stringResource(R.string.list_count, count))
            }
            Icon(
                painterResource(R.drawable.ic_chevron),
                contentDescription = null,
                Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        VerticalDivider(Modifier.padding(vertical = 10.dp))
        Switch(checked, onCheckedChange = onChange)
    }
}

@Composable
private fun BypassSheet(
    title: Int,
    description: Int,
    values: List<String>,
    current: String,
    placeholder: String,
    isValid: (String) -> Boolean,
    onDismiss: () -> Unit,
    onChange: (String, Boolean) -> Unit,
) {
    var input by rememberSaveable { mutableStateOf("") }
    var invalid by rememberSaveable { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding()
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(title), style = MaterialTheme.typography.titleLarge)
            Hint(stringResource(description))
            if (current.isNotEmpty() && values.none { it.equals(current, ignoreCase = true) }) {
                SoftButton(onClick = { onChange(current, true) }, Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.add_current, current), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Column {
                values.forEach { value ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(value, style = MaterialTheme.typography.bodyLarge)
                            if (value.equals(current, ignoreCase = true)) Hint(stringResource(R.string.connected_now))
                        }
                        IconButton(onClick = { onChange(value, false) }) {
                            Icon(painterResource(R.drawable.ic_close), stringResource(R.string.delete_item, value))
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    input,
                    onValueChange = {
                        input = it
                        invalid = false
                    },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text(placeholder) },
                    supportingText = if (invalid) ({ Text(stringResource(R.string.msg_bad_mac)) }) else null,
                    isError = invalid,
                    singleLine = true,
                    shape = MaterialTheme.shapes.large,
                )
                PrimaryButton(
                    onClick = {
                        val value = input.trim()
                        if (isValid(value)) {
                            onChange(value, true)
                            input = ""
                        } else {
                            invalid = true
                        }
                    },
                    enabled = input.isNotBlank(),
                ) { Text(stringResource(R.string.add)) }
            }
        }
    }
}

@Composable
private fun AppsPage(vm: AltinViewModel, cfg: AltinConfig) {
    LaunchedEffect(Unit) { if (vm.apps.isEmpty()) vm.loadApps() }
    var query by rememberSaveable { mutableStateOf("") }
    var onlyExcluded by rememberSaveable { mutableStateOf(false) }
    val excluded = cfg.excludedApps.toSet()
    val apps = vm.apps
        .filter { !onlyExcluded || it.pkg in excluded }
        .filter { it.label.contains(query.trim(), true) || it.pkg.contains(query.trim(), true) }
        .sortedBy { it.pkg !in excluded }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = ScreenPadding,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            SectionCard(title = stringResource(R.string.excluded_apps), trailing = { Tag(excluded.size.toString()) }) {
                OutlinedTextField(
                    query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(stringResource(R.string.search_app)) },
                    singleLine = true,
                    shape = MaterialTheme.shapes.large,
                )
                FilterChip(
                    onlyExcluded,
                    onClick = { onlyExcluded = !onlyExcluded },
                    label = { Text(stringResource(R.string.only_excluded)) },
                )
            }
        }
        items(apps, key = { it.pkg }) { app ->
            AppRow(app, app.pkg in excluded) { on ->
                vm.edit { it.copy(excludedApps = if (on) it.excludedApps + app.pkg else it.excludedApps - app.pkg) }
            }
        }
    }
}

@Composable
private fun SitesPage(vm: AltinViewModel, cfg: AltinConfig) {
    LaunchedEffect(Unit) { vm.loadYaml() }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(ScreenPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (cfg.isCustom) CustomConfigNotice()
        SectionCard {
            SwitchRow(stringResource(R.string.ru_bypass), stringResource(R.string.ru_bypass_desc), cfg.ruBypass, vm::setRuBypass)
            vm.yaml?.ruDomains?.takeIf { it.isNotEmpty() }?.let { domains -> Hint(domains.joinToString("  ") { ".$it" }) }
        }
        CustomRulesCard(vm, cfg.customRules)
    }
}

private const val RULES_SHOWN = 4

private val RuleKinds = listOf(
    "DOMAIN-SUFFIX" to R.string.kind_suffix,
    "DOMAIN" to R.string.kind_domain,
    "DOMAIN-KEYWORD" to R.string.kind_keyword,
    "IP-CIDR" to R.string.kind_cidr,
)

private val RuleTargets = listOf(
    "DIRECT" to R.string.target_direct,
    MAIN_GROUP to R.string.target_vpn,
    "REJECT" to R.string.target_reject,
)

@Composable
private fun CustomRulesCard(vm: AltinViewModel, rules: List<CustomRule>) {
    val signals = LocalSignals.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var editing by remember { mutableStateOf<CustomRule?>(null) }
    // One rule over the limit is shown as is: a button would take the same space.
    val foldable = rules.size > RULES_SHOWN + 1

    SectionCard(
        Modifier.animateContentSize(),
        title = stringResource(R.string.custom_rules),
        trailing = {
            SoftButton(onClick = { adding = true }) { Text(stringResource(R.string.add)) }
        },
    ) {
        Hint(stringResource(R.string.custom_rules_desc))
        (if (foldable && !expanded) rules.take(RULES_SHOWN) else rules).forEach { rule ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).clickable { editing = rule }.padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(rule.value, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Hint(RuleKinds.firstOrNull { it.first == rule.kind }?.let { stringResource(it.second) } ?: rule.kind)
                    }
                    Tag(
                        RuleTargets.firstOrNull { it.first == rule.target }?.let { stringResource(it.second) } ?: rule.target,
                        when (rule.target) {
                            "DIRECT" -> signals.direct
                            "REJECT" -> MaterialTheme.colorScheme.error
                            else -> signals.ok
                        },
                    )
                }
                Switch(rule.enabled, onCheckedChange = { on ->
                    vm.editRules { list -> list.map { if (it == rule) it.copy(enabled = on) else it } }
                })
            }
        }
        if (foldable) {
            PlainButton(onClick = { expanded = !expanded }, Modifier.fillMaxWidth()) {
                Text(if (expanded) stringResource(R.string.collapse) else stringResource(R.string.show_all, rules.size))
            }
        }
    }

    if (adding) {
        RuleSheet(CustomRule("DOMAIN-SUFFIX", "", "DIRECT"), onDismiss = { adding = false }) { rule -> vm.editRules { it + rule } }
    }
    editing?.let { old ->
        RuleSheet(old, onDismiss = { editing = null }, onDelete = { vm.editRules { it - old } }) { rule ->
            vm.editRules { list -> list.map { if (it == old) rule else it } }
        }
    }
}

@Composable
private fun RuleSheet(
    initial: CustomRule,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)? = null,
    onSave: (CustomRule) -> Unit,
) {
    var draft by remember { mutableStateOf(initial) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding()
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(if (onDelete == null) R.string.new_rule else R.string.edit_rule),
                style = MaterialTheme.typography.titleLarge,
            )
            OutlinedTextField(
                draft.value,
                onValueChange = { draft = draft.copy(value = it) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.rule_value)) },
                placeholder = { Text(if (draft.kind == "IP-CIDR") "1.2.3.0/24" else "example.com") },
                singleLine = true,
            )
            Dropdown(
                stringResource(R.string.rule_kind),
                RuleKinds.map { (id, label) -> Option(id, stringResource(label), hint = id) },
                draft.kind,
            ) { draft = draft.copy(kind = it) }
            Dropdown(
                stringResource(R.string.rule_target),
                RuleTargets.map { (id, label) -> Option(id, stringResource(label)) },
                draft.target,
            ) { draft = draft.copy(target = it) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onDelete != null) {
                    PlainButton(onClick = {
                        onDismiss()
                        onDelete()
                    }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
                }
                PrimaryButton(
                    onClick = {
                        onDismiss()
                        onSave(draft.copy(value = draft.value.trim()))
                    },
                    modifier = Modifier.weight(1f),
                    enabled = draft.value.isNotBlank(),
                ) { Text(stringResource(R.string.save)) }
            }
        }
    }
}

@Composable
private fun AppRow(app: AppEntry, excluded: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(excluded, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(app.pkg, 40.dp)
        Column(Modifier.weight(1f)) {
            Text(app.label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Hint("${app.pkg} · ${app.uid}", maxLines = 1)
        }
        Switch(excluded, onCheckedChange = null)
    }
}
