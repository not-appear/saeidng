package com.v2ray.ang.core

import android.content.Context
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * SaeidNG: measures an AnyTLS profile's delay through its sing-box core, mirroring
 * [TuicDelayTester]: the live session's core when it runs this profile, else a
 * short-lived test core that starts, is probed through, and stops. The core is
 * single-instance on a fixed port ([AnyTlsCore.port]), so a test cannot run beside a live
 * session's core for another profile: that returns [AetherDelayTester.UNTESTED].
 */
object AnyTlsDelayTester {

    private val tests = Mutex()

    /** The delay of [profile] in milliseconds, or [AetherDelayTester.UNTESTED] when it could not be measured. */
    suspend fun measure(context: Context, guid: String, profile: ProfileItem, url: String): Long =
        measureVia(context, guid, AnyTlsCore.of(profile)) { port, deadline ->
            AetherDelayTester.cancellableRequestDelay(port, url, deadline)
        }

    /**
     * Runs [probe] against [core]: the live session when it runs this core, a test core on the
     * AnyTLS listen port while no session runs on AnyTLS, and none at all beside a session that does,
     * whose core holds that port. [probe] gets the core's SOCKS port and the deadline of the
     * budget. A chain or a custom configuration that runs on an AnyTLS core is measured this way,
     * with its own Xray configuration, which dials that port.
     */
    suspend fun measureVia(
        context: Context,
        guid: String,
        core: AnyTlsCore,
        probe: suspend (port: Int, deadline: Long) -> Long,
    ): Long = tests.withLock {
        val running = AnyTlsCoreManager.runningCore
        when {
            // The live session runs this profile's core: probe its SOCKS port.
            running != null && running.runsAs(core) && guid == MmkvManager.getSelectServer() ->
                probe(core.port, AetherDelayTester.deadlineAfter(AetherDelayTester.TEST_BUDGET_MS))
            // Another profile's core holds the port: no test beside it.
            running != null -> {
                LogUtil.i(AppConfig.TAG, "AnyTlsTest: left untested beside the live AnyTLS session, guid=$guid")
                AetherDelayTester.UNTESTED
            }
            else -> throughNewCore(context, guid, core, probe)
        }
    }

    private suspend fun throughNewCore(
        context: Context,
        guid: String,
        core: AnyTlsCore,
        probe: suspend (port: Int, deadline: Long) -> Long,
    ): Long {
        // A test core has no service to stop when it ends on its own.
        AnyTlsCoreManager.start(context, core) { }
        try {
            if (!AnyTlsCoreManager.awaitListening()) {
                LogUtil.i(AppConfig.TAG, "AnyTlsTest: test core did not listen, guid=$guid")
                return AetherDelayTester.UNTESTED
            }
            return probe(core.port, AetherDelayTester.deadlineAfter(AetherDelayTester.TEST_BUDGET_MS))
        } finally {
            AnyTlsCoreManager.stop()
        }
    }
}
