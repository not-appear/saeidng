package com.v2ray.ang.ui.mobile.server

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.toast
import com.v2ray.ang.extension.toastSuccess
import com.v2ray.ang.fmt.TuicFmt
import com.v2ray.ang.handler.CertificateFingerprintManager
import com.v2ray.ang.ui.mobile.compose.FormDropdownField
import com.v2ray.ang.ui.mobile.compose.FormTextField
import com.v2ray.ang.ui.mobile.compose.LocalEditorFocus
import com.v2ray.ang.ui.mobile.compose.SettingsSwitchItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * SaeidNG: the TUIC (TUICv5) server editor. The uuid lives in the profile's username, the
 * password in its password, see TuicFmt. The traffic itself is carried by the local sing-box
 * core, see TuicCoreManager.
 */
class ServerTuicActivity : BaseServerActivity() {

    override val serverConfigType: EConfigType = EConfigType.TUIC

    @Composable
    override fun EditorContent() {
        val uiState = rememberSaveable(saver = ServerUiState.Saver) {
            ServerUiState.from(
                initialConfig = initialConfig
            )
        }.apply {
            configType = EConfigType.TUIC
        }

        ServerEditorScaffold(
            title = serverConfigType.toString(),
            onSaveClick = { saveServer(uiState) }
        ) {
            CommonBasicFields(uiState)
            TuicProtocolFields(uiState)
            CommonDialModeField(uiState)
            CommonTargetStrategyField(uiState)

        }
    }

    override fun validateProtocolConfig(config: ProfileItem): Boolean {
        if (config.username.isNullOrBlank()) {
            return false
        }
        if (config.password.isNullOrBlank()) {
            return false
        }
        if (config.security.isNullOrBlank()) {
            config.security = AppConfig.TLS
        }
        return true
    }

    @Composable
    private fun TuicProtocolFields(state: ServerUiState) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()

        FormTextField(
            label = stringResource(R.string.server_lab_id),
            value = state.username,
            onValueChange = { state.username = it },
            isError = state.isPasswordError
        )
        FormTextField(
            label = stringResource(R.string.server_lab_id3),
            value = state.password,
            onValueChange = { state.password = it },
            isError = state.isPasswordError
        )
        FormDropdownField(
            label = stringResource(R.string.server_lab_tuic_congestion_control),
            value = state.tuicCongestionControl,
            options = TuicFmt.CONGESTION_CONTROLS,
            onValueChange = { state.tuicCongestionControl = it }
        )
        FormDropdownField(
            label = stringResource(R.string.server_lab_tuic_udp_relay_mode),
            value = state.tuicUdpRelayMode,
            options = TuicFmt.UDP_RELAY_MODES,
            onValueChange = { state.tuicUdpRelayMode = it }
        )

        SettingsSwitchItem(
            title = stringResource(R.string.server_lab_allow_insecure),
            checked = state.allowInsecure,
            onCheckedChange = { state.allowInsecure = it }
        )
        FormTextField(
            stringResource(R.string.server_lab_sni),
            state.sni,
            { state.sni = it }
        )
        FormTextField(
            stringResource(R.string.server_lab_ech_config_list),
            state.echConfigList,
            { state.echConfigList = it }
        )
        FormTextField(
            stringResource(R.string.server_lab_ech_outbound),
            state.echOutbound,
            { state.echOutbound = it }
        )
        FormTextField(
            stringResource(R.string.server_lab_pinned_ca256),
            state.pinnedCA256,
            { state.pinnedCA256 = it }
        )

        FinalMaskField(
            stringResource(R.string.server_lab_final_mask),
            state.finalMask,
            { state.finalMask = it }
        )

        Button(
            onClick = {
                if (state.address.isBlank()) {
                    context.toast(R.string.server_lab_address)
                    return@Button
                }
                if (
                    state.configType != EConfigType.TUIC &&
                    (state.port.toIntOrNull() ?: 0) <= 0
                ) {
                    context.toast(R.string.server_lab_port)
                    return@Button
                }
                val temp = state.toProfileItem(initialConfig)
                scope.launch {
                    state.isFetchingCert = true
                    try {
                        val sha256 = withContext(Dispatchers.IO) {
                            CertificateFingerprintManager.fetchForManualFill(temp)
                        }
                        if (sha256.isNullOrBlank()) {
                            context.toast(R.string.toast_fetch_cert_sha256_failed)
                        } else {
                            state.pinnedCA256 = sha256
                            context.toastSuccess(R.string.toast_fetch_cert_sha256_success)
                        }
                    } finally {
                        state.isFetchingCert = false
                    }
                }
            },
            enabled = !state.isFetchingCert,
            modifier = Modifier.padding(start = 16.dp).then(LocalEditorFocus.current?.target() ?: Modifier)
        ) {
            Text(stringResource(R.string.pinned_ca256_action_fetch))
        }
    }
}
