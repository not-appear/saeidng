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
 * SaeidNG: the local AnyTLS core (sing-box) a configuration runs on, see [AnyTlsCore].
 */
class AnyTlsCoreTest {

    // SaeidNG: one dummy REALITY public key, shared by the profile and the assertion
    // so a hand-typed repeat cannot drift apart again.
    private val realityPublicKey = "uQvpw9t5J8hYQvQpKzKzKzKzKzKzKzKzKzKzKzKzKzKzKzKzKzKzKzKzK"

    private fun profile(block: ProfileItem.() -> Unit) =
        ProfileItem.create(EConfigType.ANYTLS).apply {
            remarks = "My AnyTLS"
            password = "mypassword"
            server = "anytls.example.com"
            serverPort = "8445"
            block()
        }

    private fun configOf(core: AnyTlsCore): JsonObject =
        JsonParser.parseString(core.configJson()).asJsonObject

    @Test
    fun theCoreOfAProfileIsASocksInboundAndOneAnyTlsOutbound() {
        val config = configOf(AnyTlsCore.of(profile {
            sni = "sni.example.com"
            alpn = "h2,http/1.1"
            fingerPrint = "chrome"
            insecure = true
            publicKey = realityPublicKey
            shortId = "0123456789ab"
            pinnedCA256 = "0123456789abcdef"
        }))

        assertEquals("warning", config.getAsJsonObject("log").get("level").asString)

        val inbound = config.getAsJsonArray("inbounds")[0].asJsonObject
        assertEquals("socks", inbound.get("type").asString)
        assertEquals("socks-in", inbound.get("tag").asString)
        assertEquals(AppConfig.LOOPBACK, inbound.get("listen").asString)
        assertEquals(AppConfig.PORT_ANYTLS_SOCKS.toInt(), inbound.get("listen_port").asInt)

        val outbound = config.getAsJsonArray("outbounds")[0].asJsonObject
        assertEquals("anytls", outbound.get("type").asString)
        assertEquals("anytls-out", outbound.get("tag").asString)
        assertEquals("anytls.example.com", outbound.get("server").asString)
        assertEquals(8445, outbound.get("server_port").asInt)
        assertEquals("mypassword", outbound.get("password").asString)
        assertEquals("30s", outbound.get("idle_session_check_interval").asString)
        assertEquals("30s", outbound.get("idle_session_timeout").asString)
        assertEquals(0, outbound.get("min_idle_session").asInt)

        val tls = outbound.getAsJsonObject("tls")
        assertTrue(tls.get("enabled").asBoolean)
        assertEquals("sni.example.com", tls.get("server_name").asString)
        assertTrue(tls.get("insecure").asBoolean)
        assertEquals(listOf("h2", "http/1.1"), tls.getAsJsonArray("alpn").map { it.asString })
        assertEquals("0123456789abcdef", tls.get("pinned_peer_certificate_sha256").asString)

        val utls = tls.getAsJsonObject("utls")
        assertTrue(utls.get("enabled").asBoolean)
        assertEquals("chrome", utls.get("fingerprint").asString)

        val reality = tls.getAsJsonObject("reality")
        assertTrue(reality.get("enabled").asBoolean)
        assertEquals(realityPublicKey, reality.get("public_key").asString)
        assertEquals("0123456789ab", reality.get("short_id").asString)

        assertEquals("anytls-out", config.getAsJsonObject("route").get("final").asString)
        assertTrue(config.getAsJsonObject("route").getAsJsonArray("rules").isEmpty)
    }

    @Test
    fun noFingerprintAndNoRealityMeansNoUtlsAndNoRealityBlock() {
        val tls = configOf(AnyTlsCore.of(profile {}))
            .getAsJsonArray("outbounds")[0].asJsonObject.getAsJsonObject("tls")
        assertFalse(tls.has("utls"))
        assertFalse(tls.has("reality"))
    }

    @Test
    fun theTlsServerNameIsTheSniElseTheDomainAndNeverAnIp() {
        assertEquals("sni.example.com", AnyTlsCore.of(profile { sni = "sni.example.com" }).tlsServerName())
        assertEquals("anytls.example.com", AnyTlsCore.of(profile {}).tlsServerName())
        assertNull(AnyTlsCore.of(profile { server = "203.0.113.10" }).tlsServerName())
        // Without a name the TLS block names no server.
        assertFalse(configOf(AnyTlsCore.of(profile { server = "203.0.113.10" }))
            .getAsJsonArray("outbounds")[0].asJsonObject.getAsJsonObject("tls").has("server_name"))
    }

    @Test
    fun alpnDefaultsToH2AndHttp11AndSplitsOnCommas() {
        assertEquals(listOf("h2", "http/1.1"), AnyTlsCore.of(profile {}).alpnProtocols())
        assertEquals(listOf("h2", "http/1.1"), AnyTlsCore.of(profile { alpn = "" }).alpnProtocols())
        assertEquals(listOf("h2"), AnyTlsCore.of(profile { alpn = "h2" }).alpnProtocols())
    }

    @Test
    fun runsAsIgnoresTheNameButNotTheSettings() {
        val core = AnyTlsCore.of(profile { sni = "sni.example.com" })
        assertTrue(core.runsAs(AnyTlsCore.of(profile { remarks = "Another name"; sni = "sni.example.com" })))
        assertFalse(core.runsAs(AnyTlsCore.of(profile { password = "other" })))
        assertFalse(core.runsAs(AnyTlsCore.of(profile { sni = "other.example.com" })))
        assertFalse(core.runsAs(AnyTlsCore.of(profile { publicKey = "other" })))
        assertFalse(core.runsAs(AnyTlsCore.of(profile { server = "other.example.com" })))
    }

    @Test
    fun ofOutboundsTakesTheFirstAnyTlsProfile() {
        val anytls = profile {}
        val vmess = ProfileItem.create(EConfigType.VMESS).apply { remarks = "VMess"; server = "vmess.example.com"; serverPort = "443" }
        val otherAnytls = profile { remarks = "Second AnyTLS"; server = "second.example.com" }
        val resolved = listOf(
            CoreConfigContext.ResolvedOutbound("proxy", ProfileEntry("g1", vmess), emptyList(), CoreResolvedType.NORMAL),
            CoreConfigContext.ResolvedOutbound(
                "chain", ProfileEntry("g2", ProfileItem.create(EConfigType.CUSTOM)),
                listOf(ProfileEntry("g3", anytls), ProfileEntry("g4", otherAnytls)), CoreResolvedType.PROXYCHAIN
            ),
        )

        val core = AnyTlsCore.ofOutbounds(resolved)
        assertEquals("anytls.example.com", core?.profile?.server)
        assertEquals("My AnyTLS", core?.profile?.remarks)
        assertEquals(AppConfig.PORT_ANYTLS_SOCKS.toInt(), core?.port)

        assertNull(AnyTlsCore.ofOutbounds(listOf(
            CoreConfigContext.ResolvedOutbound("proxy", ProfileEntry("g1", vmess), emptyList(), CoreResolvedType.NORMAL),
        )))
        assertNull(AnyTlsCore.ofOutbounds(emptyList()))
    }
}
