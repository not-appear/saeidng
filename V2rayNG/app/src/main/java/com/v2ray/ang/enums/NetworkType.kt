package com.v2ray.ang.enums

enum class NetworkType(val type: String) {
    TCP("tcp"),
    KCP("kcp"),
    WS("ws"),
    HTTP_UPGRADE("httpupgrade"),
    XHTTP("xhttp"),
    HTTP("http"),
    H2("h2"),

    //QUIC("quic"),
    GRPC("grpc"),
    HYSTERIA("hysteria"),
    // SaeidNG: TUIC, a QUIC protocol like Hysteria2; its transport marker, see TuicFmt.
    TUIC("tuic"),
    // SaeidNG: AnyTLS, a TLS protocol carried by the sing-box core; its transport marker, see AnyTlsFmt.
    ANYTLS("anytls"),
    MASQUE("masque"),
    XDRIVE("xdrive");

    companion object {
        fun fromString(type: String?) = entries.find { it.type == type } ?: TCP
    }
}
