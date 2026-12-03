package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.CoreConfigContext
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType

/**
 * SaeidNG: the local Mihomo core (Clash Meta) a configuration runs on, for one Clash profile.
 *
 * Mihomo is a separate core from Xray: it reads the profile's Clash YAML configuration and
 * serves a SOCKS inbound on the loopback, which the profile's Xray outbound dials, see
 * CoreOutboundBuilder.toOutboundMihomo. One core serves one profile; a configuration with
 * several Clash profiles of different settings runs the first, see [ofOutbounds]. The core is
 * a plain Mihomo process, built from source in CI, see compile-mihomo.sh, and managed by
 * [MihomoCoreManager].
 *
 * The profile stores the user's Clash YAML as it was imported, see ProfileItem.clashYaml;
 * [configYaml] returns it with the few keys the app owns injected: the mixed port the core
 * serves SOCKS on, no LAN, rule mode, and no external controller, so the core never opens
 * a port of its own beyond the loopback one Xray dials. The user's proxies, proxy-groups,
 * rules and dns stay as they are. There is no YAML library in the app, so the injection is
 * line based: only top-level keys (no leading whitespace) are touched, and nested keys of
 * the same name inside a proxy or a group are left alone.
 *
 * A Clash YAML that enables tun is not supported on this path: Xray owns the tunnel, and
 * the core has no VPN interface to put a tun device on, so such a configuration fails to
 * start and the session is refused.
 */
data class MihomoCore(val profile: ProfileItem) {

    /** The loopback port the core's mixed (HTTP + SOCKS) inbound listens on, the port Xray dials. */
    val port: Int = AppConfig.PORT_MIHOMO_SOCKS.toInt()

    /**
     * The Mihomo configuration for this core, as YAML: the profile's Clash YAML with the
     * app-owned keys injected, see [INJECTED_KEYS].
     */
    fun configYaml(): String {
        val raw = profile.clashYaml.orEmpty()
        val kept = raw.lines().filterNot { isInjectedTopLevelKey(it) }
        val injected = listOf(
            "# SaeidNG: injected by MihomoCore — the core serves SOCKS on the loopback for Xray.",
            "mixed-port: $port",
            "allow-lan: false",
            "bind-address: ${AppConfig.LOOPBACK}",
            "mode: rule",
            "log-level: warning",
        )
        // A leading document marker starts a new document; the injected keys go after it, so
        // they land in the document the core reads.
        val lines = kept.toMutableList()
        val insertAt = lines.indexOfFirst { it.isNotBlank() }.takeIf { it >= 0 && lines[it].trim() == "---" }
            ?.plus(1) ?: 0
        lines.addAll(insertAt, injected)
        return lines.joinToString("\n").trimEnd() + "\n"
    }

    /**
     * Whether this core is the same as [other]: the same Clash YAML, so a running core need
     * not restart for it. The remarks are the profile's name, not its traffic, so they do
     * not count, as the name does not in TuicCore.runsAs.
     */
    fun runsAs(other: MihomoCore): Boolean =
        profile.clashYaml == other.profile.clashYaml

    companion object {
        /**
         * The top-level keys MihomoCore owns, see [configYaml]: the user's own values for them
         * are dropped, so the core only ever listens on the loopback port Xray dials, never
         * opens the REST API, and always runs in rule mode.
         */
        val INJECTED_KEYS = setOf(
            "mixed-port",
            "socks-port",
            "port",
            "allow-lan",
            "bind-address",
            "mode",
            "log-level",
            "external-controller",
        )

        /** True when [line] sets one of [INJECTED_KEYS] at the top level of a YAML document. */
        fun isInjectedTopLevelKey(line: String): Boolean {
            if (line.isEmpty() || line[0] == ' ' || line[0] == '\t') return false
            val key = line.substringBefore(':').trim()
            return key in INJECTED_KEYS && line.contains(':')
        }

        fun of(profile: ProfileItem): MihomoCore = MihomoCore(profile)

        /**
         * The Mihomo core a configuration runs on: the first Clash profile among its resolved
         * outbounds, the primary first, then its hops; null when none is Clash. One core serves
         * one profile, as one TUIC core serves one profile.
         */
        fun ofOutbounds(resolvedOutbounds: List<CoreConfigContext.ResolvedOutbound>): MihomoCore? {
            for (outbound in resolvedOutbounds) {
                val entries = listOf(outbound.entry) + outbound.resolvedEntries
                for (entry in entries) {
                    if (entry.profile.configType == EConfigType.CLASH) {
                        return of(entry.profile)
                    }
                }
            }
            return null
        }
    }
}
