package com.v2ray.ang.core

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.CoreConfigContext
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.nullIfBlank
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.Utils

/**
 * SaeidNG: the local TUIC core (sing-box) a configuration runs on, for one TUIC profile.
 *
 * sing-box is a separate core from Xray: it dials the TUIC server over QUIC and serves a SOCKS
 * inbound on the loopback, which the profile's Xray outbound dials, see
 * CoreOutboundBuilder.toOutboundTuic. One core serves one profile; a configuration with several
 * TUIC profiles of different settings runs the first, see [ofOutbounds]. The core is a plain
 * sing-box process, built from source in CI, see compile-singbox.sh, and managed by
 * [TuicCoreManager].
 */
data class TuicCore(val profile: ProfileItem) {

    /** The loopback port the core's SOCKS inbound listens on, the port Xray dials. */
    val port: Int = AppConfig.PORT_TUIC_SOCKS.toInt()

    /**
     * The sing-box configuration for this core, as JSON: a SOCKS inbound on the loopback and a
     * single TUIC outbound for the profile, with every packet routed to it.
     */
    fun configJson(): String {
        val root = JsonObject()
        root.add("log", JsonObject().apply { addProperty("level", "warning") })

        val socks = JsonObject().apply {
            addProperty("type", "socks")
            addProperty("tag", "socks-in")
            addProperty("listen", AppConfig.LOOPBACK)
            addProperty("listen_port", port)
        }
        root.add("inbounds", JsonArray().apply { add(socks) })

        val tls = JsonObject().apply {
            addProperty("enabled", true)
            tlsServerName()?.let { addProperty("server_name", it) }
            addProperty("insecure", profile.insecure == true)
            add("alpn", JsonArray().apply {
                alpnProtocols().forEach { add(it) }
            })
            profile.pinnedCA256?.nullIfBlank()?.let { addProperty("pinned_peer_certificate_sha256", it) }
        }
        val tuic = JsonObject().apply {
            addProperty("type", "tuic")
            addProperty("tag", "tuic-out")
            addProperty("server", profile.server.orEmpty())
            addProperty("server_port", profile.serverPort?.toIntOrNull() ?: AppConfig.DEFAULT_PORT)
            addProperty("uuid", profile.username.orEmpty())
            addProperty("password", profile.password.orEmpty())
            profile.tuicCongestionControl?.nullIfBlank()?.let { addProperty("congestion_control", it) }
            profile.tuicUdpRelayMode?.nullIfBlank()?.let { addProperty("udp_relay_mode", it) }
            add("tls", tls)
        }
        root.add("outbounds", JsonArray().apply { add(tuic) })

        root.add("route", JsonObject().apply {
            add("rules", JsonArray())
            addProperty("final", "tuic-out")
        })

        return JsonUtil.toJson(root) ?: "{}"
    }

    /** The TLS server name: the profile's SNI, else its server when it is a domain name. */
    fun tlsServerName(): String? {
        if (!profile.sni.isNullOrBlank()) return profile.sni
        val server = profile.server.orEmpty()
        // A bare domain is a valid TLS server name; Utils.isDomainName also requires
        // Android URL patterns, which do not work in unit tests, so only exclude IPs.
        return server.takeIf { !Utils.isPureIpAddress(it) }
    }

    /** The ALPN protocols, split on commas; h3 when the profile names none. */
    fun alpnProtocols(): List<String> =
        profile.alpn?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }
            ?: listOf("h3")

    /**
     * Whether this core is the same as [other]: the same server, port, uuid, password and TUIC
     * settings, so a running core need not restart for it.
     */
    fun runsAs(other: TuicCore): Boolean {
        val a = profile
        val b = other.profile
        return a.server == b.server &&
            a.serverPort == b.serverPort &&
            a.username == b.username &&
            a.password == b.password &&
            a.tuicCongestionControl == b.tuicCongestionControl &&
            a.tuicUdpRelayMode == b.tuicUdpRelayMode &&
            a.sni == b.sni &&
            a.alpn == b.alpn &&
            a.insecure == b.insecure &&
            a.pinnedCA256 == b.pinnedCA256
    }

    companion object {
        fun of(profile: ProfileItem): TuicCore = TuicCore(profile)

        /**
         * The TUIC core a configuration runs on: the first TUIC profile among its resolved
         * outbounds, the primary first, then its hops; null when none is TUIC. One core serves
         * one profile, as one Aether core serves one profile.
         */
        fun ofOutbounds(resolvedOutbounds: List<CoreConfigContext.ResolvedOutbound>): TuicCore? {
            for (outbound in resolvedOutbounds) {
                val entries = listOf(outbound.entry) + outbound.resolvedEntries
                for (entry in entries) {
                    if (entry.profile.configType == EConfigType.TUIC) {
                        return of(entry.profile)
                    }
                }
            }
            return null
        }
    }
}
