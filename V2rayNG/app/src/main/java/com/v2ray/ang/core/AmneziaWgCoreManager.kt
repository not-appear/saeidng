package com.v2ray.ang.core

import android.content.Context
import com.v2ray.ang.AppConfig
import com.v2ray.ang.util.LogUtil
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * SaeidNG: the local AmneziaWG core (sing-box) process, one per AmneziaWG profile, see
 * [AmneziaWgCore]. The manager mirrors [TuicCoreManager], with one difference that is
 * the whole point of this file: the core cannot run yet.
 *
 * The sing-box binary shipped here is vanilla v1.14.7, which has no AmneziaWG: the
 * endpoint fields need the `with_awg` build tag, available only in the sing-box-lx fork
 * (helloworld1479/sing-box-lx, based on sing-box v1.14.0-alpha/beta, NOT the stable
 * v1.14.7 the TUIC and AnyTLS cores run on). Switching the core to that fork now would
 * downgrade the core under the TUIC path, whose first real test is still pending, so the
 * switch was deliberately NOT made in this pass. To enable AmneziaWG later:
 *   1. Point compile-singbox.sh at the fork (git clone --recurse-submodules, the
 *      with_awg code lives in the Leadaxe/wireguard-go submodule) and build it with
 *      `make -f Makefile.lx lx-build`, so the shipped libsing-box.so carries with_awg.
 *   2. Validate the configuration [AmneziaWgCore] writes with `sing-box check -c`
 *      against that binary, and fix the endpoint/detour wiring if it complains.
 *   3. Flip [SUPPORTED] below to true.
 * Until then [isSupported] is false, [start] refuses, and the delay tester reports
 * UNTESTED, so an AmneziaWG profile is stored and shown but never pretends to connect.
 */
object AmneziaWgCoreManager {

    /**
     * False until the shipped sing-box carries AmneziaWG (with_awg), see the class note.
     * This is the one flag the fork switch flips.
     */
    const val SUPPORTED = false

    private const val BINARY_NAME = "libsing-box.so"
    private const val CONFIG_NAME = "amneziawg-singbox.json"

    /** How long the session waits for the core to listen, before refusing the start. */
    const val LISTEN_WAIT_MS = 5_000L

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "amneziawg-core").apply { isDaemon = true }
    }

    @Volatile
    private var process: Process? = null

    @Volatile
    private var current: AmneziaWgCore? = null

    /** True when the core process is alive. */
    val isRunning: Boolean get() = process?.isAlive == true

    /** The core now running, or null when none is. */
    val runningCore: AmneziaWgCore? get() = current.takeIf { isRunning }

    fun binary(context: Context): File =
        File(context.applicationInfo.nativeLibraryDir, BINARY_NAME)

    /** False until the shipped sing-box carries AmneziaWG, see [SUPPORTED]. */
    fun isSupported(context: Context): Boolean = SUPPORTED && binary(context).canExecute()

    fun configFile(context: Context): File =
        File(context.filesDir, CONFIG_NAME)

    /**
     * Starts the core for [core], replacing any core now running. Refuses at once while
     * the core is unsupported, see [SUPPORTED]: nothing starts, and [onExit] is not
     * called, because nothing exited. When supported, the process starts on the manager's
     * thread; [onExit] runs when it ends on its own. Returns at once; the caller waits
     * for the core with [awaitListening].
     */
    @Synchronized
    fun start(context: Context, core: AmneziaWgCore, onExit: () -> Unit) {
        if (!SUPPORTED) {
            LogUtil.w(AppConfig.TAG, "AmneziaWgCore: not supported, the shipped sing-box has no AmneziaWG (with_awg); refusing to start, profile=${core.profile.remarks}")
            return
        }
        stop()
        val appContext = context.applicationContext
        current = core
        executor.execute {
            val config = try {
                val file = configFile(appContext)
                file.writeText(core.configJson())
                file
            } catch (e: IOException) {
                LogUtil.e(AppConfig.TAG, "AmneziaWgCore: failed to write the sing-box configuration", e)
                current = null
                onExit()
                return@execute
            }
            val process = try {
                ProcessBuilder(
                    listOf(binary(appContext).absolutePath, "run", "-c", config.absolutePath)
                ).redirectErrorStream(true).start()
            } catch (e: IOException) {
                LogUtil.e(AppConfig.TAG, "AmneziaWgCore: failed to launch sing-box", e)
                current = null
                onExit()
                return@execute
            }
            synchronized(this@AmneziaWgCoreManager) {
                // A stop that came while the process started owns what follows.
                if (current !== core) {
                    end(process)
                    return@execute
                }
                this@AmneziaWgCoreManager.process = process
            }
            thread(name = "amneziawg-core-output", isDaemon = true) { watch(core, process, onExit) }
        }
    }

    /**
     * True when the core's SOCKS port answers within [timeoutMs]; false when it does not, or
     * when no core is running. The session calls this after [start] before starting Xray, whose
     * AmneziaWG outbound dials the port as soon as it starts.
     */
    fun awaitListening(timeoutMs: Long = LISTEN_WAIT_MS): Boolean {
        val port = AppConfig.PORT_AMNEZIAWG_SOCKS.toInt()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!isRunning) return false
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(AppConfig.LOOPBACK, port), 200)
                    return true
                }
            } catch (_: IOException) {
                // Not listening yet; keep waiting.
            }
            Thread.sleep(100)
        }
        return isRunning && try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(AppConfig.LOOPBACK, port), 200)
                true
            }
        } catch (_: IOException) {
            false
        }
    }

    /** Stops the core, if one runs. A start that follows waits for the old process to end. */
    @Synchronized
    fun stop() {
        val running = process ?: run {
            current = null
            return
        }
        process = null
        current = null
        executor.execute { end(running) }
    }

    /**
     * Drains the core's output so a full buffer cannot stall it, and reports its exit. A core
     * that ends on its own ends the session's AmneziaWG traffic, so [onExit] runs.
     */
    private fun watch(core: AmneziaWgCore, process: Process, onExit: () -> Unit) {
        try {
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    if (line.isNotBlank()) {
                        LogUtil.d(AppConfig.TAG, "AmneziaWgCore: $line")
                    }
                }
            }
        } catch (_: IOException) {
            // The stream ends when the process does; nothing to report.
        } finally {
            try {
                process.waitFor()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            synchronized(this) {
                if (this.process === process) {
                    this.process = null
                    current = null
                }
            }
            LogUtil.w(AppConfig.TAG, "AmneziaWgCore: sing-box ended, profile=${core.profile.remarks}")
            onExit()
        }
    }

    private fun end(process: Process) {
        try {
            process.destroy()
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                process.destroyForcibly()
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            process.destroyForcibly()
        } catch (_: Exception) {
            // The process is gone already; nothing to end.
        }
    }
}
