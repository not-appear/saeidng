package com.v2ray.ang.fmt

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.nullIfBlank
import com.v2ray.ang.util.Utils
import java.net.URI

/**
 * SaeidNG: AmneziaWG link parser and serializer.
 *
 * Link forms (as Hiddify and the Amnezia clients write them):
 *   amneziawg://<base64url of a .conf>#<name>
 *   awg://<base64url of a .conf>#<name>
 *   wg://<base64url of a .conf>#<name>
 *   vpn://<base64url of a .conf>#<name>
 *   amneziawg://<private-key>@<host>:<port>?publickey=...&address=...&jc=...&s1=...#<name>
 *
 * A .conf is the AmneziaWG configuration file: an [Interface] section (PrivateKey,
 * Address, DNS, MTU, Jc/Jmin/Jmax, S1-S4, H1-H4, I1-I5) and a [Peer] section
 * (PublicKey, PresharedKey, AllowedIPs, Endpoint, PersistentKeepalive). The obfuscation
 * keys live in [ProfileItem.awgJc] and friends; the WireGuard keys and addresses reuse
 * the profile's WireGuard fields. A link whose .conf carries no obfuscation key is plain
 * WireGuard, and parses as a WIREGUARD profile; only amneziawg:// and awg:// force the
 * AMNEZIAWG type. The share form is always the base64 .conf, as the Amnezia clients
 * write it.
 *
 * The native piece is still missing: the sing-box core shipped here is vanilla v1.14.7,
 * which has no AmneziaWG; the core that can run these profiles needs the `with_awg`
 * build tag (sing-box-lx fork), see AmneziaWgCoreManager. Until then a parsed profile
 * is stored and shown, but cannot connect.
 */
object AmneziaWgFmt : FmtBase() {

    /** The obfuscation keys of a .conf, lowercase as parsed; their presence makes a link AmneziaWG. */
    val AWG_KEYS = setOf(
        "jc", "jmin", "jmax",
        "s1", "s2", "s3", "s4",
        "h1", "h2", "h3", "h4",
        "i1", "i2", "i3", "i4", "i5"
    )

    /** The client MTU AmneziaWG recommends; the S3/S4 junk leaves less room than plain WireGuard's 1420. */
    const val DEFAULT_MTU = 1280

    /**
     * Parses an AmneziaWG (or plain WireGuard, when the link carries no obfuscation) URI
     * string into a ProfileItem object.
     *
     * @param str the URI string to parse
     * @return the parsed ProfileItem object, or null if parsing fails
     */
    fun parse(str: String): ProfileItem? {
        val forcedAwg = str.startsWith(AppConfig.AMNEZIAWG, ignoreCase = true) ||
            str.startsWith(AppConfig.AWG, ignoreCase = true)
        val afterScheme = str.substringAfter("://", "")
        if (afterScheme.isEmpty()) return null
        // The fragment is the name, in both link forms.
        val body = afterScheme.substringBefore("#")
        val remarks = Utils.decodeURIComponent(afterScheme.substringAfter("#", "")).let { it.ifEmpty { "none" } }

        // A "@" marks the URI-shaped form (private-key@host:port); base64 never holds one.
        return if ("@" in body) parseUriForm(body, remarks, forcedAwg) else parseConfForm(body, remarks, forcedAwg)
    }

    private fun parseUriForm(body: String, remarks: String, forcedAwg: Boolean): ProfileItem? {
        // The private key is base64 and may hold "/" (and "+" and "="), which a URI would
        // read as a path: encode the user info first, then parse the rest as a URI.
        val at = body.lastIndexOf('@')
        if (at < 0) return null
        val encodedBody = "${Utils.encodeURIComponent(body.substring(0, at))}@${body.substring(at + 1)}"
        val uri = try {
            URI(Utils.fixIllegalUrl("${AppConfig.AMNEZIAWG}$encodedBody"))
        } catch (_: Exception) {
            return null
        }
        if (uri.host.isNullOrBlank() && uri.rawAuthority.isNullOrBlank()) return null
        val queryParam = if (!uri.rawQuery.isNullOrEmpty()) getQueryParam(uri) else emptyMap()
        val hasAwg = forcedAwg || queryParam.keys.any { it.lowercase() in AWG_KEYS }

        val config = ProfileItem.create(if (hasAwg) EConfigType.AMNEZIAWG else EConfigType.WIREGUARD)
        config.remarks = remarks
        config.secretKey = Utils.decodeURIComponent(uri.userInfo.orEmpty())
        // The host of a URI-shaped link is the endpoint; an IPv6 host stays unbracketed here.
        config.server = uri.host ?: uri.rawAuthority?.substringBefore(":")
        config.serverPort = (if (uri.port == -1) 51820 else uri.port).toString()
        config.publicKey = queryParam["publickey"].orEmpty()
        config.preSharedKey = queryParam["presharedkey"]?.nullIfBlank()
        config.localAddress = queryParam["address"] ?: ""
        config.remoteDNS = queryParam["dns"] ?: ""
        config.mtu = Utils.parseInt(queryParam["mtu"] ?: if (hasAwg) DEFAULT_MTU.toString() else AppConfig.WIREGUARD_LOCAL_MTU)
        config.reserved = queryParam["reserved"] ?: "0,0,0"
        if (hasAwg) {
            readAwgParams(config, queryParam)
        }
        return config
    }

    private fun parseConfForm(body: String, remarks: String, forcedAwg: Boolean): ProfileItem? {
        // The base64 may itself be percent-encoded by the client that wrote the link.
        val conf = Utils.decode(Utils.decodeURIComponent(body)).takeIf { it.contains("[Interface]", ignoreCase = true) } ?: return null
        val interfaceParams: MutableMap<String, String> = mutableMapOf()
        val peerParams: MutableMap<String, String> = mutableMapOf()
        var currentSection: String? = null

        conf.lines().forEach { line ->
            val trimmedLine = line.trim()
            if (trimmedLine.isEmpty() || trimmedLine.startsWith("#")) return@forEach
            when {
                trimmedLine.startsWith("[Interface]", ignoreCase = true) -> currentSection = "Interface"
                trimmedLine.startsWith("[Peer]", ignoreCase = true) -> currentSection = "Peer"
                else -> {
                    if (currentSection != null) {
                        val parts = trimmedLine.split("=", limit = 2).map { it.trim() }
                        if (parts.size == 2) {
                            val key = parts[0].lowercase()
                            val value = parts[1]
                            when (currentSection) {
                                "Interface" -> interfaceParams[key] = value
                                "Peer" -> peerParams[key] = value
                            }
                        }
                    }
                }
            }
        }

        val hasAwg = forcedAwg || interfaceParams.keys.any { it in AWG_KEYS }
        val config = ProfileItem.create(if (hasAwg) EConfigType.AMNEZIAWG else EConfigType.WIREGUARD)
        config.remarks = remarks
        config.secretKey = interfaceParams["privatekey"].orEmpty()
        config.localAddress = interfaceParams["address"] ?: ""
        config.remoteDNS = interfaceParams["dns"] ?: ""
        config.mtu = Utils.parseInt(interfaceParams["mtu"] ?: if (hasAwg) DEFAULT_MTU.toString() else AppConfig.WIREGUARD_LOCAL_MTU)
        config.publicKey = peerParams["publickey"].orEmpty()
        config.preSharedKey = peerParams["presharedkey"]?.nullIfBlank()
        val endpoint = peerParams["endpoint"].orEmpty()
        val (server, port) = when {
            // IPv6
            endpoint.startsWith("[") ->
                endpoint.substringAfter("[").substringBefore("]") to
                    endpoint.substringAfter("]").removePrefix(":")
            // Domain/IPv4
            endpoint.count { it == ':' } == 1 ->
                endpoint.substringBefore(":") to endpoint.substringAfter(":")
            // No port
            else -> endpoint to ""
        }
        config.server = server
        config.serverPort = port.ifEmpty { "51820" }
        config.reserved = peerParams["reserved"] ?: "0,0,0"
        if (hasAwg) {
            readAwgParams(config, interfaceParams)
        }
        return config
    }

    private fun readAwgParams(config: ProfileItem, params: Map<String, String>) {
        // A .conf's keys are lowercased while parsing; a link's query keys may not be.
        val lower = params.entries.associate { it.key.lowercase() to it.value }
        config.awgJc = lower["jc"]?.nullIfBlank()
        config.awgJmin = lower["jmin"]?.nullIfBlank()
        config.awgJmax = lower["jmax"]?.nullIfBlank()
        config.awgS1 = lower["s1"]?.nullIfBlank()
        config.awgS2 = lower["s2"]?.nullIfBlank()
        config.awgS3 = lower["s3"]?.nullIfBlank()
        config.awgS4 = lower["s4"]?.nullIfBlank()
        config.awgH1 = lower["h1"]?.nullIfBlank()
        config.awgH2 = lower["h2"]?.nullIfBlank()
        config.awgH3 = lower["h3"]?.nullIfBlank()
        config.awgH4 = lower["h4"]?.nullIfBlank()
        config.awgI1 = lower["i1"]?.nullIfBlank()
        config.awgI2 = lower["i2"]?.nullIfBlank()
        config.awgI3 = lower["i3"]?.nullIfBlank()
        config.awgI4 = lower["i4"]?.nullIfBlank()
        config.awgI5 = lower["i5"]?.nullIfBlank()
    }

    /**
     * The AmneziaWG configuration file of [config], as the clients write it. AllowedIPs
     * stays the client default (all traffic through the tunnel); PersistentKeepalive has
     * no field on the profile and is left to the core's default.
     */
    fun toConf(config: ProfileItem): String {
        val lines = mutableListOf<String>()
        lines += "[Interface]"
        lines += "PrivateKey = ${config.secretKey.orEmpty()}"
        config.localAddress?.nullIfBlank()?.let { lines += "Address = $it" }
        config.remoteDNS?.nullIfBlank()?.let { lines += "DNS = $it" }
        lines += "MTU = ${config.mtu ?: DEFAULT_MTU}"
        config.awgJc?.nullIfBlank()?.let { lines += "Jc = $it" }
        config.awgJmin?.nullIfBlank()?.let { lines += "Jmin = $it" }
        config.awgJmax?.nullIfBlank()?.let { lines += "Jmax = $it" }
        config.awgS1?.nullIfBlank()?.let { lines += "S1 = $it" }
        config.awgS2?.nullIfBlank()?.let { lines += "S2 = $it" }
        config.awgS3?.nullIfBlank()?.let { lines += "S3 = $it" }
        config.awgS4?.nullIfBlank()?.let { lines += "S4 = $it" }
        config.awgH1?.nullIfBlank()?.let { lines += "H1 = $it" }
        config.awgH2?.nullIfBlank()?.let { lines += "H2 = $it" }
        config.awgH3?.nullIfBlank()?.let { lines += "H3 = $it" }
        config.awgH4?.nullIfBlank()?.let { lines += "H4 = $it" }
        config.awgI1?.nullIfBlank()?.let { lines += "I1 = $it" }
        config.awgI2?.nullIfBlank()?.let { lines += "I2 = $it" }
        config.awgI3?.nullIfBlank()?.let { lines += "I3 = $it" }
        config.awgI4?.nullIfBlank()?.let { lines += "I4 = $it" }
        config.awgI5?.nullIfBlank()?.let { lines += "I5 = $it" }
        lines += ""
        lines += "[Peer]"
        lines += "PublicKey = ${config.publicKey.orEmpty()}"
        config.preSharedKey?.nullIfBlank()?.let { lines += "PresharedKey = $it" }
        lines += "AllowedIPs = 0.0.0.0/0, ::/0"
        val server = config.server.orEmpty()
        val port = config.serverPort?.nullIfBlank() ?: "51820"
        val endpoint = if (Utils.isPureIpAddress(server) && server.contains(":")) "[$server]:$port" else "$server:$port"
        lines += "Endpoint = $endpoint"
        return lines.joinToString("\n")
    }

    /**
     * Converts a ProfileItem object to a URI string: the base64 .conf form, as the Amnezia
     * clients write it.
     *
     * @param config the ProfileItem object to convert
     * @return the converted URI string
     */
    fun toUri(config: ProfileItem): String {
        // Base64url without padding, as the clients write it; Utils.decode reads both forms.
        val encoded = Utils.encode(toConf(config))
            .replace('+', '-').replace('/', '_').trimEnd('=')
        return "$encoded#${Utils.encodeURIComponent(config.remarks)}"
    }
}
