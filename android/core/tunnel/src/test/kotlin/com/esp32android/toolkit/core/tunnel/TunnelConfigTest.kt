package com.esp32android.toolkit.core.tunnel

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class TunnelConfigTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun `tailnet and reverse ssh configs serialize round trip`() {
        val ts = TailnetTunnelConfig(hostname = "esp-phone", controlUrl = "https://hs.example.com", listenPort = 48321)
        val tsDecoded = json.decodeFromString<TailnetTunnelConfig>(json.encodeToString(ts))
        assertEquals("esp-phone", tsDecoded.hostname)
        assertEquals("https://hs.example.com", tsDecoded.controlUrl)

        val ssh = ReverseSshTunnelConfig(serverAddr = "1.2.3.4:22", user = "ubuntu", remoteBindAddr = "127.0.0.1:48321")
        val sshDecoded = json.decodeFromString<ReverseSshTunnelConfig>(json.encodeToString(ssh))
        assertEquals("1.2.3.4:22", sshDecoded.serverAddr)
        assertEquals("ubuntu", sshDecoded.user)
    }

    @Test
    fun `daemon status defaults are safe and inactive`() {
        val status = TunnelDaemonStatus()
        assertFalse(status.tailnet.running)
        assertFalse(status.ssh.running)
        assertEquals("Stopped", status.tailnet.backendState)
        assertEquals(5, TunnelKind.entries.size)
    }
}
