package com.v2ray.ang.handler

import android.content.Context
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.CoreConfigManager
import com.v2ray.ang.core.CoreNativeManager
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * SaeidNG: an Ookla-like speed test of one config at a time, through that
 * config's own tunnel, short by design (about four seconds down and four
 * up, byte-capped) so testing a whole subscription stays affordable. It is
 * user-initiated only; nothing here runs in the background or iterates on
 * its own — the screen walks the chosen configs one by one and can stop.
 *
 * How a config is tested without disturbing the active connection: the
 * config's speed-test configuration (the same one the delay test builds,
 * LegacyOutboundFlattener included) is handed to
 * [CoreNativeManager.openExit] with its main outbound renamed to the
 * exit-node tag. That opens a mixed proxy inbound on loopback in this
 * (UI) process's own Xray instance — the running VPN/proxy session lives
 * in the daemon process and is not touched, and the selected config does
 * not change. Plain HTTP requests through that inbound then measure
 * public speed-test endpoints: Cloudflare first (speed.cloudflare.com,
 * the same ones its own test uses: `/meta` for the exit IP/ISP/country,
 * `/__down?bytes=N` for download and ping, `/__up` for upload, spread
 * over the t0–t2 hosts), with LibreSpeed public servers as fallback —
 * Cloudflare refuses its speed test (HTTP 403) to some exits, notably
 * datacenter ones, which is exactly where many configs exit; the first
 * provider whose ping answers measures the config. Requests carry a
 * browser user-agent (and Cloudflare referer/origin) for the same
 * reason: a non-browser agent is refused even where a browser is not.
 * Payloads are small and adaptive: a phase stops early once its rate
 * is stable, so a typical config costs a few MB and a few seconds.
 *
 * Aether configs (which need their own core running beside Xray) and
 * policy-group configs (a balancer, no single main outbound) are refused
 * with a plain message instead of a wrong number.
 *
 * Results are kept as a JSON array in settings storage under
 * [AppConfig.PREF_SPEED_TEST_HISTORY], newest first, capped at
 * [HISTORY_LIMIT]; settings storage rides in backup/restore, so the
 * history survives both. An entry names the config and its subscription
 * and protocol/server as they were when tested, so entries stay
 * comparable after the config itself changes or goes.
 */
object ConfigSpeedTest {

    /** One measured (or failed) config, as stored in the history. */
    data class Entry(
        val id: String,
        val guid: String,
        val configName: String,
        val subscriptionName: String,
        val protocol: String,
        val server: String,
        val network: String?,
        val security: String?,
        val testedAtMillis: Long,
        val pingMs: Double?,
        val downloadMbps: Double?,
        val uploadMbps: Double?,
        val exitIp: String?,
        val isp: String?,
        val country: String?,
        val city: String?,
        val downloadBytes: Long,
        val uploadBytes: Long,
        val error: String?,
    )

    enum class Phase { PING, DOWNLOAD, UPLOAD }

    /** Live progress of the config under test, for the screen's status line. */
    data class Progress(
        val phase: Phase,
        val currentMbps: Double?,
        val pingMs: Double?,
    )

    enum class Sort { NEWEST, DOWNLOAD, UPLOAD, PING }

    /** What a run of [configCount] configs can cost, shown before it starts. */
    data class Estimate(
        val configCount: Int,
        val maxBytesPerConfig: Long,
        val maxTotalBytes: Long,
        val approxSecondsPerConfig: Int,
        val approxTotalSeconds: Long,
    )

    const val DOWNLOAD_SECONDS = 3
    const val UPLOAD_SECONDS = 3
    const val DOWNLOAD_MAX_BYTES = 8_000_000L
    const val UPLOAD_MAX_BYTES = 4_000_000L
    const val HISTORY_LIMIT = 500

    /** Ping/meta traffic is a few KB; the caps above are the real budget. */
    private const val MAX_BYTES_PER_CONFIG = DOWNLOAD_MAX_BYTES + UPLOAD_MAX_BYTES

    /** Ping + meta + the two phases + tunnel setup, when everything answers. */
    private const val APPROX_SECONDS_PER_CONFIG = DOWNLOAD_SECONDS + UPLOAD_SECONDS + 2

    fun estimate(configCount: Int): Estimate {
        val count = configCount.coerceAtLeast(0)
        return Estimate(
            configCount = count,
            maxBytesPerConfig = MAX_BYTES_PER_CONFIG,
            maxTotalBytes = MAX_BYTES_PER_CONFIG * count,
            approxSecondsPerConfig = APPROX_SECONDS_PER_CONFIG,
            approxTotalSeconds = APPROX_SECONDS_PER_CONFIG.toLong() * count,
        )
    }

    // ------------------------------------------------------------------
    // History storage
    // ------------------------------------------------------------------

    fun loadHistory(): List<Entry> =
        parseHistory(MmkvManager.decodeSettingsString(AppConfig.PREF_SPEED_TEST_HISTORY))

    /** [entry] at the head of the history, the oldest beyond the cap dropped. */
    fun recordHistory(entry: Entry): List<Entry> {
        val history = (listOf(entry) + loadHistory()).take(HISTORY_LIMIT)
        MmkvManager.encodeSettings(AppConfig.PREF_SPEED_TEST_HISTORY, serializeHistory(history))
        return history
    }

    fun clearHistory() {
        MmkvManager.encodeSettings(AppConfig.PREF_SPEED_TEST_HISTORY, serializeHistory(emptyList()))
    }

    fun sorted(history: List<Entry>, sort: Sort): List<Entry> = when (sort) {
        Sort.NEWEST -> history.sortedByDescending { it.testedAtMillis }
        // Failures (no number) always sink, whichever way the numbers run.
        Sort.DOWNLOAD -> history.sortedWith(
            compareByDescending<Entry> { it.downloadMbps != null }
                .thenByDescending { it.downloadMbps ?: 0.0 }
        )
        Sort.UPLOAD -> history.sortedWith(
            compareByDescending<Entry> { it.uploadMbps != null }
                .thenByDescending { it.uploadMbps ?: 0.0 }
        )
        Sort.PING -> history.sortedWith(
            compareByDescending<Entry> { it.pingMs != null }
                .thenBy { it.pingMs ?: Double.MAX_VALUE }
        )
    }

    fun serializeHistory(history: List<Entry>): String = JsonArray().apply {
        history.forEach { entry ->
            add(JsonObject().apply {
                addProperty("id", entry.id)
                addProperty("guid", entry.guid)
                addProperty("configName", entry.configName)
                addProperty("subscriptionName", entry.subscriptionName)
                addProperty("protocol", entry.protocol)
                addProperty("server", entry.server)
                entry.network?.let { addProperty("network", it) }
                entry.security?.let { addProperty("security", it) }
                addProperty("testedAtMillis", entry.testedAtMillis)
                entry.pingMs?.let { addProperty("pingMs", it) }
                entry.downloadMbps?.let { addProperty("downloadMbps", it) }
                entry.uploadMbps?.let { addProperty("uploadMbps", it) }
                entry.exitIp?.let { addProperty("exitIp", it) }
                entry.isp?.let { addProperty("isp", it) }
                entry.country?.let { addProperty("country", it) }
                entry.city?.let { addProperty("city", it) }
                addProperty("downloadBytes", entry.downloadBytes)
                addProperty("uploadBytes", entry.uploadBytes)
                entry.error?.let { addProperty("error", it) }
            })
        }
    }.toString()

    /** The entries [stored] holds; empty for unset or unreadable stored text. */
    fun parseHistory(stored: String?): List<Entry> {
        if (stored.isNullOrBlank()) return emptyList()
        val array = runCatching { JsonParser.parseString(stored) }.getOrNull()
            ?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        val entries = mutableListOf<Entry>()
        for (elem in array) {
            val obj = elem.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            fun text(key: String): String? =
                obj.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            fun number(key: String): Double? =
                obj.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                    ?.let { runCatching { it.asDouble }.getOrNull() }
            val guid = text("guid") ?: continue
            entries += Entry(
                id = text("id") ?: UUID.randomUUID().toString(),
                guid = guid,
                configName = text("configName").orEmpty(),
                subscriptionName = text("subscriptionName").orEmpty(),
                protocol = text("protocol").orEmpty(),
                server = text("server").orEmpty(),
                network = text("network"),
                security = text("security"),
                testedAtMillis = number("testedAtMillis")?.toLong() ?: 0L,
                pingMs = number("pingMs"),
                downloadMbps = number("downloadMbps"),
                uploadMbps = number("uploadMbps"),
                exitIp = text("exitIp"),
                isp = text("isp"),
                country = text("country"),
                city = text("city"),
                downloadBytes = number("downloadBytes")?.toLong() ?: 0L,
                uploadBytes = number("uploadBytes")?.toLong() ?: 0L,
                error = text("error"),
            )
        }
        return entries
    }

    // ------------------------------------------------------------------
    // Pure measurement helpers
    // ------------------------------------------------------------------

    /**
     * The configuration [CoreNativeManager.openExit] opens for a speed
     * test: [speedtestConfig] (from
     * [CoreConfigManager.getV2rayConfig4Speedtest]) with its main outbound
     * — tagged `proxy`, or for a custom config the first outbound that is
     * not direct/block/dns — renamed to the exit-node tag, references to
     * the old tag (`dialerProxy`, `proxySettings.tag`, `outboundTag`,
     * balancer selectors) renamed with it. An outbound already tagged
     * exit-node (a custom config exported from a session) is renamed out
     * of the way first. Null when there is no single main outbound to
     * measure — a policy group measures through its balancer, which this
     * test does not open.
     */
    fun exitConfiguration(speedtestConfig: String): String? {
        val json = runCatching { JsonParser.parseString(speedtestConfig) }.getOrNull()
            ?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val outbounds = json.get("outbounds")?.takeIf { it.isJsonArray }?.asJsonArray
            ?: return null
        fun tagOf(outbound: JsonObject): String? =
            outbound.get("tag")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        fun protocolOf(outbound: JsonObject): String? =
            outbound.get("protocol")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

        val objects = outbounds.mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject }
        // A policy group has no main outbound, only balancer members; picking
        // one member would report its speed as the group's, so refuse.
        val hasBalancer = json.get("routing")?.takeIf { it.isJsonObject }?.asJsonObject
            ?.get("balancers")?.takeIf { it.isJsonArray }?.asJsonArray
            ?.any { balancer ->
                balancer.isJsonObject &&
                    tagOf(balancer.asJsonObject) == AppConfig.TAG_BALANCER
            } == true
        if (hasBalancer && objects.none { tagOf(it) == AppConfig.TAG_PROXY }) return null
        val main = objects.firstOrNull { tagOf(it) == AppConfig.TAG_PROXY }
            ?: objects.firstOrNull {
                tagOf(it) == AppConfig.TAG_EXIT_NODE && protocolOf(it) != AppConfig.PROTOCOL_FREEDOM
            }
            ?: objects.firstOrNull {
                protocolOf(it) !in setOf(AppConfig.PROTOCOL_FREEDOM, "blackhole", "dns") &&
                    tagOf(it) !in setOf(AppConfig.TAG_DIRECT, AppConfig.TAG_BLOCKED, AppConfig.TAG_DNS)
            }
            ?: return null
        val oldTag = tagOf(main)
        if (oldTag == AppConfig.TAG_EXIT_NODE) return json.toString()

        // A pre-existing exit-node (not the main outbound) gives up the tag.
        objects.filter { it !== main && tagOf(it) == AppConfig.TAG_EXIT_NODE }
            .forEach { it.addProperty("tag", "exit-node-previous") }
        if (oldTag != null) renameTagReferences(json, oldTag, AppConfig.TAG_EXIT_NODE)
        main.addProperty("tag", AppConfig.TAG_EXIT_NODE)
        return json.toString()
    }

    /** Every reference to [oldTag] as a dialer/proxy/routing target becomes [newTag]. */
    private fun renameTagReferences(element: JsonElement, oldTag: String, newTag: String) {
        when {
            element.isJsonObject -> {
                val obj = element.asJsonObject
                for ((key, value) in obj.entrySet().toList()) {
                    val isReference = key == "dialerProxy" || key == "outboundTag" ||
                        (key == "tag" && obj.has("transportLayer"))
                    if (isReference && value.isJsonPrimitive && value.asJsonPrimitive.isString &&
                        value.asString == oldTag
                    ) {
                        obj.addProperty(key, newTag)
                    } else if (key == "selector" && value.isJsonArray) {
                        val selector = value.asJsonArray
                        for (i in 0 until selector.size()) {
                            val item = selector[i]
                            if (item.isJsonPrimitive && item.asJsonPrimitive.isString &&
                                item.asString == oldTag
                            ) {
                                selector.set(i, com.google.gson.JsonPrimitive(newTag))
                            }
                        }
                    } else if (key != "tag") {
                        renameTagReferences(value, oldTag, newTag)
                    }
                }
            }
            element.isJsonArray -> element.asJsonArray.forEach { renameTagReferences(it, oldTag, newTag) }
        }
    }

    /**
     * Megabits per second from (elapsedMillis, cumulativeBytes) samples.
     * When the phase ran long enough, the first second (tunnel/TLS ramp-up
     * and TCP slow start) is left out of the window; a phase that hit its
     * byte cap quickly is measured whole. Null when the samples cannot
     * give a rate.
     */
    fun mbps(samples: List<Pair<Long, Long>>): Double? {
        if (samples.size < 2) return null
        val sorted = samples.sortedBy { it.first }
        val end = sorted.last()
        val start = sorted.firstOrNull { it.first >= 1_000 && end.first - it.first >= 1_000 }
            ?: sorted.first()
        val millis = end.first - start.first
        val bytes = end.second - start.second
        if (millis <= 0 || bytes <= 0) return null
        return bytes * 8.0 / millis / 1_000.0
    }

    /**
     * Whether the rate has settled enough to stop a phase early: at
     * least two seconds in and a megabyte moved, and the last second's
     * rate within 15% of the second before it. Keeps a fast config
     * from burning the whole byte cap for the same number.
     */
    fun rateStable(samples: List<Pair<Long, Long>>): Boolean {
        if (samples.size < 4) return false
        val sorted = samples.sortedBy { it.first }
        val end = sorted.last()
        if (end.first < 2_000 || end.second < 1_000_000) return false
        fun bytesAt(millis: Long): Long? =
            sorted.lastOrNull { it.first <= millis }?.second
        val atMinus1 = bytesAt(end.first - 1_000) ?: return false
        val atMinus2 = bytesAt(end.first - 2_000) ?: return false
        val lastSecond = end.second - atMinus1
        val before = atMinus1 - atMinus2
        if (lastSecond <= 0 || before <= 0) return false
        val ratio = lastSecond.toDouble() / before.toDouble()
        return ratio in 0.85..1.15
    }

    /** The median of ping samples in milliseconds; null when there are none. */
    fun pingMs(samples: List<Long>): Double? {
        if (samples.isEmpty()) return null
        val sorted = samples.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[middle].toDouble()
        else (sorted[middle - 1] + sorted[middle]) / 2.0
    }

    /** What the exit looks like from outside: IP, ISP/organization, country, city. */
    data class ExitInfo(
        val ip: String? = null,
        val isp: String? = null,
        val country: String? = null,
        val city: String? = null,
    )

    /**
     * Exit info from a geo-IP JSON answer — Cloudflare's `/meta`
     * (clientIp/asOrganization/country/city) or the app's configured IP
     * API (ip/organization/country_code) — whichever fields are present.
     */
    fun parseExitInfo(json: String): ExitInfo? {
        val obj = runCatching { JsonParser.parseString(json) }.getOrNull()
            ?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        fun text(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
            obj.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                ?.asString?.takeIf { it.isNotBlank() }
        }
        val info = ExitInfo(
            ip = text("clientIp", "ip", "ip_addr", "query"),
            isp = text("asOrganization", "organization", "isp", "org"),
            country = text("country", "country_code", "countryCode", "country_name"),
            city = text("city"),
        )
        return info.takeIf { it.ip != null || it.isp != null || it.country != null }
    }

    /** Exit IP and country from a Cloudflare `/cdn-cgi/trace` answer. */
    fun parseTrace(text: String): ExitInfo? {
        val fields = text.lineSequence()
            .mapNotNull { line ->
                val at = line.indexOf('=')
                if (at <= 0) null else line.substring(0, at) to line.substring(at + 1).trim()
            }
            .toMap()
        val info = ExitInfo(ip = fields["ip"]?.takeIf { it.isNotBlank() },
            country = fields["loc"]?.takeIf { it.isNotBlank() })
        return info.takeIf { it.ip != null }
    }
}

/**
 * Runs [ConfigSpeedTest] measurements one config at a time. One runner
 * serves a whole batch; [cancel] stops the config under test (its entry
 * comes back with a "Stopped" error only if the caller still wants it —
 * the screen drops it) and disconnects its HTTP connections so blocking
 * reads/writes end promptly. The runner is single-use per batch: after
 * [cancel], make a new one.
 */
class SpeedTestRunner(private val context: Context) {

    private val cancelled = AtomicBoolean(false)
    private val activeConnections: MutableSet<HttpURLConnection> =
        ConcurrentHashMap.newKeySet()

    val isCancelled: Boolean get() = cancelled.get()

    fun cancel() {
        cancelled.set(true)
        activeConnections.forEach { runCatching { it.disconnect() } }
    }

    /**
     * Measures the config [guid] names and returns its entry (also recorded
     * in the history, unless the run was stopped). Never throws for a dead
     * or unsupported config: the entry's error says what happened.
     */
    suspend fun test(
        guid: String,
        onProgress: (ConfigSpeedTest.Progress) -> Unit = {},
    ): ConfigSpeedTest.Entry {
        val entry = withContext(Dispatchers.IO) { measure(guid, onProgress) }
        if (!cancelled.get()) {
            withContext(Dispatchers.IO) { ConfigSpeedTest.recordHistory(entry) }
        }
        return entry
    }

    private suspend fun measure(
        guid: String,
        onProgress: (ConfigSpeedTest.Progress) -> Unit,
    ): ConfigSpeedTest.Entry {
        val profile = MmkvManager.decodeServerConfig(guid)
        val base = baseEntry(guid, profile)
        if (profile == null) return base.copy(error = "Config not found")
        if (cancelled.get()) return base.copy(error = STOPPED)

        val configResult = CoreConfigManager.getV2rayConfig4Speedtest(context, guid)
        if (!configResult.status) {
            return base.copy(
                error = configResult.errorMessage.takeIf { it.isNotBlank() }
                    ?: "Could not build this config for testing"
            )
        }
        if (configResult.aetherCore != null) {
            return base.copy(error = "Speed test is not supported for Aether configs yet")
        }
        val exitConfig = ConfigSpeedTest.exitConfiguration(configResult.content)
            ?: return base.copy(
                error = "Speed test is not supported for this config (no single main outbound)"
            )

        val port = try {
            CoreNativeManager.openExit(context, exitConfig)
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "SpeedTest: exit did not open for guid=$guid", e)
            return base.copy(error = "Could not start the test tunnel: ${e.message ?: e.javaClass.simpleName}")
        }
        try {
            // A dead tunnel must not hang the batch: ping/meta time out on
            // their own, the phases are deadline-bound, and this watchdog
            // caps the whole config whatever a socket does.
            val measured = withTimeoutOrNull(CONFIG_TIMEOUT_MS) {
                measureThrough(port, base, onProgress)
            }
            if (measured != null) return measured
            cancelConnections()
            return base.copy(error = if (cancelled.get()) STOPPED else "Timed out")
        } catch (e: CancellationException) {
            cancelConnections()
            throw e
        } finally {
            withContext(Dispatchers.IO) { CoreNativeManager.closeExit() }
        }
    }

    private fun cancelConnections() {
        activeConnections.forEach { runCatching { it.disconnect() } }
    }

    private suspend fun measureThrough(
        port: Int,
        base: ConfigSpeedTest.Entry,
        onProgress: (ConfigSpeedTest.Progress) -> Unit,
    ): ConfigSpeedTest.Entry {
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", port))

        onProgress(ConfigSpeedTest.Progress(ConfigSpeedTest.Phase.PING, null, null))
        val exitInfo = fetchExitInfo(proxy)
        // The first provider whose ping answers measures this config.
        // Cloudflare refuses some exits outright (403), so a refused
        // ping there says nothing about the tunnel — try the next
        // provider before calling the config dead. Exit info above
        // already proved the tunnel itself works when it resolved.
        var provider: Provider? = null
        var ping: Double? = null
        for (candidate in PROVIDERS) {
            if (cancelled.get()) return base.copy(error = STOPPED)
            val pingSamples = mutableListOf<Long>()
            // One warm-up request (tunnel + TLS setup), then three timed ones.
            repeat(4) { attempt ->
                if (cancelled.get()) return base.copy(error = STOPPED)
                val started = System.nanoTime()
                val ok = runCatching { fetchText(proxy, candidate.pingUrl) }.isSuccess
                if (ok && attempt > 0) {
                    pingSamples += (System.nanoTime() - started) / 1_000_000
                }
            }
            ping = ConfigSpeedTest.pingMs(pingSamples)
            if (ping != null) {
                provider = candidate
                break
            }
            LogUtil.w(AppConfig.TAG, "SpeedTest: ${candidate.name} did not answer ping, trying next provider")
        }
        if (ping == null || provider == null) {
            return base.copy(
                exitIp = exitInfo?.ip, isp = exitInfo?.isp,
                country = exitInfo?.country, city = exitInfo?.city,
                error = if (cancelled.get()) STOPPED
                else "Tunnel did not reach any speed test server",
            )
        }
        val chosenProvider = provider
        val chosenPing = ping
        onProgress(ConfigSpeedTest.Progress(ConfigSpeedTest.Phase.PING, null, chosenPing))

        val download = transferPhase(
            phase = ConfigSpeedTest.Phase.DOWNLOAD,
            seconds = ConfigSpeedTest.DOWNLOAD_SECONDS,
            maxBytes = ConfigSpeedTest.DOWNLOAD_MAX_BYTES,
            ping = chosenPing,
            onProgress = onProgress,
        ) { counter, deadline ->
            downloadStreams(proxy, chosenProvider, counter, deadline)
        }
        if (cancelled.get()) return stoppedEntry(base, exitInfo, chosenPing, download, null)

        val upload = transferPhase(
            phase = ConfigSpeedTest.Phase.UPLOAD,
            seconds = ConfigSpeedTest.UPLOAD_SECONDS,
            maxBytes = ConfigSpeedTest.UPLOAD_MAX_BYTES,
            ping = chosenPing,
            onProgress = onProgress,
        ) { counter, deadline ->
            uploadStreams(proxy, chosenProvider, counter, deadline)
        }
        if (cancelled.get()) return stoppedEntry(base, exitInfo, chosenPing, download, upload)

        val errors = listOfNotNull(
            if (download.mbps == null) "Download failed" else null,
            if (upload.mbps == null) "Upload failed" else null,
        )
        return base.copy(
            pingMs = chosenPing,
            downloadMbps = download.mbps,
            uploadMbps = upload.mbps,
            exitIp = exitInfo?.ip,
            isp = exitInfo?.isp,
            country = exitInfo?.country,
            city = exitInfo?.city,
            downloadBytes = download.bytes,
            uploadBytes = upload.bytes,
            error = errors.joinToString("; ").takeIf { it.isNotEmpty() },
        )
    }

    private fun stoppedEntry(
        base: ConfigSpeedTest.Entry,
        exitInfo: ConfigSpeedTest.ExitInfo?,
        ping: Double,
        download: TransferResult,
        upload: TransferResult?,
    ): ConfigSpeedTest.Entry = base.copy(
        pingMs = ping,
        downloadMbps = download.mbps,
        uploadMbps = upload?.mbps,
        exitIp = exitInfo?.ip,
        isp = exitInfo?.isp,
        country = exitInfo?.country,
        city = exitInfo?.city,
        downloadBytes = download.bytes,
        uploadBytes = upload?.bytes ?: 0,
        error = STOPPED,
    )

    private data class TransferResult(val mbps: Double?, val bytes: Long)

    /**
     * One transfer phase: [streams] run against a shared byte counter
     * until the deadline or the byte cap, while samples of the counter
     * are taken for the rate and the live progress line.
     */
    private suspend fun transferPhase(
        phase: ConfigSpeedTest.Phase,
        seconds: Int,
        maxBytes: Long,
        ping: Double,
        onProgress: (ConfigSpeedTest.Progress) -> Unit,
        streams: suspend (AtomicLong, Long) -> Unit,
    ): TransferResult = coroutineScope {
        val counter = AtomicLong(0)
        val startedAt = System.currentTimeMillis()
        val deadline = startedAt + seconds * 1_000L
        val samples = mutableListOf(0L to 0L)
        val work = async(Dispatchers.IO) { streams(counter, deadline) }
        while (!work.isCompleted) {
            delay(SAMPLE_INTERVAL_MS)
            val elapsed = System.currentTimeMillis() - startedAt
            samples += elapsed to counter.get()
            onProgress(
                ConfigSpeedTest.Progress(phase, ConfigSpeedTest.mbps(samples), ping)
            )
            if (cancelled.get() || counter.get() >= maxBytes ||
                System.currentTimeMillis() >= deadline ||
                ConfigSpeedTest.rateStable(samples)
            ) {
                // End blocking reads/writes at the deadline instead of
                // waiting out a socket timeout past it.
                cancelConnections()
            }
        }
        runCatching { work.await() }
        val elapsed = System.currentTimeMillis() - startedAt
        samples += elapsed to counter.get()
        TransferResult(ConfigSpeedTest.mbps(samples), counter.get())
    }

    private suspend fun downloadStreams(
        proxy: Proxy,
        provider: Provider,
        counter: AtomicLong,
        deadline: Long,
    ) {
        coroutineScope {
            (0 until DOWNLOAD_STREAMS).map { stream ->
                async(Dispatchers.IO) {
                    runCatching {
                        val connection = open(proxy, provider.downloadUrl(stream))
                        try {
                            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                                throw IOException("HTTP ${connection.responseCode}")
                            }
                            connection.inputStream.use { input ->
                                val buffer = ByteArray(BUFFER_BYTES)
                                while (!cancelled.get() &&
                                    System.currentTimeMillis() < deadline &&
                                    counter.get() < ConfigSpeedTest.DOWNLOAD_MAX_BYTES
                                ) {
                                    val read = input.read(buffer)
                                    if (read < 0) break
                                    counter.addAndGet(read.toLong())
                                }
                            }
                        } finally {
                            close(connection)
                        }
                    }
                }
            }.awaitAll()
        }
    }

    private suspend fun uploadStreams(
        proxy: Proxy,
        provider: Provider,
        counter: AtomicLong,
        deadline: Long,
    ) {
        coroutineScope {
            (0 until UPLOAD_STREAMS).map { stream ->
                async(Dispatchers.IO) {
                    // Incompressible body, generated once per stream and reused.
                    val body = ByteArray(MAX_UPLOAD_CHUNK).also { Random.nextBytes(it) }
                    var chunk = FIRST_UPLOAD_CHUNK
                    while (!cancelled.get() &&
                        System.currentTimeMillis() < deadline &&
                        counter.get() < ConfigSpeedTest.UPLOAD_MAX_BYTES
                    ) {
                        val size = chunk.coerceAtMost(
                            (ConfigSpeedTest.UPLOAD_MAX_BYTES - counter.get())
                                .coerceAtLeast(1).toInt()
                        )
                        val started = System.nanoTime()
                        val ok = runCatching {
                            val connection = open(proxy, provider.uploadUrl(stream))
                            try {
                                connection.requestMethod = "POST"
                                connection.doOutput = true
                                connection.setRequestProperty(
                                    "Content-Type", "application/octet-stream"
                                )
                                connection.setFixedLengthStreamingMode(size)
                                connection.outputStream.use { it.write(body, 0, size) }
                                if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                                    throw IOException("HTTP ${connection.responseCode}")
                                }
                                connection.inputStream.use { it.readBytes() }
                            } finally {
                                close(connection)
                            }
                        }.isSuccess
                        if (!ok) break
                        counter.addAndGet(size.toLong())
                        // Aim for about 0.4 s per request, so the counter
                        // moves smoothly and a slow link is not stuck in one
                        // huge write past the deadline.
                        val millis = ((System.nanoTime() - started) / 1_000_000)
                            .coerceAtLeast(1)
                        chunk = (size * 400L / millis).toInt()
                            .coerceIn(MIN_UPLOAD_CHUNK, MAX_UPLOAD_CHUNK)
                    }
                }
            }.awaitAll()
        }
    }

    /** Exit IP/ISP/country through the tunnel; null when every source fails. */
    private fun fetchExitInfo(proxy: Proxy): ConfigSpeedTest.ExitInfo? {
        runCatching { fetchText(proxy, "$SPEED_HOST/meta") }.getOrNull()
            ?.let { ConfigSpeedTest.parseExitInfo(it) }
            ?.takeIf { it.ip != null && it.isp != null }
            ?.let { return it }
        val ipApiUrl = MmkvManager.decodeSettingsString(AppConfig.PREF_IP_API_URL)
            .takeIf { !it.isNullOrBlank() } ?: AppConfig.IP_API_URL
        runCatching { fetchText(proxy, ipApiUrl) }.getOrNull()
            ?.let { ConfigSpeedTest.parseExitInfo(it) }
            ?.let { return it }
        return runCatching { fetchText(proxy, "$SPEED_HOST/cdn-cgi/trace") }.getOrNull()
            ?.let { ConfigSpeedTest.parseTrace(it) }
    }

    private fun fetchText(proxy: Proxy, url: String): String {
        val connection = open(proxy, url)
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                throw IOException("HTTP ${connection.responseCode}")
            }
            return connection.inputStream.use { input ->
                input.readBytes().toString(Charsets.UTF_8)
            }
        } finally {
            close(connection)
        }
    }

    private fun open(proxy: Proxy, url: String): HttpURLConnection {
        val connection = URL(url).openConnection(proxy) as HttpURLConnection
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.useCaches = false
        // Browser agent + Cloudflare referer: Cloudflare's speed test
        // refuses non-browser agents (403) even from exits it serves
        // to a browser, which read as a dead tunnel.
        connection.setRequestProperty("User-Agent", BROWSER_USER_AGENT)
        if (url.contains("speed.cloudflare.com")) {
            connection.setRequestProperty("Referer", "https://speed.cloudflare.com/")
            connection.setRequestProperty("Origin", "https://speed.cloudflare.com")
        }
        // Identity, so a compressed answer can never inflate the rate.
        connection.setRequestProperty("Accept-Encoding", "identity")
        activeConnections += connection
        return connection
    }

    private fun close(connection: HttpURLConnection) {
        activeConnections -= connection
        runCatching { connection.disconnect() }
    }

    private fun baseEntry(guid: String, profile: ProfileItem?): ConfigSpeedTest.Entry {
        val subscriptionName = profile?.subscriptionId
            ?.takeIf { it.isNotBlank() && it != AppConfig.DEFAULT_SUBSCRIPTION_ID }
            ?.let { MmkvManager.decodeSubscription(it)?.remarks }
            ?: "Default"
        val server = profile?.let {
            val host = it.server?.takeIf { s -> s.isNotBlank() }
            val port = it.serverPort?.takeIf { p -> p.isNotBlank() }
            when {
                host != null && port != null -> "$host:$port"
                host != null -> host
                else -> ""
            }
        }.orEmpty()
        return ConfigSpeedTest.Entry(
            id = UUID.randomUUID().toString(),
            guid = guid,
            configName = profile?.remarks.orEmpty(),
            subscriptionName = subscriptionName,
            protocol = profile?.configType?.name.orEmpty(),
            server = server,
            network = profile?.network?.takeIf { it.isNotBlank() },
            security = profile?.security?.takeIf { it.isNotBlank() },
            testedAtMillis = System.currentTimeMillis(),
            pingMs = null,
            downloadMbps = null,
            uploadMbps = null,
            exitIp = null,
            isp = null,
            country = null,
            city = null,
            downloadBytes = 0,
            uploadBytes = 0,
            error = null,
        )
    }

    /** One speed-test service: ping, download and upload endpoints. */
    private class Provider(
        val name: String,
        val pingUrl: String,
        val downloadUrl: (Int) -> String,
        val uploadUrl: (Int) -> String,
    )

    companion object {
        const val STOPPED = "Stopped"
        private const val SPEED_HOST = "https://speed.cloudflare.com"
        private const val BROWSER_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/131.0 Mobile Safari/537.36"

        /**
         * Cloudflare first (anycast, nearest server), then two public
         * LibreSpeed servers (Amsterdam and Atlanta, Clouvider) for
         * exits Cloudflare refuses. LibreSpeed's garbage.php serves
         * ckSize megabytes of incompressible data; empty.php takes the
         * upload and answers the ping.
         */
        private val PROVIDERS = listOf(
            Provider(
                name = "Cloudflare",
                pingUrl = "$SPEED_HOST/__down?bytes=0",
                downloadUrl = { stream ->
                    "https://t$stream.speed.cloudflare.com/__down" +
                        "?bytes=${ConfigSpeedTest.DOWNLOAD_MAX_BYTES}"
                },
                uploadUrl = { stream -> "https://t$stream.speed.cloudflare.com/__up" },
            ),
            Provider(
                name = "LibreSpeed Amsterdam",
                pingUrl = "https://ams.speedtest.clouvider.net/backend/empty.php",
                downloadUrl = {
                    "https://ams.speedtest.clouvider.net/backend/garbage.php?ckSize=8"
                },
                uploadUrl = { "https://ams.speedtest.clouvider.net/backend/empty.php" },
            ),
            Provider(
                name = "LibreSpeed Atlanta",
                pingUrl = "https://atl.speedtest.clouvider.net/backend/empty.php",
                downloadUrl = {
                    "https://atl.speedtest.clouvider.net/backend/garbage.php?ckSize=8"
                },
                uploadUrl = { "https://atl.speedtest.clouvider.net/backend/empty.php" },
            ),
        )
        private const val DOWNLOAD_STREAMS = 3
        private const val UPLOAD_STREAMS = 2
        private const val BUFFER_BYTES = 64 * 1024
        private const val FIRST_UPLOAD_CHUNK = 64 * 1024
        private const val MIN_UPLOAD_CHUNK = 32 * 1024
        private const val MAX_UPLOAD_CHUNK = 4 * 1024 * 1024
        private const val SAMPLE_INTERVAL_MS = 150L
        private const val CONNECT_TIMEOUT_MS = 6_000
        private const val READ_TIMEOUT_MS = 6_000
        private const val CONFIG_TIMEOUT_MS = 35_000L

        /** Bytes as a short human size, for the estimate and entry lines. */
        fun formatBytes(bytes: Long): String = when {
            bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1e9)
            bytes >= 1_000_000 -> "%.0f MB".format(bytes / 1e6)
            bytes >= 1_000 -> "%.0f KB".format(bytes / 1e3)
            else -> "$bytes B"
        }

        /** Seconds as a short human duration, for the estimate line. */
        fun formatDuration(seconds: Long): String = when {
            seconds >= 3600 -> "%.1f h".format(seconds / 3600.0)
            seconds >= 60 -> "${(seconds / 60.0).roundToLong()} min"
            else -> "$seconds s"
        }
    }
}
