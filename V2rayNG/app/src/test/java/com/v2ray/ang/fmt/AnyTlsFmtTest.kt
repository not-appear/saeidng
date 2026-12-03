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
 * SaeidNG: AnyTLS link parsing and serialization, see [AnyTlsFmt].
 */
class AnyTlsFmtTest {

    private fun link(config: ProfileItem) =
        EConfigType.ANYTLS.protocolScheme + AnyTlsFmt.toUri(config)

    private fun profile(block: ProfileItem.() -> Unit) =
        ProfileItem.create(EConfigType.ANYTLS).apply {
            remarks = "My AnyTLS"
            block()
        }

    @Test
    fun aFullAnyTlsLinkSurvivesTheRoundTrip() {
        val original = profile {
            password = "mypassword"
            server = "anytls.example.com"
            serverPort = "8445"
            security = AppConfig.TLS
            sni = "sni.example.com"
            alpn = "h2,http/1.1"
            fingerPrint = "chrome"
            insecure = true
            publicKey = "uQvpw9t5J8hYQvQpKzKzKzKzKzKzKzKzKzKzKzKzKzKzKzKzKzKzKzK"
            shortId = "0123456789ab"
            pinnedCA256 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        }

        val parsed = AnyTlsFmt.parse(link(original))

        assertEquals(EConfigType.ANYTLS, parsed.configType)
        assertEquals(NetworkType.ANYTLS.type, parsed.network)
        assertEquals("My AnyTLS", parsed.remarks)
        assertEquals("mypassword", parsed.password)
        assertEquals("anytls.example.com", parsed.server)
        assertEquals("8445", parsed.serverPort)
        assertEquals(AppConfig.TLS, parsed.security)
        assertEquals("sni.example.com", parsed.sni)
        assertEquals("h2,http/1.1", parsed.alpn)
        assertEquals("chrome", parsed.fingerPrint)
        assertEquals(true, parsed.insecure)
        assertEquals("uQvpw9t5J8hYQvQpKzKzKzKzKzKzKzKzKzKzKzKzKzKzKzKzKzKzKzK", parsed.publicKey)
        assertEquals("0123456789ab", parsed.shortId)
        assertEquals("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", parsed.pinnedCA256)
    }

    @Test
    fun aCanonicalAnyTlsLinkParses() {
        val parsed = AnyTlsFmt.parse(
            "anytls://password@yourdomain.com:8445?sni=yourdomain.com&insecure=0#Name"
        )

        assertEquals(EConfigType.ANYTLS, parsed.configType)
        assertEquals(NetworkType.ANYTLS.type, parsed.network)
        assertEquals("Name", parsed.remarks)
        assertEquals("password", parsed.password)
        assertEquals("yourdomain.com", parsed.server)
        assertEquals("8445", parsed.serverPort)
        assertEquals(AppConfig.TLS, parsed.security)
        assertEquals("yourdomain.com", parsed.sni)
        assertEquals(false, parsed.insecure)
    }

    @Test
    fun thePortDefaultsTo443AndSecurityToTls() {
        val parsed = AnyTlsFmt.parse("anytls://password@anytls.example.com#X")

        assertEquals("443", parsed.serverPort)
        assertEquals(AppConfig.TLS, parsed.security)
        assertEquals(false, parsed.insecure)
    }

    @Test
    fun peerAndHostAreSniAliases() {
        assertEquals("peer.example.com", AnyTlsFmt.parse("anytls://pw@h.example.com:443?peer=peer.example.com#X").sni)
        assertEquals("host.example.com", AnyTlsFmt.parse("anytls://pw@h.example.com:443?host=host.example.com#X").sni)
        // An explicit sni wins over the aliases.
        assertEquals("sni.example.com", AnyTlsFmt.parse("anytls://pw@h.example.com:443?sni=sni.example.com&peer=peer.example.com#X").sni)
    }

    @Test
    fun aNamelessLinkStillGetsALabel() {
        assertEquals("none", AnyTlsFmt.parse("anytls://password@anytls.example.com:443").remarks)
    }

    @Test
    fun anIpv6EndpointSurvivesTheRoundTrip() {
        val uri = link(profile {
            server = "2606:4700:d0::a29f:c001"
            serverPort = "443"
        })
        assertTrue(uri.contains("[2606:4700:d0::a29f:c001]:443"), "uri should bracket the address: $uri")

        val parsed = AnyTlsFmt.parse(uri)
        assertEquals("2606:4700:d0::a29f:c001", parsed.server)
        assertEquals("443", parsed.serverPort)
    }

    @Test
    fun aLinkWithoutAnyTlsSettingsCarriesNone() {
        val uri = link(profile {})
        assertFalse(uri.contains("pbk="), uri)
        assertFalse(uri.contains("sid="), uri)
        assertFalse(uri.contains("fp="), uri)
        assertFalse(uri.contains("pcs="), uri)

        val parsed = AnyTlsFmt.parse(uri)
        assertNotNull(parsed)
        assertNull(parsed.publicKey)
        assertNull(parsed.shortId)
        assertNull(parsed.fingerPrint)
        assertNull(parsed.pinnedCA256)
    }
}
