package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import com.v2ray.ang.dto.GroupMapItem
import com.v2ray.ang.dto.LocateTarget
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.ui.mobile.compose.FavoritesViewButton
import com.v2ray.ang.ui.mobile.compose.IosConnectBar
import com.v2ray.ang.ui.mobile.compose.IosSegmentedControl
import com.v2ray.ang.ui.mobile.compose.verticalScrollbar
import com.v2ray.ang.ui.mobile.main.MainAction
import com.v2ray.ang.vm.MainViewModel
import kotlinx.coroutines.launch

// SaeidNG: the home screen as a modern iOS design (ZedSecure-style), shown only when the iOS
// theme style is selected, see MainScreen. Every action it offers is one the SaeidNG theme's
// home screen offers too — connect, test, search, import, the overflow menu, donate, the
// drawer, group tabs, and the server list's select/share/edit/delete — only the layout and the
// components differ. The state (pager, dialogs, drawer) stays owned by MainScreen.

/**
 * SaeidNG: the iOS home screen. A thin connection bar is the connection control, the
 * segmented control picks the subscription group, and the servers sit in one iOS grouped card
 * (or a grid of iOS cards when the double-column display is on). There is no bottom bar:
 * the bar shows the same status text it showed.
 */
@Composable
fun IosMainScreen(
    mainViewModel: MainViewModel,
    groups: List<GroupMapItem>,
    selectedGuid: String?,
    selectedServerRemarks: String?,
    selectedSubscriptionRemarks: String?,
    locateTarget: LocateTarget?,
    doubleColumnDisplay: Boolean,
    searchQuery: String,
    showSearch: Boolean,
    isRunning: Boolean,
    displayText: String,
    selectedServerDelayMillis: Long,
    favoriteCount: Int,
    // SaeidNG: the star beside search, see FavoritesViewButton.
    isFavoritesActive: Boolean,
    onFavoritesClick: () -> Unit,
    isLoading: Boolean,
    pagerState: PagerState,
    onAction: (MainAction) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onSearchClose: () -> Unit,
    onSearchToggle: (Boolean) -> Unit,
    onMenuClick: () -> Unit,
    onDonateClick: () -> Unit,
    onMoreMenuAction: (MainMoreMenuAction) -> Unit,
    onSelectServer: (String) -> Unit,
    onEditServer: (String, ProfileItem) -> Unit,
    onShareServer: (String, ProfileItem) -> Unit,
    onMoreServer: (String, ProfileItem) -> Unit,
    onRemoveServer: (String, String) -> Unit
) {
    val scope = rememberCoroutineScope()

    Scaffold(
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            IosMainTopBar(
                isLoading = isLoading,
                showSearch = showSearch,
                searchQuery = searchQuery,
                onSearchQueryChange = onSearchQueryChange,
                onSearchClose = onSearchClose,
                onSearchToggle = onSearchToggle,
                onMenuClick = onMenuClick,
                onDonateClick = onDonateClick,
                isFavoritesActive = isFavoritesActive,
                favoriteCount = favoriteCount,
                onFavoritesClick = onFavoritesClick,
                onAction = onAction,
                onMoreMenuAction = onMoreMenuAction
            )
        },
        floatingActionButton = {},
    ) { innerPadding ->
        val layoutDirection = LocalLayoutDirection.current

        // SaeidNG: the Scaffold's content insets do not include the navigation bar,
        // so the pager would run under it and its last row would be cut; pad the
        // content above the navigation bar, the way the SaeidNG theme's floating
        // bottom bar pads itself.
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = innerPadding.calculateStartPadding(layoutDirection),
                    top = innerPadding.calculateTopPadding(),
                    end = innerPadding.calculateEndPadding(layoutDirection),
                    bottom = innerPadding.calculateBottomPadding()
                )
                .navigationBarsPadding()
        ) {
            IosConnectBar(
                displayText = displayText,
                isRunning = isRunning,
                selectedServerDelayMillis = selectedServerDelayMillis,
                onToggle = { onAction(MainAction.ToggleService) },
                onTestCurrent = { onAction(MainAction.TestCurrentServer) }
            )

            if (groups.size > 1) {
                IosSegmentedControl(
                    groups = groups,
                    selectedIndex = pagerState.currentPage.coerceIn(0, groups.lastIndex),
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

            if (groups.isNotEmpty()) {
                // SaeidNG: always-visible active-config bar under the segmented
                // control; tapping it jumps to the selected config's group and
                // row, see ActiveConfigBar.
                ActiveConfigBar(
                    selectedServerRemarks = selectedServerRemarks,
                    selectedSubscriptionRemarks = selectedSubscriptionRemarks,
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
                        locateTarget = locateTarget,
                        doubleColumnDisplay = doubleColumnDisplay,
                        searchQuery = searchQuery,
                        onSelectServer = onSelectServer,
                        onEditServer = onEditServer,
                        onShareServer = onShareServer,
                        onMoreServer = onMoreServer,
                        onRemoveServer = onRemoveServer,
                        favoriteCount = favoriteCount,
                        isIos = true,
                        contentPadding = PaddingValues(
                            start = 0.dp,
                            top = 4.dp,
                            end = 0.dp,
                            bottom = 16.dp
                        )
                    )
                }
            }
        }
    }
}

/**
 * SaeidNG: the iOS navigation bar — a plain toolbar row and a large bold title, with an iOS
 * search field in place of the title while searching. The buttons are the same ones the
 * SaeidNG theme's top bar shows: the drawer, donate, search, import, and the overflow menu.
 */
@Composable
private fun IosMainTopBar(
    isLoading: Boolean,
    showSearch: Boolean,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onSearchClose: () -> Unit,
    onSearchToggle: (Boolean) -> Unit,
    onMenuClick: () -> Unit,
    onDonateClick: () -> Unit,
    isFavoritesActive: Boolean,
    favoriteCount: Int,
    onFavoritesClick: () -> Unit,
    onAction: (MainAction) -> Unit,
    onMoreMenuAction: (MainMoreMenuAction) -> Unit
) {
    var showImportMenu by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    val importMenuScrollState = rememberScrollState()
    val moreMenuScrollState = rememberScrollState()
    val statusBarHeight = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBarHeight = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val maxMenuHeight = LocalConfiguration.current.screenHeightDp.dp - statusBarHeight - navBarHeight - 20.dp

    // SaeidNG: the top bar sits below the system status bar — Material3's TopAppBar
    // pads itself that way, and this hand-rolled bar must do the same, or its icons
    // draw under the status bar (the app draws edge to edge).
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .background(MaterialTheme.colorScheme.background)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onMenuClick) {
                Icon(
                    painterResource(R.drawable.ic_menu_24dp),
                    contentDescription = stringResource(R.string.acc_open_menu)
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            if (!showSearch) {
                IconButton(onClick = onDonateClick) {
                    Icon(
                        painterResource(R.drawable.ic_donate_24dp),
                        contentDescription = stringResource(R.string.title_donate)
                    )
                }
                IconButton(onClick = { onSearchToggle(true) }) {
                    Icon(
                        painterResource(R.drawable.ic_search_24dp),
                        contentDescription = stringResource(R.string.acc_search)
                    )
                }
            }
            // SaeidNG: the star stands beside search (and stays while the
            // search field is open below, so Favorites is one tap away).
            FavoritesViewButton(
                isActive = isFavoritesActive,
                favoriteCount = favoriteCount,
                onClick = onFavoritesClick
            )
            Box(modifier = Modifier.wrapContentSize(Alignment.TopEnd)) {
                IconButton(onClick = { showImportMenu = true }) {
                    Icon(
                        painterResource(R.drawable.ic_add_24dp),
                        contentDescription = stringResource(R.string.acc_add)
                    )
                }
                DropdownMenu(
                    expanded = showImportMenu,
                    onDismissRequest = { showImportMenu = false },
                    scrollState = importMenuScrollState,
                    containerColor = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .heightIn(max = maxMenuHeight)
                        .verticalScrollbar(importMenuScrollState)
                ) {
                    ImportMenuContent(
                        onAction = { action ->
                            showImportMenu = false
                            onAction(action)
                        }
                    )
                }
            }
            Box(modifier = Modifier.wrapContentSize(Alignment.TopEnd)) {
                IconButton(onClick = { showMenu = true }) {
                    Icon(
                        painterResource(R.drawable.ic_more_vert_24dp),
                        contentDescription = stringResource(R.string.acc_more)
                    )
                }
                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false },
                    scrollState = moreMenuScrollState,
                    containerColor = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .heightIn(max = maxMenuHeight)
                        .verticalScrollbar(moreMenuScrollState)
                ) {
                    MoreMenuContent { action ->
                        showMenu = false
                        onMoreMenuAction(action)
                    }
                }
            }
        }
        if (showSearch) {
            IosSearchField(
                query = searchQuery,
                onQueryChange = onSearchQueryChange,
                placeholder = stringResource(R.string.menu_item_search),
                onCancel = onSearchClose,
                modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 8.dp)
            )
        } else {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp)
            )
        }
        AnimatedVisibility(
            visible = isLoading,
            enter = expandVertically(),
            exit = shrinkVertically()
        ) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.secondary
            )
        }
    }
}

/** SaeidNG: the iOS search field — a rounded grey field with a magnifier, and a Cancel button. */
@Composable
private fun IosSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String?,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_search_24dp),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = TextStyle(
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 16.sp
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focusRequester),
                decorationBox = { innerTextField ->
                    Box {
                        if (query.isEmpty() && placeholder != null) {
                            Text(
                                text = placeholder,
                                style = TextStyle(
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 16.sp
                                )
                            )
                        }
                        innerTextField()
                    }
                }
            )
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }, modifier = Modifier.size(24.dp)) {
                    Icon(
                        painter = painterResource(android.R.drawable.ic_menu_close_clear_cancel),
                        contentDescription = stringResource(R.string.acc_search),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
        TextButton(onClick = onCancel) {
            Text(text = stringResource(R.string.action_cancel))
        }
    }
}
