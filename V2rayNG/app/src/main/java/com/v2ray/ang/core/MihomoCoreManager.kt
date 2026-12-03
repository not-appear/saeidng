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
 * SaeidNG: the local Mihomo core (Clash Meta) process, one per Clash profile, see [MihomoCore].
 *
 * Mihomo is built from source in CI, see compile-mihomo.sh, and shipped as libmihomo.so
 * beside the other native cores. The manager starts it with the configuration [MihomoCore]
 * writes, on the fixed loopback port [AppConfig.PORT_MIHOMO_SOCKS], and stops it when the
 * session ends. Unlike the Aether core, the Mihomo core dials its servers directly, not
 * through Xray, so it starts before Xray and the session waits for it to listen, see
 * [awaitListening]. A single thread owns the process; every call is safe from any thread.
 *
 * The core runs as `libmihomo.so -f <config> -d <filesDir>`: -f names the Clash YAML
 * configuration file, -d the directory its other files (geo data, caches) live in.
 */
object MihomoCoreManager {

    private const val BINARY_NAME = "libmihomo.so"
    private const val CONFIG_NAME = "mihomo-config.yaml"

    /** How long the session waits for the core to listen, before refusing the start. */
    const val LISTEN_WAIT_MS = 5_000L

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "mihomo-core").apply { isDaemon = true }
    }

    @Volatile
    private var process: Process? = null

    @Volatile
    private var current: MihomoCore? = null

    /** True when the core process is alive. */
    val isRunning: Boolean get() = process?.isAlive == true

    /** The core now running, or null when none is. */
    val runningCore: MihomoCore? get() = current.takeIf { isRunning }

    fun binary(context: Context): File =
        File(context.applicationInfo.nativeLibraryDir, BINARY_NAME)

    fun isSupported(context: Context): Boolean = binary(context).canExecute()

    fun configFile(context: Context): File =
        File(context.filesDir, CONFIG_NAME)

    /**
     * Starts the core for [core], replacing any core now running. The process starts on the
     * manager's thread; [onExit] runs when it ends on its own. Returns at once; the caller waits
     * for the core with [awaitListening].
     */
    @Synchronized
    fun start(context: Context, core: MihomoCore, onExit: () -> Unit) {
        stop()
        val appContext = context.applicationContext
        current = core
        executor.execute {
            val config = try {
                val file = configFile(appContext)
                file.writeText(core.configYaml())
                file
            } catch (e: IOException) {
                LogUtil.e(AppConfig.TAG, "MihomoCore: failed to write the Mihomo configuration", e)
                current = null
                onExit()
                return@execute
            }
            val process = try {
                ProcessBuilder(
                    listOf(
                        binary(appContext).absolutePath,
                        "-f", config.absolutePath,
                        "-d", appContext.filesDir.absolutePath,
                    )
                ).redirectErrorStream(true).start()
            } catch (e: IOException) {
                LogUtil.e(AppConfig.TAG, "MihomoCore: failed to launch mihomo", e)
                current = null
                onExit()
                return@execute
            }
            synchronized(this@MihomoCoreManager) {
                // A stop that came while the process started owns what follows.
                if (current !== core) {
                    end(process)
                    return@execute
                }
                this@MihomoCoreManager.process = process
            }
            thread(name = "mihomo-core-output", isDaemon = true) { watch(core, process, onExit) }
        }
    }

    /**
     * True when the core's mixed port answers within [timeoutMs]; false when it does not, or
     * when no core is running. The session calls this after [start] before starting Xray, whose
     * Clash outbound dials the port as soon as it starts.
     */
    fun awaitListening(timeoutMs: Long = LISTEN_WAIT_MS): Boolean {
        val port = AppConfig.PORT_MIHOMO_SOCKS.toInt()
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
     * that ends on its own ends the session's Clash traffic, so [onExit] runs.
     */
    private fun watch(core: MihomoCore, process: Process, onExit: () -> Unit) {
        try {
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    if (line.isNotBlank()) {
                        LogUtil.d(AppConfig.TAG, "MihomoCore: $line")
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
            LogUtil.w(AppConfig.TAG, "MihomoCore: mihomo ended, profile=${core.profile.remarks}")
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
