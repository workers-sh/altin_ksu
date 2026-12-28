package dev.local.altinvpn.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.local.altinvpn.AltinConfig
import dev.local.altinvpn.AltinViewModel
import dev.local.altinvpn.Backup
import dev.local.altinvpn.DaemonJson
import dev.local.altinvpn.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonObject

@Composable
fun SettingsScreen(vm: AltinViewModel, cfg: AltinConfig) {
    LaunchedEffect(Unit) { vm.loadYaml() }
    Column(
        Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(ScreenPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionCard {
            SwitchRow(stringResource(R.string.disable_ipv6), stringResource(R.string.disable_ipv6_desc), cfg.disableIpv6) { on ->
                vm.edit { it.copy(disableIpv6 = on) }
            }
        }
        BackupCards(vm, cfg)
        YamlCard(vm)
    }
}

@Composable
private fun YamlCard(vm: AltinViewModel) {
    val context = LocalContext.current
    val info = vm.yaml ?: return
    var draft by rememberSaveable { mutableStateOf<String?>(null) }
    var resetting by remember { mutableStateOf(false) }
    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)

    SectionCard(
        title = "config.yaml",
        trailing = {
            val signals = LocalSignals.current
            Tag(if (info.customMode) "CUSTOM" else "AUTO", if (info.customMode) signals.warn else signals.ok)
        },
    ) {
        Hint(stringResource(if (info.customMode) R.string.yaml_custom_desc else R.string.yaml_auto_desc))
        val text = draft
        if (text == null) {
            SelectionContainer(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                Text(info.effectiveYaml, style = mono)
            }
        } else {
            OutlinedTextField(text, { draft = it }, Modifier.fillMaxWidth().heightIn(max = 420.dp), textStyle = mono, shape = MaterialTheme.shapes.large)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (text == null) {
                SoftButton(onClick = { draft = info.effectiveYaml }) { Text(stringResource(R.string.edit)) }
            } else {
                PrimaryButton(onClick = { vm.saveYaml(text) { draft = null } }, enabled = text.isNotBlank()) {
                    Text(stringResource(R.string.yaml_apply))
                }
                PlainButton(onClick = { draft = null }) { Text(stringResource(R.string.cancel)) }
            }
            PlainButton(onClick = {
                context.copy(text ?: info.effectiveYaml)
                vm.say(R.string.msg_copied)
            }) { Text(stringResource(R.string.copy)) }
            if (info.customMode) {
                PlainButton(onClick = { resetting = true }) { Text(stringResource(R.string.yaml_reset)) }
            }
        }
    }
    if (resetting) {
        ConfirmDialog(
            stringResource(R.string.yaml_reset_confirm),
            stringResource(R.string.yaml_reset),
            onDismiss = { resetting = false },
        ) { vm.saveYaml(null) { draft = null } }
    }
}

// ---- backup ----

@Composable
private fun BackupCards(vm: AltinViewModel, cfg: AltinConfig) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var json by rememberSaveable { mutableStateOf("") }
    var confirming by remember { mutableStateOf(false) }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            vm.exportBackup {
                context.writeText(uri, it)
                vm.say(R.string.msg_saved)
            }
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                runCatching { context.readText(uri) }
                    .onSuccess { json = it }
                    .onFailure { vm.say(R.string.msg_read_failed) }
            }
        }
    }

    SectionCard(title = stringResource(R.string.backup_export)) {
        Hint(backupSummary(cfg))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            PrimaryButton(
                onClick = {
                    val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(Date())
                    save.launch("altin-backup-$stamp.json")
                },
                modifier = Modifier.weight(1f),
            ) { Text(stringResource(R.string.export)) }
            SoftIconButton(R.drawable.ic_copy, stringResource(R.string.copy)) {
                vm.exportBackup {
                    context.copy(it)
                    vm.say(R.string.msg_copied)
                }
            }
            SoftIconButton(R.drawable.ic_share, stringResource(R.string.share)) {
                vm.exportBackup { text ->
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                    context.startActivity(Intent.createChooser(send, null))
                }
            }
        }
        Hint(stringResource(R.string.backup_secret_warning))
    }

    SectionCard(title = stringResource(R.string.backup_import)) {
        val parsed = remember(json) { parseBackup(json) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val padding = PaddingValues(horizontal = 8.dp)
            SoftButton(
                onClick = { pick.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                modifier = Modifier.weight(1f),
                contentPadding = padding,
            ) { Text(stringResource(R.string.pick_file), maxLines = 1) }
            PrimaryButton(
                onClick = { confirming = true },
                modifier = Modifier.weight(1f),
                enabled = parsed != null,
                contentPadding = padding,
            ) { Text(stringResource(R.string.backup_apply), maxLines = 1) }
        }
        OutlinedTextField(
            json,
            onValueChange = { json = it },
            modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 260.dp),
            placeholder = { Text(stringResource(R.string.paste_backup)) },
            shape = MaterialTheme.shapes.large,
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        )
        if (json.isNotBlank()) {
            if (parsed != null) Hint(backupSummary(parsed))
            else Text(stringResource(R.string.bad_backup), color = MaterialTheme.colorScheme.error)
        }
    }

    if (confirming) {
        ConfirmDialog(
            stringResource(R.string.backup_confirm),
            stringResource(R.string.backup_apply),
            onDismiss = { confirming = false },
        ) { vm.importBackup(json) { json = "" } }
    }
}

@Composable
private fun backupSummary(cfg: AltinConfig) = stringResource(
    R.string.backup_summary,
    cfg.subscriptions.size,
    cfg.bypassMacs.size,
    cfg.bypassSsids.size,
    cfg.excludedApps.size,
    cfg.customRules.size,
)

/** Accepts a full backup or a bare config, like the daemon does; anything else would silently reset settings. */
private fun parseBackup(json: String): AltinConfig? = runCatching {
    val root = DaemonJson.parseToJsonElement(json).jsonObject
    if ("config" in root) {
        DaemonJson.decodeFromJsonElement(Backup.serializer(), root).config
    } else {
        require("subscriptions" in root)
        DaemonJson.decodeFromJsonElement(AltinConfig.serializer(), root)
    }
}.getOrNull()

private suspend fun Context.writeText(uri: Uri, text: String) = withContext(Dispatchers.IO) {
    checkNotNull(contentResolver.openOutputStream(uri, "wt")).use { it.write(text.toByteArray()) }
}

private suspend fun Context.readText(uri: Uri): String = withContext(Dispatchers.IO) {
    checkNotNull(contentResolver.openInputStream(uri)).use { it.readBytes().decodeToString() }
}
