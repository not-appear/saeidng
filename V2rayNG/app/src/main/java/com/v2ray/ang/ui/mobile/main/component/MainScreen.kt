package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.extension.toastError
import com.v2ray.ang.ui.mobile.compose.LocalDarkTheme
import com.v2ray.ang.ui.mobile.compose.QRCodeDialog
import com.v2ray.ang.ui.mobile.compose.SubscriptionUpdateDialog
import com.v2ray.ang.ui.mobile.compose.ThemeManager
import com.v2ray.ang.ui.mobile.compose.ThemeStyle
import com.v2ray.ang.ui.mobile.main.MainAction
import com.v2ray.ang.vm.MainViewModel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@Composable
fun MainScreen(
    mainViewModel: MainViewModel,
    onAction: (MainAction) -> Unit,
    onNavigate: (MainDestination) -> Unit,
) {
    val uiState by mainViewModel.uiState.collectAsStateWithLifecycle()
    val groups = uiState.groups
    val isLoading by mainViewModel.isLoading.collectAsStateWithLifecycle()
    val isRunning = uiState.isRunning
    val displayText = mainViewModel.formatStatus(uiState.status)
    val selectedGuid = uiState.selectedGuid
    val doubleColumnDisplay = uiState.doubleColumnDisplay
    // SaeidNG: the selected server's measured delay for the iOS connection bar. The
    // selected server may live in a group other than the one on screen, so read its
    // own group's rows — reading the displayed group's rows shows "—" and hides a
    // measured delay whenever the groups differ.
    val selectedServerGroupId = remember(selectedGuid, groups) {
        mainViewModel.selectedServerGroupId()
    }
    val selectedServerGroupState by remember(selectedServerGroupId) {
        mainViewModel.serverGroupState(selectedServerGroupId ?: uiState.selectedGroupId)
    }.collectAsStateWithLifecycle()
    val selectedServerDelayMillis = selectedServerGroupState.rows
        .firstOrNull { it.guid == selectedGuid }?.testDelayMillis ?: 0L
    val confirmRemove = uiState.confirmRemove
    val shareQRCodeBitmap = uiState.shareQRCodeBitmap

    // PattNG: a move of a profile the storage refused is told once, each refusal by its number, so that one set again
    // right after the last was told is told too; the groups are shown anew, as stored.
    val context = LocalContext.current
    val failureText = stringResource(R.string.toast_failure)
    val moveRefusal = uiState.moveRefusal
    LaunchedEffect(moveRefusal) {
        if (moveRefusal != null) {
            context.toastError(failureText)
            onAction(MainAction.MoveRefusalShown(moveRefusal))
        }
    }

    // SaeidNG: smart select / auto-fallback / Iran preset ask to (re)connect
    // through this counter; RestartService is permission-aware when stopped.
    val connectRequests by mainViewModel.connectRequests.collectAsStateWithLifecycle()
    LaunchedEffect(connectRequests) {
        if (connectRequests > 0) onAction(MainAction.RestartService)
    }

    val isDarkTheme = LocalDarkTheme.current
    // SaeidNG: the iOS theme style replaces the home layout with the modern iOS design, see
    // IosMainScreen; the SaeidNG theme keeps the layout below unchanged.
    val themeStyle by ThemeManager.themeStyle.collectAsStateWithLifecycle()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var showSearch by rememberSaveable { mutableStateOf(false) }
    val searchQuery = uiState.searchQuery
    var showDelAllConfirm by remember { mutableStateOf(false) }
    var showDelDuplicateConfirm by remember { mutableStateOf(false) }
    var showDelInvalidConfirm by remember { mutableStateOf(false) }
    var showSubscriptionUpdateDialog by remember { mutableStateOf(false) }
    var showUpdateAllConfirm by remember { mutableStateOf(false) }
    var showRemoveConfirm by rememberSaveable(stateSaver = ServerDeleteTarget.Saver) {
        mutableStateOf<ServerDeleteTarget?>(null)
    }
    var showDonate by rememberSaveable { mutableStateOf(false) }

    var shareTarget by remember { mutableStateOf<Triple<String, ProfileItem, Boolean>?>(null) }
    val removeServer: (String, String) -> Unit = { guid, profileName ->
        if (confirmRemove) {
            showRemoveConfirm = ServerDeleteTarget(guid, profileName)
        } else {
            onAction(MainAction.RemoveServer(guid))
        }
    }

    val pagerState = rememberPagerState(
        initialPage = 0,
        pageCount = { groups.size.coerceAtLeast(1) }
    )

    LaunchedEffect(groups, uiState.selectedGroupId) {
        if (groups.isEmpty()) return@LaunchedEffect
        val selectedIndex = groups.indexOfFirst { it.id == uiState.selectedGroupId }
            .takeIf { it >= 0 } ?: 0
        if (!pagerState.isScrollInProgress && pagerState.settledPage != selectedIndex) {
            pagerState.scrollToPage(selectedIndex)
        }
    }

    val latestGroups by rememberUpdatedState(groups)
    // Height of the floating connection bar, so the server lists can scroll clear of it.
    var bottomBarHeightPx by remember { mutableIntStateOf(0) }

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .collect { page ->
                val currentGroups = latestGroups
                if (page in currentGroups.indices) {
                    onAction(MainAction.SelectGroup(currentGroups[page].id))
                }
            }
    }

    MainDialogs(
        showDelAllConfirm = showDelAllConfirm,
        onDismissDelAll = { showDelAllConfirm = false },
        onConfirmDelAll = { showDelAllConfirm = false; onAction(MainAction.RemoveAllServers) },
        showDelDuplicateConfirm = showDelDuplicateConfirm,
        onDismissDelDuplicate = { showDelDuplicateConfirm = false },
        onConfirmDelDuplicate = { showDelDuplicateConfirm = false; onAction(MainAction.RemoveDuplicateServers) },
        showDelInvalidConfirm = showDelInvalidConfirm,
        onDismissDelInvalid = { showDelInvalidConfirm = false },
        onConfirmDelInvalid = { showDelInvalidConfirm = false; onAction(MainAction.RemoveInvalidServers) },
        showRemoveConfirm = showRemoveConfirm,
        onDismissRemove = { showRemoveConfirm = null },
        onConfirmRemove = { guid -> showRemoveConfirm = null; onAction(MainAction.RemoveServer(guid)) },
        showUpdateAllConfirm = showUpdateAllConfirm,
        onDismissUpdateAll = { showUpdateAllConfirm = false },
        onConfirmUpdateAll = { showUpdateAllConfirm = false; onAction(MainAction.UpdateSubscriptions) },
        showDonate = showDonate,
        onDismissDonate = { showDonate = false },
        onCopyDonationAddress = { address -> onAction(MainAction.CopyDonationAddress(address)) },
        onOpenAuthorTelegram = { onAction(MainAction.OpenAuthorTelegram) }
    )

    if (shareTarget != null) {
        val (guid, profile, more) = shareTarget!!
        ShareMethodDialog(
            guid = guid,
            profile = profile,
            more = more,
            onDismiss = { shareTarget = null },
            onAction = onAction,
            onRemove = removeServer,
        )
    }
    if (shareQRCodeBitmap != null) {
        QRCodeDialog(bitmap = shareQRCodeBitmap, onDismiss = { onAction(MainAction.DismissQRCodeDialog) })
    }
    if (showSubscriptionUpdateDialog) {
        SubscriptionUpdateDialog(
            onLoadingStateChanged = { loading -> mainViewModel.setLoading(loading) },
            onUpdated = {
                onAction(MainAction.RefreshGroups)
                mainViewModel.refreshSelectedGuid()
            },
            onDismiss = { showSubscriptionUpdateDialog = false }
        )
    }

    // SaeidNG: the overflow menu's actions, shared by the SaeidNG theme's top bar and the iOS
    // theme's top bar, see IosMainScreen.
    val onMoreMenuAction: (MainMoreMenuAction) -> Unit = { action ->
        when (action) {
            MainMoreMenuAction.RestartService -> onAction(MainAction.RestartService)
            MainMoreMenuAction.DeleteAll -> showDelAllConfirm = true
            MainMoreMenuAction.DeleteDuplicate -> showDelDuplicateConfirm = true
            MainMoreMenuAction.DeleteInvalid -> showDelInvalidConfirm = true
            MainMoreMenuAction.ExportAll -> onAction(MainAction.ExportAll)
            MainMoreMenuAction.LocateSelected -> onAction(MainAction.LocateSelectedServer)
            MainMoreMenuAction.SortByTestResults -> onAction(MainAction.SortByTestResults)
                            MainMoreMenuAction.SortBySpeedScore -> onAction(MainAction.SortBySpeedScore)
            MainMoreMenuAction.SortBySpeedScore -> onAction(MainAction.SortBySpeedScore)
            MainMoreMenuAction.TestAll -> onAction(MainAction.TestAllServers)
            MainMoreMenuAction.TestAllRealPing -> onAction(MainAction.TestRealAllServers)
            MainMoreMenuAction.SmartSelect -> onAction(MainAction.SmartSelect)
            MainMoreMenuAction.Diagnostics -> onNavigate(MainDestination.Diagnostics)
            MainMoreMenuAction.SpeedTest -> onNavigate(MainDestination.SpeedTest)
            MainMoreMenuAction.IranPresetToggle -> onAction(MainAction.ToggleIranPreset)
            MainMoreMenuAction.UpdateSubscriptions -> showUpdateAllConfirm = true
            MainMoreMenuAction.UpdateSubscriptionsMore -> showSubscriptionUpdateDialog = true
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            MainDrawerContent(
                drawerState = drawerState,
                onNavigate = { route ->
                    scope.launch { drawerState.close() }
                    onNavigate(route)
                }
            )
        }
    ) {
        Box(Modifier.fillMaxSize()) {
        if (themeStyle == ThemeStyle.IOS) {
            IosMainScreen(
                mainViewModel = mainViewModel,
                groups = groups,
                selectedGuid = selectedGuid,
                selectedServerRemarks = uiState.selectedServerRemarks,
                selectedSubscriptionRemarks = uiState.selectedSubscriptionRemarks,
                locateTarget = uiState.locateTarget,
                doubleColumnDisplay = doubleColumnDisplay,
                searchQuery = searchQuery,
                showSearch = showSearch,
                isRunning = isRunning,
                displayText = displayText,
                selectedServerDelayMillis = selectedServerDelayMillis,
                favoriteCount = uiState.favoriteGuids.size,
                isFavoritesActive = uiState.selectedGroupId == AppConfig.FAVORITES_GROUP_ID,
                onFavoritesClick = { onAction(MainAction.ToggleFavoritesView) },
                isLoading = isLoading,
                pagerState = pagerState,
                onAction = onAction,
                onSearchQueryChange = { onAction(MainAction.Search(it)) },
                onSearchClose = {
                    onAction(MainAction.Search(""))
                    showSearch = false
                },
                onSearchToggle = { show: Boolean -> showSearch = show },
                onMenuClick = { scope.launch { drawerState.open() } },
                onDonateClick = { showDonate = true },
                onMoreMenuAction = onMoreMenuAction,
                onSelectServer = { guid -> onAction(MainAction.SelectServer(guid)) },
                onEditServer = { guid, profile -> onAction(MainAction.EditServer(guid, profile)) },
                onShareServer = { guid, profile ->
                    shareTarget = Triple(guid, profile, false)
                },
                onMoreServer = { guid, profile ->
                    shareTarget = Triple(guid, profile, true)
                },
                onRemoveServer = removeServer
            )
        } else {
        Scaffold(
            contentWindowInsets = ScaffoldDefaults.contentWindowInsets,
            topBar = {
                MainTopBar(
                    isLoading = isLoading,
                    showSearch = showSearch,
                    searchQuery = searchQuery,
                    onSearchQueryChange = { onAction(MainAction.Search(it)) },
                    onSearchClose = {
                        onAction(MainAction.Search(""))
                        showSearch = false
                    },
                    onSearchToggle = { show: Boolean -> showSearch = show },
                    onMenuClick = { scope.launch { drawerState.open() } },
                    onDonateClick = { showDonate = true },
                    isFavoritesActive = uiState.selectedGroupId == AppConfig.FAVORITES_GROUP_ID,
                    favoriteCount = uiState.favoriteGuids.size,
                    onFavoritesClick = { onAction(MainAction.ToggleFavoritesView) },
                    onAction = onAction,
                    onMoreMenuAction = { action ->
                        when (action) {
                            MainMoreMenuAction.RestartService -> onAction(MainAction.RestartService)
                            MainMoreMenuAction.DeleteAll -> showDelAllConfirm = true
                            MainMoreMenuAction.DeleteDuplicate -> showDelDuplicateConfirm = true
                            MainMoreMenuAction.DeleteInvalid -> showDelInvalidConfirm = true
                            MainMoreMenuAction.ExportAll -> onAction(MainAction.ExportAll)
                            MainMoreMenuAction.LocateSelected -> onAction(MainAction.LocateSelectedServer)
                            MainMoreMenuAction.SortByTestResults -> onAction(MainAction.SortByTestResults)
                            MainMoreMenuAction.TestAll -> onAction(MainAction.TestAllServers)
                            MainMoreMenuAction.TestAllRealPing -> onAction(MainAction.TestRealAllServers)
                            MainMoreMenuAction.SmartSelect -> onAction(MainAction.SmartSelect)
                            MainMoreMenuAction.Diagnostics -> onNavigate(MainDestination.Diagnostics)
                            MainMoreMenuAction.SpeedTest -> onNavigate(MainDestination.SpeedTest)
                            MainMoreMenuAction.IranPresetToggle -> onAction(MainAction.ToggleIranPreset)
                            MainMoreMenuAction.UpdateSubscriptions -> showUpdateAllConfirm = true
                            MainMoreMenuAction.UpdateSubscriptionsMore -> showSubscriptionUpdateDialog = true
                        }
                    }
                )
            },
            floatingActionButton = {},
        ) { innerPadding ->
            val layoutDirection = LocalLayoutDirection.current
            val bottomBarHeight = with(LocalDensity.current) { bottomBarHeightPx.toDp() }

            Box(Modifier.fillMaxSize()) {
                if (groups.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            // No bottom padding: the lists run behind the floating connection bar.
                            .padding(
                                start = innerPadding.calculateStartPadding(layoutDirection),
                                top = innerPadding.calculateTopPadding(),
                                end = innerPadding.calculateEndPadding(layoutDirection)
                            )
                    ) {
                        if (groups.size > 1) {
                            GroupTabBar(
                                groups = groups,
                                selectedTabIndex = pagerState.currentPage.coerceIn(0, groups.lastIndex),
                                mainViewModel = mainViewModel,
                                onTabClick = { targetIndex ->
                                    scope.launch {
                                        pagerState.navigateToPageOptimized(
                                            targetPage = targetIndex,
                                            animateAdjacentPage = true
                                        )
                                    }
                                }
                            )
                        }

                        // SaeidNG: always-visible active-config bar under the group
                        // tabs; tapping it jumps to the selected config's group and
                        // row, see ActiveConfigBar.
                        ActiveConfigBar(
                            selectedServerRemarks = uiState.selectedServerRemarks,
                            selectedSubscriptionRemarks = uiState.selectedSubscriptionRemarks,
                            onGoToActiveConfig = { onAction(MainAction.LocateSelectedServer) }
                        )

                        HorizontalPager(
                            state = pagerState,
                            modifier = Modifier.weight(1f),
                            userScrollEnabled = true,
                            beyondViewportPageCount = 1,
                            key = { page -> groups.getOrNull(page)?.id ?: "group-page-$page" }
                        ) { page ->
                            val group = groups.getOrNull(page) ?: return@HorizontalPager

                            GroupPagerPage(
                                groupId = group.id,
                                mainViewModel = mainViewModel,
                                selectedGuid = selectedGuid,
                                locateTarget = uiState.locateTarget,
                                doubleColumnDisplay = doubleColumnDisplay,
                                searchQuery = searchQuery,
                                onSelectServer = { guid -> onAction(MainAction.SelectServer(guid)) },
                                onEditServer = { guid, profile -> onAction(MainAction.EditServer(guid, profile)) },
                                onShareServer = { guid, profile ->
                                    shareTarget = Triple(guid, profile, false)
                                },
                                onMoreServer = { guid, profile ->
                                    shareTarget = Triple(guid, profile, true)
                                },
                                onRemoveServer = removeServer,
                                favoriteCount = uiState.favoriteGuids.size,
                                contentPadding = PaddingValues(
                                    start = 0.dp,
                                    top = 0.dp,
                                    end = 0.dp,
                                    bottom = bottomBarHeight + 8.dp
                                )
                            )
                        }
                    }
                }
                MainBottomBar(
                    displayText = displayText,
                    isRunning = isRunning,
                    isDarkTheme = isDarkTheme,
                    onAction = onAction,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .onSizeChanged { bottomBarHeightPx = it.height }
                )
            }
        }
        }
        // SaeidNG: visible stop button while a delay test runs, both themes;
        // partial results are kept, see MainViewModel.cancelAllPing.
        if (uiState.isTesting) {
            Button(
                onClick = { onAction(MainAction.StopTest) },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 96.dp)
            ) {
                Text(stringResource(R.string.action_stop_test))
            }
        }
        }
    }
}
