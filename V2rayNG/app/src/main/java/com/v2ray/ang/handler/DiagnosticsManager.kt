package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.UrlContentRequest
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * SaeidNG: network diagnostics ported from SaeidN (Windows). Each probe is
 * bounded by socket timeouts and reports a plain verdict; server addresses
 * and credentials never enter the report or the log. The verdicts also feed
 * smart auto-select: a network where UDP or plain traffic looks interfered
 * with deprioritizes those protocol families, see [SmartSelect].
 */
object DiagnosticsManager {

    enum class Verdict { OK, SUSPECT, FAIL, NA }

    data class DnsResult(val verdict: Verdict, val systemOk: Boolean, val dohOk: Boolean)
    data class SniResult(val verdict: Verdict, val controlOk: Boolean, val filteredOk: Boolean)
    data class FamilyResult(
        val family: ProtocolFamily,
        val reachable: Int,
        val sampled: Int
    )

    data class EarlyDropResult(val verdict: Verdict, val completed: Boolean)
    data class VpnResult(val verdict: Verdict, val proxyFetchOk: Boolean, val exitIp: String?)

    data class Report(
        val dns: DnsResult,
        val sni: SniResult,
        val families: List<FamilyResult>,
        val earlyDrop: EarlyDropResult,
        val vpn: VpnResult
    )

    private const val TIMEOUT_MS = 5000
    private const val DNS_HOST = "www.google.com"
    private const val CONTROL_HOST = "www.google.com"
    private const val FILTERED_HOST = "www.youtube.com"

    /** Runs every probe in order; [onSection] names the section starting. */
    suspend fun run(onSection: (String) -> Unit = {}): Report = withContext(Dispatchers.IO) {
        onSection("dns")
        val dns = probeDns()
        currentCoroutineContext().ensureActive()
        onSection("sni")
        val sni = probeSni()
        currentCoroutineContext().ensureActive()
        onSection("protocols")
        val families = probeFamilies()
        currentCoroutineContext().ensureActive()
        onSection("early")
        val early = probeEarlyDrop()
        currentCoroutineContext().ensureActive()
        onSection("vpn")
        val vpn = probeVpn()
        persistVerdicts(sni, families)
        Report(dns, sni, families, early, vpn)
    }

    // ---- DNS poisoning: system resolver vs DNS-over-HTTPS ----

    private fun probeDns(): DnsResult {
        val systemIps = try {
            InetAddress.getAllByName(DNS_HOST).map { it.hostAddress.orEmpty() }
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "Diagnostics DNS system lookup failed: ${e.javaClass.simpleName}")
            emptyList()
        }
        val dohIps = dohResolve(DNS_HOST)
        val bogus = systemIps.any { ip ->
            try {
                val addr = InetAddress.getByName(ip)
                addr.isSiteLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress
            } catch (e: Exception) {
                false
            }
        }
        val verdict = when {
            systemIps.isEmpty() && dohIps.isEmpty() -> Verdict.FAIL
            bogus -> Verdict.SUSPECT
            systemIps.isEmpty() && dohIps.isNotEmpty() -> Verdict.SUSPECT
            else -> Verdict.OK
        }
        return DnsResult(verdict, systemIps.isNotEmpty(), dohIps.isNotEmpty())
    }

    private fun dohResolve(host: String): List<String> {
        var connection: HttpsURLConnection? = null
        return try {
            val url = URL("https://dns.google/resolve?name=$host&type=A")
            connection = url.openConnection() as HttpsURLConnection
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("Accept", "application/dns-json")
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            Regex(""""data"\s*:\s*"(\d+\.\d+\.\d+\.\d+)"""")
                .findAll(body).map { it.groupValues[1] }.toList()
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "Diagnostics DoH lookup failed: ${e.javaClass.simpleName}")
            emptyList()
        } finally {
            connection?.disconnect()
        }
    }

    // ---- TLS/SNI blocking: control handshake vs filtered-site handshake ----

    private fun probeSni(): SniResult {
        val control = tlsHandshake(CONTROL_HOST)
        val filtered = tlsHandshake(FILTERED_HOST)
        val verdict = when {
            control && filtered -> Verdict.OK
            control && !filtered -> Verdict.SUSPECT
            else -> Verdict.FAIL
        }
        return SniResult(verdict, control, filtered)
    }

    private fun tlsSocket(host: String): SSLSocket {
        val plain = Socket()
        plain.connect(InetSocketAddress(host, 443), TIMEOUT_MS)
        plain.soTimeout = TIMEOUT_MS
        val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
        val ssl = factory.createSocket(plain, host, 443, true) as SSLSocket
        ssl.soTimeout = TIMEOUT_MS
        ssl.sslParameters = ssl.sslParameters.apply {
            serverNames = listOf(SNIHostName(host))
        }
        return ssl
    }

    private fun tlsHandshake(host: String): Boolean = try {
        tlsSocket(host).use { it.startHandshake() }
        true
    } catch (e: Exception) {
        LogUtil.w(AppConfig.TAG, "Diagnostics TLS handshake failed for $host: ${e.javaClass.simpleName}")
        false
    }

    // ---- Protocol reachability: sample the current group by family ----

    private fun probeFamilies(): List<FamilyResult> {
        val groupId = MmkvManager.decodeSettingsString(AppConfig.CACHE_SUBSCRIPTION_ID, "").orEmpty()
        val guids = if (groupId.isEmpty()) {
            MmkvManager.decodeAllServerList()
        } else {
            MmkvManager.decodeServerList(groupId)
        }
        val profiles = guids.mapNotNull { MmkvManager.decodeServerConfig(it) }
            .filter { !it.server.isNullOrBlank() && it.serverPort?.toIntOrNull() != null }
        val byFamily = profiles.groupBy { SmartSelect.familyOf(it) }
        val results = mutableListOf<FamilyResult>()
        for ((family, members) in byFamily) {
            if (family == ProtocolFamily.UDP) {
                // UDP servers cannot be TCP-probed; a DNS query over UDP to a
                // public resolver shows whether UDP egress works at all.
                val ok = udpDnsProbe()
                results += FamilyResult(family, if (ok) 1 else 0, 1)
            } else {
                val sample = members.take(2)
                val reachable = sample.count { profile ->
                    tcpConnect(profile.server.orEmpty(), profile.serverPort!!.toInt())
                }
                results += FamilyResult(family, reachable, sample.size)
            }
        }
        return results.sortedBy { it.family.ordinal }
    }

    private fun tcpConnect(host: String, port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(host, port), 3000) }
        true
    } catch (e: Exception) {
        false
    }

    private fun udpDnsProbe(): Boolean {
        // Minimal DNS A query for www.google.com, id 0x1234, RD set.
        val query = byteArrayOf(
            0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00,
            3, 'w'.code.toByte(), 'w'.code.toByte(), 'w'.code.toByte(),
            6, 'g'.code.toByte(), 'o'.code.toByte(), 'o'.code.toByte(),
            'g'.code.toByte(), 'l'.code.toByte(), 'e'.code.toByte(),
            3, 'c'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
            0, 0, 1, 0, 1
        )
        return try {
            DatagramSocket().use { socket ->
                socket.soTimeout = 3000
                val target = InetAddress.getByName("8.8.8.8")
                socket.send(DatagramPacket(query, query.size, target, 53))
                val buffer = ByteArray(512)
                val response = DatagramPacket(buffer, buffer.size)
                socket.receive(response)
                response.length > 12
            }
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "Diagnostics UDP probe failed: ${e.javaClass.simpleName}")
            false
        }
    }

    // ---- Early packet drop: TLS, then the request in small pieces ----

    private fun probeEarlyDrop(): EarlyDropResult {
        val host = "www.gstatic.com"
        return try {
            tlsSocket(host).use { ssl ->
                ssl.startHandshake()
                val request = "GET /generate_204 HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n"
                    .toByteArray(Charsets.US_ASCII)
                val out = ssl.outputStream
                var offset = 0
                while (offset < request.size) {
                    val end = minOf(offset + 8, request.size)
                    out.write(request, offset, end - offset)
                    out.flush()
                    offset = end
                    Thread.sleep(60)
                }
                val firstLine = BufferedReader(InputStreamReader(ssl.inputStream)).readLine()
                val completed = firstLine?.startsWith("HTTP/") == true
                EarlyDropResult(if (completed) Verdict.OK else Verdict.SUSPECT, completed)
            }
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "Diagnostics early-drop probe failed: ${e.javaClass.simpleName}")
            EarlyDropResult(Verdict.SUSPECT, false)
        }
    }

    // ---- Tunnel state: real fetch through the local proxy + exit IP ----

    private fun probeVpn(): VpnResult {
        val httpPort = SettingsManager.getHttpPort()
        val username = SettingsManager.getSocksUsername()
        val password = SettingsManager.getSocksPassword()
        val fetch = HttpUtil.getUrlContent(
            UrlContentRequest(
                url = SettingsManager.getDelayTestUrl(),
                timeout = 8000,
                httpPort = httpPort,
                proxyUsername = username,
                proxyPassword = password
            )
        )
        val ipBody = HttpUtil.getUrlContent(
            UrlContentRequest(
                url = MmkvManager.decodeSettingsString(AppConfig.PREF_IP_API_URL)
                    ?: AppConfig.IP_API_URL,
                timeout = 8000,
                httpPort = httpPort,
                proxyUsername = username,
                proxyPassword = password
            )
        )
        val exitIp = ipBody?.let {
            Regex(""""ip"\s*:\s*"([^"]+)"""").find(it)?.groupValues?.get(1)
        }
        val ok = fetch != null
        return VpnResult(if (ok) Verdict.OK else Verdict.FAIL, ok, exitIp)
    }

    /** SaeidNG: feed the verdicts into smart auto-select scoring. */
    private fun persistVerdicts(sni: SniResult, families: List<FamilyResult>) {
        val udp = families.firstOrNull { it.family == ProtocolFamily.UDP }
        if (udp != null) {
            MmkvManager.encodeSettings(
                AppConfig.PREF_DIAG_UDP_SUSPECTED,
                udp.sampled > 0 && udp.reachable == 0
            )
        }
        val plain = families.firstOrNull { it.family == ProtocolFamily.PLAIN_TCP }
        val tls = families.firstOrNull {
            it.family == ProtocolFamily.TLS || it.family == ProtocolFamily.REALITY_TLS
        }
        val plainSuspected = sni.verdict == Verdict.SUSPECT ||
            (plain != null && plain.sampled >= 2 && plain.reachable == 0 &&
                tls != null && tls.reachable > 0)
        MmkvManager.encodeSettings(AppConfig.PREF_DIAG_PLAIN_SUSPECTED, plainSuspected)
    }
}
