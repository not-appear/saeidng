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
 * SaeidNG: the local AnyTLS core (sing-box) a configuration runs on, for one AnyTLS profile.
 *
 * sing-box is a separate core from Xray: it dials the AnyTLS server over TLS and serves a
 * SOCKS inbound on the loopback, which the profile's Xray outbound dials, see
 * CoreOutboundBuilder.toOutboundAnyTls. One core serves one profile; a configuration with
 * several AnyTLS profiles of different settings runs the first, see [ofOutbounds]. The core
 * is the same sing-box binary the TUIC core uses, built from source in CI, see
 * compile-singbox.sh, and managed by [AnyTlsCoreManager]. AnyTLS has been a sing-box
 * outbound since 1.12.0, in the vanilla build, so no build tag is needed.
 */
data class AnyTlsCore(val profile: ProfileItem) {

    /** The loopback port the core's SOCKS inbound listens on, the port Xray dials. */
    val port: Int = AppConfig.PORT_ANYTLS_SOCKS.toInt()

    /**
     * The sing-box configuration for this core, as JSON: a SOCKS inbound on the loopback and a
     * single AnyTLS outbound for the profile, with every packet routed to it.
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
            profile.fingerPrint?.nullIfBlank()?.let {
                add("utls", JsonObject().apply {
                    addProperty("enabled", true)
                    addProperty("fingerprint", it)
                })
            }
            profile.publicKey?.nullIfBlank()?.let { publicKey ->
                add("reality", JsonObject().apply {
                    addProperty("enabled", true)
                    addProperty("public_key", publicKey)
                    profile.shortId?.nullIfBlank()?.let { addProperty("short_id", it) }
                })
            }
            profile.pinnedCA256?.nullIfBlank()?.let { addProperty("pinned_peer_certificate_sha256", it) }
        }
        val anytls = JsonObject().apply {
            addProperty("type", "anytls")
            addProperty("tag", "anytls-out")
            addProperty("server", profile.server.orEmpty())
            addProperty("server_port", profile.serverPort?.toIntOrNull() ?: 443)
            addProperty("password", profile.password.orEmpty())
            addProperty("idle_session_check_interval", "30s")
            addProperty("idle_session_timeout", "30s")
            addProperty("min_idle_session", 0)
            add("tls", tls)
        }
        root.add("outbounds", JsonArray().apply { add(anytls) })

        root.add("route", JsonObject().apply {
            add("rules", JsonArray())
            addProperty("final", "anytls-out")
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

    /** The ALPN protocols, split on commas; h2 and http/1.1 when the profile names none. */
    fun alpnProtocols(): List<String> =
        profile.alpn?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }
            ?: listOf("h2", "http/1.1")

    /**
     * Whether this core is the same as [other]: the same server, port, password and TLS
     * settings, so a running core need not restart for it.
     */
    fun runsAs(other: AnyTlsCore): Boolean {
        val a = profile
        val b = other.profile
        return a.server == b.server &&
            a.serverPort == b.serverPort &&
            a.password == b.password &&
            a.sni == b.sni &&
            a.alpn == b.alpn &&
            a.insecure == b.insecure &&
            a.fingerPrint == b.fingerPrint &&
            a.publicKey == b.publicKey &&
            a.shortId == b.shortId &&
            a.pinnedCA256 == b.pinnedCA256
    }

    companion object {
        fun of(profile: ProfileItem): AnyTlsCore = AnyTlsCore(profile)

        /**
         * The AnyTLS core a configuration runs on: the first AnyTLS profile among its resolved
         * outbounds, the primary first, then its hops; null when none is AnyTLS. One core serves
         * one profile, as one TUIC core serves one profile.
         */
        fun ofOutbounds(resolvedOutbounds: List<CoreConfigContext.ResolvedOutbound>): AnyTlsCore? {
            for (outbound in resolvedOutbounds) {
                val entries = listOf(outbound.entry) + outbound.resolvedEntries
                for (entry in entries) {
                    if (entry.profile.configType == EConfigType.ANYTLS) {
                        return of(entry.profile)
                    }
                }
            }
            return null
        }
    }
}
