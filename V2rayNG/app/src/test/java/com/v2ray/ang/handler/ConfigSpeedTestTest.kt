package com.v2ray.ang.handler

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** SaeidNG: speed-test exit configuration, rate math, estimate and history. */
class ConfigSpeedTestTest {

    private fun tagsOf(config: String): List<String?> {
        val json = JsonParser.parseString(config).asJsonObject
        return json.getAsJsonArray("outbounds").map {
            it.asJsonObject.get("tag")?.asString
        }
    }

    @Test
    fun exitConfiguration_renamesMainOutboundAndItsReferences() {
        // A chained config: the entry outbound is tagged proxy and dials
        // through the next hop; another outbound dials through proxy.
        val config = """
            {
              "log": {"loglevel": "warning"},
              "outbounds": [
                {"tag": "proxy", "protocol": "vless",
                 "streamSettings": {"sockopt": {"dialerProxy": "hop"}}},
                {"tag": "hop", "protocol": "shadowsocks"},
                {"tag": "direct", "protocol": "freedom"},
                {"tag": "ech", "protocol": "vless",
                 "proxySettings": {"tag": "proxy", "transportLayer": true}}
              ],
              "routing": {"rules": [{"type": "field", "outboundTag": "proxy"}]}
            }
        """.trimIndent()
        val exit = ConfigSpeedTest.exitConfiguration(config)
        assertNotNull(exit)
        assertEquals(listOf("exit-node", "hop", "direct", "ech"), tagsOf(exit!!))
        val json = JsonParser.parseString(exit).asJsonObject
        // The chain hop reference is untouched, references to proxy follow it.
        val proxySettings = json.getAsJsonArray("outbounds")[3].asJsonObject
            .getAsJsonObject("proxySettings")
        assertEquals("exit-node", proxySettings.get("tag").asString)
        val rule = json.getAsJsonObject("routing").getAsJsonArray("rules")[0].asJsonObject
        assertEquals("exit-node", rule.get("outboundTag").asString)
        val sockopt = json.getAsJsonArray("outbounds")[0].asJsonObject
            .getAsJsonObject("streamSettings").getAsJsonObject("sockopt")
        assertEquals("hop", sockopt.get("dialerProxy").asString)
    }

    @Test
    fun exitConfiguration_customConfigPicksFirstRealOutbound() {
        // A Hiddify-style custom config: no proxy tag, direct first.
        val config = """
            {"outbounds": [
              {"tag": "direct", "protocol": "freedom"},
              {"protocol": "vless", "settings": {"address": "example.com"}},
              {"tag": "block", "protocol": "blackhole"}
            ]}
        """.trimIndent()
        val exit = ConfigSpeedTest.exitConfiguration(config)
        assertNotNull(exit)
        assertEquals(listOf("direct", "exit-node", "block"), tagsOf(exit!!))
    }

    @Test
    fun exitConfiguration_preExistingExitNodeGivesUpTheTag() {
        val config = """
            {"outbounds": [
              {"tag": "proxy", "protocol": "trojan"},
              {"tag": "exit-node", "protocol": "freedom"}
            ]}
        """.trimIndent()
        val exit = ConfigSpeedTest.exitConfiguration(config)
        assertNotNull(exit)
        assertEquals(listOf("exit-node", "exit-node-previous"), tagsOf(exit!!))
    }

    @Test
    fun exitConfiguration_policyGroupAndGarbageAreRefused() {
        // Balancer members only: measuring one member as the group is wrong.
        val policyGroup = """
            {"outbounds": [
               {"tag": "proxy-main-0", "protocol": "vless"},
               {"tag": "proxy-main-1", "protocol": "vless"},
               {"tag": "direct", "protocol": "freedom"}
             ],
             "routing": {"balancers": [{"tag": "balancer-main", "selector": ["proxy-main-"]}]}}
        """.trimIndent()
        assertNull(ConfigSpeedTest.exitConfiguration(policyGroup))
        assertNull(ConfigSpeedTest.exitConfiguration("not json"))
        assertNull(ConfigSpeedTest.exitConfiguration("{}"))
        assertNull(ConfigSpeedTest.exitConfiguration("""{"outbounds": []}"""))
        assertNull(
            ConfigSpeedTest.exitConfiguration(
                """{"outbounds": [{"tag": "direct", "protocol": "freedom"}]}"""
            )
        )
    }

    @Test
    fun mbps_leavesOutTheFirstSecondWhenThePhaseRanLongEnough() {
        // 1 MB in the ramp-up second, then 10 MB over the next 3 seconds:
        // 10 MB * 8 / 3 s = 26.67 Mbps, not the whole-phase average.
        val samples = listOf(
            0L to 0L,
            1_000L to 1_000_000L,
            2_000L to 4_500_000L,
            4_000L to 11_000_000L,
        )
        assertEquals(26.67, ConfigSpeedTest.mbps(samples)!!, 0.01)
    }

    @Test
    fun mbps_shortPhaseIsMeasuredWhole() {
        // Byte cap hit in half a second: 25 MB * 8 / 0.5 s = 400 Mbps.
        val samples = listOf(0L to 0L, 500L to 25_000_000L)
        assertEquals(400.0, ConfigSpeedTest.mbps(samples)!!, 0.01)
        assertNull(ConfigSpeedTest.mbps(emptyList()))
        assertNull(ConfigSpeedTest.mbps(listOf(0L to 0L)))
        assertNull(ConfigSpeedTest.mbps(listOf(0L to 0L, 1_000L to 0L)))
    }

    @Test
    fun rateStable_settledRateStopsEarly() {
        // Steady 2 MB/s for two seconds: settled.
        val steady = listOf(
            0L to 0L, 500L to 1_000_000L, 1_000L to 2_000_000L,
            1_500L to 3_000_000L, 2_000L to 4_000_000L,
        )
        assertTrue(ConfigSpeedTest.rateStable(steady))
        // Still ramping: last second far faster than the one before.
        val ramping = listOf(
            0L to 0L, 500L to 100_000L, 1_000L to 300_000L,
            1_500L to 1_500_000L, 2_000L to 4_000_000L,
        )
        assertFalse(ConfigSpeedTest.rateStable(ramping))
        // Too early / too little moved, however steady.
        assertFalse(ConfigSpeedTest.rateStable(steady.take(3)))
        assertFalse(ConfigSpeedTest.rateStable(emptyList()))
    }

    @Test
    fun pingMs_isTheMedian() {
        assertEquals(120.0, ConfigSpeedTest.pingMs(listOf(300, 100, 120))!!, 0.001)
        assertEquals(110.0, ConfigSpeedTest.pingMs(listOf(100, 120))!!, 0.001)
        assertNull(ConfigSpeedTest.pingMs(emptyList()))
    }

    @Test
    fun estimate_scalesWithConfigCount() {
        val one = ConfigSpeedTest.estimate(1)
        assertEquals(
            ConfigSpeedTest.DOWNLOAD_MAX_BYTES + ConfigSpeedTest.UPLOAD_MAX_BYTES,
            one.maxBytesPerConfig,
        )
        assertEquals(one.maxBytesPerConfig, one.maxTotalBytes)
        val fifty = ConfigSpeedTest.estimate(50)
        assertEquals(one.maxBytesPerConfig * 50, fifty.maxTotalBytes)
        assertEquals(one.approxSecondsPerConfig * 50L, fifty.approxTotalSeconds)
        assertEquals(0, ConfigSpeedTest.estimate(0).maxTotalBytes)
    }

    private fun entry(
        id: String,
        testedAt: Long,
        download: Double?,
        upload: Double?,
        ping: Double?,
    ) = ConfigSpeedTest.Entry(
        id = id,
        guid = "guid-$id",
        configName = "Config $id",
        subscriptionName = "My Host",
        protocol = "VLESS",
        server = "example.com:443",
        network = "ws",
        security = "tls",
        testedAtMillis = testedAt,
        pingMs = ping,
        downloadMbps = download,
        uploadMbps = upload,
        exitIp = "203.0.113.7",
        isp = "Example ISP",
        country = "DE",
        city = "Frankfurt",
        downloadBytes = 20_000_000,
        uploadBytes = 8_000_000,
        error = if (download == null) "Tunnel did not reach the speed test server" else null,
    )

    @Test
    fun history_roundtripsThroughTheStoredForm() {
        val history = listOf(
            entry("a", 1_700_000_000_000, 42.5, 12.25, 98.0),
            entry("b", 1_700_000_100_000, null, null, null),
        )
        val restored = ConfigSpeedTest.parseHistory(ConfigSpeedTest.serializeHistory(history))
        assertEquals(history, restored)
        assertEquals(emptyList<ConfigSpeedTest.Entry>(), ConfigSpeedTest.parseHistory(null))
        assertEquals(emptyList<ConfigSpeedTest.Entry>(), ConfigSpeedTest.parseHistory("garbage"))
    }

    @Test
    fun history_sortsForComparisonWithFailuresLast() {
        val history = listOf(
            entry("slow", 300, 10.0, 30.0, 200.0),
            entry("fast", 100, 90.0, 5.0, 50.0),
            entry("dead", 200, null, null, null),
        )
        assertEquals(
            listOf("slow", "dead", "fast"),
            ConfigSpeedTest.sorted(history, ConfigSpeedTest.Sort.NEWEST).map { it.id },
        )
        assertEquals(
            listOf("fast", "slow", "dead"),
            ConfigSpeedTest.sorted(history, ConfigSpeedTest.Sort.DOWNLOAD).map { it.id },
        )
        assertEquals(
            listOf("slow", "fast", "dead"),
            ConfigSpeedTest.sorted(history, ConfigSpeedTest.Sort.UPLOAD).map { it.id },
        )
        assertEquals(
            listOf("fast", "slow", "dead"),
            ConfigSpeedTest.sorted(history, ConfigSpeedTest.Sort.PING).map { it.id },
        )
    }

    @Test
    fun exitInfo_parsesCloudflareMetaAndIpApiAndTrace() {
        val meta = ConfigSpeedTest.parseExitInfo(
            """{"clientIp": "203.0.113.7", "asOrganization": "Example ISP",
                "country": "DE", "city": "Frankfurt", "colo": "FRA"}"""
        )
        assertEquals("203.0.113.7", meta?.ip)
        assertEquals("Example ISP", meta?.isp)
        assertEquals("DE", meta?.country)
        assertEquals("Frankfurt", meta?.city)

        val ipApi = ConfigSpeedTest.parseExitInfo(
            """{"ip": "198.51.100.9", "organization": "Other ISP", "country_code": "NL"}"""
        )
        assertEquals("198.51.100.9", ipApi?.ip)
        assertEquals("Other ISP", ipApi?.isp)
        assertEquals("NL", ipApi?.country)

        val trace = ConfigSpeedTest.parseTrace("fl=1\nip=192.0.2.4\nloc=FR\n")
        assertEquals("192.0.2.4", trace?.ip)
        assertEquals("FR", trace?.country)

        assertNull(ConfigSpeedTest.parseExitInfo("not json"))
        assertNull(ConfigSpeedTest.parseTrace("fl=1\n"))
        assertTrue(ConfigSpeedTest.parseExitInfo("""{"country": "DE"}""") != null)
    }
}
