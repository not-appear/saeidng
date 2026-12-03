package com.v2ray.ang.core

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.CoreConfigContext
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.nullIfBlank
import com.v2ray.ang.fmt.AmneziaWgFmt
import com.v2ray.ang.util.JsonUtil

/**
 * SaeidNG: the local AmneziaWG core (sing-box) a configuration runs on, for one AmneziaWG profile.
 *
 * AmneziaWG is WireGuard plus obfuscation (junk packets, padding, rewritten headers,
 * signature packets). In sing-box it is a `wireguard` **endpoint** with extra fields
 * (`jc`, `jmin`, `jmax`, `s1`-`s4`, `h1`-`h4`, `i1`-`i5`), and the traffic reaches it
 * through a `direct` outbound that detours to the endpoint; the SOCKS inbound on the
 * loopback is what the profile's Xray outbound dials, see
 * CoreOutboundBuilder.toOutboundAmneziaWg. One core serves one profile; a configuration
 * with several AmneziaWG profiles of different settings runs the first, see [ofOutbounds].
 *
 * The native piece is still missing: the sing-box binary shipped here is vanilla v1.14.7,
 * which has no AmneziaWG — those endpoint fields need the `with_awg` build tag, available
 * only in the sing-box-lx fork (helloworld1479/sing-box-lx, based on sing-box
 * v1.14.0-alpha/beta). Without the tag sing-box rejects an AWG field at load time with an
 * explicit error, so this configuration is never started here: see
 * [AmneziaWgCoreManager.isSupported]. When the core is switched to that fork, flip the
 * flag there and validate this configuration with `sing-box check -c` first — the
 * endpoint/detour wiring below follows the sing-box wireguard-endpoint pattern and has
 * not been load-tested against the fork yet.
 */
data class AmneziaWgCore(val profile: ProfileItem) {

    /** The loopback port the core's SOCKS inbound listens on, the port Xray dials. */
    val port: Int = AppConfig.PORT_AMNEZIAWG_SOCKS.toInt()

    /**
     * The sing-box configuration for this core, as JSON: a SOCKS inbound on the loopback, a
     * wireguard endpoint carrying the profile's AmneziaWG fields, and a direct outbound
     * that detours to it, with every packet routed to that outbound.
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

        val addresses = JsonArray().apply {
            localAddresses().forEach { add(it) }
        }
        val peer = JsonObject().apply {
            addProperty("public_key", profile.publicKey.orEmpty())
            addProperty("address", profile.server.orEmpty())
            addProperty("port", profile.serverPort?.toIntOrNull() ?: 51820)
            add("allowed_ips", JsonArray().apply {
                add("0.0.0.0/0")
                add("::/0")
            })
            profile.preSharedKey?.nullIfBlank()?.let { addProperty("pre_shared_key", it) }
            // The profile's reserved bytes are kept for the .conf round-trip, but are not
            // written here: they are zero by default, and the endpoint's field shape for
            // them is not pinned down until the AWG core is validated, see the class note.
        }
        val endpoint = JsonObject().apply {
            addProperty("type", "wireguard")
            addProperty("tag", "awg-ep")
            add("address", addresses)
            addProperty("private_key", profile.secretKey.orEmpty())
            add("peers", JsonArray().apply { add(peer) })
            addProperty("mtu", profile.mtu ?: AmneziaWgFmt.DEFAULT_MTU)
            // AmneziaWG fields, on the wireguard endpoint (sing-box-lx, with_awg).
            profile.awgJc?.nullIfBlank()?.toIntOrNull()?.let { addProperty("jc", it) }
            profile.awgJmin?.nullIfBlank()?.toIntOrNull()?.let { addProperty("jmin", it) }
            profile.awgJmax?.nullIfBlank()?.toIntOrNull()?.let { addProperty("jmax", it) }
            profile.awgS1?.nullIfBlank()?.toIntOrNull()?.let { addProperty("s1", it) }
            profile.awgS2?.nullIfBlank()?.toIntOrNull()?.let { addProperty("s2", it) }
            profile.awgS3?.nullIfBlank()?.toIntOrNull()?.let { addProperty("s3", it) }
            profile.awgS4?.nullIfBlank()?.toIntOrNull()?.let { addProperty("s4", it) }
            addAwgHeader("h1", profile.awgH1)
            addAwgHeader("h2", profile.awgH2)
            addAwgHeader("h3", profile.awgH3)
            addAwgHeader("h4", profile.awgH4)
            profile.awgI1?.nullIfBlank()?.let { addProperty("i1", it) }
            profile.awgI2?.nullIfBlank()?.let { addProperty("i2", it) }
            profile.awgI3?.nullIfBlank()?.let { addProperty("i3", it) }
            profile.awgI4?.nullIfBlank()?.let { addProperty("i4", it) }
            profile.awgI5?.nullIfBlank()?.let { addProperty("i5", it) }
        }
        root.add("endpoints", JsonArray().apply { add(endpoint) })

        val direct = JsonObject().apply {
            addProperty("type", "direct")
            addProperty("tag", "awg-out")
            addProperty("detour", "awg-ep")
        }
        root.add("outbounds", JsonArray().apply { add(direct) })

        profile.remoteDNS?.nullIfBlank()?.let { dns ->
            val addresses = dns.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            val servers = JsonArray().apply {
                addresses.forEachIndexed { index, address ->
                    add(JsonObject().apply {
                        addProperty("tag", "dns-remote-$index")
                        addProperty("address", address)
                    })
                }
            }
            if (servers.size() > 0) {
                root.add("dns", JsonObject().apply {
                    add("servers", servers)
                    addProperty("final", "dns-remote-0")
                })
            }
        }

        root.add("route", JsonObject().apply {
            add("rules", JsonArray())
            addProperty("final", "awg-out")
        })

        return JsonUtil.toJson(root) ?: "{}"
    }

    /**
     * An H1-H4 header value: a single number goes in as a number, an AWG 2.0 "N-M" range
     * as a string, as the core reads them.
     */
    private fun JsonObject.addAwgHeader(name: String, value: String?) {
        val trimmed = value?.trim().orEmpty()
        if (trimmed.isEmpty()) return
        trimmed.toIntOrNull()?.let { addProperty(name, it) } ?: addProperty(name, trimmed)
    }

    /** The tunnel addresses, split on commas; the app's WireGuard default when the profile names none. */
    fun localAddresses(): List<String> =
        profile.localAddress?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }
            ?: listOf(AppConfig.WIREGUARD_LOCAL_ADDRESS_V4)

    /**
     * Whether this core is the same as [other]: the same endpoint, keys and AmneziaWG
     * settings, so a running core need not restart for it.
     */
    fun runsAs(other: AmneziaWgCore): Boolean {
        val a = profile
        val b = other.profile
        return a.server == b.server &&
            a.serverPort == b.serverPort &&
            a.secretKey == b.secretKey &&
            a.publicKey == b.publicKey &&
            a.preSharedKey == b.preSharedKey &&
            a.localAddress == b.localAddress &&
            a.mtu == b.mtu &&
            a.remoteDNS == b.remoteDNS &&
            a.reserved == b.reserved &&
            a.awgJc == b.awgJc &&
            a.awgJmin == b.awgJmin &&
            a.awgJmax == b.awgJmax &&
            a.awgS1 == b.awgS1 &&
            a.awgS2 == b.awgS2 &&
            a.awgS3 == b.awgS3 &&
            a.awgS4 == b.awgS4 &&
            a.awgH1 == b.awgH1 &&
            a.awgH2 == b.awgH2 &&
            a.awgH3 == b.awgH3 &&
            a.awgH4 == b.awgH4 &&
            a.awgI1 == b.awgI1 &&
            a.awgI2 == b.awgI2 &&
            a.awgI3 == b.awgI3 &&
            a.awgI4 == b.awgI4 &&
            a.awgI5 == b.awgI5
    }

    companion object {
        fun of(profile: ProfileItem): AmneziaWgCore = AmneziaWgCore(profile)

        /**
         * The AmneziaWG core a configuration runs on: the first AmneziaWG profile among its
         * resolved outbounds, the primary first, then its hops; null when none is AmneziaWG.
         * One core serves one profile, as one TUIC core serves one profile.
         */
        fun ofOutbounds(resolvedOutbounds: List<CoreConfigContext.ResolvedOutbound>): AmneziaWgCore? {
            for (outbound in resolvedOutbounds) {
                val entries = listOf(outbound.entry) + outbound.resolvedEntries
                for (entry in entries) {
                    if (entry.profile.configType == EConfigType.AMNEZIAWG) {
                        return of(entry.profile)
                    }
                }
            }
            return null
        }
    }
}
