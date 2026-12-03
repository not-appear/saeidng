package com.v2ray.ang.ui.mobile.compose

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.R
import com.v2ray.ang.dto.GroupMapItem
import com.v2ray.ang.vm.MainViewModel
import sh.calvin.reorderable.ReorderableCollectionItemScope

// SaeidNG: the iOS theme style's building blocks (ZedSecure-style). These are only used when
// ThemeStyle is iOS, see ThemeManager; the SaeidNG theme never touches them, so its screens stay
// exactly as they are. The look is iOS's inset-grouped design: the screen background is the
// grouped grey, content sits in rounded white cards, rows are separated by inset hairlines, and
// the connection control is one large circular button with a soft halo when connected.

/** SaeidNG: the corner radius of an iOS grouped card. */
private val IOS_CARD_RADIUS = 16.dp

/**
 * SaeidNG: the shape of one row inside an iOS grouped card. Only the card's outer corners are
 * rounded: the first row rounds the top, the last row rounds the bottom, a lone row rounds all
 * four, and a middle row rounds none, so the rows read as one continuous card.
 */
fun iosListRowShape(isFirst: Boolean, isLast: Boolean): RoundedCornerShape =
    RoundedCornerShape(
        topStart = if (isFirst) IOS_CARD_RADIUS else 0.dp,
        topEnd = if (isFirst) IOS_CARD_RADIUS else 0.dp,
        bottomStart = if (isLast) IOS_CARD_RADIUS else 0.dp,
        bottomEnd = if (isLast) IOS_CARD_RADIUS else 0.dp
    )

/**
 * SaeidNG: the iOS connection hero — a circular button with the connection status under it.
 * Tapping the button toggles the service; tapping the status text tests the current server,
 * the same two actions the SaeidNG theme's bottom bar offers. The button is 110 dp — about
 * half the area of the original 164 dp hero — per Saeid's feedback that it took too much
 * space; the halo keeps its 20 dp margin around the button.
 */
@Composable
fun IosConnectHero(
    displayText: String,
    isRunning: Boolean,
    onToggle: () -> Unit,
    onTestCurrent: () -> Unit,
    modifier: Modifier = Modifier
) {
    // SaeidNG: the halo breathes while connected, so the connected state is visible at a glance.
    val pulse = rememberInfiniteTransition(label = "IosConnectHalo")
    val haloAlpha by pulse.animateFloat(
        initialValue = 0.10f,
        targetValue = 0.22f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400),
            repeatMode = RepeatMode.Reverse
        ),
        label = "IosConnectHaloAlpha"
    )

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (isRunning) {
                Box(
                    Modifier
                        .size(150.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.tertiary.copy(alpha = haloAlpha))
                )
            }
            Surface(
                onClick = onToggle,
                modifier = Modifier.size(110.dp),
                shape = CircleShape,
                color = if (isRunning) MaterialTheme.colorScheme.tertiary
                else MaterialTheme.colorScheme.surfaceContainerHigh,
                shadowElevation = 8.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painter = painterResource(
                            if (isRunning) R.drawable.ic_stop_24dp else R.drawable.ic_play_24dp
                        ),
                        contentDescription = stringResource(
                            if (isRunning) R.string.acc_stop else R.string.acc_start
                        ),
                        tint = Color.White,
                        modifier = Modifier.size(38.dp)
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = displayText,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 32.dp)
                .clickable(onClick = onTestCurrent)
        )
    }
}

/**
 * SaeidNG: the subscription-group picker as an iOS segmented control — a grey rounded track
 * whose selected segment is a raised white card. Three or fewer groups share the width; more
 * scroll horizontally, like the SaeidNG theme's tab bar.
 *
 * The track is a plain clipped container and the scroll lives on an inner list: putting
 * horizontalScroll on the same Row that carried the clip and the background let the
 * segments bleed past the rounded frame (the first item was cut off at the left edge).
 * The inner list's content padding keeps every segment inside the pill, and the list
 * scrolls the selected segment into view so its rounded background is never clipped.
 */
@Composable
fun IosSegmentedControl(
    groups: List<GroupMapItem>,
    selectedIndex: Int,
    mainViewModel: MainViewModel,
    onTabClick: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    // SaeidNG: three or fewer groups share the width, like iOS's segmented control; more keep
    // their natural width and the track scrolls. The scroll and the weights cannot be combined:
    // a scrolling list measures its children with infinite width, so weighted segments would not
    // share the track.
    val fillWidth = groups.size <= 3
    val safeSelected = selectedIndex.coerceIn(0, groups.lastIndex.coerceAtLeast(0))
    // SaeidNG: the list starts on the selected segment and follows it, so the selected
    // segment's rounded background is always fully inside the pill.
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = safeSelected)
    LaunchedEffect(safeSelected) {
        if (!fillWidth) listState.scrollToItem(safeSelected)
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(colors.surfaceContainerHigh)
            .padding(2.dp)
    ) {
        if (fillWidth) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                groups.forEachIndexed { index, group ->
                    key(group.id) {
                        IosSegment(
                            group = group,
                            selected = index == selectedIndex,
                            mainViewModel = mainViewModel,
                            onTabClick = { onTabClick(index) },
                            segmentModifier = Modifier.weight(1f),
                            fillWidth = true
                        )
                    }
                }
            }
        } else {
            LazyRow(
                state = listState,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                itemsIndexed(groups, key = { _, group -> group.id }) { index, group ->
                    IosSegment(
                        group = group,
                        selected = index == selectedIndex,
                        mainViewModel = mainViewModel,
                        onTabClick = { onTabClick(index) },
                        segmentModifier = Modifier,
                        fillWidth = false
                    )
                }
            }
        }
    }
}

/**
 * SaeidNG: one segment of the iOS segmented control — a raised card when selected, a plain
 * tappable row otherwise.
 */
@Composable
private fun IosSegment(
    group: GroupMapItem,
    selected: Boolean,
    mainViewModel: MainViewModel,
    onTabClick: () -> Unit,
    segmentModifier: Modifier,
    fillWidth: Boolean
) {
    val colors = MaterialTheme.colorScheme
    val serverFlow = remember(group.id, mainViewModel) {
        mainViewModel.serversForGroup(group.id)
    }
    val servers by serverFlow.collectAsStateWithLifecycle()
    // SaeidNG: the default group (empty id) never showed a count, as in GroupTabBar.
    val count = if (group.id.isEmpty()) 0 else servers.size
    if (selected) {
        Surface(
            modifier = segmentModifier,
            shape = RoundedCornerShape(10.dp),
            color = colors.surface,
            shadowElevation = 2.dp
        ) {
            IosSegmentContent(
                remarks = group.remarks,
                count = count,
                selected = true,
                fillWidth = fillWidth
            )
        }
    } else {
        Box(
            modifier = segmentModifier
                .clip(RoundedCornerShape(10.dp))
                .clickable { onTabClick() },
            contentAlignment = Alignment.Center
        ) {
            IosSegmentContent(
                remarks = group.remarks,
                count = count,
                selected = false,
                fillWidth = fillWidth
            )
        }
    }
}

@Composable
private fun IosSegmentContent(remarks: String, count: Int, selected: Boolean, fillWidth: Boolean) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = if (fillWidth) {
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)
        } else {
            Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Text(
            text = remarks,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
            ),
            color = if (selected) colors.onSurface else colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (count > 0) {
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) colors.primary else colors.onSurfaceVariant
            )
        }
    }
}

/**
 * SaeidNG: one server row inside the iOS grouped card. The title is the server name, the
 * subtitle its details, the protocol line sits below them, the measured delay is a coloured
 * pill on the right, and the selected server carries iOS's blue checkmark. Tapping the row
 * selects the server; the ellipsis opens the same share/edit/delete menu the SaeidNG theme's
 * row buttons offer.
 */
@Composable
fun IosServerRow(
    remarks: String,
    statistics: String,
    typeDescription: String,
    testDelayMillis: Long,
    subscriptionBadge: String,
    isSelected: Boolean,
    showDivider: Boolean,
    onSelect: () -> Unit,
    onMore: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val testResult = if (testDelayMillis == 0L) {
        ""
    } else {
        stringResource(R.string.server_test_delay_value, testDelayMillis)
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clickable { onSelect() }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = remarks,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                    ),
                    color = if (isSelected) colors.primary else colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = statistics,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (isSelected) {
                Icon(
                    painter = painterResource(R.drawable.ic_fab_check),
                    contentDescription = stringResource(R.string.acc_selected_server),
                    tint = colors.primary,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
            if (testResult.isNotEmpty()) {
                Text(
                    text = testResult,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (testDelayMillis < 0L) colorPingRed else colorPing,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            IconButton(onClick = onMore, modifier = Modifier.size(36.dp)) {
                Icon(
                    painter = painterResource(R.drawable.ic_more_vert_24dp),
                    contentDescription = stringResource(R.string.acc_more),
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (subscriptionBadge.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(colors.primary.copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = subscriptionBadge.uppercase(),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = colors.primary
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
            }
            Text(
                text = typeDescription,
                style = MaterialTheme.typography.bodySmall,
                color = colorConfigType,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
        }
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(start = 16.dp),
                thickness = 1.dp,
                color = colors.outlineVariant
            )
        }
    }
}

/**
 * SaeidNG: one row of an iOS grouped list that can be dragged to reorder, mirroring
 * [ReorderableListItem] but with the card's rounded shape, so the drag surface never paints
 * square corners over the grouped background.
 */
@Composable
fun ReorderableCollectionItemScope.IosReorderableRow(
    isDragging: Boolean,
    shape: RoundedCornerShape,
    content: @Composable () -> Unit
) {
    val elevation by animateDpAsState(
        targetValue = if (isDragging) 4.dp else 0.dp,
        label = "IosReorderElevation"
    )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        shadowElevation = elevation,
        color = MaterialTheme.colorScheme.surface
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(reorderableDragHandle())
        ) {
            content()
        }
    }
}

/**
 * SaeidNG: a settings group as an iOS inset-grouped card — a rounded white card on the grouped
 * background. Outside the iOS theme it is a plain column, so the SaeidNG theme's settings are
 * byte-for-byte the same layout as before.
 */
@Composable
fun IosSettingsGroupCard(
    isIos: Boolean,
    content: @Composable ColumnScope.() -> Unit
) {
    if (isIos) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            shape = RoundedCornerShape(IOS_CARD_RADIUS),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(content = content)
        }
    } else {
        Column(content = content)
    }
}
