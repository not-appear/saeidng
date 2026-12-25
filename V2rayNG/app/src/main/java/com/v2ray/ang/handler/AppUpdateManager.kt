package com.v2ray.ang.handler

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.dto.CheckUpdateResult
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/**
 * SaeidNG in-app update: downloads the release APK inside the app (with progress),
 * verifies it, and hands it to the system installer. Android still asks the user
 * to confirm the install; nothing is installed silently.
 */
object AppUpdateManager {

    data class Progress(val downloadedBytes: Long, val totalBytes: Long) {
        val fraction: Float
            get() = if (totalBytes > 0) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
    }

    fun canInstallPackages(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun unknownSourcesSettingsIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /**
     * Downloads [result]'s APK to cache/updates and verifies size, SHA-256 digest
     * (when GitHub provides one), package name and signing certificate.
     * Tries a direct connection first, then the local HTTP proxy of the running
     * core, mirroring UpdateCheckerManager.
     */
    suspend fun download(
        context: Context,
        result: CheckUpdateResult,
        onProgress: (Progress) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val url = result.downloadUrl ?: throw IllegalStateException("No download URL")
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        // Remove stale downloads from earlier attempts/versions.
        dir.listFiles()?.forEach { it.delete() }
        val fileName = result.assetName?.takeIf { it.endsWith(".apk", true) }
            ?: "SaeidNG_${result.latestVersion}.apk"
        val target = File(dir, fileName)
        val partial = File(dir, "$fileName.part")

        val attempts: List<Proxy?> = listOf(null, localProxy())
        var lastError: Exception? = null
        for (proxy in attempts) {
            try {
                downloadOnce(url, partial, result.assetSize, proxy, onProgress)
                lastError = null
                break
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                lastError = e
                LogUtil.w(AppConfig.TAG, "Update download attempt failed (proxy=${proxy != null}): ${e.message}")
                partial.delete()
            }
        }
        lastError?.let { throw it }

        if (!partial.renameTo(target)) {
            partial.copyTo(target, overwrite = true)
            partial.delete()
        }
        verify(context, target, result)
        target
    }

    private fun localProxy(): Proxy? = try {
        Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", SettingsManager.getHttpPort()))
    } catch (e: Exception) {
        null
    }

    private suspend fun downloadOnce(
        url: String,
        partial: File,
        expectedSize: Long,
        proxy: Proxy?,
        onProgress: (Progress) -> Unit
    ) {
        var current = url
        var redirects = 0
        while (true) {
            val connection = (if (proxy == null) URL(current).openConnection()
            else URL(current).openConnection(proxy)) as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15000
            connection.readTimeout = 30000
            connection.setRequestProperty("User-Agent", "SaeidNG/${BuildConfig.VERSION_NAME}")
            connection.setRequestProperty("Accept", "application/octet-stream")
            try {
                val code = connection.responseCode
                if (code in 301..308) {
                    val location = connection.getHeaderField("Location")
                        ?: throw IllegalStateException("Redirect without Location")
                    if (++redirects > 5) throw IllegalStateException("Too many redirects")
                    current = URL(URL(current), location).toString()
                    continue
                }
                if (code != HttpURLConnection.HTTP_OK) {
                    throw IllegalStateException("Download failed: HTTP $code")
                }
                val total = when {
                    expectedSize > 0 -> expectedSize
                    connection.contentLengthLong > 0 -> connection.contentLengthLong
                    else -> 0L
                }
                var downloaded = 0L
                onProgress(Progress(0, total))
                connection.inputStream.use { input ->
                    FileOutputStream(partial).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var lastReport = 0L
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            // Report at most ~10x/sec worth of bytes to keep UI smooth.
                            if (downloaded - lastReport >= 256 * 1024 || downloaded == total) {
                                lastReport = downloaded
                                onProgress(Progress(downloaded, total))
                            }
                        }
                    }
                }
                onProgress(Progress(downloaded, if (total > 0) total else downloaded))
                if (expectedSize > 0 && downloaded != expectedSize) {
                    throw IllegalStateException("Download incomplete: $downloaded of $expectedSize bytes")
                }
                return
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun verify(context: Context, file: File, result: CheckUpdateResult) {
        result.assetDigest?.removePrefix("sha256:")?.takeIf { it.isNotBlank() }?.let { expected ->
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actual.equals(expected, ignoreCase = true)) {
                file.delete()
                throw IllegalStateException("Downloaded APK checksum mismatch")
            }
        }

        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val archive = pm.getPackageArchiveInfo(
            file.absolutePath,
            PackageManager.GET_SIGNING_CERTIFICATES
        ) ?: run {
            file.delete()
            throw IllegalStateException("Downloaded file is not a valid APK")
        }
        if (archive.packageName != context.packageName) {
            file.delete()
            throw IllegalStateException("Downloaded APK is for a different app")
        }
        // The update must carry the same signing certificate as the installed app,
        // otherwise Android would refuse it anyway; fail early with a clear error.
        val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val archiveSigners = archive.signingInfo?.apkContentsSigners?.map { it.toByteArray().toList() }?.toSet()
        val installedSigners = installed.signingInfo?.apkContentsSigners?.map { it.toByteArray().toList() }?.toSet()
        if (archiveSigners.isNullOrEmpty() || archiveSigners != installedSigners) {
            file.delete()
            throw IllegalStateException("Downloaded APK signature does not match the installed app")
        }
    }

    /** Launches the system installer for a verified downloaded APK. */
    fun install(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.cache", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun isTv(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

}
