package com.v2ray.ang.fmt

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.enums.NetworkType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * SaeidNG: TUIC (TUICv5) link parsing and serialization, see [TuicFmt].
 */
class TuicFmtTest {

    private fun link(config: ProfileItem) =
        EConfigType.TUIC.protocolScheme + TuicFmt.toUri(config)

    private fun profile(block: ProfileItem.() -> Unit) =
        ProfileItem.create(EConfigType.TUIC).apply {
            remarks = "My TUIC"
            block()
        }

    @Test
    fun aFullTuicLinkSurvivesTheRoundTrip() {
        val original = profile {
            username = "a8098c1a-f86e-11da-bd1a-00112444be1e"
            password = "mypassword"
            server = "tuic.example.com"
            serverPort = "443"
            security = AppConfig.TLS
            tuicCongestionControl = "bbr"
            tuicUdpRelayMode = "native"
            alpn = "h3"
            sni = "sni.example.com"
            insecure = true
            pinnedCA256 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        }

        val parsed = TuicFmt.parse(link(original))

        assertEquals(EConfigType.TUIC, parsed.configType)
        assertEquals(NetworkType.TUIC.type, parsed.network)
        assertEquals("My TUIC", parsed.remarks)
        assertEquals("a8098c1a-f86e-11da-bd1a-00112444be1e", parsed.username)
        assertEquals("mypassword", parsed.password)
        assertEquals("tuic.example.com", parsed.server)
        assertEquals("443", parsed.serverPort)
        assertEquals(AppConfig.TLS, parsed.security)
        assertEquals("bbr", parsed.tuicCongestionControl)
        assertEquals("native", parsed.tuicUdpRelayMode)
        assertEquals("h3", parsed.alpn)
        assertEquals("sni.example.com", parsed.sni)
        assertEquals(true, parsed.insecure)
        assertEquals("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", parsed.pinnedCA256)
        // The user info keeps its colon: the uuid and the password are encoded apart.
        assertTrue(link(original).contains("a8098c1a-f86e-11da-bd1a-00112444be1e:mypassword@"), link(original))
    }

    @Test
    fun aCanonicalTuicV5LinkParses() {
        val parsed = TuicFmt.parse(
            "tuic://a8098c1a-f86e-11da-bd1a-00112444be1e:mypassword@tuic.example.com:443" +
                "?congestion_control=bbr&udp_relay_mode=native&alpn=h3&sni=sni.example.com&allow_insecure=1#My%20TUIC%20Node"
        )

        assertEquals(EConfigType.TUIC, parsed.configType)
        assertEquals(NetworkType.TUIC.type, parsed.network)
        assertEquals("My TUIC Node", parsed.remarks)
        assertEquals("a8098c1a-f86e-11da-bd1a-00112444be1e", parsed.username)
        assertEquals("mypassword", parsed.password)
        assertEquals("tuic.example.com", parsed.server)
        assertEquals("443", parsed.serverPort)
        assertEquals(AppConfig.TLS, parsed.security)
        assertEquals("bbr", parsed.tuicCongestionControl)
        assertEquals("native", parsed.tuicUdpRelayMode)
        assertEquals("h3", parsed.alpn)
        assertEquals("sni.example.com", parsed.sni)
        assertEquals(true, parsed.insecure)
    }

    @Test
    fun unknownCongestionControlAndUdpRelayModeAreDropped() {
        val parsed = TuicFmt.parse(
            "tuic://a8098c1a-f86e-11da-bd1a-00112444be1e:mypassword@tuic.example.com:443" +
                "?congestion_control=reno&udp_relay_mode=quic2#X"
        )

        assertNull(parsed.tuicCongestionControl)
        assertNull(parsed.tuicUdpRelayMode)

        // Every control and mode the link names round-trips.
        for (control in TuicFmt.CONGESTION_CONTROLS) {
            assertEquals(control, TuicFmt.parse(link(profile { tuicCongestionControl = control })).tuicCongestionControl)
        }
        for (mode in TuicFmt.UDP_RELAY_MODES) {
            assertEquals(mode, TuicFmt.parse(link(profile { tuicUdpRelayMode = mode })).tuicUdpRelayMode)
        }
    }

    @Test
    fun alpnDefaultsToH3AndSecurityToTls() {
        val parsed = TuicFmt.parse("tuic://a8098c1a-f86e-11da-bd1a-00112444be1e:mypassword@tuic.example.com:443#X")

        assertEquals("h3", parsed.alpn)
        assertEquals(AppConfig.TLS, parsed.security)
        assertEquals(false, parsed.insecure)
    }

    @Test
    fun aNamelessLinkStillGetsALabel() {
        assertEquals("none", TuicFmt.parse("tuic://a8098c1a-f86e-11da-bd1a-00112444be1e:mypassword@tuic.example.com:443").remarks)
    }

    @Test
    fun anIpv6EndpointSurvivesTheRoundTrip() {
        val uri = link(profile {
            server = "2606:4700:d0::a29f:c001"
            serverPort = "443"
        })
        assertTrue(uri.contains("[2606:4700:d0::a29f:c001]:443"), "uri should bracket the address: $uri")

        val parsed = TuicFmt.parse(uri)
        assertEquals("2606:4700:d0::a29f:c001", parsed.server)
        assertEquals("443", parsed.serverPort)
    }

    @Test
    fun aLinkWithoutTuicSettingsCarriesNone() {
        val uri = link(profile {})
        assertFalse(uri.contains("congestion_control="), uri)
        assertFalse(uri.contains("udp_relay_mode="), uri)
        assertFalse(uri.contains("pinSHA256="), uri)

        val parsed = TuicFmt.parse(uri)
        assertNotNull(parsed)
        assertNull(parsed.tuicCongestionControl)
        assertNull(parsed.tuicUdpRelayMode)
        assertNull(parsed.pinnedCA256)
    }
}
