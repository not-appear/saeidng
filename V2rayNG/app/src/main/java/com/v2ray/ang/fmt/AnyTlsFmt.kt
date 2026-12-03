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
 * SaeidNG: AnyTLS link parser and serializer.
 *
 * Link form (Trojan-style, as Karing, Hiddify and the v2rayN mods write it):
 *   anytls://<password>@<host>:<port>?sni=<sni>&insecure=0&alpn=<alpn>&fp=<fingerprint>&pbk=<reality-pbk>&sid=<reality-sid>#<name>
 *
 * TLS is always on for AnyTLS (sing-box requires it); `pbk`/`sid` carry REALITY inside
 * that TLS. The password is kept in [ProfileItem.password]; the REALITY public key and
 * short id in [ProfileItem.publicKey] and [ProfileItem.shortId], as for VLESS/Trojan.
 * The traffic itself is carried by the local sing-box core, see AnyTlsCoreManager; the
 * outbound this profile builds is a SOCKS outbound to that core on the loopback, see
 * CoreOutboundBuilder.
 */
object AnyTlsFmt : FmtBase() {

    /**
     * Parses an AnyTLS URI string into a ProfileItem object.
     *
     * @param str the AnyTLS URI string to parse
     * @return the parsed ProfileItem object, or null if parsing fails
     */
    fun parse(str: String): ProfileItem {
        val config = ProfileItem.create(EConfigType.ANYTLS)

        val uri = URI(Utils.fixIllegalUrl(str))
        config.remarks = Utils.decodeURIComponent(uri.fragment.orEmpty()).let { it.ifEmpty { "none" } }
        config.server = uri.idnHost
        config.serverPort = (if (uri.port == -1) 443 else uri.port).toString()
        // The user info is the password alone; a client that writes user:password has its
        // password after the colon.
        val userInfo = uri.userInfo.orEmpty()
        val colonAt = userInfo.indexOf(':')
        config.password = Utils.decodeURIComponent(if (colonAt >= 0) userInfo.substring(colonAt + 1) else userInfo)
        config.security = AppConfig.TLS
        config.network = NetworkType.ANYTLS.type
        config.insecure = false

        if (!uri.rawQuery.isNullOrEmpty()) {
            val queryParam = getQueryParam(uri)

            getItemFormQuery(config, queryParam)

            // AnyTLS is TLS-only; REALITY lives inside that TLS (pbk/sid), not in security.
            config.security = AppConfig.TLS
            // sni, peer and host all name the TLS server name in AnyTLS links; the shared
            // query reader only takes sni, and reads host into the HTTP host field, which
            // has no meaning here.
            if (config.sni.isNullOrBlank()) {
                config.sni = queryParam["peer"] ?: queryParam["host"]
            }
            config.host = null
            // The shared query reader sets the network from "type"; an AnyTLS link carries
            // no transport of its own, so it stays AnyTLS.
            config.network = NetworkType.ANYTLS.type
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

        config.sni?.nullIfBlank()?.let { dicQuery["sni"] = it }
        config.alpn?.nullIfBlank()?.let { dicQuery["alpn"] = it }
        config.insecure.let { dicQuery["allow_insecure"] = if (it == true) "1" else "0" }
        config.fingerPrint?.nullIfBlank()?.let { dicQuery["fp"] = it }
        config.publicKey?.nullIfBlank()?.let { dicQuery["pbk"] = it }
        config.shortId?.nullIfBlank()?.let { dicQuery["sid"] = it }
        if (config.pinnedCA256.isNotNullEmpty()) {
            dicQuery["pcs"] = config.pinnedCA256.orEmpty()
        }
        // PattNG: ECH travels in AnyTLS links too, as in TUIC links
        config.echConfigList?.nullIfBlank()?.let { dicQuery["ech"] = it }
        config.echOutbound?.nullIfBlank()?.let { dicQuery["echOutbound"] = it }
        config.finalMask?.nullIfBlank()?.let { dicQuery["fm"] = it }
        config.dialMode?.nullIfBlank()?.let { dicQuery["dialMode"] = it }

        val query = if (dicQuery.isNotEmpty()) {
            "?" + dicQuery.toList().joinToString(separator = "&") { it.first + "=" + Utils.encodeURIComponent(it.second) }
        } else {
            ""
        }
        val url = String.format(
            "%s@%s:%s",
            Utils.encodeURIComponent(config.password.orEmpty()),
            Utils.getIpv6Address(HttpUtil.toIdnDomain(config.server.orEmpty())),
            config.serverPort
        )
        return "${url}${query}#${Utils.encodeURIComponent(config.remarks)}"
    }
}
