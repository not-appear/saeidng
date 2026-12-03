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
 * SaeidNG: the local AmneziaWG core (sing-box) a configuration runs on, see [AmneziaWgCore].
 * These tests assert the configuration the core would be started with; the core itself is
 * still unsupported (the shipped sing-box has no AmneziaWG), see AmneziaWgCoreManager.
 */
class AmneziaWgCoreTest {

    private fun profile(block: ProfileItem.() -> Unit) =
        ProfileItem.create(EConfigType.AMNEZIAWG).apply {
            remarks = "My AWG"
            secretKey = "cGFzc3dvcmQxMjM0NTY3ODkwYWJjZGVmZ2hpamtsbW5vcA=="
            publicKey = "cHVibGlja2V5MTIzNDU2Nzg5MGFiY2RlZmdoaWprbG1ub3A="
            localAddress = "10.8.0.2/32"
            remoteDNS = "1.1.1.1,1.0.0.1"
            mtu = 1280
            server = "203.0.113.10"
            serverPort = "51820"
            block()
        }

    private fun configOf(core: AmneziaWgCore): JsonObject =
        JsonParser.parseString(core.configJson()).asJsonObject

    @Test
    fun theCoreOfAProfileIsASocksInboundAndOneWireGuardEndpoint() {
        val config = configOf(AmneziaWgCore.of(profile {
            awgJc = "4"
            awgJmin = "40"
            awgJmax = "70"
            awgS1 = "10"
            awgS2 = "20"
            awgS3 = "30"
            awgS4 = "40"
            awgH1 = "123456"
            awgH2 = "234567-345678"
            awgI1 = "<r 148>"
        }))

        assertEquals("warning", config.getAsJsonObject("log").get("level").asString)

        val inbound = config.getAsJsonArray("inbounds")[0].asJsonObject
        assertEquals("socks", inbound.get("type").asString)
        assertEquals("socks-in", inbound.get("tag").asString)
        assertEquals(AppConfig.LOOPBACK, inbound.get("listen").asString)
        assertEquals(AppConfig.PORT_AMNEZIAWG_SOCKS.toInt(), inbound.get("listen_port").asInt)

        val endpoint = config.getAsJsonArray("endpoints")[0].asJsonObject
        assertEquals("wireguard", endpoint.get("type").asString)
        assertEquals("awg-ep", endpoint.get("tag").asString)
        assertEquals(listOf("10.8.0.2/32"), endpoint.getAsJsonArray("address").map { it.asString })
        assertEquals("cGFzc3dvcmQxMjM0NTY3ODkwYWJjZGVmZ2hpamtsbW5vcA==", endpoint.get("private_key").asString)
        assertEquals(1280, endpoint.get("mtu").asInt)
        assertEquals(4, endpoint.get("jc").asInt)
        assertEquals(40, endpoint.get("jmin").asInt)
        assertEquals(70, endpoint.get("jmax").asInt)
        assertEquals(10, endpoint.get("s1").asInt)
        assertEquals(20, endpoint.get("s2").asInt)
        assertEquals(30, endpoint.get("s3").asInt)
        assertEquals(40, endpoint.get("s4").asInt)
        // A single header goes in as a number, a range as a string.
        assertEquals(123456, endpoint.get("h1").asInt)
        assertEquals("234567-345678", endpoint.get("h2").asString)
        assertEquals("<r 148>", endpoint.get("i1").asString)
        assertFalse(endpoint.has("i2"))

        val peer = endpoint.getAsJsonArray("peers")[0].asJsonObject
        assertEquals("cHVibGlja2V5MTIzNDU2Nzg5MGFiY2RlZmdoaWprbG1ub3A=", peer.get("public_key").asString)
        assertEquals("203.0.113.10", peer.get("address").asString)
        assertEquals(51820, peer.get("port").asInt)
        assertEquals(listOf("0.0.0.0/0", "::/0"), peer.getAsJsonArray("allowed_ips").map { it.asString })

        val outbound = config.getAsJsonArray("outbounds")[0].asJsonObject
        assertEquals("direct", outbound.get("type").asString)
        assertEquals("awg-out", outbound.get("tag").asString)
        assertEquals("awg-ep", outbound.get("detour").asString)

        val dns = config.getAsJsonObject("dns")
        assertEquals(listOf("1.1.1.1", "1.0.0.1"), dns.getAsJsonArray("servers").map { it.asJsonObject.get("address").asString })
        assertEquals("dns-remote-0", dns.get("final").asString)

        assertEquals("awg-out", config.getAsJsonObject("route").get("final").asString)
        assertTrue(config.getAsJsonObject("route").getAsJsonArray("rules").isEmpty)
    }

    @Test
    fun noAwgFieldsMeansAPlainWireGuardEndpoint() {
        val endpoint = configOf(AmneziaWgCore.of(profile {}))
            .getAsJsonArray("endpoints")[0].asJsonObject
        assertFalse(endpoint.has("jc"))
        assertFalse(endpoint.has("s1"))
        assertFalse(endpoint.has("h1"))
        assertFalse(endpoint.has("i1"))
        assertEquals(1280, endpoint.get("mtu").asInt)
    }

    @Test
    fun localAddressesSplitOnCommasAndDefaultWhenBlank() {
        assertEquals(
            listOf("10.8.0.2/32", "fd00::2/128"),
            AmneziaWgCore.of(profile { localAddress = "10.8.0.2/32, fd00::2/128" }).localAddresses()
        )
        assertEquals(
            listOf(AppConfig.WIREGUARD_LOCAL_ADDRESS_V4),
            AmneziaWgCore.of(profile { localAddress = "" }).localAddresses()
        )
    }

    @Test
    fun runsAsIgnoresTheNameButNotTheSettings() {
        val core = AmneziaWgCore.of(profile { awgJc = "4"; awgS1 = "10" })
        assertTrue(core.runsAs(AmneziaWgCore.of(profile { remarks = "Another name"; awgJc = "4"; awgS1 = "10" })))
        assertFalse(core.runsAs(AmneziaWgCore.of(profile { secretKey = "other" })))
        assertFalse(core.runsAs(AmneziaWgCore.of(profile { awgJc = "5" })))
        assertFalse(core.runsAs(AmneziaWgCore.of(profile { awgH1 = "999" })))
        assertFalse(core.runsAs(AmneziaWgCore.of(profile { server = "other.example.com" })))
    }

    @Test
    fun ofOutboundsTakesTheFirstAmneziaWgProfile() {
        val awg = profile {}
        val vmess = ProfileItem.create(EConfigType.VMESS).apply { remarks = "VMess"; server = "vmess.example.com"; serverPort = "443" }
        val otherAwg = profile { remarks = "Second AWG"; server = "second.example.com" }
        val resolved = listOf(
            CoreConfigContext.ResolvedOutbound("proxy", ProfileEntry("g1", vmess), emptyList(), CoreResolvedType.NORMAL),
            CoreConfigContext.ResolvedOutbound(
                "chain", ProfileEntry("g2", ProfileItem.create(EConfigType.CUSTOM)),
                listOf(ProfileEntry("g3", awg), ProfileEntry("g4", otherAwg)), CoreResolvedType.PROXYCHAIN
            ),
        )

        val core = AmneziaWgCore.ofOutbounds(resolved)
        assertEquals("203.0.113.10", core?.profile?.server)
        assertEquals("My AWG", core?.profile?.remarks)
        assertEquals(AppConfig.PORT_AMNEZIAWG_SOCKS.toInt(), core?.port)

        assertNull(AmneziaWgCore.ofOutbounds(listOf(
            CoreConfigContext.ResolvedOutbound("proxy", ProfileEntry("g1", vmess), emptyList(), CoreResolvedType.NORMAL),
        )))
        assertNull(AmneziaWgCore.ofOutbounds(emptyList()))
    }
}
