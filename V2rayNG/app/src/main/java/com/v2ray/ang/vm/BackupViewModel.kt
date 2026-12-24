package com.v2ray.ang.vm

import android.app.Application
import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.tencent.mmkv.MMKV
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.WebDavConfig
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsChangeManager
import com.v2ray.ang.handler.WebDavManager
import com.v2ray.ang.util.BackupCrypto
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.ZipUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale

class BackupViewModel(application: Application) : BaseViewModel(application) {

    private val _webDavConfig = MutableStateFlow(MmkvManager.decodeWebDavConfig())
    val webDavConfig: StateFlow<WebDavConfig?> = _webDavConfig.asStateFlow()

    sealed interface BackupViewModelEvent : ViewModelEvent {
        data class ShareFile(val filePath: String) : BackupViewModelEvent
        object RestoreSuccess : BackupViewModelEvent
        object RequestRestorePassword : BackupViewModelEvent
    }

    private val _backupPasswordSet = MutableStateFlow(!storedBackupPassword().isNullOrEmpty())
    val backupPasswordSet: StateFlow<Boolean> = _backupPasswordSet.asStateFlow()

    // Encrypted backup waiting for the user to type its password. The file
    // stays in cache until restore succeeds, is cancelled, or the password
    // is rejected and the user dismisses the prompt.
    private var pendingRestoreFile: File? = null

    private fun storedBackupPassword(): String? =
        MmkvManager.decodeSettingsString(AppConfig.PREF_BACKUP_PASSWORD)

    /** Empty password turns backup encryption off. */
    fun saveBackupPassword(password: String) {
        viewModelScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    MmkvManager.encodeSettings(
                        AppConfig.PREF_BACKUP_PASSWORD,
                        password.ifEmpty { null }
                    )
                }
                if (saved) {
                    _backupPasswordSet.value = password.isNotEmpty()
                    toastSuccess(R.string.toast_success)
                } else {
                    toastError(R.string.toast_failure)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to save backup password", e)
                toastError(R.string.toast_failure)
            }
        }
    }

    fun restoreWithPassword(cacheDir: File, password: String) {
        val pending = pendingRestoreFile ?: return
        if (isLoading.value) return
        launchLoading {
            when (val result = performRestore(cacheDir, pending, password.toCharArray())) {
                is RestoreResult.Success -> {
                    clearPendingRestore()
                    toastSuccess(R.string.toast_success)
                    _viewModelEvent.send(BackupViewModelEvent.RestoreSuccess)
                }
                is RestoreResult.NeedPassword -> {
                    // Wrong password: nothing was restored; ask again.
                    toastError(R.string.toast_wrong_backup_password)
                    _viewModelEvent.send(BackupViewModelEvent.RequestRestorePassword)
                }
                is RestoreResult.Error -> {
                    clearPendingRestore()
                    toastError(result.message)
                }
            }
        }
    }

    fun cancelPendingRestore() {
        clearPendingRestore()
    }

    private fun clearPendingRestore() {
        pendingRestoreFile?.delete()
        pendingRestoreFile = null
    }

    fun saveWebDavConfig(config: WebDavConfig) {
        viewModelScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { MmkvManager.encodeWebDavConfig(config) }
                if (saved) {
                    _webDavConfig.value = config
                    toastSuccess(R.string.toast_success)
                } else {
                    LogUtil.e(AppConfig.TAG, "WebDAV configuration write rejected")
                    toastError(R.string.toast_failure)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to save WebDAV configuration", e)
                toastError(R.string.toast_failure)
            }
        }
    }

    fun cleanupProfileStorage() {
        if (isLoading.value) return
        launchLoading {
            try {
                val removed = withContext(Dispatchers.IO) {
                    MmkvManager.removeOrphanedServerProfiles()
                }
                if (removed == null) {
                    toastError(R.string.toast_profile_storage_cleanup_skipped)
                } else {
                    toastSuccess(getString(R.string.toast_profile_storage_cleanup, removed))
                }
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to clean up profile storage", e)
                toastError(R.string.toast_failure)
            }
        }
    }

    fun generateBackupFileName(appName: String): String {
        val dateFormatted = SimpleDateFormat(
            "yyyy-MM-dd-HH-mm-ss",
            Locale.getDefault()
        ).format(System.currentTimeMillis())
        return "${appName}_${dateFormatted}.zip"
    }

    fun shareBackup(cacheDir: File, appName: String) {
        launchFileOperation("share backup") {
            val archive = backupConfigurationToCache(cacheDir, appName, forShare = true) ?: return@launchFileOperation
            try {
                _viewModelEvent.send(BackupViewModelEvent.ShareFile(archive.absolutePath))
            } catch (e: CancellationException) {
                archive.delete()
                throw e
            }
        }
    }

    fun exportBackupToUri(cacheDir: File, appName: String, targetUri: Uri) {
        if (isLoading.value) return
        launchLoading {
            withContext(Dispatchers.IO) {
                var cacheFile: File? = null
                try {
                    cacheFile = backupConfigurationToCache(cacheDir, appName) ?: return@withContext
                    app.contentResolver.openOutputStream(targetUri)?.use { output ->
                        cacheFile.inputStream().use { input ->
                            input.copyTo(output)
                        }
                    } ?: throw IOException("Unable to open output stream for targetUri: $targetUri")

                    toastSuccess(R.string.toast_success)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Failed to copy backup to Uri", e)
                    toastError(R.string.toast_failure)
                } finally {
                    cacheFile?.delete()
                }
            }
        }
    }

    fun restoreFromUri(cacheDir: File, uri: Uri) {
        if (isLoading.value) return
        launchLoading {
            withContext(Dispatchers.IO) {
                var tempFile: File? = null
                try {
                    tempFile = File(cacheDir.absolutePath, "${System.currentTimeMillis()}.zip")
                    app.contentResolver.openInputStream(uri)?.use { input ->
                        tempFile.outputStream().use { fileOut ->
                            input.copyTo(fileOut)
                        }
                    } ?: throw IOException("Unable to open input stream for Uri: $uri")

                    when (val result = performRestore(cacheDir, tempFile)) {
                        is RestoreResult.Success -> {
                            toastSuccess(R.string.toast_success)
                            _viewModelEvent.send(BackupViewModelEvent.RestoreSuccess)
                        }
                        is RestoreResult.NeedPassword -> {
                            pendingRestoreFile = tempFile
                            tempFile = null // kept for the password prompt
                            _viewModelEvent.send(BackupViewModelEvent.RequestRestorePassword)
                        }
                        is RestoreResult.Error -> toastError(result.message)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Error during file restore from Uri", e)
                    toastError(R.string.toast_failure)
                } finally {
                    tempFile?.delete()
                }
            }
        }
    }

    fun backupViaWebDav(cacheDir: File, appName: String) {
        val config = _webDavConfig.value
        if (config == null || (config.baseUrl.isEmpty())) {
            toastError(R.string.title_webdav_config_setting_unknown)
            return
        }

        launchFileOperation("upload WebDAV backup") {
            val archive = backupConfigurationToCache(cacheDir, appName) ?: return@launchFileOperation
            try {
                WebDavManager.init(config)
                if (WebDavManager.uploadFile(archive, AppConfig.WEBDAV_BACKUP_FILE_NAME)) {
                    toastSuccess(R.string.toast_success)
                } else {
                    toastError(R.string.toast_failure)
                }
            } finally {
                archive.delete()
            }
        }
    }

    fun restoreViaWebDav(cacheDir: File) {
        val config = _webDavConfig.value
        if (config == null || (config.baseUrl.isEmpty())) {
            toastError(R.string.title_webdav_config_setting_unknown)
            return
        }

        launchFileOperation("download WebDAV backup") {
            val target = File.createTempFile("download_", ".zip", cacheDir)
            try {
                WebDavManager.init(config)
                val ok = WebDavManager.downloadFile(AppConfig.WEBDAV_BACKUP_FILE_NAME, target)
                if (!ok) {
                    toastError(R.string.toast_failure)
                    return@launchFileOperation
                }

                when (val result = performRestore(cacheDir, target)) {
                    is RestoreResult.Success -> {
                        toastSuccess(R.string.toast_success)
                        _viewModelEvent.send(BackupViewModelEvent.RestoreSuccess)
                    }
                    is RestoreResult.NeedPassword -> {
                        pendingRestoreFile = target
                        _viewModelEvent.send(BackupViewModelEvent.RequestRestorePassword)
                        return@launchFileOperation // keep target for the prompt
                    }
                    is RestoreResult.Error -> toastError(result.message)
                }
            } finally {
                if (pendingRestoreFile != target) target.delete()
            }
        }
    }

    private fun launchFileOperation(operation: String, block: suspend () -> Unit) {
        if (isLoading.value) return
        launchLoading {
            try {
                withContext(Dispatchers.IO) { block() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to $operation", e)
                toastError(R.string.toast_failure)
            }
        }
    }

    private fun backupConfigurationToCache(cacheDir: File, appName: String, forShare: Boolean = false): File? {
        val snapshot = File(cacheDir, "backup_${System.nanoTime()}")
        try {
            if (MMKV.backupAllToDirectory(snapshot.absolutePath) > 0) {
                val archive = if (forShare) {
                    File(cacheDir, generateBackupFileName(appName))
                } else {
                    File.createTempFile(appName, ".zip", cacheDir)
                }
                if (ZipUtil.zipFromFolder(snapshot.absolutePath, archive.absolutePath)) {
                    val password = storedBackupPassword()
                    if (password.isNullOrEmpty()) return archive
                    // Encrypt before the file leaves the app (local export,
                    // share, WebDAV upload); the plain zip never persists.
                    val encrypted = File(cacheDir, archive.name)
                    val plain = File(cacheDir, "plain_${System.nanoTime()}.zip")
                    archive.renameTo(plain)
                    try {
                        BackupCrypto.encryptFile(plain, encrypted, password.toCharArray())
                        return encrypted
                    } finally {
                        plain.delete()
                    }
                }
                archive.delete()
            }
            toastError(R.string.toast_failure)
            return null
        } finally {
            snapshot.deleteRecursively()
        }
    }

    private sealed interface RestoreResult {
        object Success : RestoreResult
        object NeedPassword : RestoreResult
        data class Error(val message: String) : RestoreResult
    }

    /* Decrypts first when the backup is encrypted: the typed password when
       given, otherwise the stored backup password. Wrong or missing password
       yields NeedPassword and restores nothing. Plain legacy backups restore
       exactly as before. */
    private suspend fun performRestore(
        cacheDir: File,
        zipFile: File,
        typedPassword: CharArray? = null
    ): RestoreResult = withContext(Dispatchers.IO) {
        var plainFile: File? = null
        try {
            val effective = if (BackupCrypto.isEncrypted(zipFile)) {
                val password = typedPassword
                    ?: storedBackupPassword()?.takeIf { it.isNotEmpty() }?.toCharArray()
                    ?: return@withContext RestoreResult.NeedPassword
                val decrypted = File(cacheDir, "decrypted_${System.nanoTime()}.zip")
                try {
                    BackupCrypto.decryptFile(zipFile, decrypted, password)
                } catch (e: BackupCrypto.WrongPasswordException) {
                    return@withContext RestoreResult.NeedPassword
                }
                plainFile = decrypted
                decrypted
            } else {
                zipFile
            }

            val backupDir = File(cacheDir, "restore_${System.nanoTime()}")
            try {
                ZipUtil.restoreToFolder(effective, backupDir.absolutePath)?.let {
                    return@withContext RestoreResult.Error(it)
                }
                val count = MMKV.restoreAllFromDirectory(backupDir.absolutePath)
                if (count <= 0) {
                    return@withContext RestoreResult.Error(getString(R.string.toast_failure))
                }
                _webDavConfig.value = MmkvManager.decodeWebDavConfig()
                _backupPasswordSet.value = !storedBackupPassword().isNullOrEmpty()
                SettingsChangeManager.makeSetupGroupTab()
                SettingsChangeManager.makeRestartService()
                RestoreResult.Success
            } finally {
                backupDir.deleteRecursively()
            }
        } finally {
            plainFile?.delete()
        }
    }
}
