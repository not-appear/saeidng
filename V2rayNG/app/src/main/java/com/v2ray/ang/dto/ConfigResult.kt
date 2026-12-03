package com.v2ray.ang.dto

import com.v2ray.ang.core.AetherCore
import com.v2ray.ang.core.AmneziaWgCore
import com.v2ray.ang.core.AnyTlsCore
import com.v2ray.ang.core.MihomoCore
import com.v2ray.ang.core.TuicCore

data class ConfigResult(
    var status: Boolean,
    var guid: String? = null,
    var content: String = "",
    var errorMessage: String = "",
    /** True when [errorMessage] is a localized resource string meant for the screen. */
    var localizedError: Boolean = false,
    /** The Aether core the configuration runs on, when it has an Aether outbound; the daemon starts it. */
    var aetherCore: AetherCore? = null,
    /** SaeidNG: the TUIC core the configuration runs on, when it has a TUIC outbound; the daemon starts it. */
    var tuicCore: TuicCore? = null,
    /** SaeidNG: the AnyTLS core the configuration runs on, when it has an AnyTLS outbound; the daemon starts it. */
    var anyTlsCore: AnyTlsCore? = null,
    /** SaeidNG: the AmneziaWG core the configuration runs on, when it has an AmneziaWG outbound; the daemon starts it once the core carries with_awg. */
    var amneziaWgCore: AmneziaWgCore? = null,
    /** SaeidNG: the Mihomo core the configuration runs on, when it has a Clash outbound; the daemon starts it. */
    var mihomoCore: MihomoCore? = null,
)
