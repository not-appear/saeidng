package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.RulesetItem
import com.v2ray.ang.enums.EConfigType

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
