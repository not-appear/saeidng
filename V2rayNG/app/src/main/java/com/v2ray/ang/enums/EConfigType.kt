package com.v2ray.ang.enums

import com.v2ray.ang.AppConfig

enum class EConfigType(val value: Int, val protocolScheme: String) {
    VMESS(1, AppConfig.VMESS),
    CUSTOM(2, AppConfig.CUSTOM),
    SHADOWSOCKS(3, AppConfig.SHADOWSOCKS),
    SOCKS(4, AppConfig.SOCKS),
    VLESS(5, AppConfig.VLESS),
    TROJAN(6, AppConfig.TROJAN),
    WIREGUARD(7, AppConfig.WIREGUARD),
    // SaeidNG: TUIC, added back (upstream v2rayNG left it commented out); its core is sing-box, see TuicCoreManager.
    TUIC(8, AppConfig.TUIC),
    HYSTERIA2(9, AppConfig.HYSTERIA2),
    HYSTERIA(900, AppConfig.HYSTERIA),
    HTTP(10, AppConfig.HTTP),
    MASQUE(11, AppConfig.MASQUE),

    // Fork-only type. Its value stays clear of the ranges upstream v2rayNG assigns so that a
    // type added upstream later cannot collide with it on merge.
    AETHER(500, AppConfig.AETHER),
    // SaeidNG: AnyTLS, a fork-only type like AETHER (501); its core is sing-box, see AnyTlsCoreManager.
    ANYTLS(501, AppConfig.ANYTLS),
    // SaeidNG: AmneziaWG, a fork-only type like AnyTLS (502); its core is sing-box with with_awg, see AmneziaWgCoreManager.
    AMNEZIAWG(502, AppConfig.AMNEZIAWG),
    // SaeidNG: Clash (Mihomo), a fork-only type like AmneziaWG (503); its core is Mihomo, see MihomoCoreManager.
    CLASH(503, AppConfig.CLASH),
    POLICYGROUP(101, AppConfig.CUSTOM),
    PROXYCHAIN(102, AppConfig.CUSTOM),
    CUSTOM_OUTBOUND(103, AppConfig.CUSTOM);

    companion object {
        fun fromInt(value: Int) = entries.firstOrNull { it.value == value }
    }
}
