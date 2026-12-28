package dev.local.altinvpn.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.local.altinvpn.AltinViewModel
import dev.local.altinvpn.R
import dev.local.altinvpn.Status
import dev.local.altinvpn.Tab
import kotlinx.coroutines.flow.collectLatest

private val Tab.label get() = when (this) {
    Tab.Status -> R.string.nav_status
    Tab.Subscriptions -> R.string.subscriptions
    Tab.Routes -> R.string.nav_routes
    Tab.Monitor -> R.string.nav_monitor
    Tab.Settings -> R.string.nav_settings
}

private val Tab.icon get() = when (this) {
    Tab.Status -> R.drawable.ic_status
    Tab.Subscriptions -> R.drawable.ic_subscriptions
    Tab.Routes -> R.drawable.ic_routes
    Tab.Monitor -> R.drawable.ic_monitor
    Tab.Settings -> R.drawable.ic_settings
}

@Composable
fun AltinApp(vm: AltinViewModel) {
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(vm) {
        // collectLatest: the newest message replaces the one on screen instead of queueing.
        vm.messages.collectLatest { snackbar.showSnackbar(it) }
    }
    BackHandler(enabled = vm.tab != Tab.Status) { vm.tab = Tab.Status }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(vm.tab.label)) },
                actions = { if (vm.tab == Tab.Subscriptions && vm.status != null) SubscriptionsActions(vm) },
            )
        },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = vm.tab == tab,
                        onClick = { vm.tab = tab },
                        icon = { Icon(painterResource(tab.icon), contentDescription = null) },
                        label = {
                            // Five labels must fit a 360dp screen without being cut.
                            Text(
                                stringResource(tab.label),
                                autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = 12.sp, stepSize = 0.5.sp),
                                letterSpacing = 0.sp,
                                maxLines = 1,
                            )
                        },
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets)) {
            val status = vm.status
            if (status == null) {
                Connecting(vm.offline)
            } else {
                Crossfade(vm.tab, label = "tab") { tab ->
                    when (tab) {
                        Tab.Status -> StatusScreen(vm, status)
                        Tab.Subscriptions -> SubscriptionsScreen(vm, status)
                        Tab.Routes -> RoutesScreen(vm, status)
                        Tab.Monitor -> MonitorScreen(vm, status)
                        Tab.Settings -> SettingsScreen(vm, status.config)
                    }
                }
            }
        }
    }
}

@Composable
private fun Connecting(offline: Boolean) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        LoadingIndicator()
        if (offline) {
            Text(stringResource(R.string.daemon_offline), style = MaterialTheme.typography.titleLarge)
            Text(
                stringResource(R.string.daemon_offline_hint),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}
