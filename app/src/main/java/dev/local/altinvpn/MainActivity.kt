package dev.local.altinvpn

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.local.altinvpn.ui.AltinApp
import dev.local.altinvpn.ui.AltinTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm: AltinViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { AltinTheme { AltinApp(vm) } }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { vm.observe() }
        }
    }

    override fun onResume() {
        super.onResume()
        StateNotifier.refreshTile(applicationContext)
    }
}
