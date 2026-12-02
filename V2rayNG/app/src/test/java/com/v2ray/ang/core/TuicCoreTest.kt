package com.v2ray.ang.core

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.CoreConfigContext
import com.v2ray.ang.dto.entities.ProfileEntry
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.CoreResolvedType
import com.v2ray.ang.enums.EConfigType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * SaeidNG: the local TUIC core (sing-box) a configuration runs on, see [TuicCore].
 */
class TuicCoreTest {

    private fun profile(block: ProfileItem.() -> Unit) =
        ProfileItem.create(EConfigType.TUIC).apply {
            remarks = "My TUIC"
            username = "a8098c1a-f86e-11da-bd1a-00112444be1e"
            password = "mypassword"
            server = "tuic.example.com"
            serverPort = "443"
            block()
        }

    private fun configOf(core: TuicCore): JsonObject =
        JsonParser.parseString(core.configJson()).asJsonObject

    @Test
    fun theCoreOfAProfileIsASocksInboundAndOneTuicOutbound() {
        val config = configOf(TuicCore.of(profile {
            tuicCongestionControl = "bbr"
            tuicUdpRelayMode = "native"
            alpn = "h3"
            sni = "sni.example.com"
            insecure = true
            pinnedCA256 = "0123456789abcdef"
        }))

        assertEquals("warning", config.getAsJsonObject("log").get("level").asString)

        val inbound = config.getAsJsonArray("inbounds")[0].asJsonObject
        assertEquals("socks", inbound.get("type").asString)
        assertEquals("socks-in", inbound.get("tag").asString)
        assertEquals(AppConfig.LOOPBACK, inbound.get("listen").asString)
        assertEquals(AppConfig.PORT_TUIC_SOCKS.toInt(), inbound.get("listen_port").asInt)

        val outbound = config.getAsJsonArray("outbounds")[0].asJsonObject
        assertEquals("tuic", outbound.get("type").asString)
        assertEquals("tuic-out", outbound.get("tag").asString)
        assertEquals("tuic.example.com", outbound.get("server").asString)
        assertEquals(443, outbound.get("server_port").asInt)
        assertEquals("a8098c1a-f86e-11da-bd1a-00112444be1e", outbound.get("uuid").asString)
        assertEquals("mypassword", outbound.get("password").asString)
        assertEquals("bbr", outbound.get("congestion_control").asString)
        assertEquals("native", outbound.get("udp_relay_mode").asString)

        val tls = outbound.getAsJsonObject("tls")
        assertTrue(tls.get("enabled").asBoolean)
        assertEquals("sni.example.com", tls.get("server_name").asString)
        assertTrue(tls.get("insecure").asBoolean)
        assertEquals(listOf("h3"), tls.getAsJsonArray("alpn").map { it.asString })
        assertEquals("0123456789abcdef", tls.get("pinned_peer_certificate_sha256").asString)

        assertEquals("tuic-out", config.getAsJsonObject("route").get("final").asString)
        assertTrue(config.getAsJsonObject("route").getAsJsonArray("rules").isEmpty)
    }

    @Test
    fun theTlsServerNameIsTheSniElseTheDomainAndNeverAnIp() {
        assertEquals("sni.example.com", TuicCore.of(profile { sni = "sni.example.com" }).tlsServerName())
        assertEquals("tuic.example.com", TuicCore.of(profile {}).tlsServerName())
        assertNull(TuicCore.of(profile { server = "203.0.113.10" }).tlsServerName())
        // Without a name the TLS block names no server.
        assertFalse(configOf(TuicCore.of(profile { server = "203.0.113.10" }))
            .getAsJsonArray("outbounds")[0].asJsonObject.getAsJsonObject("tls").has("server_name"))
    }

    @Test
    fun alpnDefaultsToH3AndSplitsOnCommas() {
        assertEquals(listOf("h3"), TuicCore.of(profile {}).alpnProtocols())
        assertEquals(listOf("h3"), TuicCore.of(profile { alpn = "" }).alpnProtocols())
        assertEquals(listOf("h3", "h2"), TuicCore.of(profile { alpn = "h3, h2" }).alpnProtocols())
    }

    @Test
    fun runsAsIgnoresTheNameButNotTheSettings() {
        val core = TuicCore.of(profile { tuicCongestionControl = "bbr" })
        assertTrue(core.runsAs(TuicCore.of(profile { remarks = "Another name"; tuicCongestionControl = "bbr" })))
        assertFalse(core.runsAs(TuicCore.of(profile { password = "other" })))
        assertFalse(core.runsAs(TuicCore.of(profile { tuicCongestionControl = "cubic" })))
        assertFalse(core.runsAs(TuicCore.of(profile { server = "other.example.com" })))
        assertFalse(core.runsAs(TuicCore.of(profile { sni = "other.example.com" })))
    }

    @Test
    fun ofOutboundsTakesTheFirstTuicProfile() {
        val tuic = profile {}
        val vmess = ProfileItem.create(EConfigType.VMESS).apply { remarks = "VMess"; server = "vmess.example.com"; serverPort = "443" }
        val otherTuic = profile { remarks = "Second TUIC"; server = "second.example.com" }
        val resolved = listOf(
            CoreConfigContext.ResolvedOutbound("proxy", ProfileEntry("g1", vmess), emptyList(), CoreResolvedType.NORMAL),
            CoreConfigContext.ResolvedOutbound(
                "chain", ProfileEntry("g2", ProfileItem.create(EConfigType.CUSTOM)),
                listOf(ProfileEntry("g3", tuic), ProfileEntry("g4", otherTuic)), CoreResolvedType.PROXYCHAIN
            ),
        )

        val core = TuicCore.ofOutbounds(resolved)
        assertEquals("tuic.example.com", core?.profile?.server)
        assertEquals("My TUIC", core?.profile?.remarks)
        assertEquals(AppConfig.PORT_TUIC_SOCKS.toInt(), core?.port)

        assertNull(TuicCore.ofOutbounds(listOf(
            CoreConfigContext.ResolvedOutbound("proxy", ProfileEntry("g1", vmess), emptyList(), CoreResolvedType.NORMAL),
        )))
        assertNull(TuicCore.ofOutbounds(emptyList()))
    }
}
