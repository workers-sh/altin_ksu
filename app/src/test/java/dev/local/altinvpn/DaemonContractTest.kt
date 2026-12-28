package dev.local.altinvpn

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DaemonContractTest {
    /** The app sends the whole config back, so losing or renaming a field would reset it on the phone. */
    @Test
    fun configSurvivesRoundTrip() {
        val config = DaemonJson.decodeFromString<AltinConfig>(FakeDaemon.CONFIG)
        assertEquals(
            Json.parseToJsonElement(FakeDaemon.CONFIG),
            Json.parseToJsonElement(DaemonJson.encodeToString(config)),
        )
    }

    @Test
    fun readsStatus() {
        val status = DaemonJson.decodeFromString<Status>(FakeDaemon.STATUS)
        assertTrue(status.running && status.ipRuleOk && status.tproxyOk)
        assertEquals(3725L, status.uptimeSec)
        assertEquals(58060L, status.mihomoRssKb)
    }
}
