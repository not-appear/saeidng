package com.v2ray.ang.vm

import android.app.Application
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.R
import com.v2ray.ang.core.CoreNativeManager
import com.v2ray.ang.dto.CheckUpdateResult
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.AppUpdateManager
import com.v2ray.ang.handler.UpdateCheckerManager
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import androidx.lifecycle.viewModelScope
import java.io.File

class CheckUpdateViewModel(application: Application) : BaseViewModel(application) {

    private val _checkPreRelease = MutableStateFlow(
        MmkvManager.decodeSettingsBool(AppConfig.PREF_CHECK_UPDATE_PRE_RELEASE, false)
    )
    val checkPreRelease: StateFlow<Boolean> = _checkPreRelease.asStateFlow()

    private val _updateResult = MutableStateFlow<CheckUpdateResult?>(null)
    val updateResult: StateFlow<CheckUpdateResult?> = _updateResult.asStateFlow()

    private val _showUpdateDialog = MutableStateFlow(false)
    val showUpdateDialog: StateFlow<Boolean> = _showUpdateDialog.asStateFlow()

    val versionText: String by lazy {
        val libVersion = CoreNativeManager.getLibVersion()
        "v${BuildConfig.VERSION_NAME} ($libVersion)"
    }

    fun toggleCheckPreRelease(enabled: Boolean) {
        _checkPreRelease.value = enabled
        MmkvManager.encodeSettings(AppConfig.PREF_CHECK_UPDATE_PRE_RELEASE, enabled)
    }

    fun checkForUpdates() {
        launchLoading {
            try {
                val result = UpdateCheckerManager.checkForUpdate(_checkPreRelease.value)
                if (result.hasUpdate) {
                    _updateResult.value = result
                    _showUpdateDialog.value = true
                } else {
                    toastSuccess(R.string.update_already_latest_version)
                }
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to check for updates", e)
                toastError(R.string.toast_failure)
            }
        }
    }

    fun dismissUpdateDialog() {
        _showUpdateDialog.value = false
    }

    /** In-app update download state (SaeidNG). */
    sealed interface DownloadState {
        data object Idle : DownloadState
        data class Downloading(val progress: AppUpdateManager.Progress) : DownloadState
        data class Ready(val file: File) : DownloadState
        data class Failed(val message: String?) : DownloadState
    }

    private val _downloadState = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val downloadState: StateFlow<DownloadState> = _downloadState.asStateFlow()

    private var downloadJob: Job? = null

    fun startDownload() {
        val result = _updateResult.value ?: return
        if (_downloadState.value is DownloadState.Downloading) return
        _showUpdateDialog.value = false
        _downloadState.value = DownloadState.Downloading(AppUpdateManager.Progress(0, result.assetSize))
        downloadJob = viewModelScope.launch {
            try {
                val file = AppUpdateManager.download(app, result) { progress ->
                    _downloadState.value = DownloadState.Downloading(progress)
                }
                _downloadState.value = DownloadState.Ready(file)
                installDownloaded()
            } catch (e: CancellationException) {
                _downloadState.value = DownloadState.Idle
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to download update", e)
                _downloadState.value = DownloadState.Failed(e.message)
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
        _downloadState.value = DownloadState.Idle
    }

    fun dismissDownloadState() {
        if (_downloadState.value !is DownloadState.Downloading) {
            _downloadState.value = DownloadState.Idle
        }
    }

    /**
     * Opens the system installer for the downloaded APK. If Android has not yet
     * allowed this app to install packages, opens that settings screen instead;
     * the user returns and taps Install again.
     */
    fun installDownloaded() {
        val ready = _downloadState.value as? DownloadState.Ready ?: return
        try {
            if (AppUpdateManager.canInstallPackages(app)) {
                AppUpdateManager.install(app, ready.file)
            } else {
                toast(R.string.update_allow_installs)
                app.startActivity(AppUpdateManager.unknownSourcesSettingsIntent(app))
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to launch installer", e)
            toastError(R.string.toast_failure)
        }
    }
}
