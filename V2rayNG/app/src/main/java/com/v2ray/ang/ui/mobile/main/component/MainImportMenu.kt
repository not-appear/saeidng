package com.v2ray.ang.ui.mobile.main.component

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.isComplexType
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.ui.mobile.compose.AppDropdownMenuItems
import com.v2ray.ang.ui.mobile.compose.AppDropdownMenuItemsWithLabel
import com.v2ray.ang.ui.mobile.compose.SelectListDialog
import com.v2ray.ang.ui.mobile.main.MainAction

internal enum class ImportMenuAction(@StringRes val labelRes: Int, val action: MainAction) {
    QRCode(R.string.menu_item_import_config_qrcode, MainAction.ImportQRcode),
    Clipboard(R.string.menu_item_import_config_clipboard, MainAction.ImportClipboard),
    LocalFile(R.string.menu_item_import_config_local, MainAction.ImportConfigLocal),
    PolicyGroup(R.string.menu_item_import_config_policy_group, MainAction.ImportManually(EConfigType.POLICYGROUP.value)),
    ProxyChain(R.string.menu_item_import_config_proxy_chain, MainAction.ImportManually(EConfigType.PROXYCHAIN.value)),
    Vmess(R.string.menu_item_import_config_manually_vmess, MainAction.ImportManually(EConfigType.VMESS.value)),
    Vless(R.string.menu_item_import_config_manually_vless, MainAction.ImportManually(EConfigType.VLESS.value)),
    Shadowsocks(R.string.menu_item_import_config_manually_ss, MainAction.ImportManually(EConfigType.SHADOWSOCKS.value)),
    Socks(R.string.menu_item_import_config_manually_socks, MainAction.ImportManually(EConfigType.SOCKS.value)),
    Http(R.string.menu_item_import_config_manually_http, MainAction.ImportManually(EConfigType.HTTP.value)),
    Trojan(R.string.menu_item_import_config_manually_trojan, MainAction.ImportManually(EConfigType.TROJAN.value)),
    WireGuard(R.string.menu_item_import_config_manually_wireguard, MainAction.ImportManually(EConfigType.WIREGUARD.value)),
    Hysteria2(R.string.menu_item_import_config_manually_hysteria2, MainAction.ImportManually(EConfigType.HYSTERIA2.value)),
    Masque(R.string.menu_item_import_config_manually_masque, MainAction.ImportManually(EConfigType.MASQUE.value)),
    Aether(R.string.menu_item_import_config_manually_aether, MainAction.ImportManually(EConfigType.AETHER.value))
}

enum class MainMoreMenuAction(@StringRes val labelRes: Int) {
    RestartService(R.string.title_service_restart),
    DeleteAll(R.string.title_del_all_config),
    DeleteDuplicate(R.string.title_del_duplicate_config),
    DeleteInvalid(R.string.title_del_invalid_config),
    ExportAll(R.string.title_export_all),
    LocateSelected(R.string.title_locate_selected_config),
    SortByTestResults(R.string.title_sort_by_test_results),
    SortBySpeedScore(R.string.title_sort_by_speed_score),
    TestAll(R.string.title_ping_all_server),
    TestAllRealPing(R.string.title_real_ping_all_server),
    // SaeidNG: ported from SaeidN.
    Diagnostics(R.string.menu_diagnostics),
    SmartSelect(R.string.menu_smart_select),
    // SaeidNG: in-app speed test through a config's own tunnel.
    SpeedTest(R.string.menu_speed_test),
    IranPresetToggle(R.string.menu_iran_preset_toggle),
    UpdateSubscriptions(R.string.title_sub_update),
    UpdateSubscriptionsMore(R.string.title_sub_update_more)
}

internal enum class ServerMenuAction(
    @StringRes val labelRes: Int,
    val isShareAction: Boolean,
    val supportsComplexProfiles: Boolean,
) {
    ShareQRCode(R.string.share_method_qrcode, isShareAction = true, supportsComplexProfiles = false),
    ShareClipboard(R.string.share_method_clipboard, isShareAction = true, supportsComplexProfiles = false),
    ShareFullContent(R.string.share_method_full_content, isShareAction = true, supportsComplexProfiles = true),
    // SaeidNG: speed test from the config's own row menu.
    SpeedTest(R.string.menu_speed_test, isShareAction = false, supportsComplexProfiles = true),
    // SaeidNG: this config's speed-test history, from the same menu.
    SpeedTestHistory(R.string.speed_test_history_for_config, isShareAction = false, supportsComplexProfiles = true),
    Edit(R.string.action_edit, isShareAction = false, supportsComplexProfiles = true),
    Delete(R.string.action_delete, isShareAction = false, supportsComplexProfiles = true),
}

internal fun serverMenuActions(
    isComplexProfile: Boolean,
    includeManagementActions: Boolean,
): List<ServerMenuAction> = ServerMenuAction.entries.filter { action ->
    (includeManagementActions || action.isShareAction) && (!isComplexProfile || action.supportsComplexProfiles)
}

@Composable
fun ImportMenuContent(onAction: (MainAction) -> Unit) = AppDropdownMenuItems(
    items = ImportMenuAction.entries,
    labelRes = { it.labelRes },
    onSelected = { onAction(it.action) }
)

@Composable
fun MoreMenuContent(onSelected: (MainMoreMenuAction) -> Unit) {
    // SaeidNG: show the current Iran preset mode in the menu itself, so the
    // state is visible before tapping (روتینگ خودم / ایران مستقیم / همه از تونل).
    val modeLabels = stringArrayResource(R.array.iran_preset_mode)
    val modeValues = stringArrayResource(R.array.iran_preset_mode_value)
    val currentMode = SettingsManager.getIranPresetMode()
    val currentLabel = modeLabels.getOrNull(modeValues.indexOf(currentMode)).orEmpty()
    val iranPresetLabel = stringResource(R.string.title_pref_iran_preset) +
        if (currentLabel.isEmpty()) "" else ": $currentLabel"
    AppDropdownMenuItemsWithLabel(
        items = MainMoreMenuAction.entries,
        label = { action ->
            when (action) {
                MainMoreMenuAction.IranPresetToggle -> iranPresetLabel
                // SaeidNG: show whether speed-score sorting is kept on.
                MainMoreMenuAction.SortBySpeedScore -> stringResource(action.labelRes) +
                    if (com.v2ray.ang.handler.MmkvManager.decodeSettingsBool(
                            com.v2ray.ang.AppConfig.PREF_SORT_BY_SPEED_SCORE, false
                        )
                    ) " ✓" else ""
                else -> stringResource(action.labelRes)
            }
        },
        onSelected = onSelected
    )
}

@Composable
fun ShareMethodDialog(
    guid: String,
    profile: ProfileItem,
    more: Boolean,
    onDismiss: () -> Unit,
    onAction: (MainAction) -> Unit,
    onRemove: (String, String) -> Unit,
) {
    val menuActions = serverMenuActions(
        isComplexProfile = profile.configType.isComplexType(),
        includeManagementActions = more,
    )
    SelectListDialog(
        options = menuActions,
        optionText = { stringResource(it.labelRes) },
        onSelected = { action ->
            onDismiss()
            action.dispatch(guid, profile, onAction, onRemove)
        },
        onDismiss = onDismiss
    )
}

internal fun ServerMenuAction.dispatch(guid: String, profile: ProfileItem, onAction: (MainAction) -> Unit, onRemove: (String, String) -> Unit) {
    when (this) {
        ServerMenuAction.ShareQRCode -> onAction(MainAction.ShareQRCode(guid))
        ServerMenuAction.ShareClipboard -> onAction(MainAction.ShareClipboard(guid))
        ServerMenuAction.ShareFullContent -> onAction(MainAction.ShareFullContent(guid))
        ServerMenuAction.SpeedTest -> onAction(MainAction.SpeedTestServer(guid))
        ServerMenuAction.SpeedTestHistory -> onAction(MainAction.SpeedTestHistoryServer(guid))
        ServerMenuAction.Edit -> onAction(MainAction.EditServer(guid, profile))
        ServerMenuAction.Delete -> onRemove(guid, profile.remarks)
    }
}
