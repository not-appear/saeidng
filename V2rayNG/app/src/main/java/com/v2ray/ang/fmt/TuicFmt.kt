package com.v2ray.ang.fmt

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.enums.NetworkType
import com.v2ray.ang.extension.idnHost
import com.v2ray.ang.extension.isNotNullEmpty
import com.v2ray.ang.extension.nullIfBlank
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.Utils
import java.net.URI

/**
 * SaeidNG: TUIC (TUICv5) link parser and serializer.
 *
 * Link form (TUICv5, as Hiddify and sing-box write it):
 *   tuic://<uuid>:<password>@<host>:<port>?congestion_control=bbr&udp_relay_mode=native&alpn=h3&sni=<sni>&allow_insecure=1#<name>
 *
 * The uuid is kept in [ProfileItem.username], the password in [ProfileItem.password]. The TUIC
 * traffic itself is carried by the local sing-box core, see TuicCoreManager; the outbound this
 * profile builds is a SOCKS outbound to that core on the loopback, see CoreOutboundBuilder.
 */
object TuicFmt : FmtBase() {

    /** Congestion controls TUICv5 takes, as its link and sing-box name them. */
    val CONGESTION_CONTROLS = listOf("cubic", "new_reno", "bbr")

    /** UDP relay modes TUICv5 takes, as its link and sing-box name them. */
    val UDP_RELAY_MODES = listOf("native", "quic")

    /**
     * Parses a TUIC URI string into a ProfileItem object.
     *
     * @param str the TUIC URI string to parse
     * @return the parsed ProfileItem object, or null if parsing fails
     */
    fun parse(str: String): ProfileItem {
        val config = ProfileItem.create(EConfigType.TUIC)

        val uri = URI(Utils.fixIllegalUrl(str))
        config.remarks = Utils.decodeURIComponent(uri.fragment.orEmpty()).let { it.ifEmpty { "none" } }
        config.server = uri.idnHost
        config.serverPort = (if (uri.port == -1) AppConfig.DEFAULT_PORT else uri.port).toString()
        // The user info is uuid:password; the uuid holds no colon, so the first one splits them.
        val userInfo = uri.userInfo.orEmpty()
        val colonAt = userInfo.indexOf(':')
        if (colonAt >= 0) {
            config.username = Utils.decodeURIComponent(userInfo.substring(0, colonAt))
            config.password = Utils.decodeURIComponent(userInfo.substring(colonAt + 1))
        } else {
            config.username = Utils.decodeURIComponent(userInfo)
        }
        config.security = AppConfig.TLS
        config.network = NetworkType.TUIC.type
        config.alpn = "h3"
        config.insecure = false

        if (!uri.rawQuery.isNullOrEmpty()) {
            val queryParam = getQueryParam(uri)

            getItemFormQuery(config, queryParam)

            config.security = queryParam["security"] ?: AppConfig.TLS
            config.tuicCongestionControl = queryParam["congestion_control"]?.takeIf { it in CONGESTION_CONTROLS }
            config.tuicUdpRelayMode = queryParam["udp_relay_mode"]?.takeIf { it in UDP_RELAY_MODES }
            config.pinnedCA256 = queryParam["pinSHA256"] ?: config.pinnedCA256
            // The shared query reader sets the network from "type"; a TUIC link carries no
            // transport of its own, so it stays TUIC.
            config.network = NetworkType.TUIC.type
            // A TUIC link without an alpn still speaks QUIC; h3 is its ALPN.
            if (config.alpn.isNullOrBlank()) {
                config.alpn = "h3"
            }
        }

        return config
    }

    /**
     * Converts a ProfileItem object to a URI string.
     *
     * @param config the ProfileItem object to convert
     * @return the converted URI string
     */
    fun toUri(config: ProfileItem): String {
        val dicQuery = HashMap<String, String>()

        config.security.let { if (it != null) dicQuery["security"] = it }
        config.tuicCongestionControl?.nullIfBlank()?.let { dicQuery["congestion_control"] = it }
        config.tuicUdpRelayMode?.nullIfBlank()?.let { dicQuery["udp_relay_mode"] = it }
        config.sni?.nullIfBlank()?.let { dicQuery["sni"] = it }
        config.alpn?.nullIfBlank()?.let { dicQuery["alpn"] = it }
        config.insecure.let { dicQuery["allow_insecure"] = if (it == true) "1" else "0" }
        if (config.pinnedCA256.isNotNullEmpty()) {
            dicQuery["pinSHA256"] = config.pinnedCA256.orEmpty()
        }
        // PattNG: ECH travels in TUIC links too, as in Hysteria2 links
        config.echConfigList?.nullIfBlank()?.let { dicQuery["ech"] = it }
        config.echOutbound?.nullIfBlank()?.let { dicQuery["echOutbound"] = it }
        // PattNG: fm too, which parse reads back through getItemFormQuery as in the other links
        config.finalMask?.nullIfBlank()?.let { dicQuery["fm"] = it }
        config.dialMode?.nullIfBlank()?.let { dicQuery["dialMode"] = it }

        // The user info is uuid:password; each half is encoded on its own so the colon between
        // them stays a colon (the shared toUri would encode it as %3A).
        val userInfo = "${Utils.encodeURIComponent(config.username.orEmpty())}:${Utils.encodeURIComponent(config.password.orEmpty())}"
        val query = if (dicQuery.isNotEmpty()) {
            "?" + dicQuery.toList().joinToString(separator = "&") { it.first + "=" + Utils.encodeURIComponent(it.second) }
        } else {
            ""
        }
        val url = String.format(
            "%s@%s:%s",
            userInfo,
            Utils.getIpv6Address(HttpUtil.toIdnDomain(config.server.orEmpty())),
            config.serverPort
        )
        return "${url}${query}#${Utils.encodeURIComponent(config.remarks)}"
    }
}
