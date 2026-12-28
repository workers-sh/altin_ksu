package dev.local.altinvpn

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.isRoot
import androidx.lifecycle.ViewModelProvider
import java.io.File
import java.time.Duration
import org.junit.Rule
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Runs the real activity against [FakeDaemon]. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "ru-w411dp-h914dp-xhdpi")
abstract class AppTest(private val prepare: FakeDaemon.() -> Unit = {}) {
    protected lateinit var daemon: FakeDaemon
    protected val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() { daemon = FakeDaemon().apply(prepare) }
        override fun after() = daemon.close()
    }).around(compose)

    private val vm get() = ViewModelProvider(compose.activity)[AltinViewModel::class.java]

    protected fun open(tab: Tab) = compose.runOnUiThread { vm.tab = tab }

    protected fun awaitUntil(condition: () -> Boolean) = compose.waitUntil(15_000) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        condition()
    }

    protected fun await(text: String) = awaitUntil {
        compose.onAllNodes(hasText(text, substring = true) or hasContentDescription(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    }

    protected fun sent(method: String, path: String) = daemon.requests.filter { it.method == method && it.path == path }

    /** Saves the screen to build/screens for a human to look at. */
    protected fun shot(name: String) {
        // App icons are decoded off the main thread.
        Thread.sleep(300)
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        val file = File("build/screens/$name.png").apply { parentFile!!.mkdirs() }
        val roots = compose.onAllNodes(isRoot())
        roots[0].captureToImage().asAndroidBitmap().save(file)
        // Sheets and menus are separate windows, and captureToImage() sees only the main one.
        roots.fetchSemanticsNodes().drop(1).forEachIndexed { i, node ->
            val view = (node.root as ViewRootForTest).view.rootView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            compose.runOnUiThread { view.draw(Canvas(bitmap)) }
            bitmap.save(File(file.path.replace(".png", "-window${i + 1}.png")))
        }
    }

    private fun Bitmap.save(file: File) = file.outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) }

    protected fun walkTabs(suffix: String) {
        // Robolectric knows no app icons until they are registered.
        val icon = compose.activity.getDrawable(R.drawable.ic_altin_launcher)
        shadowOf(compose.activity.packageManager).setApplicationIcon("dev.local.altinvpn", icon)
        await("Hysteria2 · 64 ms")
        await("VPN 1")
        shot("status-$suffix")
        listOf(
            Tab.Subscriptions to "240 ms",
            Tab.Routes to "Включать автоматически",
            Tab.Monitor to "youtube.com",
            Tab.Settings to "mixed-port",
        ).forEach { (tab, marker) ->
            open(tab)
            await(marker)
            shot("${tab.name.lowercase()}-$suffix")
        }
    }
}
