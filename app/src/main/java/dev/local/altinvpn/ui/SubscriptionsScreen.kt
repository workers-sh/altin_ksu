package dev.local.altinvpn.ui

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.local.altinvpn.AltinViewModel
import dev.local.altinvpn.DIRECT
import dev.local.altinvpn.MAIN_GROUP
import dev.local.altinvpn.R
import dev.local.altinvpn.Status
import dev.local.altinvpn.Subscription
import dev.local.altinvpn.countryFlag
import dev.local.altinvpn.profileTitle
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay

@Composable
fun SubscriptionsActions(vm: AltinViewModel) {
    if (vm.proxies.isNotEmpty()) {
        val pinging = vm.group in vm.pinging
        SoftButton(
            onClick = { vm.pingGroup(vm.group) },
            enabled = !pinging,
            contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
        ) {
            Icon(painterResource(R.drawable.ic_ping), contentDescription = null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (pinging) "…" else stringResource(R.string.ping))
        }
    }
    IconButton(onClick = { vm.editingSubscription = NewSubscription }) {
        Icon(painterResource(R.drawable.ic_add), stringResource(R.string.add_subscription))
    }
}

private val NewSubscription = Subscription(id = "", name = "", url = "")

@Composable
fun SubscriptionsScreen(vm: AltinViewModel, status: Status) {
    val cfg = status.config
    val subs = cfg.subscriptions
    var query by rememberSaveable { mutableStateOf("") }
    var deleting by remember { mutableStateOf<Subscription?>(null) }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, subs, status.running) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                vm.refreshProfiles()
                // A new subscription downloads in the background. Otherwise this only keeps the core awake with the VPN off.
                val waiting = vm.profilesError == null && subs.any { it.enabled && vm.providers[it.id]?.proxies.isNullOrEmpty() }
                delay(if (waiting) 2_000 else 20_000)
            }
        }
    }

    val groups = if (cfg.isCustom) vm.proxies.values.filter { it.all.isNotEmpty() && it.name != "GLOBAL" }.sortedBy { it.name } else emptyList()
    val group = groups.firstOrNull { it.name == vm.group } ?: groups.firstOrNull()
    LaunchedEffect(cfg.isCustom, group?.name) { vm.group = group?.name ?: MAIN_GROUP }
    val total = if (cfg.isCustom) group?.all.orEmpty().size else subs.sumOf { vm.providers[it.id]?.proxies.orEmpty().size }
    fun List<String>.matching() = filter { it.contains(query.trim(), ignoreCase = true) }

    LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = ScreenPadding, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        vm.profilesError?.let { error -> item { ErrorCard(error, Modifier.padding(bottom = 10.dp)) } }
        if (total > 8) {
            item {
                OutlinedTextField(
                    query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    placeholder = { Text(stringResource(R.string.search_profile)) },
                    singleLine = true,
                    shape = MaterialTheme.shapes.large,
                )
            }
        }
        if (cfg.isCustom) {
            item { CustomConfigNotice() }
            if (group != null) {
                item {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(groups) { g -> FilterChip(g.name == group.name, onClick = { vm.group = g.name }, label = { Text(g.name) }) }
                    }
                }
                val names = group.all.matching()
                itemsIndexed(names) { i, name ->
                    ProfileRow(vm, group.name, name, group.now == name, segmentShape(first = i == 0, last = i == names.lastIndex))
                }
            }
        }
        if (subs.isEmpty()) {
            item {
                SectionCard(title = stringResource(R.string.no_subscriptions)) {
                    Hint(stringResource(R.string.no_subscriptions_desc))
                    PrimaryButton(onClick = { vm.editingSubscription = NewSubscription }) { Text(stringResource(R.string.add_subscription)) }
                }
            }
        }
        val active = vm.proxies[MAIN_GROUP]?.now
        subs.forEachIndexed { index, sub ->
            val names = if (cfg.isCustom || !sub.enabled) emptyList() else vm.providers[sub.id]?.proxies.orEmpty().map { it.name }.matching()
            item {
                SubscriptionHeader(
                    vm, status, sub, segmentShape(first = true, last = names.isEmpty()),
                    Modifier.padding(top = if (index == 0) 0.dp else 14.dp),
                ) { deleting = sub }
            }
            itemsIndexed(names) { i, name ->
                ProfileRow(vm, MAIN_GROUP, name, active == name, segmentShape(first = false, last = i == names.lastIndex))
            }
        }
    }

    vm.editingSubscription?.let { sub ->
        SubscriptionDialog(sub, onDismiss = { vm.editingSubscription = null }) { saved ->
            vm.editingSubscription = null
            vm.edit(R.string.msg_saved) { current ->
                current.copy(
                    subscriptions = if (saved.id.isEmpty()) {
                        current.subscriptions + saved.copy(id = "sub_" + System.currentTimeMillis().toString(36))
                    } else {
                        current.subscriptions.map { if (it.id == saved.id) saved.copy(enabled = it.enabled) else it }
                    },
                )
            }
        }
    }
    deleting?.let { sub ->
        ConfirmDialog(
            stringResource(R.string.delete_subscription, sub.name),
            stringResource(R.string.delete),
            onDismiss = { deleting = null },
        ) { vm.edit { it.copy(subscriptions = it.subscriptions.filterNot { s -> s.id == sub.id }) } }
    }
}

/** A subscription and its profiles read as one block: only the outer corners are large. */
private fun segmentShape(first: Boolean, last: Boolean): Shape {
    val top = if (first) 28.dp else 6.dp
    val bottom = if (last) 28.dp else 6.dp
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}

@Composable
private fun SubscriptionHeader(
    vm: AltinViewModel,
    status: Status,
    sub: Subscription,
    shape: Shape,
    modifier: Modifier,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val provider = vm.providers[sub.id]
    val meta = vm.subsMeta[sub.id]
    val count = provider?.proxies?.size?.takeIf { it > 0 } ?: meta?.proxyCount ?: 0
    var menu by remember { mutableStateOf(false) }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    sub.name,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (sub.enabled) {
                    IconButton(onClick = { vm.refreshSubscriptions(listOf(sub.id)) }) {
                        Icon(painterResource(R.drawable.ic_refresh), stringResource(R.string.refresh))
                    }
                } else {
                    PlainButton(onClick = { vm.setSubscriptionEnabled(sub.id, true) }) { Text(stringResource(R.string.enable)) }
                }
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(painterResource(R.drawable.ic_more), stringResource(R.string.more))
                    }
                    DropdownMenu(menu, onDismissRequest = { menu = false }) {
                        @Composable
                        fun Item(label: Int, color: Color = Color.Unspecified, action: () -> Unit) = DropdownMenuItem(
                            text = { Text(stringResource(label), color = color) },
                            onClick = {
                                menu = false
                                action()
                            },
                        )
                        Item(R.string.edit) { vm.editingSubscription = sub }
                        Item(R.string.copy_url) {
                            context.copy(sub.url)
                            vm.say(R.string.msg_copied)
                        }
                        if (sub.enabled) Item(R.string.disable) { vm.setSubscriptionEnabled(sub.id, false) }
                        Item(R.string.delete, MaterialTheme.colorScheme.error, onDelete)
                    }
                }
            }
            Column(Modifier.padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!sub.enabled) {
                    Hint(stringResource(R.string.disabled))
                    return@Column
                }
                val updated = meta?.updatedAt?.takeIf { it > 0 }
                    ?.let { DateUtils.getRelativeTimeSpanString(it * 1_000).toString() }
                    ?: stringResource(R.string.never)
                val loading = vm.profilesError == null && !status.config.isCustom && provider?.proxies.isNullOrEmpty()
                Hint(if (loading) stringResource(R.string.profiles_loading) else stringResource(R.string.sub_summary, count, updated))
                provider?.subscriptionInfo?.takeIf { it.total > 0 }?.let { info ->
                    val used = info.upload + info.download
                    LinearProgressIndicator(
                        progress = { (used.toFloat() / info.total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val expires = if (info.expire > 0) {
                        DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(info.expire * 1_000))
                    } else {
                        stringResource(R.string.unlimited)
                    }
                    Hint("${formatBytes(used)} / ${formatBytes(info.total)} · ${stringResource(R.string.expires)}: $expires")
                }
            }
        }
    }
}

/** The flag of a profile's country, or a globe when the name does not tell. */
@Composable
fun FlagBadge(profile: String?, size: Dp) {
    val flag = remember(profile) { profile?.let(::countryFlag) }
    Box(
        Modifier.size(size).background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (flag != null) {
            Text(flag, fontSize = (size.value * 0.5f).sp)
        } else {
            Icon(
                painterResource(R.drawable.ic_globe),
                contentDescription = null,
                Modifier.size(size * 0.5f),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ProfileRow(vm: AltinViewModel, group: String, name: String, selected: Boolean, shape: Shape) {
    val scheme = MaterialTheme.colorScheme
    val proxy = vm.proxies[name]
    Card(
        onClick = { if (!selected) vm.selectNode(group, name) },
        modifier = Modifier.fillMaxWidth().semantics { this.selected = selected },
        shape = shape,
        colors = CardDefaults.cardColors(
            containerColor = if (selected) scheme.primaryContainer else scheme.surfaceContainer,
            contentColor = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
        ),
    ) {
        Row(
            Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FlagBadge(name, 36.dp)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(profileTitle(name), style = MaterialTheme.typography.bodyLarge)
                Text(
                    listOfNotNull(proxy?.type, proxy?.now?.takeIf { it.isNotEmpty() }).joinToString(" → "),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (name != DIRECT && name != "REJECT") Delay(vm, group, name, selected)
            if (selected && group == MAIN_GROUP && name != DIRECT) {
                IconButton(onClick = vm::clearProfile) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear_profile))
                }
            }
        }
    }
}

/** Latency; a tap measures this profile again. */
@Composable
private fun Delay(vm: AltinViewModel, group: String, name: String, selected: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val signals = LocalSignals.current
    val delay = vm.delays[name]
    PlainButton(onClick = { vm.pingNode(name) }) {
        Text(
            when {
                name in vm.pinging || group in vm.pinging -> "…"
                delay == null -> "—"
                delay == 0 -> stringResource(R.string.timeout)
                else -> "$delay ms"
            },
            color = when {
                // Signal colors are tuned for the plain surface, not for the tinted selected card.
                selected -> scheme.onPrimaryContainer
                delay == null -> scheme.onSurfaceVariant
                delay == 0 || delay >= 380 -> scheme.error
                delay >= 180 -> signals.warn
                else -> signals.ok
            },
        )
    }
}

@Composable
private fun SubscriptionDialog(initial: Subscription, onDismiss: () -> Unit, onSave: (Subscription) -> Unit) {
    var draft by remember { mutableStateOf(initial) }
    val url = draft.url.trim()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (initial.id.isEmpty()) R.string.add_subscription else R.string.edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(draft.name, { draft = draft.copy(name = it) }, label = { Text(stringResource(R.string.name)) }, singleLine = true)
                OutlinedTextField(draft.url, { draft = draft.copy(url = it) }, label = { Text("URL") }, singleLine = true)
                Hint(stringResource(R.string.update_interval))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1L, 6L, 12L, 24L).forEach { hours ->
                        FilterChip(
                            draft.interval == hours * 3_600,
                            onClick = { draft = draft.copy(interval = hours * 3_600) },
                            label = { Text(stringResource(R.string.hours, hours)) },
                        )
                    }
                }
                OutlinedTextField(draft.userAgent, { draft = draft.copy(userAgent = it) }, label = { Text("User-Agent") }, singleLine = true)
            }
        },
        confirmButton = {
            PlainButton(
                onClick = { onSave(draft.copy(name = draft.name.trim(), url = url)) },
                enabled = draft.name.isNotBlank() && (url.startsWith("http://") || url.startsWith("https://")),
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { PlainButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
