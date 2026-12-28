package dev.local.altinvpn

import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf

class ExportTest : AppTest() {
    @Test
    fun copiesAndSharesThroughIcons() {
        open(Tab.Settings)
        await("Экспортировать")
        compose.onNodeWithContentDescription("Копировать").performClick()
        val clipboard = compose.activity.getSystemService(ClipboardManager::class.java)
        awaitUntil { clipboard.hasPrimaryClip() }
        assertTrue("altin-vpn-backup" in clipboard.primaryClip!!.getItemAt(0).text)

        compose.onNodeWithContentDescription("Поделиться").performClick()
        var started: Intent? = null
        awaitUntil { shadowOf(compose.activity).nextStartedActivity?.also { started = it } != null }
        assertEquals(Intent.ACTION_CHOOSER, started!!.action)
    }
}
