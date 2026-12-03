package com.v2ray.ang.ui.mobile.server

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.fmt.AmneziaWgFmt
import com.v2ray.ang.ui.mobile.compose.FormTextField

/**
 * SaeidNG: the AmneziaWG server editor. It mirrors the WireGuard editor for the keys
 * and addresses, then the sixteen obfuscation fields (Jc/Jmin/Jmax, S1-S4, H1-H4,
 * I1-I5), which must match the server exactly. The MTU defaults to 1280, the
 * AmneziaWG-recommended client MTU, not plain WireGuard's 1420.
 *
 * The native piece is still missing: the shipped sing-box has no AmneziaWG, see
 * AmneziaWgCoreManager, so a profile saved here is stored and shown, but cannot
 * connect until the core carries with_awg.
 */
class ServerAmneziaWgActivity : BaseServerActivity() {

    override val serverConfigType: EConfigType = EConfigType.AMNEZIAWG

    @Composable
    override fun EditorContent() {
        val uiState = rememberSaveable(saver = ServerUiState.Saver) {
            ServerUiState.from(
                initialConfig = initialConfig
            )
        }.apply {
            configType = EConfigType.AMNEZIAWG
            // SaeidNG: a new AmneziaWG profile starts at the AmneziaWG MTU, not WireGuard's.
            if (initialConfig.mtu == null) mtu = AmneziaWgFmt.DEFAULT_MTU.toString()
        }

        ServerEditorScaffold(
            title = serverConfigType.toString(),
            onSaveClick = { saveServer(uiState) }
        ) {
            CommonBasicFields(uiState)
            AmneziaWgProtocolFields(uiState)
            CommonDialModeField(uiState)
            CommonTargetStrategyField(uiState)

        }
    }

    override fun validateProtocolConfig(config: ProfileItem): Boolean {
        if (config.secretKey.isNullOrBlank()) {
            return false
        }
        if (config.publicKey.isNullOrBlank()) {
            return false
        }
        return true
    }

    @Composable
    private fun AmneziaWgProtocolFields(state: ServerUiState) {
        FormTextField(
            stringResource(R.string.server_lab_secret_key),
            state.secretKey,
            { state.secretKey = it }
        )
        FormTextField(
            stringResource(R.string.server_lab_public_key),
            state.publicKey,
            { state.publicKey = it }
        )
        FormTextField(
            stringResource(R.string.server_lab_preshared_key),
            state.preSharedKey,
            { state.preSharedKey = it }
        )
        FormTextField(
            stringResource(R.string.server_lab_reserved),
            state.reserved,
            { state.reserved = it }
        )
        FormTextField(
            stringResource(R.string.server_lab_local_address),
            state.localAddress,
            { state.localAddress = it },
            supportingText = stringResource(
                R.string.server_lab_local_address_hint,
                "${AppConfig.WIREGUARD_LOCAL_ADDRESS_V4},${AppConfig.WIREGUARD_LOCAL_ADDRESS_V6}"
            )
        )
        FormTextField(
            stringResource(R.string.server_lab_local_mtu),
            state.mtu,
            { state.mtu = it },
            keyboardType = KeyboardType.Number
        )

        FinalMaskField(
            stringResource(R.string.server_lab_final_mask),
            state.finalMask,
            { state.finalMask = it }
        )

        FormTextField(
            stringResource(R.string.server_lab_remote_dns),
            state.remoteDNS,
            { state.remoteDNS = it },
            supportingText = stringResource(
                R.string.server_lab_remote_dns_hint,
                AppConfig.WIREGUARD_LOCAL_REMOTE_DNS
            )
        )

        // SaeidNG: the AmneziaWG obfuscation, see AmneziaWgFmt. These must match the
        // server exactly, or the tunnel comes up but passes no traffic.
        Text(
            text = stringResource(R.string.server_lab_awg_obfuscation),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(start = 16.dp, top = 8.dp)
        )
        FormTextField(
            stringResource(R.string.server_lab_awg_jc),
            state.awgJc,
            { state.awgJc = it },
            keyboardType = KeyboardType.Number
        )
        FormTextField(
            stringResource(R.string.server_lab_awg_jmin),
            state.awgJmin,
            { state.awgJmin = it },
            keyboardType = KeyboardType.Number
        )
        FormTextField(
            stringResource(R.string.server_lab_awg_jmax),
            state.awgJmax,
            { state.awgJmax = it },
            keyboardType = KeyboardType.Number
        )
        FormTextField(
            stringResource(R.string.server_lab_awg_s1),
            state.awgS1,
            { state.awgS1 = it },
            keyboardType = KeyboardType.Number
        )
        FormTextField(
            stringResource(R.string.server_lab_awg_s2),
            state.awgS2,
            { state.awgS2 = it },
            keyboardType = KeyboardType.Number
        )
        FormTextField(
            stringResource(R.string.server_lab_awg_s3),
            state.awgS3,
            { state.awgS3 = it },
            keyboardType = KeyboardType.Number
        )
        FormTextField(
            stringResource(R.string.server_lab_awg_s4),
            state.awgS4,
            { state.awgS4 = it },
            keyboardType = KeyboardType.Number
        )
        FormTextField(
            stringResource(R.string.server_lab_awg_h1),
            state.awgH1,
            { state.awgH1 = it }
        )
        FormTextField(
            stringResource(R.string.server_lab_awg_h2),
            state.awgH2,
            { state.awgH2 = it }
        )
        FormTextField(
            stringResource(R.string.server_lab_awg_h3),
            state.awgH3,
            { state.awgH3 = it }
        )
        FormTextField(
            stringResource(R.string.server_lab_awg_h4),
            state.awgH4,
            { state.awgH4 = it }
        )
        FormTextField(
            stringResource(R.string.server_lab_awg_i1),
            state.awgI1,
            { state.awgI1 = it }
        )
        FormTextField(
            stringResource(R.string.server_lab_awg_i2),
            state.awgI2,
            { state.awgI2 = it }
        )
        FormTextField(
            stringResource(R.string.server_lab_awg_i3),
            state.awgI3,
            { state.awgI3 = it }
        )
        FormTextField(
            stringResource(R.string.server_lab_awg_i4),
            state.awgI4,
            { state.awgI4 = it }
        )
        FormTextField(
            stringResource(R.string.server_lab_awg_i5),
            state.awgI5,
            { state.awgI5 = it }
        )
    }
}
