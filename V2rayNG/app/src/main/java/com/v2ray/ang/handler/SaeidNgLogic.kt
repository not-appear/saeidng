package com.v2ray.ang.handler

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.RulesetItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.util.JsonUtil
import java.security.MessageDigest

/**
 * SaeidNG: deterministic logic for the features ported from SaeidN (Windows):
 * the subscription shrink guard, smart auto-select health scoring, and the
 * Iran preset routing rules. Kept free of Android and storage so unit tests
 * can cover it on the JVM.
 */

/** SaeidNG: a subscription update must never wipe or gut the last-good profiles. */
object SubscriptionGuard {

    /**
     * Whether an update that parsed [newCount] profiles may replace the
     * [oldCount] profiles already stored. Empty/garbage responses (nothing
     * parsed) are always rejected; a response that shrinks a large
     * subscription to under half its size is treated as a broken panel
     * answer, not a real change. Small subscriptions may shrink freely,
     * panels legitimately drop a few configs there.
     */
    fun accept(oldCount: Int, newCount: Int): Boolean {
        if (newCount <= 0) return false
        if (oldCount > 10 && newCount * 2 < oldCount) return false
        return true
    }
}

/** SaeidNG: the transport family a profile belongs to, for scoring and diagnostics. */
enum class ProtocolFamily {
    /** TLS with REALITY (or an equivalent camouflaged handshake): hardest to fingerprint. */
    REALITY_TLS,

    /** Plain TLS / WebSocket-over-TLS / gRPC-over-TLS. */
    TLS,

    /** No TLS: plain TCP transports, Shadowsocks, SOCKS, HTTP. */
    PLAIN_TCP,

    /** UDP-based: WireGuard, Hysteria2, MASQUE, QUIC/KCP transports. */
    UDP,

    /** Custom, policy group, proxy chain, Aether: not scored by family. */
    OTHER
}

object SmartSelect {

    data class Candidate(
        val guid: String,
        val delayMillis: Long,
        val family: ProtocolFamily,
        val isLastWinner: Boolean = false
    )

    fun familyOf(profile: ProfileItem): ProtocolFamily {
        val network = profile.network?.lowercase().orEmpty()
        val security = profile.security?.lowercase().orEmpty()
        return when (profile.configType) {
            EConfigType.WIREGUARD, EConfigType.HYSTERIA2, EConfigType.HYSTERIA,
            EConfigType.MASQUE -> ProtocolFamily.UDP

            EConfigType.CUSTOM, EConfigType.CUSTOM_OUTBOUND, EConfigType.POLICYGROUP,
            EConfigType.PROXYCHAIN, EConfigType.AETHER -> ProtocolFamily.OTHER

            else -> when {
                network in setOf("quic", "kcp", "mkcp") -> ProtocolFamily.UDP
                security == "reality" -> ProtocolFamily.REALITY_TLS
                security == "tls" -> ProtocolFamily.TLS
                // Trojan and VLESS/VMess over ws/grpc without an explicit security
                // field still present a TLS handshake in practice only when the
                // link says so; treat the rest as plain.
                else -> ProtocolFamily.PLAIN_TCP
            }
        }
    }

    /**
     * Lower is better. The measured delay dominates; the family adjustment
     * only breaks near-ties unless diagnostics suspect UDP or plain traffic
     * is being interfered with on this network, in which case those families
     * are pushed well down the list. Untested profiles rank behind tested
     * ones but ahead of known failures, so a fresh subscription still gets
     * real-tested. The last winner on this network gets a head start.
     */
    fun healthScore(
        candidate: Candidate,
        udpSuspected: Boolean = false,
        plainSuspected: Boolean = false
    ): Double {
        val base = when {
            candidate.delayMillis > 0 -> candidate.delayMillis.toDouble()
            candidate.delayMillis == 0L -> 800.0
            else -> 5000.0
        }
        val familyAdjustment = when (candidate.family) {
            ProtocolFamily.REALITY_TLS -> -80.0
            ProtocolFamily.TLS -> -40.0
            ProtocolFamily.OTHER -> 0.0
            ProtocolFamily.PLAIN_TCP -> if (plainSuspected) 900.0 else 150.0
            ProtocolFamily.UDP -> if (udpSuspected) 1200.0 else 100.0
        }
        val winnerAdjustment = if (candidate.isLastWinner) -120.0 else 0.0
        return base + familyAdjustment + winnerAdjustment
    }

    /** The best [limit] candidates to real-test, best first. */
    fun rank(
        candidates: List<Candidate>,
        udpSuspected: Boolean = false,
        plainSuspected: Boolean = false,
        limit: Int = 15
    ): List<Candidate> = candidates
        .sortedBy { healthScore(it, udpSuspected, plainSuspected) }
        .take(limit)

    /**
     * The winner after a real test: the lowest positive delay, with the
     * family adjustment as tie-break. Null when every candidate failed.
     */
    fun winner(
        candidates: List<Candidate>,
        udpSuspected: Boolean = false,
        plainSuspected: Boolean = false
    ): Candidate? = candidates
        .filter { it.delayMillis > 0 }
        .minByOrNull { healthScore(it, udpSuspected, plainSuspected) }
}

/**
 * SaeidNG: the user's editable Own List (direct exceptions): domains
 * and IPs that always bypass the tunnel. Unlike the Iran preset modes, which
 * replace the user's routing rulesets while active, these entries are injected
 * as the very first rules in every mode (own / iran / global), so an exception
 * the user added can never be silently overridden by a preset or by their own
 * rules. Stored one entry per line in settings storage, which the backup
 * already covers (it archives all MMKV stores).
 */
object DirectExceptions {

    /**
     * Normalize one user-typed entry, or null when it is not a usable domain,
     * IP, or CIDR. Accepts a plain domain (`example.com`, also pasted as a URL
     * or with a `*.` prefix), the Xray prefixes `domain:` / `full:` /
     * `keyword:` / `geosite:` / `geoip:`, an IPv4/IPv6 address, and CIDR
     * (`1.2.3.0/24`, `2001:db8::/32`), an IPv4 wildcard (`192.168.14.*`,
     * stored as the equivalent CIDR `192.168.14.0/24`; `192.168.*.*` is
     * `/16`), an IP range (`192.168.14.1-192.168.14.254`, also shorthand
     * `192.168.14.1-254`; stored as written and expanded to CIDRs in
     * [rules]), and a domain wildcard (`*.example.com`, `sub.*.example.com`).
     * Persian/Arabic digits are folded to
     * Latin, as an IP typed on a Persian keyboard arrives with them.
     * The stored form keeps the prefix only when the user wrote one that
     * changes matching (`full:`, `keyword:`, `geosite:`, `geoip:`); a plain
     * domain and `domain:` both store as the bare host.
     */
    fun normalize(raw: String): String? {
        var entry = raw.trim()
            .map { ch ->
                when (ch) {
                    in '۰'..'۹' -> '0' + (ch - '۰')
                    in '٠'..'٩' -> '0' + (ch - '٠')
                    '\u200C' -> ' '
                    else -> ch
                }
            }
            .joinToString("")
            .trim()
        if (entry.isEmpty() || entry.any { it.isWhitespace() }) return null

        val lower = entry.lowercase()
        for (prefix in listOf("full:", "keyword:", "geosite:", "geoip:", "regexp:")) {
            if (lower.startsWith(prefix)) {
                val rest = entry.substring(prefix.length)
                val valid = when (prefix) {
                    "geoip:" -> rest.matches(Regex("[A-Za-z0-9_-]+"))
                    "geosite:" -> rest.matches(Regex("[A-Za-z0-9_@!-]+"))
                    "keyword:", "regexp:" -> rest.isNotEmpty()
                    else -> isDomain(rest.lowercase())
                }
                return if (valid) prefix + if (prefix == "regexp:") rest else rest.lowercase() else null
            }
        }
        if (lower.startsWith("domain:")) entry = entry.substring("domain:".length)

        // A pasted URL reduces to its host; a CIDR keeps its /prefix, which is
        // told apart from a URL path by an IP host and a numeric suffix.
        entry = entry.substringAfter("://")
        entry = entry.substringBefore('?').substringBefore('#')
        if ('/' in entry) {
            val hostPart = entry.substringBefore('/').removeSurrounding("[", "]")
            val suffix = entry.substringAfter('/')
            val numericSuffix = suffix.isNotEmpty() && suffix.all { it.isDigit() }
            if (numericSuffix && !isIpv4(hostPart) && !isIpv6(hostPart)) {
                // Looks like a CIDR on a domain: a mistake, not a URL path.
                return null
            }
            if (!numericSuffix) {
                entry = entry.substringBefore('/')
            }
        }
        // Strip a domain wildcard prefix, but never from an IPv4 wildcard
        // like *.*.*.*, whose remainder has no letters.
        while (entry.startsWith("*.") && entry.drop(2).any { it.isLetter() }) {
            entry = entry.removePrefix("*.")
        }
        entry = entry.removeSuffix(".")
        // host:port, but never an IPv6 literal (several colons) or [v6]:port.
        if (entry.startsWith("[")) {
            val close = entry.indexOf(']')
            if (close < 0) return null
            val rest = entry.substring(close + 1)
            entry = entry.substring(1, close) + when {
                rest.isEmpty() -> ""
                rest.startsWith("/") && rest.drop(1).all { it.isDigit() } -> rest
                rest.startsWith(":") && rest.drop(1).all { it.isDigit() } -> ""
                else -> return null
            }
        } else if (entry.count { it == ':' } == 1 && '/' !in entry) {
            val port = entry.substringAfter(':')
            if (port.isEmpty() || !port.all { it.isDigit() }) return null
            entry = entry.substringBefore(':')
        }
        if (entry.isEmpty()) return null

        val host = entry.substringBefore('/')
        val cidr = if ('/' in entry) entry.substringAfter('/') else null
        if (cidr != null && (cidr.isEmpty() || !cidr.all { it.isDigit() })) return null

        return when {
            isIpv4(host) -> {
                val prefix = cidr?.toIntOrNull()
                if (cidr != null && (prefix == null || prefix !in 0..32)) null
                else host + if (cidr != null) "/$prefix" else ""
            }

            isIpv6(host) -> {
                val prefix = cidr?.toIntOrNull()
                if (cidr != null && (prefix == null || prefix !in 0..128)) null
                else host.lowercase() + if (cidr != null) "/$prefix" else ""
            }

            cidr != null -> null
            wildcardIpv4(host) != null -> wildcardIpv4(host)
            ipRange(host) != null -> ipRange(host)
            // A reversed or malformed IP range is a mistake, not a domain
            // whose labels happen to be numeric around a hyphen.
            host.split('-').let { sides ->
                sides.size == 2 && sides.all { side ->
                    '.' in side && side.all { it.isDigit() || it == '.' }
                }
            } -> null
            domainWildcard(host.lowercase()) != null -> domainWildcard(host.lowercase())
            isDomain(host.lowercase()) -> host.lowercase()
            else -> null
        }
    }

    /** Whether a normalized entry belongs in a rule's `ip` list rather than `domain`. */
    fun isIpEntry(entry: String): Boolean =
        entry.startsWith("geoip:") || isIpv4(entry.substringBefore('/')) ||
            isIpv6(entry.substringBefore('/')) || ipRange(entry) != null

    /** The stored newline-separated value as normalized, de-duplicated entries. */
    fun parse(stored: String?): List<String> =
        stored.orEmpty().lines().mapNotNull { normalize(it) }.distinct()

    /** Entries as the stored newline-separated value. */
    fun serialize(entries: List<String>): String = entries.joinToString("\n")

    /**
     * The direct rules for [entries]: one domain rule and one IP rule, either
     * omitted when empty. Plain domains become `domain:` matchers so the host
     * and all its subdomains bypass; prefixed entries pass through as written.
     */
    fun rules(entries: List<String>, enabled: Boolean = true): List<RulesetItem> {
        if (!enabled) return emptyList()
        val normalized = entries.mapNotNull { normalize(it) }.distinct()
        val domains = normalized.filterNot { isIpEntry(it) }
            .map { if (':' in it) it else "domain:$it" }
        val ips = normalized.filter { isIpEntry(it) }.flatMap { expandRange(it) }.distinct()
        return buildList {
            if (domains.isNotEmpty()) add(
                RulesetItem(
                    id = "saeidng-direct-exceptions-domain",
                    remarks = "Direct exceptions (domains)",
                    domain = domains,
                    outboundTag = AppConfig.TAG_DIRECT,
                    enabled = true,
                    locked = true
                )
            )
            if (ips.isNotEmpty()) add(
                RulesetItem(
                    id = "saeidng-direct-exceptions-ip",
                    remarks = "Direct exceptions (IPs)",
                    ip = ips,
                    outboundTag = AppConfig.TAG_DIRECT,
                    enabled = true,
                    locked = true
                )
            )
        }
    }

    /**
     * An IPv4 wildcard with trailing `*` octets (`192.168.14.*`,
     * `192.168.*.*`) as the equivalent CIDR, or null. A `*` before a numeric
     * octet is not a contiguous block, so it is rejected.
     */
    private fun wildcardIpv4(host: String): String? {
        if ('*' !in host) return null
        val parts = host.split('.')
        if (parts.size != 4) return null
        val firstStar = parts.indexOf("*")
        if (firstStar < 0 || parts.drop(firstStar).any { it != "*" }) return null
        val fixed = parts.take(firstStar)
        if (!fixed.all {
                it.isNotEmpty() && it.length <= 3 && it.all { c -> c.isDigit() } &&
                    (it == "0" || !it.startsWith("0")) && it.toInt() in 0..255
            }
        ) return null
        val base = (fixed + List(4 - firstStar) { "0" }).joinToString(".")
        return "$base/${firstStar * 8}"
    }

    /**
     * An IP range (`192.168.14.1-192.168.14.254`, shorthand
     * `192.168.14.1-254`, or IPv6 `2001:db8::1-2001:db8::ff`) in canonical
     * full form, or null. Start must not exceed end.
     */
    private fun ipRange(entry: String): String? {
        if ('-' !in entry || '/' in entry) return null
        val sides = entry.split('-')
        if (sides.size != 2) return null
        val (start, endRaw) = sides
        val end = when {
            isIpv4(start) && isIpv4(endRaw) -> endRaw
            isIpv4(start) && endRaw.isNotEmpty() && endRaw.length <= 3 &&
                endRaw.all { it.isDigit() } && endRaw.toInt() in 0..255 ->
                start.substringBeforeLast('.') + "." + endRaw.toInt()
            isIpv6(start) && isIpv6(endRaw) -> endRaw.lowercase()
            else -> return null
        }
        val startNorm = if (isIpv6(start)) start.lowercase() else start
        return if (ipToBigInteger(startNorm) <= ipToBigInteger(end)) "$startNorm-$end" else null
    }

    /** A range entry expanded to the smallest covering list of CIDRs. */
    private fun expandRange(entry: String): List<String> {
        val range = ipRange(entry) ?: return listOf(entry)
        val (start, end) = range.split('-')
        val bits = if (isIpv6(start)) 128 else 32
        var current = ipToBigInteger(start)
        val last = ipToBigInteger(end)
        val result = mutableListOf<String>()
        while (current <= last) {
            // Largest aligned block at current that still fits before last.
            var size = current.lowestSetBit.takeIf { current.signum() != 0 } ?: bits
            while (size > 0 && current + (java.math.BigInteger.ONE.shiftLeft(size)) - java.math.BigInteger.ONE > last) {
                size--
            }
            result += bigIntegerToIp(current, bits) + "/" + (bits - size)
            current += java.math.BigInteger.ONE.shiftLeft(size)
        }
        return result
    }

    private fun ipToBigInteger(ip: String): java.math.BigInteger {
        if (isIpv4(ip)) {
            return ip.split('.').fold(java.math.BigInteger.ZERO) { acc, part ->
                acc.shiftLeft(8) + java.math.BigInteger.valueOf(part.toLong())
            }
        }
        val halves = ip.split("::")
        fun groups(part: String): List<String> =
            if (part.isEmpty()) emptyList() else part.split(':')
        val head = groups(halves[0])
        val tail = if (halves.size == 2) groups(halves[1]) else emptyList()
        val embedded = (head + tail).lastOrNull()?.contains('.') == true
        val hex = (head + tail).let { if (embedded) it.dropLast(1) else it }
        val missing = 8 - hex.size - if (embedded) 2 else 0
        val all = if (halves.size == 2) {
            head.let { if (embedded && tail.isEmpty()) it.dropLast(1) else it } +
                List(missing) { "0" } +
                tail.let { if (embedded && tail.isNotEmpty()) it.dropLast(1) else it }
        } else hex
        var value = all.fold(java.math.BigInteger.ZERO) { acc, group ->
            acc.shiftLeft(16) + java.math.BigInteger(group, 16)
        }
        if (embedded) {
            val v4 = (head + tail).last()
            value = value.shiftLeft(32) + ipToBigInteger(v4)
        }
        return value
    }

    private fun bigIntegerToIp(value: java.math.BigInteger, bits: Int): String {
        if (bits == 32) {
            return (3 downTo 0).joinToString(".") {
                value.shiftRight(it * 8).and(java.math.BigInteger.valueOf(255)).toString()
            }
        }
        val groups = (7 downTo 0).map {
            value.shiftRight(it * 16).and(java.math.BigInteger.valueOf(65535)).toString(16)
        }
        // Compress the longest run of zero groups, as IPv6 text usually does.
        var bestStart = -1
        var bestLen = 0
        var i = 0
        while (i < groups.size) {
            if (groups[i] == "0") {
                var j = i
                while (j < groups.size && groups[j] == "0") j++
                if (j - i > bestLen) { bestStart = i; bestLen = j - i }
                i = j
            } else i++
        }
        if (bestLen < 2) return groups.joinToString(":")
        val left = groups.take(bestStart).joinToString(":")
        val right = groups.drop(bestStart + bestLen).joinToString(":")
        return "$left::$right"
    }

    /**
     * A domain with a `*` label (`sub.*.example.com`) as an Xray `regexp:`
     * matcher, or null. A leading `*.` never reaches here: it is stripped
     * earlier and stored as the bare domain, which already covers every
     * subdomain (and the apex).
     */
    private fun domainWildcard(host: String): String? {
        if ('*' !in host) return null
        val labels = host.split('.')
        // All-numeric labels are an IP shape (192.*.14.*), not a domain.
        if (labels.size < 2 || labels.last() == "*" || labels.none { l -> l.any { it.isLetter() } }) return null
        if (!labels.all {
                it == "*" || (it.length in 1..63 && !it.startsWith('-') && !it.endsWith('-') &&
                    it.all { c -> c.isLetterOrDigit() || c == '-' || c == '_' })
            }) return null
        val pattern = labels.joinToString("\\.") { if (it == "*") "[^.]+" else it }
        return "regexp:^$pattern$"
    }

    private fun isIpv4(host: String): Boolean {
        val parts = host.split('.')
        return parts.size == 4 && parts.all {
            it.isNotEmpty() && it.length <= 3 && it.all { c -> c.isDigit() } &&
                (it == "0" || !it.startsWith("0")) && it.toInt() in 0..255
        }
    }

    private fun isIpv6(host: String): Boolean {
        if (':' !in host) return false
        val halves = host.split("::")
        if (halves.size > 2) return false
        fun groups(part: String): List<String> =
            if (part.isEmpty()) emptyList() else part.split(':')
        val all = halves.flatMap { groups(it) }
        // A trailing embedded IPv4 counts as two groups.
        val embeddedV4 = all.lastOrNull()?.contains('.') == true
        if (embeddedV4 && !isIpv4(all.last())) return false
        val hexGroups = if (embeddedV4) all.dropLast(1) else all
        if (!hexGroups.all { it.length in 1..4 && it.all { c -> c.isDigit() || c.lowercaseChar() in 'a'..'f' } }) {
            return false
        }
        val count = hexGroups.size + if (embeddedV4) 2 else 0
        return if (halves.size == 2) count < 8 else count == 8
    }

    private fun isDomain(host: String): Boolean {
        if (host.length !in 1..253 || host.startsWith('.') || host.endsWith('.')) return false
        // A bare number or dotted quad that failed IPv4 is not a domain either;
        // it would never match a sniffed host.
        if (host.all { it.isDigit() || it == '.' }) return false
        return host.split('.').all { label ->
            label.length in 1..63 && !label.startsWith('-') && !label.endsWith('-') &&
                label.all { it.isLetterOrDigit() || it == '-' || it == '_' }
        }
    }
}

/**
 * SaeidNG: the Iran preset, ported from SaeidN, as a three-state routing
 * selector. While [MODE_IRAN] or [MODE_GLOBAL] is stored, config generation
 * uses these generated rules instead of the user's routing rulesets, which
 * are left untouched. [MODE_OWN] («روتینگ خودم», my own routing) injects
 * nothing: the user's own rulesets apply exactly as before the preset was
 * ever used. It is also the default: an unset or unknown stored value
 * normalizes to [MODE_OWN], so fresh installs and installs that never
 * touched the preset behave unchanged, and switching back to [MODE_OWN]
 * from either preset mode restores the user's rules exactly.
 */
object IranPreset {

    const val MODE_OWN = "own"
    const val MODE_IRAN = "iran"
    const val MODE_GLOBAL = "global"

    /** The effective mode for a stored value; unset/unknown means [MODE_OWN]. */
    fun normalize(mode: String?): String = when (mode) {
        MODE_IRAN, MODE_GLOBAL -> mode
        else -> MODE_OWN
    }

    /** The next mode when cycling: own → iran → global → own. */
    fun next(mode: String?): String = when (normalize(mode)) {
        MODE_OWN -> MODE_IRAN
        MODE_IRAN -> MODE_GLOBAL
        else -> MODE_OWN
    }

    /** Generated rules for a preset mode, or null for [MODE_OWN] (user's rules). */
    fun rules(mode: String?): List<RulesetItem>? = when (normalize(mode)) {
        MODE_IRAN -> iranRules()
        MODE_GLOBAL -> globalRules()
        else -> null
    }

    private fun rule(
        remarks: String,
        outboundTag: String,
        domain: List<String>? = null,
        ip: List<String>? = null,
        port: String? = null,
        network: String? = null,
        protocol: List<String>? = null
    ) = RulesetItem(
        id = "saeidng-preset-$remarks",
        remarks = remarks,
        domain = domain,
        ip = ip,
        port = port,
        network = network,
        protocol = protocol,
        outboundTag = outboundTag,
        enabled = true,
        locked = true
    )

    /** Iran preset on: Iranian and LAN traffic direct, everything else via the tunnel. */
    fun iranRules(): List<RulesetItem> = listOf(
        rule("Bypass bittorrent", AppConfig.TAG_DIRECT, protocol = listOf("bittorrent")),
        rule("Block udp443", AppConfig.TAG_BLOCKED, port = "443", network = "udp"),
        rule("Direct LAN IP", AppConfig.TAG_DIRECT, ip = listOf(AppConfig.GEOIP_PRIVATE)),
        rule("Direct LAN domains", AppConfig.TAG_DIRECT, domain = listOf(AppConfig.GEOSITE_PRIVATE)),
        // domain:ir covers every .ir host, banking and government included;
        // geosite:category-ir adds Iranian services on non-.ir domains.
        rule(
            "Bypass Iran domains", AppConfig.TAG_DIRECT,
            domain = listOf("domain:ir", "geosite:category-ir")
        ),
        rule("Bypass Iran IP", AppConfig.TAG_DIRECT, ip = listOf("geoip:ir")),
        rule("Proxy rest", AppConfig.TAG_PROXY, port = "0-65535")
    )

    /** Iran preset off: everything via the tunnel except LAN/private. */
    fun globalRules(): List<RulesetItem> = listOf(
        rule("Block udp443", AppConfig.TAG_BLOCKED, port = "443", network = "udp"),
        rule("Direct LAN IP", AppConfig.TAG_DIRECT, ip = listOf(AppConfig.GEOIP_PRIVATE)),
        rule("Direct LAN domains", AppConfig.TAG_DIRECT, domain = listOf(AppConfig.GEOSITE_PRIVATE)),
        rule("Proxy rest", AppConfig.TAG_PROXY, port = "0-65535")
    )
}

/**
 * SaeidNG: the master switch for background subscription auto-update. Off by
 * default: with very many subscriptions the background refresh (and the delay
 * test after it) runs for hours and eats data, so nothing updates itself
 * until the user turns the switch on. Per-subscription flags stay untouched
 * and apply again once it is on; manual updates always run.
 */
object SubscriptionAutoUpdate {

    /** Whether a background auto-update task may be scheduled for one subscription. */
    fun maySchedule(masterEnabled: Boolean, subscriptionAutoUpdate: Boolean): Boolean =
        masterEnabled && subscriptionAutoUpdate

    /**
     * Whether an update start may run. Only the background worker marks its
     * start forced; a manual start from the UI is never forced and always runs.
     */
    fun mayRun(masterEnabled: Boolean, forcedUpdate: Boolean): Boolean =
        !forcedUpdate || masterEnabled
}

/**
 * SaeidNG: flatten legacy nested outbound settings for the current Xray core.
 *
 * Xray-core removed the legacy nested outbound format (XTLS #7505, error in
 * #7599): VLESS/VMess `settings.vnext[]` and Trojan/Shadowsocks/SOCKS/HTTP
 * `settings.servers[]` now make the core refuse to start, which broke every
 * Hiddify-panel Custom config in 2.4.6.9 (only flat-format Hysteria2 still
 * connected). The stored profile is left as written; the configuration handed
 * to the core gets address/port and the first user merged flat into settings.
 * A field already flat in settings wins. VLESS also gets the explicit
 * `encryption: "none"` the new core requires when none is set.
 */
object LegacyOutboundFlattener {

    private val nestedKeyByProtocol = mapOf(
        "vless" to "vnext",
        "vmess" to "vnext",
        "trojan" to "servers",
        "shadowsocks" to "servers",
        "socks" to "servers",
        "http" to "servers",
    )

    /** Flatten every outbound of a whole configuration, in place. */
    fun flattenConfig(config: JsonObject) {
        val outbounds = config.get("outbounds")?.takeIf { it.isJsonArray }?.asJsonArray ?: return
        for (elem in outbounds) {
            if (elem.isJsonObject) flattenOutbound(elem.asJsonObject)
        }
    }

    /** Flatten one outbound's settings, in place. Unknown protocols are untouched. */
    fun flattenOutbound(outbound: JsonObject) {
        val protocol = outbound.get("protocol")
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.lowercase()
            ?: return
        val settings = outbound.get("settings")?.takeIf { it.isJsonObject }?.asJsonObject ?: return
        val nestedKey = nestedKeyByProtocol[protocol]
        if (nestedKey != null) {
            val nested = settings.get(nestedKey)?.takeIf { it.isJsonArray }?.asJsonArray
            val first = nested?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            if (first != null) {
                for ((key, value) in first.entrySet()) {
                    if (key != "users" && !settings.has(key)) settings.add(key, value.deepCopy())
                }
                val user = first.get("users")?.takeIf { it.isJsonArray }?.asJsonArray
                    ?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
                if (user != null) {
                    for ((key, value) in user.entrySet()) {
                        if (!settings.has(key)) settings.add(key, value.deepCopy())
                    }
                }
            }
            if (nested != null) settings.remove(nestedKey)
        }
        if (protocol == "vless") {
            val encryption = settings.get("encryption")
                ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            if (encryption.isNullOrEmpty()) settings.addProperty("encryption", "none")
        }
    }
}

/**
 * SaeidNG: subscription categories — groups the user names himself (for
 * example by where the subscriptions come from) to keep a long subscription
 * list readable. A subscription carries its category name in
 * [com.v2ray.ang.dto.entities.SubscriptionItem.category] (null =
 * uncategorized), so the assignment rides along in the subscription's own
 * stored JSON: subscription updates, which only rewrite the update time and
 * usage on the stored item, and backup/restore, which copies the whole MMKV
 * stores, both keep it. The list of created categories (including empty
 * ones) is kept separately as a JSON array of names in the user's order under
 * [AppConfig.PREF_SUBSCRIPTION_CATEGORIES] in settings storage, which
 * backup/restore carries too. Deleting a category only clears the name off
 * its subscriptions; it never deletes a subscription. A category can also be
 * hidden ([AppConfig.PREF_HIDDEN_SUBSCRIPTION_CATEGORIES], same JSON-array
 * form): its subscriptions then get no tab in the main screen's top bar (and
 * no rows in the "All" tab), while staying fully manageable in the
 * subscription list and fully usable when selected — hiding is display only.
 */
object SubscriptionCategories {

    /** The categories seeded once, at his request, for him to rename or delete; see [seed]. */
    val PRESETS = listOf("Cloudflare Subs", "My Host", "Free Subs", "Suspended CF Subs")

    /**
     * What the created list becomes the first time it is read ([seeded] false):
     * [PRESETS] when nothing is stored yet, else what is stored (as a backup
     * written by a script could hold) — the presets are never added twice, and
     * once seeded, deleting one does not bring it back.
     */
    fun seed(categories: List<String>, seeded: Boolean): List<String> =
        if (seeded || categories.isNotEmpty()) categories else PRESETS

    /** One section of the grouped list: a category (null = uncategorized) and its subscriptions, in list order. */
    data class Section(val category: String?, val subscriptions: List<SubscriptionCache>)

    /** The category name as stored: trimmed, inner whitespace collapsed; null when nothing is left. */
    fun normalize(name: String?): String? =
        name?.trim()?.replace(Regex("\\s+"), " ")?.takeIf { it.isNotEmpty() }

    /**
     * The name two spellings of one category share: [normalize]d and lowercased, so
     * "My Host", "my  host" and " MY HOST " are the same category wherever a name is
     * matched — a subscription a backup wrote with another spelling still belongs to
     * the created category, instead of forming its own section after the created
     * ones in the list and the top tabs. Null for no category (null or blank).
     */
    fun key(name: String?): String? = normalize(name)?.lowercase()

    /** Whether [a] and [b] name the same category, see [key]; no category matches only no category. */
    fun same(a: String?, b: String?): Boolean = key(a) == key(b)

    /** Whether [categories] already holds [name], so "CF Subs" and "cf subs" cannot both exist, see [key]. */
    fun contains(categories: List<String>, name: String): Boolean =
        categories.any { same(it, name) }

    /**
     * [categories] with [name] added at the end; unchanged when the name is
     * blank or already there (ignoring case — the existing spelling wins).
     */
    fun add(categories: List<String>, name: String?): List<String> {
        val normalized = normalize(name) ?: return categories
        return if (contains(categories, normalized)) categories else categories + normalized
    }

    /**
     * [categories] with [old] renamed to [new], keeping its place; unchanged
     * when [new] is blank or another category already has that name
     * (ignoring case). Renaming to the same name in another case is allowed.
     */
    fun rename(categories: List<String>, old: String, new: String?): List<String> {
        val normalized = normalize(new) ?: return categories
        if (categories.any { !same(it, old) && same(it, normalized) }) return categories
        return categories.map { if (same(it, old)) normalized else it }
    }

    /** [categories] without [name]. Its subscriptions become uncategorized; they are not deleted. */
    fun remove(categories: List<String>, name: String): List<String> =
        categories.filterNot { same(it, name) }

    /**
     * [categories] with [name] moved one place [delta] (-1 = up, +1 = down), swapping with its
     * neighbour; unchanged when [name] is not there or already at that end. The uncategorized
     * section is not a category and never takes part: it always stays last, see [group].
     */
    fun move(categories: List<String>, name: String, delta: Int): List<String> {
        val from = categories.indexOfFirst { same(it, name) }
        val to = from + delta
        if (from < 0 || to !in categories.indices) return categories
        return categories.toMutableList().apply {
            val neighbour = this[to]
            this[to] = this[from]
            this[from] = neighbour
        }
    }

    /**
     * The named categories in the order the grouped list shows them: [categories] in their
     * stored order, then any category found only on a subscription (as a restored backup could
     * hold). Moving one stores this whole order, so such a category joins the created list at
     * the place it was shown instead of jumping when the order is saved.
     */
    fun orderedNames(categories: List<String>, subscriptions: List<SubscriptionCache>): List<String> =
        group(categories, subscriptions).mapNotNull { it.category }

    /** The stored form: a JSON array of the names, in order. */
    fun serialize(categories: List<String>): String =
        JsonArray().apply { categories.forEach { add(it) } }.toString()

    /** The categories [stored] holds; empty for unset or unreadable stored text, blanks and duplicates dropped. */
    fun parse(stored: String?): List<String> {
        if (stored.isNullOrBlank()) return emptyList()
        val array = runCatching { JsonParser.parseString(stored) }.getOrNull()
            ?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        val names = mutableListOf<String>()
        for (elem in array) {
            val name = normalize(elem.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString)
            if (name != null && !contains(names, name)) names += name
        }
        return names
    }

    /**
     * The subscriptions grouped for the list: one section per category in
     * [categories] order (empty categories included, so a just-created one is
     * visible), then any category found on a subscription but missing from
     * [categories] (as a restored backup could hold), then the uncategorized
     * subscriptions last — that section only when it has any. Subscriptions
     * keep their list order inside a section. Names match by [key], and the
     * stored list's own entries are [normalize]d and de-duplicated first, so a
     * spelling variant on a subscription (or in the stored list) joins the
     * created category's section under the stored spelling instead of forming
     * a section of its own after the created ones.
     */
    fun group(categories: List<String>, subscriptions: List<SubscriptionCache>): List<Section> {
        val created = categories.mapNotNull { normalize(it) }.distinctBy { key(it) }
        // The spelling a section is shown under, by key: the created list's for
        // its categories, else the first spelling a subscription carries.
        val shown = LinkedHashMap<String, String>()
        created.forEach { shown[key(it)!!] = it }
        val byCategory = LinkedHashMap<String?, MutableList<SubscriptionCache>>()
        for (subscription in subscriptions) {
            val name = normalize(subscription.subscription.category)
            val section = name?.let { shown.getOrPut(key(it)!!) { it } }
            byCategory.getOrPut(section) { mutableListOf() } += subscription
        }
        val sections = created.map { Section(it, byCategory[it].orEmpty()) }.toMutableList()
        for ((category, subs) in byCategory) {
            if (category != null && category !in created) sections += Section(category, subs)
        }
        byCategory[null]?.let { if (it.isNotEmpty()) sections += Section(null, it) }
        return sections
    }

    /** Whether [category] is hidden from the top tabs; uncategorized (null) never is. */
    fun isHidden(hidden: List<String>, category: String?): Boolean =
        category != null && hidden.any { same(it, category) }

    /** [hidden] with [name] hidden or shown as [hide] says; unchanged when already so. */
    fun withHidden(hidden: List<String>, name: String, hide: Boolean): List<String> {
        val normalized = normalize(name) ?: return hidden
        return when {
            hide && !isHidden(hidden, normalized) -> hidden + normalized
            !hide -> hidden.filterNot { same(it, normalized) }
            else -> hidden
        }
    }

    /**
     * The subscriptions that get a tab in the main screen's top bar: all but those in a
     * hidden category. The "All" pseudo-subscription (blank guid, no category) stays.
     */
    fun visibleSubscriptions(
        subscriptions: List<SubscriptionCache>,
        hidden: List<String>
    ): List<SubscriptionCache> =
        if (hidden.isEmpty()) subscriptions
        else subscriptions.filterNot { isHidden(hidden, it.subscription.category) }

    /**
     * The top tabs in the order the main screen shows them: the category order
     * drives the tab order, so the subscriptions of the first category come
     * first, then the second category's, and so on — the same sections, in
     * the same order, as the grouped subscription list ([group]), flattened.
     * Inside a category the subscriptions keep their stored list order (the
     * order [subscriptions] arrives in); a category found only on a
     * subscription follows the created ones, as in the list; the
     * uncategorized subscriptions come last; a hidden category's
     * subscriptions get no tab at all. The "All" pseudo-subscription (blank
     * guid) is not a subscription and keeps its place at the front, right
     * after the virtual Favorites tab the caller puts before these. An empty
     * category contributes no tab. Reordering the categories, or moving a
     * subscription to another category, therefore reorders the tabs the next
     * time they are set up — no restart, the caller refreshes on return from
     * the subscription list.
     */
    fun tabSubscriptions(
        categories: List<String>,
        subscriptions: List<SubscriptionCache>,
        hidden: List<String>
    ): List<SubscriptionCache> {
        val (all, real) = visibleSubscriptions(subscriptions, hidden)
            .partition { it.guid.isEmpty() }
        return all + group(categories, real).flatMap { it.subscriptions }
    }

    /**
     * The category shade of each tab in [tabSubscriptions] (the list
     * [tabSubscriptions] returns), parallel to it: 0 or 1, alternating each
     * time the category changes along the bar, so one category's
     * subscriptions read as one block and the next category sits a shade
     * apart — a light/dark step, not a colour of its own. The "All"
     * pseudo-subscription (blank guid) belongs to no category and gets -1,
     * as the caller gives the virtual Favorites tab. The uncategorized
     * subscriptions are a section of their own and take the next shade.
     * Only categories that actually contribute a tab take part: a hidden or
     * empty category consumes no shade, so the visible blocks always
     * alternate. Names match by [key], so a spelling variant shades with
     * its category.
     */
    fun tabCategoryShades(tabSubscriptions: List<SubscriptionCache>): List<Int> {
        var shade = 0
        var currentKey: String? = null
        var started = false
        return tabSubscriptions.map { subscription ->
            if (subscription.guid.isEmpty()) {
                -1
            } else {
                val categoryKey = key(subscription.subscription.category)
                if (!started) {
                    started = true
                    currentKey = categoryKey
                } else if (categoryKey != currentKey) {
                    currentKey = categoryKey
                    shade = 1 - shade
                }
                shade
            }
        }
    }

    /** The collapsed list's key for [category]: its name, or "" for the uncategorized section. */
    fun collapseKey(category: String?): String = normalize(category) ?: ""

    /** Whether [category]'s section is collapsed in the subscription list. */
    fun isCollapsed(collapsed: List<String>, category: String?): Boolean =
        collapsed.any { same(it, category) }

    /** [collapsed] with [category] collapsed or expanded as [collapse] says; unchanged when already so. */
    fun withCollapsed(collapsed: List<String>, category: String?, collapse: Boolean): List<String> {
        val key = collapseKey(category)
        return when {
            collapse && !isCollapsed(collapsed, category) -> collapsed + key
            !collapse -> collapsed.filterNot { same(it, category) }
            else -> collapsed
        }
    }

    /** The collapsed categories [stored] holds; like [parse], but the "" uncategorized entry is kept. */
    fun parseCollapsed(stored: String?): List<String> {
        if (stored.isNullOrBlank()) return emptyList()
        val array = runCatching { JsonParser.parseString(stored) }.getOrNull()
            ?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        val keys = mutableListOf<String>()
        for (elem in array) {
            val raw = elem.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: continue
            val key = collapseKey(raw)
            if (keys.none { same(it, key) }) keys += key
        }
        return keys
    }

    /**
     * Whether [subscription] matches the list search [query]: every word of
     * the query must appear in its name, URL, or category, ignoring case, so
     * searching works across all categories. A blank query matches all.
     */
    fun matches(subscription: SubscriptionCache, query: String): Boolean {
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val item = subscription.subscription
        val haystack = "${item.remarks}\n${item.url}\n${item.category.orEmpty()}".lowercase()
        return words.all { it in haystack }
    }
}

/**
 * SaeidNG: favorite (starred) configs, shown in a virtual "Favorites" group
 * ([AppConfig.FAVORITES_GROUP_ID]) at the top of the main screen's tabs. A
 * favorite config does not move: it stays in its own subscription group and
 * only also appears in Favorites.
 *
 * Storage: a JSON array under [AppConfig.PREF_FAVORITE_CONFIGS] in settings
 * storage, one object per favorite in starred order:
 * `{"guid":…,"subscriptionId":…,"remarks":…,"server":…,"serverPort":…,
 * "configType":…,"identity":…}`. Settings storage rides in backup/restore
 * (including the encrypted backup, which encrypts the whole archive), so
 * favorites survive both. A script/converter carrying favorites between
 * backups must copy that settings value and rewrite each entry's `guid` and
 * `subscriptionId` to the target backup's ids when it rebuilds profiles with
 * new ids; the fingerprint fields let the app re-match an entry whose guid
 * no longer exists, within the entry's subscription.
 *
 * Why a fingerprint and not just the guid: a subscription update replaces
 * every profile with a new guid, so a guid-only favorite would vanish on the
 * first update. Each entry therefore also carries the config's remarks,
 * server, port, protocol type, and [Entry.identity] — a SHA-256 of the
 * profile's connection identity ([ProfileItem.duplicateIdentity]: every
 * field but remarks/description/subscription/added time), or of the raw
 * config for a CUSTOM profile, whose payload lives outside the profile.
 * The hash means no credential is duplicated into settings storage.
 * Re-matching after an update, within the same subscription, in order:
 * same guid; same identity hash; same remarks+server+port+type; then, only
 * when unique among the subscription's configs, same remarks+server+type
 * (port changed) and same remarks+type (server changed). An entry that
 * matches nothing stays stored (the config may return in a later update)
 * but is not shown or counted; an entry whose subscription is deleted is
 * removed with it. See MmkvManager's favorite functions for the storage side.
 */
object Favorites {

    /** One stored favorite: the config's guid as last resolved, plus its fingerprint. */
    data class Entry(
        val guid: String,
        val subscriptionId: String,
        val remarks: String,
        val server: String?,
        val serverPort: String?,
        val configType: String,
        val identity: String,
    )

    /** The subscription a profile belongs to, as entries store it: blank means the default group. */
    fun subscriptionIdOf(profile: ProfileItem): String =
        profile.subscriptionId.ifEmpty { AppConfig.DEFAULT_SUBSCRIPTION_ID }

    /**
     * The identity hash of [profile]: of its raw config [rawConfig] when it
     * has one (a CUSTOM profile's real payload), else of its connection
     * identity, so a remarks-only change across an update still matches.
     */
    fun identityOf(profile: ProfileItem, rawConfig: String? = null): String {
        val canonical = rawConfig?.takeIf { it.isNotBlank() }?.let(::canonicalJson)
            ?: JsonUtil.toJson(profile.duplicateIdentity())
        return MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    /** [json] with object keys sorted at every level, so key order alone never changes a hash. */
    private fun canonicalJson(json: String): String {
        val parsed = runCatching { JsonParser.parseString(json) }.getOrNull() ?: return json
        fun canonical(element: JsonElement): JsonElement = when {
            element.isJsonObject -> JsonObject().apply {
                element.asJsonObject.entrySet().sortedBy { it.key }
                    .forEach { (key, value) -> add(key, canonical(value)) }
            }
            element.isJsonArray -> JsonArray().apply {
                element.asJsonArray.forEach { add(canonical(it)) }
            }
            else -> element
        }
        return canonical(parsed).toString()
    }

    /** The entry for the config [guid] names, fingerprinted from [profile] as stored now. */
    fun entryOf(guid: String, profile: ProfileItem, rawConfig: String? = null): Entry = Entry(
        guid = guid,
        subscriptionId = subscriptionIdOf(profile),
        remarks = profile.remarks,
        server = profile.server,
        serverPort = profile.serverPort,
        configType = profile.configType.name,
        identity = identityOf(profile, rawConfig),
    )

    /** The stored form: a JSON array of entry objects, in starred order. */
    fun serialize(entries: List<Entry>): String = JsonArray().apply {
        entries.forEach { entry ->
            add(JsonObject().apply {
                addProperty("guid", entry.guid)
                addProperty("subscriptionId", entry.subscriptionId)
                addProperty("remarks", entry.remarks)
                entry.server?.let { addProperty("server", it) }
                entry.serverPort?.let { addProperty("serverPort", it) }
                addProperty("configType", entry.configType)
                addProperty("identity", entry.identity)
            })
        }
    }.toString()

    /**
     * The entries [stored] holds; empty for unset or unreadable stored text.
     * Entries without a guid or subscription are dropped, and a guid stored
     * twice keeps its first place, so a hand-written backup cannot show a
     * config twice in Favorites.
     */
    fun parse(stored: String?): List<Entry> {
        if (stored.isNullOrBlank()) return emptyList()
        val array = runCatching { JsonParser.parseString(stored) }.getOrNull()
            ?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        val entries = mutableListOf<Entry>()
        for (elem in array) {
            val obj = elem.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            fun text(key: String): String? =
                obj.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            val guid = text("guid")?.takeIf { it.isNotBlank() } ?: continue
            if (entries.any { it.guid == guid }) continue
            val subscriptionId = text("subscriptionId")?.takeIf { it.isNotBlank() } ?: continue
            entries += Entry(
                guid = guid,
                subscriptionId = subscriptionId,
                remarks = text("remarks").orEmpty(),
                server = text("server"),
                serverPort = text("serverPort"),
                configType = text("configType").orEmpty(),
                identity = text("identity").orEmpty(),
            )
        }
        return entries
    }

    private fun sameText(left: String?, right: String?): Boolean =
        !left.isNullOrBlank() && !right.isNullOrBlank() &&
            left.trim().equals(right.trim(), ignoreCase = true)

    /**
     * The guid in [candidates] (one subscription's configs, in list order,
     * none already claimed by an earlier favorite) that [entry] now names
     * after an update replaced the guids, or null when nothing matches.
     * [identityOf] hashes a candidate the way [entryOf] hashed the favorite.
     * The tiers are strictest first; the two loosest (port or server changed)
     * match only when unique, so an ambiguous remarks never stars a guess.
     */
    fun match(
        entry: Entry,
        candidates: List<Pair<String, ProfileItem>>,
        identityOf: (String, ProfileItem) -> String,
    ): String? {
        if (candidates.isEmpty()) return null
        if (entry.identity.isNotBlank()) {
            candidates.firstOrNull { (guid, profile) -> identityOf(guid, profile) == entry.identity }
                ?.let { return it.first }
        }
        fun sameType(profile: ProfileItem) = profile.configType.name == entry.configType
        candidates.firstOrNull { (_, profile) ->
            sameType(profile) && sameText(profile.remarks, entry.remarks) &&
                sameText(profile.server, entry.server) && sameText(profile.serverPort, entry.serverPort)
        }?.let { return it.first }
        val sameServer = candidates.filter { (_, profile) ->
            sameType(profile) && sameText(profile.remarks, entry.remarks) &&
                sameText(profile.server, entry.server)
        }
        if (sameServer.size == 1) return sameServer.single().first
        val sameRemarks = candidates.filter { (_, profile) ->
            sameType(profile) && sameText(profile.remarks, entry.remarks)
        }
        if (sameRemarks.size == 1) return sameRemarks.single().first
        return null
    }
}
