package com.v2ray.ang.fmt

import android.util.Base64
import android.util.Log
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.Mockito.mockStatic
import java.util.Base64 as JavaBase64

/**
 * SaeidNG: AmneziaWG link parsing and serialization, see [AmneziaWgFmt]. The parser
 * reads android.util.Base64 through Utils, so the test mocks it onto java.util.Base64,
 * as ShadowsocksFmtTest does.
 */
class AmneziaWgFmtTest {

    private lateinit var mockBase64: MockedStatic<Base64>
    private lateinit var mockLog: MockedStatic<Log>

    @BeforeEach
    fun setUp() {
        mockLog = mockStatic(Log::class.java, Mockito.RETURNS_DEFAULTS)

        mockBase64 = mockStatic(Base64::class.java)
        mockBase64.`when`<ByteArray> {
            Base64.decode(Mockito.anyString(), Mockito.anyInt())
        }.thenAnswer { invocation ->
            val input = invocation.arguments[0] as String
            val flags = invocation.arguments[1] as Int
            val isUrlSafe = (flags and Base64.URL_SAFE) != 0
            val decoder = if (isUrlSafe) JavaBase64.getUrlDecoder() else JavaBase64.getDecoder()
            decoder.decode(input)
        }
        mockBase64.`when`<String> {
            Base64.encodeToString(Mockito.any(ByteArray::class.java), Mockito.anyInt())
        }.thenAnswer { invocation ->
            val input = invocation.arguments[0] as ByteArray
            val flags = invocation.arguments[1] as Int
            val isUrlSafe = (flags and Base64.URL_SAFE) != 0
            val noPadding = (flags and Base64.NO_PADDING) != 0
            var encoder = if (isUrlSafe) JavaBase64.getUrlEncoder() else JavaBase64.getEncoder()
            if (noPadding) encoder = encoder.withoutPadding()
            encoder.encodeToString(input)
        }
    }

    @AfterEach
    fun tearDown() {
        mockLog.close()
        mockBase64.close()
    }

    private val conf = """
        [Interface]
        PrivateKey = cGFzc3dvcmQxMjM0NTY3ODkwYWJjZGVmZ2hpamtsbW5vcA==
        Address = 10.8.0.2/32
        DNS = 1.1.1.1
        MTU = 1280
        Jc = 4
        Jmin = 40
        Jmax = 70
        S1 = 10
        S2 = 20
        S3 = 30
        S4 = 40
        H1 = 123456
        H2 = 234567
        H3 = 345678
        H4 = 456789
        I1 = <r 148>

        [Peer]
        PublicKey = cHVibGlja2V5MTIzNDU2Nzg5MGFiY2RlZmdoaWprbG1ub3A=
        PresharedKey = cHJlc2hhcmVka2V5MTIzNDU2Nzg5MGFiY2RlZmdoaWprbG0=
        AllowedIPs = 0.0.0.0/0, ::/0
        Endpoint = 203.0.113.10:51820
    """.trimIndent()

    private fun confLink(conf: String, scheme: String = "amneziawg"): String {
        val encoded = JavaBase64.getUrlEncoder().withoutPadding().encodeToString(conf.toByteArray())
        return "$scheme://$encoded#My%20AWG"
    }

    private fun profile(block: ProfileItem.() -> Unit) =
        ProfileItem.create(EConfigType.AMNEZIAWG).apply {
            remarks = "My AWG"
            block()
        }

    @Test
    fun aFullConfLinkParses() {
        val parsed = AmneziaWgFmt.parse(confLink(conf))!!

        assertEquals(EConfigType.AMNEZIAWG, parsed.configType)
        assertEquals("My AWG", parsed.remarks)
        assertEquals("cGFzc3dvcmQxMjM0NTY3ODkwYWJjZGVmZ2hpamtsbW5vcA==", parsed.secretKey)
        assertEquals("10.8.0.2/32", parsed.localAddress)
        assertEquals("1.1.1.1", parsed.remoteDNS)
        assertEquals(1280, parsed.mtu)
        assertEquals("cHVibGlja2V5MTIzNDU2Nzg5MGFiY2RlZmdoaWprbG1ub3A=", parsed.publicKey)
        assertEquals("cHJlc2hhcmVka2V5MTIzNDU2Nzg5MGFiY2RlZmdoaWprbG0=", parsed.preSharedKey)
        assertEquals("203.0.113.10", parsed.server)
        assertEquals("51820", parsed.serverPort)
        assertEquals("4", parsed.awgJc)
        assertEquals("40", parsed.awgJmin)
        assertEquals("70", parsed.awgJmax)
        assertEquals("10", parsed.awgS1)
        assertEquals("20", parsed.awgS2)
        assertEquals("30", parsed.awgS3)
        assertEquals("40", parsed.awgS4)
        assertEquals("123456", parsed.awgH1)
        assertEquals("234567", parsed.awgH2)
        assertEquals("345678", parsed.awgH3)
        assertEquals("456789", parsed.awgH4)
        assertEquals("<r 148>", parsed.awgI1)
        assertNull(parsed.awgI2)
    }

    @Test
    fun aConfLinkSurvivesTheRoundTrip() {
        val original = profile {
            secretKey = "cGFzc3dvcmQxMjM0NTY3ODkwYWJjZGVmZ2hpamtsbW5vcA=="
            publicKey = "cHVibGlja2V5MTIzNDU2Nzg5MGFiY2RlZmdoaWprbG1ub3A="
            localAddress = "10.8.0.2/32"
            remoteDNS = "1.1.1.1"
            mtu = 1280
            server = "203.0.113.10"
            serverPort = "51820"
            awgJc = "4"
            awgJmin = "40"
            awgJmax = "70"
            awgS1 = "10"
            awgH1 = "123456-789012"
            awgI1 = "<r 148>"
        }

        val parsed = AmneziaWgFmt.parse("amneziawg://" + AmneziaWgFmt.toUri(original))!!

        assertEquals(EConfigType.AMNEZIAWG, parsed.configType)
        assertEquals("My AWG", parsed.remarks)
        assertEquals(original.secretKey, parsed.secretKey)
        assertEquals(original.publicKey, parsed.publicKey)
        assertEquals("10.8.0.2/32", parsed.localAddress)
        assertEquals(1280, parsed.mtu)
        assertEquals("203.0.113.10", parsed.server)
        assertEquals("51820", parsed.serverPort)
        assertEquals("4", parsed.awgJc)
        assertEquals("10", parsed.awgS1)
        // A ranged header survives the round-trip as a string.
        assertEquals("123456-789012", parsed.awgH1)
        assertEquals("<r 148>", parsed.awgI1)
    }

    @Test
    fun aPlainWireGuardConfParsesAsWireGuard() {
        val plainConf = conf.lines().filter { line ->
            !line.startsWith("Jc") && !line.startsWith("Jmin") && !line.startsWith("Jmax") &&
                !line.startsWith("S1") && !line.startsWith("S2") && !line.startsWith("S3") &&
                !line.startsWith("S4") && !line.startsWith("H1") && !line.startsWith("H2") &&
                !line.startsWith("H3") && !line.startsWith("H4") && !line.startsWith("I1")
        }.joinToString("\n")

        val parsed = AmneziaWgFmt.parse(confLink(plainConf, "wg"))!!
        assertEquals(EConfigType.WIREGUARD, parsed.configType)
        assertEquals("203.0.113.10", parsed.server)
        assertNull(parsed.awgJc)
    }

    @Test
    fun aVpnLinkWithAwgKeysParsesAsAmneziaWg() {
        val parsed = AmneziaWgFmt.parse(confLink(conf, "vpn"))!!
        assertEquals(EConfigType.AMNEZIAWG, parsed.configType)
    }

    @Test
    fun aUriShapedLinkParses() {
        val parsed = AmneziaWgFmt.parse(
            "amneziawg://cGFzc3dvcmQxMjM0NTY3ODkwYWJjZGVmZ2hpamtsbW5vcA==@203.0.113.10:51820" +
                "?publickey=cHVibGlja2V5MTIzNDU2Nzg5MGFiY2RlZmdoaWprbG1ub3A%3D" +
                "&address=10.8.0.2%2F32&jc=4&jmin=40&jmax=70&s1=10&h1=123456#My%20AWG"
        )!!

        assertEquals(EConfigType.AMNEZIAWG, parsed.configType)
        assertEquals("My AWG", parsed.remarks)
        assertEquals("cGFzc3dvcmQxMjM0NTY3ODkwYWJjZGVmZ2hpamtsbW5vcA==", parsed.secretKey)
        assertEquals("203.0.113.10", parsed.server)
        assertEquals("51820", parsed.serverPort)
        assertEquals("10.8.0.2/32", parsed.localAddress)
        assertEquals("4", parsed.awgJc)
        assertEquals("10", parsed.awgS1)
        assertEquals("123456", parsed.awgH1)
    }

    @Test
    fun aNonConfBase64ReturnsNull() {
        assertNull(AmneziaWgFmt.parse("amneziawg://aGVsbG8gd29ybGQ=#X"))
        assertNull(AmneziaWgFmt.parse("amneziawg://#X"))
    }

    @Test
    fun toConfWritesTheAwgLines() {
        val text = AmneziaWgFmt.toConf(profile {
            secretKey = "priv"
            publicKey = "pub"
            server = "203.0.113.10"
            serverPort = "51820"
            awgJc = "4"
            awgS4 = "40"
            awgH2 = "1-9"
            awgI1 = "<r 148>"
        })
        assertTrue(text.contains("Jc = 4"), text)
        assertTrue(text.contains("S4 = 40"), text)
        assertTrue(text.contains("H2 = 1-9"), text)
        assertTrue(text.contains("I1 = <r 148>"), text)
        assertTrue(text.contains("Endpoint = 203.0.113.10:51820"), text)
        assertTrue(text.contains("MTU = 1280"), text)
    }
}
