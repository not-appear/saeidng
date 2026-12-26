package com.v2ray.ang.ui.mobile

import android.content.Intent
import android.os.Bundle
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.extension.toTrafficString
import com.v2ray.ang.extension.toastError
import com.v2ray.ang.handler.SubscriptionCategories
import com.v2ray.ang.ui.mobile.base.BaseComponentActivity
import com.v2ray.ang.ui.mobile.compose.AppTopBar
import com.v2ray.ang.ui.mobile.compose.ConfirmDialog
import com.v2ray.ang.ui.mobile.compose.DeleteConfirmDialog
import com.v2ray.ang.ui.mobile.compose.InputDialog
import com.v2ray.ang.ui.mobile.compose.InputField
import com.v2ray.ang.ui.mobile.compose.ItemDivider
import com.v2ray.ang.ui.mobile.compose.NavigationBarsBottomPadding
import com.v2ray.ang.ui.mobile.compose.QRCodeDialog
import com.v2ray.ang.ui.mobile.compose.ReorderableListItem
import com.v2ray.ang.ui.mobile.compose.SelectListDialog
import com.v2ray.ang.ui.mobile.compose.SubscriptionUpdateDialog
import com.v2ray.ang.ui.mobile.compose.verticalScrollbar
import com.v2ray.ang.util.Utils
import com.v2ray.ang.vm.SubscriptionsViewModel
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import com.v2ray.ang.vm.SubEditRepository

private enum class SubscriptionShareAction(@StringRes val labelRes: Int) {
    QRCode(R.string.share_subscription_qrcode),
    Clipboard(R.string.share_subscription_clipboard)
}

private data class SubscriptionDeleteTarget(val guid: String, val name: String)

class SubSettingActivity : BaseComponentActivity() {
    /** PattNG: the list, read and changed off the main thread, see [SubscriptionsViewModel]. */
    private val viewModel: SubscriptionsViewModel by viewModels {
        viewModelFactory {
            initializer { SubscriptionsViewModel(application, SubEditRepository()) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    @Composable
    override fun ScreenContent() {
        val isLoading by viewModel.isLoading.collectAsStateWithLifecycle()
        // PattNG: a change the storage refused is told once, each refusal by its number, so that one set again right
        // after the last was told is told too; the list shows the subscriptions as stored.
        val refusal = viewModel.refused.collectAsStateWithLifecycle().value
        val failureText = stringResource(R.string.toast_failure)
        LaunchedEffect(refusal) {
            if (refusal != null) {
                toastError(failureText)
                viewModel.onRefusalShown(refusal)
            }
        }
        SubSettingScreen(
            viewModel = viewModel,
            isLoading = isLoading,
            onBackClick = { finish() },
            onAddClick = { startActivity(Intent(this, SubEditActivity::class.java)) },
            onSubUpdate = { subId -> viewModel.updateSubscriptionsOnly(subId) },
            onEditSub = { subId ->
                startActivity(Intent(this, SubEditActivity::class.java).putExtra("subId", subId))
            },
            onRemoveSub = { subId -> removeSub(subId) },
            onShareQRCode = viewModel::shareQRCode,
            onShareClipboard = { url -> viewModel.shareClipboard(url) }
        )
    }

    override fun onResume() {
        super.onResume()
        viewModel.reload()
    }

    private fun removeSub(subId: String) {
        viewModel.remove(subId)
    }
}

@Composable
fun SubSettingScreen(
    viewModel: SubscriptionsViewModel,
    isLoading: Boolean,
    onBackClick: () -> Unit,
    onAddClick: () -> Unit,
    onSubUpdate: (String?) -> Unit,
    onEditSub: (String) -> Unit,
    onRemoveSub: (String) -> Unit,
    onShareQRCode: (String) -> Unit,
    onShareClipboard: (String) -> Unit
) {
    val subscriptions by viewModel.subsFlow.collectAsStateWithLifecycle()
    // SaeidNG: the categories the user created; the list is grouped under them, see SubscriptionCategories.
    val categories by viewModel.categoriesFlow.collectAsStateWithLifecycle()
    // SaeidNG: categories hidden from the main screen's top tabs (switch on each header).
    val hiddenCategories by viewModel.hiddenCategoriesFlow.collectAsStateWithLifecycle()
    // SaeidNG: collapsed sections, persisted across visits and restarts.
    val collapsedCategories by viewModel.collapsedCategoriesFlow.collectAsStateWithLifecycle()
    var showMenu by remember { mutableStateOf(false) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var showUpdateAllConfirm by remember { mutableStateOf(false) }
    var removeTarget by remember { mutableStateOf<SubscriptionDeleteTarget?>(null) }
    // PattNG: read off the main thread with the subscriptions, see SubscriptionsViewModel.reload.
    val confirmRemove by viewModel.confirmRemove.collectAsStateWithLifecycle()

    var shareTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    val qrCodeBitmap by viewModel.qrCode.collectAsStateWithLifecycle()

    // SaeidNG: search across all categories (searching shows every section expanded).
    var query by remember { mutableStateOf("") }
    // SaeidNG: the subscription whose category is being chosen; the new-category dialog, with the subscription
    // to put into it once created (null = just create); the category being renamed or deleted.
    var categoryTarget by remember { mutableStateOf<SubscriptionCache?>(null) }
    var newCategoryFor by remember { mutableStateOf<String?>(null) }
    var showNewCategory by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<String?>(null) }
    var deleteCategoryTarget by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current

    val searching = query.isNotBlank()
    val sections = remember(subscriptions, categories, query) {
        val shown = if (searching) subscriptions.filter { SubscriptionCategories.matches(it, query) } else subscriptions
        SubscriptionCategories.group(categories, shown)
            .filter { !searching || it.subscriptions.isNotEmpty() }
    }
    // SaeidNG: the count each header shows is the category's whole count, also while searching.
    // SaeidNG: named categories in shown order, for the headers' Move up/down at the ends;
    // the uncategorized section is not in it and always stays last.
    val namedCategories = remember(subscriptions, categories) {
        SubscriptionCategories.orderedNames(categories, subscriptions)
    }
    val totals = remember(subscriptions, categories) {
        SubscriptionCategories.group(categories, subscriptions)
            .associate { it.category to it.subscriptions.size }
    }
    // SaeidNG: the first and last subscription of each category in the whole list (not
    // only the ones a search shows), for the row menu's Move to top/bottom at the ends.
    val categoryEdges = remember(subscriptions) {
        subscriptions.groupBy { SubscriptionCategories.key(it.subscription.category) }
            .mapValues { (_, peers) -> peers.first().guid to peers.last().guid }
    }

    val lazyListState = rememberLazyListState()
    val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        // PattNG: by the keys of the subscriptions, which the rows are keyed by, not by their positions.
        // SaeidNG: section headers are not subscriptions; a drag onto one moves nothing.
        // Reordering stays inside one category, and not while searching, where neighbours
        // are hidden: the row menu's Move up/down covers that case.
        if (searching) return@rememberReorderableLazyListState
        val fromId = from.key as? String ?: return@rememberReorderableLazyListState
        val toId = to.key as? String ?: return@rememberReorderableLazyListState
        val fromSub = subscriptions.firstOrNull { it.guid == fromId } ?: return@rememberReorderableLazyListState
        val toSub = subscriptions.firstOrNull { it.guid == toId } ?: return@rememberReorderableLazyListState
        if (!SubscriptionCategories.same(fromSub.subscription.category, toSub.subscription.category)) {
            return@rememberReorderableLazyListState
        }
        viewModel.moveById(fromId, toId)
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar(
                title = stringResource(R.string.title_sub_setting),
                onBackClick = onBackClick,
                isLoading = isLoading,
                actions = {
                    IconButton(onClick = onAddClick) {
                        Icon(painterResource(R.drawable.ic_add_24dp), contentDescription = stringResource(R.string.acc_add_subscription))
                    }
                    Box {
                        IconButton(onClick = { showMenu = true }) {
                            Icon(
                                painterResource(R.drawable.ic_more_vert_24dp),
                                contentDescription = stringResource(R.string.acc_more)
                            )
                        }
                        DropdownMenu(
                            expanded = showMenu,
                            onDismissRequest = { showMenu = false },
                            containerColor = MaterialTheme.colorScheme.surface
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.title_sub_update)) },
                                onClick = {
                                    showMenu = false
                                    showUpdateAllConfirm = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.title_sub_update_more)) },
                                onClick = {
                                    showMenu = false
                                    showUpdateDialog = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_new_category)) },
                                onClick = {
                                    showMenu = false
                                    newCategoryFor = null
                                    showNewCategory = true
                                }
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(stringResource(R.string.hint_search_subscriptions)) },
                leadingIcon = {
                    Icon(
                        painterResource(R.drawable.ic_search_24dp),
                        contentDescription = stringResource(R.string.hint_search_subscriptions)
                    )
                },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            )
            LazyColumn(
                state = lazyListState,
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScrollbar(lazyListState),
                contentPadding = NavigationBarsBottomPadding()
            ) {
                sections.forEach { section ->
                    val sectionKey = section.category ?: ""
                    val isCollapsed = !searching &&
                        SubscriptionCategories.isCollapsed(collapsedCategories, section.category)
                    val categoryIndex = section.category?.let { namedCategories.indexOf(it) } ?: -1
                    item(key = "category:$sectionKey") {
                        CategoryHeader(
                            name = section.category ?: stringResource(R.string.category_uncategorized),
                            count = totals[section.category] ?: section.subscriptions.size,
                            collapsed = isCollapsed,
                            onToggle = { viewModel.setCategoryCollapsed(section.category, !isCollapsed) },
                            onMoveUp = section.category?.takeIf { categoryIndex > 0 }
                                ?.let { name -> { viewModel.moveCategory(name, -1) } },
                            onMoveDown = section.category?.takeIf { categoryIndex in 0 until namedCategories.lastIndex }
                                ?.let { name -> { viewModel.moveCategory(name, 1) } },
                            visibleInTopBar = !SubscriptionCategories.isHidden(hiddenCategories, section.category),
                            onVisibleChange = section.category?.let { name ->
                                { visible: Boolean -> viewModel.setCategoryHidden(name, !visible) }
                            },
                            onRename = section.category?.let { name -> { renameTarget = name } },
                            onDelete = section.category?.let { name -> { deleteCategoryTarget = name } }
                        )
                    }
                    if (!isCollapsed) {
                        itemsIndexed(
                            items = section.subscriptions,
                            key = { _, subCache -> subCache.guid }
                        ) { indexInSection, subCache ->
                            ReorderableItem(reorderableState, key = subCache.guid) { isDragging ->
                                ReorderableListItem(
                                    scope = this,
                                    isDragging = isDragging,
                                    dragEnabled = !searching
                                ) {
                                    SubscriptionRow(
                                        subCache = subCache,
                                        onSubUpdate = onSubUpdate,
                                        onEditSub = onEditSub,
                                        onShare = { shareTarget = Pair(subCache.guid, subCache.subscription.url) },
                                        onRemove = {
                                            if (confirmRemove) removeTarget = SubscriptionDeleteTarget(subCache.guid, subCache.subscription.remarks)
                                            else onRemoveSub(subCache.guid)
                                        },
                                        onEnabledChange = { checked -> viewModel.setEnabled(subCache.guid, checked) },
                                        onCategoryClick = { categoryTarget = subCache },
                                        // Move within the category, to the shown neighbour's place
                                        // (also while searching, where hidden ones are jumped over).
                                        onMoveUp = if (indexInSection > 0) {
                                            { viewModel.moveById(subCache.guid, section.subscriptions[indexInSection - 1].guid) }
                                        } else null,
                                        onMoveDown = if (indexInSection < section.subscriptions.lastIndex) {
                                            { viewModel.moveById(subCache.guid, section.subscriptions[indexInSection + 1].guid) }
                                        } else null,
                                        // Top/bottom of the whole category, even while searching.
                                        onMoveToTop = categoryEdges[SubscriptionCategories.key(section.category)]?.first
                                            ?.takeIf { it != subCache.guid }
                                            ?.let { { viewModel.moveWithinCategoryToEdge(subCache.guid, top = true) } },
                                        onMoveToBottom = categoryEdges[SubscriptionCategories.key(section.category)]?.second
                                            ?.takeIf { it != subCache.guid }
                                            ?.let { { viewModel.moveWithinCategoryToEdge(subCache.guid, top = false) } }
                                    )
                                }
                                ItemDivider()
                            }
                        }
                    }
                }
            }
        }
    }

    if (shareTarget != null) {
        val (_, url) = shareTarget!!
        SelectListDialog(
            options = SubscriptionShareAction.entries,
            optionText = { stringResource(it.labelRes) },
            onSelected = { action ->
                shareTarget = null
                when (action) {
                    SubscriptionShareAction.QRCode -> onShareQRCode(url)
                    SubscriptionShareAction.Clipboard -> onShareClipboard(url)
                }
            },
            onDismiss = { shareTarget = null }
        )
    }

    // SaeidNG: choose the subscription's category: none, a created one, or a new one named on the spot.
    categoryTarget?.let { target ->
        val options = listOf<String?>(null) + categories
        SelectListDialog(
            options = options + NEW_CATEGORY_OPTION,
            optionText = { option ->
                when (option) {
                    null -> stringResource(R.string.category_none)
                    NEW_CATEGORY_OPTION -> stringResource(R.string.action_new_category)
                    else -> option
                }
            },
            title = stringResource(R.string.title_subscription_category),
            selectedOption = categories.firstOrNull {
                SubscriptionCategories.same(it, target.subscription.category)
            },
            showRadio = true,
            onSelected = { option ->
                categoryTarget = null
                if (option == NEW_CATEGORY_OPTION) {
                    newCategoryFor = target.guid
                    showNewCategory = true
                } else {
                    viewModel.setCategory(target.guid, option)
                }
            },
            onDismiss = { categoryTarget = null }
        )
    }

    if (showNewCategory) {
        var name by remember { mutableStateOf("") }
        InputDialog(
            title = stringResource(R.string.action_new_category),
            fields = listOf(InputField(stringResource(R.string.hint_category_name), name)),
            onFieldChange = { _, value -> name = value },
            confirmText = stringResource(R.string.action_ok),
            dismissText = stringResource(R.string.action_cancel),
            onConfirm = {
                val normalized = SubscriptionCategories.normalize(name)
                showNewCategory = false
                if (normalized != null) {
                    val existing = categories.firstOrNull { it.equals(normalized, ignoreCase = true) }
                    when {
                        // Naming an existing category for a subscription just puts it there.
                        existing != null && newCategoryFor != null ->
                            viewModel.setCategory(newCategoryFor!!, existing)
                        existing != null -> context.toastError(R.string.toast_category_exists)
                        newCategoryFor != null -> viewModel.setCategory(newCategoryFor!!, normalized)
                        else -> viewModel.createCategory(normalized)
                    }
                }
                newCategoryFor = null
            },
            onDismiss = {
                showNewCategory = false
                newCategoryFor = null
            }
        )
    }

    renameTarget?.let { old ->
        var name by remember(old) { mutableStateOf(old) }
        InputDialog(
            title = stringResource(R.string.action_rename_category),
            fields = listOf(InputField(stringResource(R.string.hint_category_name), name)),
            onFieldChange = { _, value -> name = value },
            confirmText = stringResource(R.string.action_ok),
            dismissText = stringResource(R.string.action_cancel),
            onConfirm = {
                val normalized = SubscriptionCategories.normalize(name)
                renameTarget = null
                if (normalized != null && normalized != old) {
                    if (categories.any { it != old && it.equals(normalized, ignoreCase = true) }) {
                        context.toastError(R.string.toast_category_exists)
                    } else {
                        viewModel.renameCategory(old, normalized)
                    }
                }
            },
            onDismiss = { renameTarget = null }
        )
    }

    deleteCategoryTarget?.let { name ->
        DeleteConfirmDialog(
            message = stringResource(R.string.message_delete_category),
            itemName = name,
            onConfirm = {
                deleteCategoryTarget = null
                viewModel.deleteCategory(name)
            },
            onDismiss = { deleteCategoryTarget = null }
        )
    }

    // QR Code Dialog
    if (qrCodeBitmap != null) {
        QRCodeDialog(
            bitmap = qrCodeBitmap,
            onDismiss = viewModel::dismissQRCode
        )
    }

    removeTarget?.let { target ->
        DeleteConfirmDialog(
            message = stringResource(R.string.confirm_delete_subscription_group),
            itemName = target.name,
            onConfirm = {
                removeTarget = null
                onRemoveSub(target.guid)
            },
            onDismiss = { removeTarget = null }
        )
    }

    if (showUpdateAllConfirm) {
        // SaeidNG: updating every subscription replaces configs wholesale; warn before it starts.
        ConfirmDialog(
            title = stringResource(R.string.title_sub_update),
            message = stringResource(R.string.confirm_update_all_subscriptions),
            confirmText = stringResource(R.string.title_sub_update),
            onConfirm = { showUpdateAllConfirm = false; onSubUpdate(null) },
            onDismiss = { showUpdateAllConfirm = false }
        )
    }

    if (showUpdateDialog) {
        SubscriptionUpdateDialog(
            onLoadingStateChanged = { loading -> viewModel.setLoading(loading) },
            onUpdated = { viewModel.reload() },
            storedSubscriptions = viewModel::storedSubscriptions,
            onDismiss = { showUpdateDialog = false }
        )
    }
}

/** SaeidNG: the "New category" row of the category chooser; a control character no typed name keeps (names are trimmed). */
private const val NEW_CATEGORY_OPTION = "\u0000new-category"

/** SaeidNG: a category header: name and count, tap to collapse/expand, switch to show/hide it in the top tabs, menu to move/rename/delete. */
@Composable
private fun CategoryHeader(
    name: String,
    count: Int,
    collapsed: Boolean,
    onToggle: () -> Unit,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    visibleInTopBar: Boolean,
    onVisibleChange: ((Boolean) -> Unit)?,
    onRename: (() -> Unit)?,
    onDelete: (() -> Unit)?
) {
    var showMenu by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onToggle() }
            .padding(start = 14.dp, end = 4.dp, top = 14.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_expand_more_24dp),
            contentDescription = null,
            modifier = Modifier.rotate(if (collapsed) -90f else 0f),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = name,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            // SaeidNG: a hidden category's header is dimmed; its subscriptions stay listed here.
            color = if (visibleInTopBar) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.weight(1f))
        if (onVisibleChange != null) {
            // SaeidNG: show/hide this category's subscriptions in the main screen's top tabs.
            val showLabel = stringResource(R.string.acc_show_category_in_top_bar)
            Switch(
                checked = visibleInTopBar,
                onCheckedChange = onVisibleChange,
                modifier = Modifier
                    .scale(0.75f)
                    .semantics { contentDescription = showLabel },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = MaterialTheme.colorScheme.onSecondary,
                    checkedTrackColor = MaterialTheme.colorScheme.secondary
                )
            )
        }
        if (onRename != null && onDelete != null) {
            Box {
                IconButton(onClick = { showMenu = true }) {
                    Icon(
                        painterResource(R.drawable.ic_more_vert_24dp),
                        contentDescription = stringResource(R.string.acc_more)
                    )
                }
                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false },
                    containerColor = MaterialTheme.colorScheme.surface
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.action_move_up)) },
                        enabled = onMoveUp != null,
                        onClick = {
                            showMenu = false
                            onMoveUp?.invoke()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.action_move_down)) },
                        enabled = onMoveDown != null,
                        onClick = {
                            showMenu = false
                            onMoveDown?.invoke()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.action_rename_category)) },
                        onClick = {
                            showMenu = false
                            onRename()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.action_delete_category)) },
                        onClick = {
                            showMenu = false
                            onDelete()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun SubscriptionRow(
    subCache: SubscriptionCache,
    onSubUpdate: (String?) -> Unit,
    onEditSub: (String) -> Unit,
    onShare: () -> Unit,
    onRemove: () -> Unit,
    onEnabledChange: (Boolean) -> Unit,
    onCategoryClick: () -> Unit,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    onMoveToTop: (() -> Unit)?,
    onMoveToBottom: (() -> Unit)?
) {
    var showMenu by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = subCache.subscription.remarks,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (subCache.subscription.url.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subCache.subscription.url,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                // SaeidNG: the subscription's category, tap to change it. The chip says so
                // ("Category: X" / "Set category", with a dropdown mark), and the row's
                // overflow menu beside it repeats Set category with the Move actions, so neither
                // depends on guessing that the chip (or a long-press drag) does it.
                Spacer(modifier = Modifier.height(6.dp))
                val category = subCache.subscription.category
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (category != null) {
                            stringResource(R.string.category_chip, category)
                        } else {
                            stringResource(R.string.action_set_category) + " \u25BE"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (category != null) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .border(
                                width = 1.dp,
                                color = MaterialTheme.colorScheme.outlineVariant,
                                shape = RoundedCornerShape(50)
                            )
                            .clickable { onCategoryClick() }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                    Box {
                        IconButton(onClick = { showMenu = true }, modifier = Modifier.width(40.dp)) {
                            Icon(
                                painterResource(R.drawable.ic_more_vert_24dp),
                                contentDescription = stringResource(R.string.acc_more)
                            )
                        }
                        DropdownMenu(
                            expanded = showMenu,
                            onDismissRequest = { showMenu = false },
                            containerColor = MaterialTheme.colorScheme.surface
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_set_category)) },
                                onClick = {
                                    showMenu = false
                                    onCategoryClick()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_move_to_top)) },
                                enabled = onMoveToTop != null,
                                onClick = {
                                    showMenu = false
                                    onMoveToTop?.invoke()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_move_up)) },
                                enabled = onMoveUp != null,
                                onClick = {
                                    showMenu = false
                                    onMoveUp?.invoke()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_move_down)) },
                                enabled = onMoveDown != null,
                                onClick = {
                                    showMenu = false
                                    onMoveDown?.invoke()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_move_to_bottom)) },
                                enabled = onMoveToBottom != null,
                                onClick = {
                                    showMenu = false
                                    onMoveToBottom?.invoke()
                                }
                            )
                        }
                    }
                }
            }

            Column(
                horizontalAlignment = Alignment.End,
                modifier = Modifier.padding(start = 8.dp)
            ) {
                Row {
                    if (subCache.subscription.url.isNotEmpty()) {
                        IconButton(onClick = { onSubUpdate(subCache.guid) }) {
                            Icon(
                                painter = painterResource(R.drawable.ic_refresh_24dp),
                                contentDescription = stringResource(R.string.title_sub_update)
                            )
                        }
                        IconButton(onClick = onShare) {
                            Icon(
                                painter = painterResource(R.drawable.ic_share_24dp),
                                contentDescription = stringResource(R.string.acc_share_subscription)
                            )
                        }
                    }
                    IconButton(onClick = { onEditSub(subCache.guid) }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_edit_24dp),
                            contentDescription = stringResource(R.string.acc_edit)
                        )
                    }
                    IconButton(onClick = onRemove) {
                        Icon(
                            painter = painterResource(R.drawable.ic_delete_24dp),
                            contentDescription = stringResource(R.string.acc_delete)
                        )
                    }
                }
                if (subCache.subscription.url.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Switch(
                        checked = subCache.subscription.enabled,
                        onCheckedChange = onEnabledChange,
                        modifier = Modifier.scale(0.7f),
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = MaterialTheme.colorScheme.onSecondary,
                            checkedTrackColor = MaterialTheme.colorScheme.secondary
                        )
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val usageInfo = subCache.subscription.usageInfo
            if (usageInfo != null) {
                val totalText = if (usageInfo.total > 0L) {
                    usageInfo.total.toTrafficString()
                } else {
                    stringResource(R.string.sub_info_unlimited)
                }
                Text(
                    text = stringResource(R.string.sub_info_traffic, usageInfo.used.toTrafficString(), totalText),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(modifier = Modifier.width(8.dp))
            } else {
                Spacer(modifier = Modifier.weight(1f))
            }
            Text(
                text = Utils.formatTimestamp(subCache.subscription.lastUpdated),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}
