package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** SaeidNG: shrink guard, smart-select scoring, and Iran preset rules. */
class SaeidNgLogicTest {

    @Test
    fun shrinkGuard_rejectsEmptyAndGarbage() {
        assertFalse(SubscriptionGuard.accept(oldCount = 100, newCount = 0))
        assertFalse(SubscriptionGuard.accept(oldCount = 0, newCount = 0))
        assertFalse(SubscriptionGuard.accept(oldCount = 5, newCount = -1))
    }

    @Test
    fun shrinkGuard_rejectsSharpShrinkOfLargeSubscription() {
        assertFalse(SubscriptionGuard.accept(oldCount = 100, newCount = 49))
        assertFalse(SubscriptionGuard.accept(oldCount = 11, newCount = 5))
        assertTrue(SubscriptionGuard.accept(oldCount = 100, newCount = 50))
        assertTrue(SubscriptionGuard.accept(oldCount = 100, newCount = 120))
    }

    @Test
    fun shrinkGuard_allowsSmallSubscriptionToShrink() {
        assertTrue(SubscriptionGuard.accept(oldCount = 10, newCount = 1))
        assertTrue(SubscriptionGuard.accept(oldCount = 0, newCount = 3))
    }

    private fun candidate(
        guid: String,
        delay: Long,
        family: ProtocolFamily,
        winner: Boolean = false
    ) = SmartSelect.Candidate(guid, delay, family, winner)

    @Test
    fun healthScore_delayDominatesAndFailureRanksLast() {
        val fast = candidate("a", 100, ProtocolFamily.PLAIN_TCP)
        val slow = candidate("b", 900, ProtocolFamily.REALITY_TLS)
        val untested = candidate("c", 0, ProtocolFamily.TLS)
        val failed = candidate("d", -1, ProtocolFamily.REALITY_TLS)
        val ranked = SmartSelect.rank(listOf(failed, slow, untested, fast))
        assertEquals(listOf("a", "c", "b", "d"), ranked.map { it.guid })
    }

    @Test
    fun healthScore_suspectedFamiliesAreDeprioritized() {
        val udp = candidate("udp", 100, ProtocolFamily.UDP)
        val tls = candidate("tls", 300, ProtocolFamily.TLS)
        assertEquals("udp", SmartSelect.rank(listOf(tls, udp)).first().guid)
        assertEquals(
            "tls",
            SmartSelect.rank(listOf(tls, udp), udpSuspected = true).first().guid
        )
        val plain = candidate("plain", 100, ProtocolFamily.PLAIN_TCP)
        assertEquals(
            "tls",
            SmartSelect.rank(listOf(tls, plain), plainSuspected = true).first().guid
        )
    }

    @Test
    fun healthScore_lastWinnerGetsHeadStart() {
        val winner = candidate("w", 300, ProtocolFamily.TLS, winner = true)
        val other = candidate("o", 250, ProtocolFamily.TLS)
        assertEquals("w", SmartSelect.rank(listOf(other, winner)).first().guid)
    }

    @Test
    fun winner_ignoresFailuresAndUntested() {
        val candidates = listOf(
            candidate("a", -1, ProtocolFamily.TLS),
            candidate("b", 0, ProtocolFamily.TLS),
            candidate("c", 400, ProtocolFamily.TLS),
            candidate("d", 200, ProtocolFamily.TLS)
        )
        assertEquals("d", SmartSelect.winner(candidates)?.guid)
        assertNull(SmartSelect.winner(candidates.take(2)))
    }

    @Test
    fun familyOf_classifiesTransports() {
        fun profile(type: EConfigType, network: String? = null, security: String? = null) =
            ProfileItem.create(type).apply {
                this.network = network
                this.security = security
            }
        assertEquals(
            ProtocolFamily.REALITY_TLS,
            SmartSelect.familyOf(profile(EConfigType.VLESS, "tcp", "reality"))
        )
        assertEquals(
            ProtocolFamily.TLS,
            SmartSelect.familyOf(profile(EConfigType.VLESS, "ws", "tls"))
        )
        assertEquals(
            ProtocolFamily.PLAIN_TCP,
            SmartSelect.familyOf(profile(EConfigType.SHADOWSOCKS))
        )
        assertEquals(
            ProtocolFamily.UDP,
            SmartSelect.familyOf(profile(EConfigType.WIREGUARD))
        )
        assertEquals(
            ProtocolFamily.UDP,
            SmartSelect.familyOf(profile(EConfigType.VMESS, "kcp", "tls"))
        )
        assertEquals(
            ProtocolFamily.OTHER,
            SmartSelect.familyOf(profile(EConfigType.POLICYGROUP))
        )
    }

    @Test
    fun iranPreset_iranDirectRestProxy() {
        val rules = IranPreset.rules(IranPreset.MODE_IRAN)!!
        val directDomains = rules.filter { it.outboundTag == AppConfig.TAG_DIRECT }
            .flatMap { it.domain.orEmpty() }
        val directIps = rules.filter { it.outboundTag == AppConfig.TAG_DIRECT }
            .flatMap { it.ip.orEmpty() }
        assertTrue("domain:ir" in directDomains)
        assertTrue("geosite:category-ir" in directDomains)
        assertTrue("geoip:ir" in directIps)
        assertTrue(AppConfig.GEOIP_PRIVATE in directIps)
        // The catch-all proxy rule is last, so direct rules win first.
        assertEquals(AppConfig.TAG_PROXY, rules.last().outboundTag)
        assertEquals("0-65535", rules.last().port)
    }

    @Test
    fun iranPreset_globalOnlyLanDirect() {
        val rules = IranPreset.rules(IranPreset.MODE_GLOBAL)!!
        val directDomains = rules.filter { it.outboundTag == AppConfig.TAG_DIRECT }
            .flatMap { it.domain.orEmpty() }
        assertFalse("domain:ir" in directDomains)
        assertTrue(AppConfig.GEOSITE_PRIVATE in directDomains)
        assertEquals(AppConfig.TAG_PROXY, rules.last().outboundTag)
    }

    @Test
    fun iranPreset_unsetModeKeepsUserRules() {
        assertNull(IranPreset.rules(null))
        assertNull(IranPreset.rules(""))
        assertNull(IranPreset.rules("something-else"))
    }

    @Test
    fun iranPreset_ownModeKeepsUserRulesExactly() {
        // «روتینگ خودم» injects no generated rules, exactly like unset, so
        // config generation falls back to the user's stored rulesets.
        assertNull(IranPreset.rules(IranPreset.MODE_OWN))
        assertEquals(IranPreset.rules(null), IranPreset.rules(IranPreset.MODE_OWN))
    }

    @Test
    fun iranPreset_normalizeDefaultsToOwn() {
        assertEquals(IranPreset.MODE_OWN, IranPreset.normalize(null))
        assertEquals(IranPreset.MODE_OWN, IranPreset.normalize(""))
        assertEquals(IranPreset.MODE_OWN, IranPreset.normalize("something-else"))
        assertEquals(IranPreset.MODE_OWN, IranPreset.normalize(IranPreset.MODE_OWN))
        // Modes stored by 2.4.6.3 keep their meaning.
        assertEquals(IranPreset.MODE_IRAN, IranPreset.normalize(IranPreset.MODE_IRAN))
        assertEquals(IranPreset.MODE_GLOBAL, IranPreset.normalize(IranPreset.MODE_GLOBAL))
    }

    @Test
    fun iranPreset_cycleReturnsToOwn() {
        assertEquals(IranPreset.MODE_IRAN, IranPreset.next(IranPreset.MODE_OWN))
        assertEquals(IranPreset.MODE_GLOBAL, IranPreset.next(IranPreset.MODE_IRAN))
        assertEquals(IranPreset.MODE_OWN, IranPreset.next(IranPreset.MODE_GLOBAL))
        // Unset cycles like own, and a full cycle restores the user's rules.
        assertEquals(IranPreset.MODE_IRAN, IranPreset.next(null))
        val cycled = IranPreset.next(IranPreset.next(IranPreset.next(null)))
        assertEquals(IranPreset.MODE_OWN, cycled)
        assertNull(IranPreset.rules(cycled))
    }
}
