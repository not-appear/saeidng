package com.v2ray.ang.ui.mobile.server

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.ui.mobile.compose.FormTextField

/**
 * SaeidNG: the AnyTLS server editor. TLS is always on for AnyTLS (sing-box requires it),
 * so the stream-security selector is hidden and the security defaults to TLS; the
 * REALITY public key and short id below are the REALITY inside that TLS, used only when
 * set. The traffic itself is carried by the local sing-box core, see AnyTlsCoreManager.
 */
class ServerAnyTlsActivity : BaseServerActivity() {

    override val serverConfigType: EConfigType = EConfigType.ANYTLS

    @Composable
    override fun EditorContent() {
        val options = rememberFieldOptions()
        val scope = rememberCoroutineScope()
        val uiState = rememberSaveable(saver = ServerUiState.Saver) {
            ServerUiState.from(
                initialConfig = initialConfig
            )
        }.apply {
            configType = EConfigType.ANYTLS
            // SaeidNG: AnyTLS is TLS-only, so a new profile starts with TLS on; without
            // it the shared stream-security fields below would show nothing.
            if (streamSecurity.isBlank()) streamSecurity = AppConfig.TLS
        }

        ServerEditorScaffold(
            title = serverConfigType.toString(),
            onSaveClick = { saveServer(uiState) }
        ) {
            CommonBasicFields(uiState)
            AnyTlsProtocolFields(uiState)
            CommonTargetStrategyField(uiState)
            CommonStreamSecurityFields(
                state = uiState,
                options = options,
                scope = scope,
                buildProfileItem = { uiState.toProfileItem(initialConfig) },
                showSecuritySelector = false
            )
        }
    }

    override fun validateProtocolConfig(config: ProfileItem): Boolean {
        if (config.password.isNullOrBlank()) {
            return false
        }
        if (config.security.isNullOrBlank()) {
            config.security = AppConfig.TLS
        }
        return true
    }

    @Composable
    private fun AnyTlsProtocolFields(state: ServerUiState) {
        FormTextField(
            label = stringResource(R.string.server_lab_id3),
            value = state.password,
            onValueChange = { state.password = it },
            isError = state.isPasswordError
        )
        // SaeidNG: REALITY inside the AnyTLS TLS, used only when the public key is set, see AnyTlsCore.
        FormTextField(
            label = stringResource(R.string.server_lab_public_key),
            value = state.publicKeyReality,
            onValueChange = { state.publicKeyReality = it }
        )
        FormTextField(
            label = stringResource(R.string.server_lab_short_id),
            value = state.shortId,
            onValueChange = { state.shortId = it }
        )
    }
}
