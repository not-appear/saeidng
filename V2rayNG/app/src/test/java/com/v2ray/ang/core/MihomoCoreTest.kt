package com.v2ray.ang.core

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
 * SaeidNG: the local Mihomo core (Clash Meta) a configuration runs on, see [MihomoCore].
 */
class MihomoCoreTest {

    private val sampleYaml = """
        mixed-port: 7890
        port: 7891
        socks-port: 7892
        allow-lan: true
        mode: global
        log-level: info
        external-controller: 127.0.0.1:9090
        proxies:
          - name: "my-ss"
            type: ss
            server: ss.example.com
            port: 8388
            cipher: aes-128-gcm
            password: "secret"
            mode: nested-stays
        proxy-groups:
          - name: PROXY
            type: select
            proxies:
              - my-ss
        rules:
          - MATCH,PROXY
        dns:
          enable: true
    """.trimIndent()

    private fun profile(block: ProfileItem.() -> Unit) =
        ProfileItem.create(EConfigType.CLASH).apply {
            remarks = "My Clash"
            clashYaml = sampleYaml
            block()
        }

    @Test
    fun theInjectedKeysReplaceTheUsersListenSettings() {
        val yaml = MihomoCore.of(profile {}).configYaml()

        assertTrue(yaml.contains("mixed-port: ${AppConfig.PORT_MIHOMO_SOCKS}"))
        assertTrue(yaml.contains("allow-lan: false"))
        assertTrue(yaml.contains("bind-address: ${AppConfig.LOOPBACK}"))
        assertTrue(yaml.contains("mode: rule"))
        assertTrue(yaml.contains("log-level: warning"))

        // The user's own listen settings are gone.
        assertFalse(yaml.contains("7890"))
        assertFalse(yaml.contains("7891"))
        assertFalse(yaml.contains("7892"))
        assertFalse(yaml.contains("9090"))
        assertFalse(yaml.contains("global"))
        assertFalse(yaml.contains("allow-lan: true"))
        assertFalse(yaml.contains("log-level: info"))
        assertEquals(listOf("mode: rule"), yaml.lines().filter { it.startsWith("mode:") })
        assertEquals(listOf("mixed-port: ${AppConfig.PORT_MIHOMO_SOCKS}"), yaml.lines().filter { it.startsWith("mixed-port:") })
    }

    @Test
    fun theUsersProxiesGroupsRulesAndDnsStayAsTheyAre() {
        val yaml = MihomoCore.of(profile {}).configYaml()

        assertTrue(yaml.contains("ss.example.com"))
        assertTrue(yaml.contains("MATCH,PROXY"))
        assertTrue(yaml.contains("enable: true"))
        // Nested keys of the same name are not top-level keys, so they stay.
        assertTrue(yaml.contains("mode: nested-stays"))
        assertTrue(yaml.contains("port: 8388"))
    }

    @Test
    fun theInjectedKeysGoAfterALeadingDocumentMarker() {
        val yaml = MihomoCore.of(profile { clashYaml = "---\nproxies:\n  - name: x\nproxy-groups:\n  - name: PROXY\nrules:\n  - MATCH,PROXY\n" }).configYaml()

        assertEquals("---", yaml.lines().first { it.isNotBlank() })
        assertTrue(yaml.indexOf("mixed-port:") > yaml.indexOf("---"))
        assertTrue(yaml.contains("mixed-port: ${AppConfig.PORT_MIHOMO_SOCKS}"))
    }

    @Test
    fun anEmptyYamlStillYieldsTheInjectedKeys() {
        val yaml = MihomoCore.of(profile { clashYaml = "" }).configYaml()

        assertTrue(yaml.contains("mixed-port: ${AppConfig.PORT_MIHOMO_SOCKS}"))
        assertTrue(yaml.contains("mode: rule"))
        assertTrue(yaml.endsWith("\n"))
    }

    @Test
    fun isInjectedTopLevelKeyOnlyMatchesUnindentedKeys() {
        assertTrue(MihomoCore.isInjectedTopLevelKey("mixed-port: 7890"))
        assertTrue(MihomoCore.isInjectedTopLevelKey("mode: global"))
        assertTrue(MihomoCore.isInjectedTopLevelKey("external-controller: 127.0.0.1:9090"))
        assertFalse(MihomoCore.isInjectedTopLevelKey("  mixed-port: 7890"))
        assertFalse(MihomoCore.isInjectedTopLevelKey("\tmode: global"))
        assertFalse(MihomoCore.isInjectedTopLevelKey("proxies:"))
        assertFalse(MihomoCore.isInjectedTopLevelKey("# mixed-port: 7890"))
        assertFalse(MihomoCore.isInjectedTopLevelKey(""))
    }

    @Test
    fun runsAsIgnoresTheNameButNotTheYaml() {
        val core = MihomoCore.of(profile {})
        assertTrue(core.runsAs(MihomoCore.of(profile { remarks = "Another name" })))
        assertFalse(core.runsAs(MihomoCore.of(profile { clashYaml = "proxies:\n  - name: y\nrules:\n  - MATCH,PROXY\n" })))
    }

    @Test
    fun ofOutboundsTakesTheFirstClashProfile() {
        val clash = profile {}
        val vmess = ProfileItem.create(EConfigType.VMESS).apply { remarks = "VMess"; server = "vmess.example.com"; serverPort = "443" }
        val otherClash = profile { remarks = "Second Clash"; clashYaml = "proxies:\n  - name: z\nrules:\n  - MATCH,PROXY\n" }
        val resolved = listOf(
            CoreConfigContext.ResolvedOutbound("proxy", ProfileEntry("g1", vmess), emptyList(), CoreResolvedType.NORMAL),
            CoreConfigContext.ResolvedOutbound(
                "chain", ProfileEntry("g2", ProfileItem.create(EConfigType.CUSTOM)),
                listOf(ProfileEntry("g3", clash), ProfileEntry("g4", otherClash)), CoreResolvedType.PROXYCHAIN
            ),
        )

        val core = MihomoCore.ofOutbounds(resolved)
        assertEquals("My Clash", core?.profile?.remarks)
        assertEquals(AppConfig.PORT_MIHOMO_SOCKS.toInt(), core?.port)

        assertNull(MihomoCore.ofOutbounds(listOf(
            CoreConfigContext.ResolvedOutbound("proxy", ProfileEntry("g1", vmess), emptyList(), CoreResolvedType.NORMAL),
        )))
        assertNull(MihomoCore.ofOutbounds(emptyList()))
    }
}
