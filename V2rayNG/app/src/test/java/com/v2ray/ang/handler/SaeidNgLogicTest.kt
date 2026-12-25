package com.v2ray.ang.handler

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.util.JsonUtil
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

    @Test
    fun directExceptions_normalizeDomains() {
        assertEquals("example.com", DirectExceptions.normalize("example.com"))
        assertEquals("example.com", DirectExceptions.normalize("  EXAMPLE.com. "))
        assertEquals("sub.example.com", DirectExceptions.normalize("domain:sub.example.com"))
        assertEquals("example.com", DirectExceptions.normalize("https://example.com/some/path?x=1"))
        assertEquals("example.com", DirectExceptions.normalize("*.example.com"))
        assertEquals("example.com", DirectExceptions.normalize("example.com:8443"))
        assertEquals("full:example.com", DirectExceptions.normalize("full:Example.COM"))
        assertEquals("keyword:bank", DirectExceptions.normalize("keyword:Bank"))
        assertEquals("geosite:category-ir", DirectExceptions.normalize("geosite:category-ir"))
    }

    @Test
    fun directExceptions_normalizeIps() {
        assertEquals("1.2.3.4", DirectExceptions.normalize("1.2.3.4"))
        assertEquals("1.2.3.0/24", DirectExceptions.normalize("1.2.3.0/24"))
        assertEquals("192.168.1.9", DirectExceptions.normalize("۱۹۲.۱۶۸.۱.۹"))
        assertEquals("2001:db8::1", DirectExceptions.normalize("[2001:DB8::1]"))
        assertEquals("2001:db8::/32", DirectExceptions.normalize("2001:db8::/32"))
        assertEquals("geoip:ir", DirectExceptions.normalize("geoip:ir"))
    }

    @Test
    fun directExceptions_rejectInvalid() {
        assertNull(DirectExceptions.normalize(""))
        assertNull(DirectExceptions.normalize("not a domain"))
        assertNull(DirectExceptions.normalize("999.1.1.1"))
        assertNull(DirectExceptions.normalize("1.2.3.0/33"))
        assertNull(DirectExceptions.normalize("2001:db8::/129"))
        assertNull(DirectExceptions.normalize("example.com/24"))
        assertNull(DirectExceptions.normalize("-bad-.com"))
        assertNull(DirectExceptions.normalize("http://"))
    }

    @Test
    fun directExceptions_normalizeWildcardsAndRanges() {
        assertEquals("192.168.14.0/24", DirectExceptions.normalize("192.168.14.*"))
        assertEquals("192.168.0.0/16", DirectExceptions.normalize("192.168.*.*"))
        assertEquals("192.0.0.0/8", DirectExceptions.normalize("192.*.*.*"))
        assertEquals("0.0.0.0/0", DirectExceptions.normalize("*.*.*.*"))
        assertEquals("example.com", DirectExceptions.normalize("*.*.example.com"))
        assertEquals(
            "regexp:^sub\\.[^.]+\\.example\\.com$",
            DirectExceptions.normalize("sub.*.example.com")
        )
        assertEquals(
            "192.168.14.1-192.168.14.254",
            DirectExceptions.normalize("192.168.14.1-192.168.14.254")
        )
        assertEquals(
            "192.168.14.1-192.168.14.254",
            DirectExceptions.normalize("192.168.14.1-254")
        )
        assertEquals(
            "192.168.14.1-192.168.14.254",
            DirectExceptions.normalize("۱۹۲.۱۶۸.۱۴.۱-۱۹۲.۱۶۸.۱۴.۲۵۴")
        )
        assertNull(DirectExceptions.normalize("192.*.14.*"))
        assertNull(DirectExceptions.normalize("192.168.14.254-192.168.14.1"))
        assertNull(DirectExceptions.normalize("example.*"))
        assertNull(DirectExceptions.normalize("999.168.14.*"))
    }

    @Test
    fun directExceptions_rangeExpandsToCidrsInRules() {
        val rules = DirectExceptions.rules(
            listOf("192.168.14.*", "192.168.14.1-192.168.14.254", "*.example.com")
        )
        assertEquals(listOf("domain:example.com"), rules[0].domain)
        // The /24 from the wildcard covers the expanded range pieces; both
        // forms are present because entries are kept as the user wrote them.
        assertTrue("192.168.14.0/24" in rules[1].ip.orEmpty())
        assertTrue("192.168.14.128/26" in rules[1].ip.orEmpty())
        assertTrue("192.168.14.1/32" in rules[1].ip.orEmpty())
        assertTrue(rules[1].ip.orEmpty().none { '-' in it || '*' in it })
        val stored = DirectExceptions.serialize(
            DirectExceptions.parse("192.168.14.*\n192.168.14.1-254\nsub.*.example.com")
        )
        assertEquals(
            listOf("192.168.14.0/24", "192.168.14.1-192.168.14.254", "regexp:^sub\\.[^.]+\\.example\\.com$"),
            DirectExceptions.parse(stored)
        )
    }

    @Test
    fun directExceptions_parseSerializeRoundTrip() {
        val stored = "example.com\n1.2.3.0/24\nEXAMPLE.com\ngarbage entry\n"
        val entries = DirectExceptions.parse(stored)
        assertEquals(listOf("example.com", "1.2.3.0/24"), entries)
        assertEquals(entries, DirectExceptions.parse(DirectExceptions.serialize(entries)))
        assertEquals(emptyList<String>(), DirectExceptions.parse(null))
    }

    @Test
    fun directExceptions_rulesAreDirectAndSplitByKind() {
        val rules = DirectExceptions.rules(
            listOf("example.com", "full:exact.example.org", "1.2.3.4", "1.2.3.0/24", "geoip:ir")
        )
        assertEquals(2, rules.size)
        assertTrue(rules.all { it.outboundTag == AppConfig.TAG_DIRECT && it.enabled })
        assertEquals(listOf("domain:example.com", "full:exact.example.org"), rules[0].domain)
        assertEquals(listOf("1.2.3.4", "1.2.3.0/24", "geoip:ir"), rules[1].ip)
        assertTrue(DirectExceptions.rules(emptyList()).isEmpty())
    }

    @Test
    fun subscriptionAutoUpdate_masterSwitchGatesBackgroundOnly() {
        // Master off: nothing schedules and no background (forced) start runs,
        // whatever the per-subscription flag says.
        assertFalse(SubscriptionAutoUpdate.maySchedule(masterEnabled = false, subscriptionAutoUpdate = true))
        assertFalse(SubscriptionAutoUpdate.maySchedule(masterEnabled = false, subscriptionAutoUpdate = false))
        assertFalse(SubscriptionAutoUpdate.mayRun(masterEnabled = false, forcedUpdate = true))
        // Manual starts are never forced and always run.
        assertTrue(SubscriptionAutoUpdate.mayRun(masterEnabled = false, forcedUpdate = false))
        assertTrue(SubscriptionAutoUpdate.mayRun(masterEnabled = true, forcedUpdate = false))
        // Master on: the per-subscription flag decides again.
        assertTrue(SubscriptionAutoUpdate.maySchedule(masterEnabled = true, subscriptionAutoUpdate = true))
        assertFalse(SubscriptionAutoUpdate.maySchedule(masterEnabled = true, subscriptionAutoUpdate = false))
        assertTrue(SubscriptionAutoUpdate.mayRun(masterEnabled = true, forcedUpdate = true))
    }

    @Test
    fun directExceptions_disabledListInjectsNothing() {
        val entries = listOf("example.com", "192.168.14.*")
        assertTrue(DirectExceptions.rules(entries, enabled = false).isEmpty())
        assertEquals(2, DirectExceptions.rules(entries, enabled = true).size)
        // The entries themselves survive being switched off (stored normalized).
        assertEquals(
            listOf("example.com", "192.168.14.0/24"),
            DirectExceptions.parse(DirectExceptions.serialize(entries))
        )
    }

    private fun flattenedSettings(config: String, index: Int = 0): JsonObject {
        val json = JsonParser.parseString(config).asJsonObject
        LegacyOutboundFlattener.flattenConfig(json)
        return json.getAsJsonArray("outbounds")[index].asJsonObject.getAsJsonObject("settings")
    }

    @Test
    fun legacyOutbound_vlessVnextFlattensAndAddsEncryptionNone() {
        val settings = flattenedSettings(
            """{"outbounds":[{"protocol":"vless","tag":"proxy","settings":{"vnext":[{"address":"example.test","port":443,"users":[{"id":"11111111-2222-3333-4444-555555555555","flow":"xtls-rprx-vision"}]}]}}]}"""
        )
        assertEquals("example.test", settings.get("address").asString)
        assertEquals(443, settings.get("port").asInt)
        assertEquals("11111111-2222-3333-4444-555555555555", settings.get("id").asString)
        assertEquals("xtls-rprx-vision", settings.get("flow").asString)
        assertEquals("none", settings.get("encryption").asString)
        assertFalse(settings.has("vnext"))
    }

    @Test
    fun legacyOutbound_shadowsocksAndTrojanServersFlatten() {
        val ss = flattenedSettings(
            """{"outbounds":[{"protocol":"shadowsocks","settings":{"servers":[{"address":"s.test","port":8388,"method":"aes-256-gcm","password":"pw"}]}}]}"""
        )
        assertEquals("s.test", ss.get("address").asString)
        assertEquals("aes-256-gcm", ss.get("method").asString)
        assertFalse(ss.has("servers"))
        val trojan = flattenedSettings(
            """{"outbounds":[{"protocol":"trojan","settings":{"servers":[{"address":"t.test","port":443,"password":"secret"}]}}]}"""
        )
        assertEquals("secret", trojan.get("password").asString)
        assertFalse(trojan.has("servers"))
    }

    @Test
    fun legacyOutbound_flatFieldWinsAndFlatConfigUnchanged() {
        val settings = flattenedSettings(
            """{"outbounds":[{"protocol":"vless","settings":{"address":"flat.test","encryption":"mlkem768x25519plus.native.0rtt.abc","vnext":[{"address":"nested.test","port":8443,"users":[{"id":"uuid","level":8}]}]}}]}"""
        )
        assertEquals("flat.test", settings.get("address").asString)
        assertEquals(8443, settings.get("port").asInt)
        assertEquals(8, settings.get("level").asInt)
        assertEquals("mlkem768x25519plus.native.0rtt.abc", settings.get("encryption").asString)
        // Hysteria2 is already flat and must pass through untouched.
        val hy2 = flattenedSettings(
            """{"outbounds":[{"protocol":"hysteria","settings":{"address":"h.test","port":443}}]}"""
        )
        assertEquals("h.test", hy2.get("address").asString)
        assertEquals(2, hy2.size())
    }

    private fun sub(guid: String, remarks: String, category: String? = null, url: String = "") =
        SubscriptionCache(guid, SubscriptionItem(remarks = remarks, url = url, category = category))

    @Test
    fun categories_normalizeTrimsAndRejectsBlank() {
        assertEquals("Cloudflare Subs", SubscriptionCategories.normalize("  Cloudflare   Subs "))
        assertNull(SubscriptionCategories.normalize("   "))
        assertNull(SubscriptionCategories.normalize(null))
    }

    @Test
    fun categories_seedPresetsOnceOnly() {
        assertEquals(SubscriptionCategories.PRESETS, SubscriptionCategories.seed(emptyList(), seeded = false))
        // Already seeded: deleting every preset must not bring them back.
        assertEquals(emptyList<String>(), SubscriptionCategories.seed(emptyList(), seeded = true))
        // Stored categories (as a script-written backup could hold) are kept, presets not added.
        assertEquals(listOf("Mine"), SubscriptionCategories.seed(listOf("Mine"), seeded = false))
    }

    @Test
    fun categories_crudKeepsOrderAndRefusesDuplicates() {
        var categories = SubscriptionCategories.add(emptyList(), "Cloudflare Subs")
        categories = SubscriptionCategories.add(categories, "My Host")
        categories = SubscriptionCategories.add(categories, "cloudflare subs")
        categories = SubscriptionCategories.add(categories, "  ")
        assertEquals(listOf("Cloudflare Subs", "My Host"), categories)

        categories = SubscriptionCategories.rename(categories, "My Host", "My Server")
        assertEquals(listOf("Cloudflare Subs", "My Server"), categories)
        // Renaming onto another category's name, ignoring case, changes nothing; recasing itself is fine.
        assertEquals(categories, SubscriptionCategories.rename(categories, "My Server", "cloudflare SUBS"))
        assertEquals(
            listOf("Cloudflare Subs", "MY SERVER"),
            SubscriptionCategories.rename(categories, "My Server", "MY SERVER")
        )

        assertEquals(listOf("Cloudflare Subs"), SubscriptionCategories.remove(categories, "My Server"))
    }

    @Test
    fun categories_groupOrdersSectionsAndKeepsUncategorizedLast() {
        val subs = listOf(
            sub("1", "one", category = "My Host"),
            sub("2", "two"),
            sub("3", "three", category = "Cloudflare Subs"),
            sub("4", "four", category = "Restored Only"),
            sub("5", "five", category = "My Host"),
        )
        val sections = SubscriptionCategories.group(listOf("Cloudflare Subs", "Empty", "My Host"), subs)
        assertEquals(
            listOf("Cloudflare Subs", "Empty", "My Host", "Restored Only", null),
            sections.map { it.category }
        )
        assertEquals(listOf("1", "5"), sections[2].subscriptions.map { it.guid })
        assertEquals(listOf("2"), sections.last().subscriptions.map { it.guid })
        // No uncategorized subscriptions, no uncategorized section.
        assertTrue(SubscriptionCategories.group(emptyList(), subs.filter { it.subscription.category != null })
            .none { it.category == null })
    }

    @Test
    fun categories_searchMatchesNameUrlAndCategoryAcrossSections() {
        val cf = sub("1", "Alpha", category = "Cloudflare Subs", url = "https://example.com/a")
        val host = sub("2", "Beta", category = "My Host", url = "https://example.org/b")
        assertTrue(SubscriptionCategories.matches(cf, "cloudflare"))
        assertTrue(SubscriptionCategories.matches(cf, "alpha example.com"))
        assertTrue(SubscriptionCategories.matches(host, "MY host"))
        assertTrue(SubscriptionCategories.matches(host, "  "))
        assertFalse(SubscriptionCategories.matches(cf, "beta"))
        assertFalse(SubscriptionCategories.matches(cf, "alpha my"))
    }

    @Test
    fun categories_moveSwapsWithNeighbourAndStopsAtTheEnds() {
        val categories = listOf("Cloudflare Subs", "My Host", "Free Subs")
        assertEquals(
            listOf("My Host", "Cloudflare Subs", "Free Subs"),
            SubscriptionCategories.move(categories, "My Host", -1)
        )
        assertEquals(
            listOf("Cloudflare Subs", "Free Subs", "My Host"),
            SubscriptionCategories.move(categories, "My Host", 1)
        )
        // Already at that end, or not there: unchanged.
        assertEquals(categories, SubscriptionCategories.move(categories, "Cloudflare Subs", -1))
        assertEquals(categories, SubscriptionCategories.move(categories, "Free Subs", 1))
        assertEquals(categories, SubscriptionCategories.move(categories, "Nope", -1))
    }

    @Test
    fun categories_reorderedOrderSurvivesTheStoredRoundtripAndUncategorizedStaysLast() {
        val subs = listOf(
            sub("1", "one", category = "My Host"),
            sub("2", "two"),
            sub("3", "three", category = "Restored Only"),
        )
        // A category found only on a subscription is shown after the created ones; moving it
        // stores the whole shown order, so it joins the list where it was shown.
        val shown = SubscriptionCategories.orderedNames(listOf("Cloudflare Subs", "My Host"), subs)
        assertEquals(listOf("Cloudflare Subs", "My Host", "Restored Only"), shown)
        val moved = SubscriptionCategories.move(shown, "Restored Only", -1)
        // The stored form is the JSON array backup/restore carries: order comes back exactly.
        val restored = SubscriptionCategories.parse(SubscriptionCategories.serialize(moved))
        assertEquals(listOf("Cloudflare Subs", "Restored Only", "My Host"), restored)
        assertEquals(
            listOf("Cloudflare Subs", "Restored Only", "My Host", null),
            SubscriptionCategories.group(restored, subs).map { it.category }
        )
    }

    @Test
    fun categories_hiddenOnesGetNoTopTabAndTheStateRoundtrips() {
        val subs = listOf(
            sub("", "All"),
            sub("1", "one", category = "Suspended CF Subs"),
            sub("2", "two", category = "My Host"),
            sub("3", "three"),
        )
        var hidden = SubscriptionCategories.withHidden(emptyList(), "Suspended CF Subs", hide = true)
        // Hiding again, or showing what is shown, changes nothing; uncategorized never hides.
        assertEquals(hidden, SubscriptionCategories.withHidden(hidden, "Suspended CF Subs", hide = true))
        assertFalse(SubscriptionCategories.isHidden(hidden, null))
        assertTrue(SubscriptionCategories.isHidden(hidden, "Suspended CF Subs"))
        // The "All" pseudo-subscription and uncategorized subscriptions keep their tabs.
        assertEquals(
            listOf("", "2", "3"),
            SubscriptionCategories.visibleSubscriptions(subs, hidden).map { it.guid }
        )
        // The stored form is the JSON array backup/restore carries.
        hidden = SubscriptionCategories.parse(SubscriptionCategories.serialize(hidden))
        assertEquals(listOf("Suspended CF Subs"), hidden)
        hidden = SubscriptionCategories.withHidden(hidden, "Suspended CF Subs", hide = false)
        assertEquals(subs.map { it.guid }, SubscriptionCategories.visibleSubscriptions(subs, hidden).map { it.guid })
    }

    @Test
    fun categories_tabOrderFollowsCategoryOrderWithUncategorizedLastAndHiddenExcluded() {
        // Stored (SUB_IDS) order interleaves the categories; the tabs must not.
        val subs = listOf(
            sub("", "All"),
            sub("host1", "host one", category = "My Host"),
            sub("cf1", "cf one", category = "Cloudflare Subs"),
            sub("free1", "free one", category = "Free Subs"),
            sub("cf2", "cf two", category = "Cloudflare Subs"),
            sub("host2", "host two", category = "My Host"),
            sub("plain", "plain"),
            sub("suspended", "suspended", category = "Suspended CF Subs"),
            sub("restored", "restored", category = "Restored Only"),
        )
        val categories = listOf("Cloudflare Subs", "My Host", "Empty", "Free Subs", "Suspended CF Subs")
        // "All" keeps the front, then each category's subscriptions in stored
        // order, a category found only on a subscription after the created
        // ones, uncategorized last; the hidden category and the empty one
        // contribute no tab.
        assertEquals(
            listOf("", "cf1", "cf2", "host1", "host2", "free1", "restored", "plain"),
            SubscriptionCategories.tabSubscriptions(categories, subs, listOf("Suspended CF Subs"))
                .map { it.guid }
        )
        // Reordering the categories reorders the tabs the same way.
        val reordered = SubscriptionCategories.move(categories, "My Host", -1)
        assertEquals(
            listOf("", "host1", "host2", "cf1", "cf2", "free1", "restored", "plain"),
            SubscriptionCategories.tabSubscriptions(reordered, subs, listOf("Suspended CF Subs"))
                .map { it.guid }
        )
        // Changing a subscription's category moves its tab into that
        // category's block, at its stored-order place inside the block.
        val recategorized = subs.map {
            if (it.guid == "cf1") it.copy(subscription = it.subscription.copy(category = "Free Subs")) else it
        }
        assertEquals(
            listOf("", "cf2", "host1", "host2", "cf1", "free1", "restored", "plain"),
            SubscriptionCategories.tabSubscriptions(categories, recategorized, listOf("Suspended CF Subs"))
                .map { it.guid }
        )
        // Without "All" and without categories, the stored order stands.
        assertEquals(
            listOf("host1", "cf1"),
            SubscriptionCategories.tabSubscriptions(emptyList(), subs.subList(1, 3), emptyList())
                .map { it.guid }
        )
    }

    @Test
    fun categories_hisCategoryOrderPutsMyHostTabsFirst() {
        // His set as reported: My Host moved to the top of the category list,
        // its five subscriptions first in the tabs, Default (Free Subs) after
        // the Cloudflare block, uncategorized last — whatever the stored
        // subscription order interleaves them as.
        val categories = listOf("My Host", "Cloudflare Subs", "Free Subs", "Suspended CF Subs")
        val subs = listOf(
            sub("default", "Default", category = "Free Subs"),
            sub("cf1", "cf one", category = "Cloudflare Subs"),
            sub("smdb", "Saeid Smdb", category = "My Host"),
            sub("plain1", "plain one"),
            sub("yakamoz", "Saeid_yakamoz", category = "My Host"),
            sub("suspended", "suspended one", category = "Suspended CF Subs"),
            sub("sanaei", "Sanaei", category = "My Host"),
            sub("cf2", "cf two", category = "Cloudflare Subs"),
            sub("hnova", "Saeid h.nova", category = "My Host"),
            sub("import", "import sub", category = "My Host"),
            sub("plain2", "plain two"),
        )
        assertEquals(
            listOf(
                "smdb", "yakamoz", "sanaei", "hnova", "import",
                "cf1", "cf2", "default", "suspended", "plain1", "plain2",
            ),
            SubscriptionCategories.tabSubscriptions(categories, subs, emptyList()).map { it.guid }
        )
        assertEquals(
            listOf("My Host", "Cloudflare Subs", "Free Subs", "Suspended CF Subs", null),
            SubscriptionCategories.group(categories, subs).map { it.category }
        )
    }

    @Test
    fun categories_tabShadesAlternatePerCategoryBlock() {
        // His category set in tab order: My Host block, Cloudflare block,
        // Free Subs, Suspended, then uncategorized — one shade per block,
        // alternating, with "All" unshaded at the front.
        val categories = listOf("My Host", "Cloudflare Subs", "Free Subs", "Suspended CF Subs")
        val subs = listOf(
            sub("", "All"),
            sub("default", "Default", category = "Free Subs"),
            sub("cf1", "cf one", category = "Cloudflare Subs"),
            sub("smdb", "Saeid Smdb", category = "My Host"),
            sub("plain1", "plain one"),
            sub("yakamoz", "Saeid_yakamoz", category = "MY  host"),
            sub("suspended", "suspended one", category = "Suspended CF Subs"),
            sub("cf2", "cf two", category = "Cloudflare Subs"),
            sub("plain2", "plain two"),
        )
        val tabs = SubscriptionCategories.tabSubscriptions(categories, subs, emptyList())
        assertEquals(
            listOf("", "smdb", "yakamoz", "cf1", "cf2", "default", "suspended", "plain1", "plain2"),
            tabs.map { it.guid }
        )
        assertEquals(
            listOf(-1, 0, 0, 1, 1, 0, 1, 0, 0),
            SubscriptionCategories.tabCategoryShades(tabs)
        )
        // A hidden category consumes no shade: the visible blocks still
        // alternate (Cloudflare hidden, Free Subs takes the darker shade).
        val visibleTabs = SubscriptionCategories.tabSubscriptions(
            categories, subs, listOf("Cloudflare Subs")
        )
        assertEquals(
            listOf(-1, 0, 0, 1, 0, 1, 1),
            SubscriptionCategories.tabCategoryShades(visibleTabs)
        )
        // No categories at all: one uncategorized block, one shade.
        val plainTabs = SubscriptionCategories.tabSubscriptions(
            emptyList(), listOf(sub("a", "a"), sub("b", "b")), emptyList()
        )
        assertEquals(listOf(0, 0), SubscriptionCategories.tabCategoryShades(plainTabs))
        assertEquals(emptyList<Int>(), SubscriptionCategories.tabCategoryShades(emptyList()))
    }

    @Test
    fun categories_caseAndWhitespaceVariantsJoinTheCreatedCategory() {
        // A spelling variant on a subscription, or in the stored list itself,
        // is the same category: it must not form its own section after the
        // created ones, in the list or in the tabs.
        val categories = listOf("  my   HOST ", "Cloudflare Subs", "free subs")
        val subs = listOf(
            sub("default", "Default", category = "Free Subs"),
            sub("cf", "cf one", category = "cloudflare  subs"),
            sub("smdb", "Saeid Smdb", category = "My Host"),
            sub("yakamoz", "Saeid_yakamoz", category = "MY  host"),
            sub("plain", "plain"),
        )
        val sections = SubscriptionCategories.group(categories, subs)
        // The stored spelling (normalized) names the section, variants merged.
        assertEquals(listOf("my HOST", "Cloudflare Subs", "free subs", null), sections.map { it.category })
        assertEquals(listOf("smdb", "yakamoz"), sections[0].subscriptions.map { it.guid })
        assertEquals(
            listOf("smdb", "yakamoz", "cf", "default", "plain"),
            SubscriptionCategories.tabSubscriptions(categories, subs, emptyList()).map { it.guid }
        )
        // Hidden and collapsed match the same way, in either spelling.
        assertTrue(SubscriptionCategories.isHidden(listOf("MY HOST"), "my  host"))
        assertEquals(
            listOf("smdb", "yakamoz", "default", "plain"),
            SubscriptionCategories.tabSubscriptions(categories, subs, listOf(" Cloudflare   SUBS "))
                .map { it.guid }
        )
        assertEquals(
            emptyList<String>(),
            SubscriptionCategories.withHidden(listOf("my host"), "My Host", hide = false)
        )
        assertTrue(SubscriptionCategories.isCollapsed(listOf("my host"), "My Host"))
        assertTrue(SubscriptionCategories.same(" My  Host ", "my host"))
        assertFalse(SubscriptionCategories.same("My Host", null))
        assertTrue(SubscriptionCategories.same(null, "  "))
    }

    @Test
    fun categories_collapsedStateRoundtripsIncludingUncategorized() {
        var collapsed = SubscriptionCategories.withCollapsed(emptyList(), "Free Subs", collapse = true)
        collapsed = SubscriptionCategories.withCollapsed(collapsed, null, collapse = true)
        assertTrue(SubscriptionCategories.isCollapsed(collapsed, "Free Subs"))
        assertTrue(SubscriptionCategories.isCollapsed(collapsed, null))
        assertFalse(SubscriptionCategories.isCollapsed(collapsed, "My Host"))
        // The stored form is the JSON array backup/restore carries; "" (uncategorized) survives.
        val restored = SubscriptionCategories.parseCollapsed(SubscriptionCategories.serialize(collapsed))
        assertEquals(listOf("Free Subs", ""), restored)
        assertEquals(emptyList<String>(), SubscriptionCategories.parseCollapsed(null))
        assertEquals(emptyList<String>(), SubscriptionCategories.parseCollapsed("not json"))
        collapsed = SubscriptionCategories.withCollapsed(restored, "Free Subs", collapse = false)
        assertEquals(listOf(""), collapsed)
    }

    @Test
    fun categories_backupRoundtripKeepsAssignmentAndList() {
        // The backup stores each subscription as its JSON and the category list as a JSON array;
        // both must come back exactly, and a pre-category backup must still read.
        val item = SubscriptionItem(remarks = "Alpha", url = "https://example.com", category = "Cloudflare Subs")
        val restored = JsonUtil.fromJsonSafe(JsonUtil.toJson(item), SubscriptionItem::class.java)
        assertEquals("Cloudflare Subs", restored?.category)
        assertEquals("Alpha", restored?.remarks)

        val old = JsonUtil.fromJsonSafe(
            """{"remarks":"Old","url":"https://example.com","enabled":true}""",
            SubscriptionItem::class.java
        )
        assertNull(old?.category)

        val categories = listOf("Cloudflare Subs", "My Host")
        assertEquals(categories, SubscriptionCategories.parse(SubscriptionCategories.serialize(categories)))
        assertEquals(emptyList<String>(), SubscriptionCategories.parse(null))
        assertEquals(emptyList<String>(), SubscriptionCategories.parse("not json"))
        assertEquals(listOf("Mine"), SubscriptionCategories.parse("""[" Mine ","mine",""]"""))
    }

    // ---------- Favorites ----------

    private fun favoriteProfile(
        remarks: String = "Alpha",
        server: String = "a.example.com",
        port: String = "443",
        password: String = "secret-1",
        type: EConfigType = EConfigType.VLESS,
    ) = ProfileItem.create(type).apply {
        subscriptionId = "sub-1"
        this.remarks = remarks
        this.server = server
        serverPort = port
        this.password = password
    }

    @Test
    fun favorites_entryRoundtripsThroughStoredJson() {
        val entry = Favorites.entryOf("guid-1", favoriteProfile())
        val restored = Favorites.parse(Favorites.serialize(listOf(entry)))
        assertEquals(listOf(entry), restored)
        assertEquals("sub-1", restored.single().subscriptionId)
        assertEquals("VLESS", restored.single().configType)
        assertTrue(restored.single().identity.isNotBlank())
        // No credential rides in the stored form, only its hash.
        assertFalse(Favorites.serialize(listOf(entry)).contains("secret-1"))
    }

    @Test
    fun favorites_parseDropsUnreadableAndDuplicateEntries() {
        assertEquals(emptyList<Favorites.Entry>(), Favorites.parse(null))
        assertEquals(emptyList<Favorites.Entry>(), Favorites.parse("not json"))
        val stored = """[
            {"guid":"g1","subscriptionId":"s1","remarks":"A"},
            {"guid":"g1","subscriptionId":"s1","remarks":"A again"},
            {"subscriptionId":"s1","remarks":"no guid"},
            {"guid":"g2","remarks":"no subscription"},
            "junk"
        ]"""
        assertEquals(listOf("g1"), Favorites.parse(stored).map { it.guid })
    }

    @Test
    fun favorites_identityIgnoresRemarksButNotCredentials() {
        val renamed = favoriteProfile(remarks = "Renamed by panel")
        assertEquals(
            Favorites.identityOf(favoriteProfile()),
            Favorites.identityOf(renamed)
        )
        assertFalse(
            Favorites.identityOf(favoriteProfile()) ==
                Favorites.identityOf(favoriteProfile(password = "secret-2"))
        )
    }

    @Test
    fun favorites_customIdentityUsesRawConfigRegardlessOfKeyOrder() {
        val profile = favoriteProfile(type = EConfigType.CUSTOM)
        val rawA = """{"outbounds":[{"protocol":"vless","settings":{"vnext":[]}}],"remarks":"A"}"""
        val rawB = """{"remarks":"A","outbounds":[{"settings":{"vnext":[]},"protocol":"vless"}]}"""
        assertEquals(
            Favorites.identityOf(profile, rawA),
            Favorites.identityOf(profile, rawB)
        )
    }

    @Test
    fun favorites_matchByIdentityAfterUpdateReplacesGuidAndRemarks() {
        val entry = Favorites.entryOf("old-guid", favoriteProfile())
        val candidates = listOf(
            "new-other" to favoriteProfile(remarks = "Beta", server = "b.example.com"),
            "new-guid" to favoriteProfile(remarks = "Alpha (renamed)"),
        )
        assertEquals(
            "new-guid",
            Favorites.match(entry, candidates) { _, profile -> Favorites.identityOf(profile) }
        )
    }

    @Test
    fun favorites_matchByRemarksServerPortTypeWhenPasswordRotated() {
        val entry = Favorites.entryOf("old-guid", favoriteProfile())
        val candidates = listOf(
            "new-other" to favoriteProfile(remarks = "Alpha", server = "other.example.com", password = "x"),
            "new-guid" to favoriteProfile(password = "rotated"),
        )
        assertEquals(
            "new-guid",
            Favorites.match(entry, candidates) { _, profile -> Favorites.identityOf(profile) }
        )
    }

    @Test
    fun favorites_matchLooseTiersOnlyWhenUnique() {
        val entry = Favorites.entryOf("old-guid", favoriteProfile())
        val identity = { _: String, profile: ProfileItem -> Favorites.identityOf(profile) }
        // Port changed, everything else same: unique remarks+server matches.
        assertEquals(
            "moved-port",
            Favorites.match(
                entry,
                listOf("moved-port" to favoriteProfile(port = "8443", password = "rotated")),
                identity
            )
        )
        // Server changed too: unique remarks+type matches.
        assertEquals(
            "moved-server",
            Favorites.match(
                entry,
                listOf(
                    "moved-server" to favoriteProfile(server = "c.example.com", password = "rotated"),
                    "other" to favoriteProfile(remarks = "Beta", server = "d.example.com")
                ),
                identity
            )
        )
        // Two configs share the remarks: no guess is starred.
        assertNull(
            Favorites.match(
                entry,
                listOf(
                    "one" to favoriteProfile(server = "c.example.com", password = "rotated"),
                    "two" to favoriteProfile(server = "d.example.com", password = "rotated")
                ),
                identity
            )
        )
        // A different protocol with the same remarks never matches.
        assertNull(
            Favorites.match(
                entry,
                listOf(
                    "trojan" to favoriteProfile(
                        server = "c.example.com",
                        password = "rotated",
                        type = EConfigType.TROJAN
                    )
                ),
                identity
            )
        )
        assertNull(Favorites.match(entry, emptyList(), identity))
    }
}
