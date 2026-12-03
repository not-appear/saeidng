package com.v2ray.ang.ui.mobile.server

import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.toast
import com.v2ray.ang.fmt.ClashFmt
import com.v2ray.ang.ui.mobile.compose.FormTextField

/**
 * SaeidNG: the Clash server editor. A Clash profile is a whole Clash YAML configuration,
 * stored on the profile, see ClashFmt; the traffic itself is carried by the local Mihomo
 * core, see MihomoCoreManager. The YAML names its own proxies, so the editor has no
 * address or port fields: only the remarks and the YAML.
 */
class ServerClashActivity : BaseServerActivity() {

    override val serverConfigType: EConfigType = EConfigType.CLASH

    @Composable
    override fun EditorContent() {
        val uiState = rememberSaveable(saver = ServerUiState.Saver) {
            ServerUiState.from(
                initialConfig = initialConfig
            )
        }.apply {
            configType = EConfigType.CLASH
        }

        ServerEditorScaffold(
            title = serverConfigType.toString(),
            onSaveClick = { saveServer(uiState) }
        ) {
            FormTextField(
                label = stringResource(R.string.server_lab_remarks),
                value = uiState.remarks,
                onValueChange = { uiState.remarks = it },
                isError = uiState.isRemarksError
            )
            FormTextField(
                label = stringResource(R.string.server_lab_clash_yaml),
                value = uiState.clashYaml,
                onValueChange = { uiState.clashYaml = it },
                maxLines = 30,
                supportingText = stringResource(R.string.clash_yaml_hint)
            )
        }
    }

    override fun validateBasicConfig(state: ServerUiState): Boolean {
        // No address or port: the YAML names the proxies, so only the remarks are required.
        val remarksErr = state.remarks.isBlank()
        state.isRemarksError = remarksErr
        state.isAddressError = false
        state.isPortError = false
        return !remarksErr
    }

    override fun validateProtocolConfig(config: ProfileItem): Boolean {
        if (ClashFmt.isClashYaml(config.clashYaml)) return true
        toast(R.string.clash_invalid_yaml)
        return false
    }
}
