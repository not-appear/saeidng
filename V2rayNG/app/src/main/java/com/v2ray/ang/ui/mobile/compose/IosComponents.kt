package com.v2ray.ang.ui.mobile.compose

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.ui.mobile.ActiveBadge
import com.v2ray.ang.ui.mobile.SpeedHistoryBadge
import com.v2ray.ang.R
import com.v2ray.ang.dto.GroupMapItem
import com.v2ray.ang.vm.MainViewModel
import kotlinx.coroutines.flow.first
import sh.calvin.reorderable.ReorderableCollectionItemScope

// SaeidNG: the iOS theme style's building blocks (ZedSecure-style). These are only used when
// ThemeStyle is iOS, see ThemeManager; the SaeidNG theme never touches them, so its screens stay
// exactly as they are. The look is iOS's inset-grouped design: the screen background is the
// grouped grey, content sits in rounded white cards, rows are separated by inset hairlines, and
// the connection control is a thin bar with a power mark on one side and the selected server's
// measured ping on the other.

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
 * SaeidNG: the iOS connection bar — a thin horizontal bar at the top of the home screen,
 * slightly wider than the subscription-group bar below it (it is inset 12 dp where the
 * group bar is inset 16 dp). The connect control sits on one side and the selected
 * server's measured ping on the other, with the connection status between them. Tapping
 * the connect control toggles the service; tapping the ping tests the current server,
 * the same two actions the old circular hero offered. The bar is thin so the server
 * list gets more room. The connect control is a modern power mark (drawn, not a play
 * triangle): iOS green when connected, grey when not. There is no breathing halo — the
 * thin bar has no room for one, and the green button shows the connected state.
 */
@Composable
fun IosConnectBar(
    displayText: String,
    isRunning: Boolean,
    selectedServerDelayMillis: Long,
    onToggle: () -> Unit,
    onTestCurrent: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    // SaeidNG: the pill shows just the number, no "ms" (Saeid's choice). A dash
    // means the selected server has no measured delay yet; a cross in red means
    // the test failed (a negative delay has no number to show).
    val pingText = when {
        selectedServerDelayMillis == 0L -> "—"
        selectedServerDelayMillis < 0L -> "✕"
        else -> selectedServerDelayMillis.toString()
    }
    val toggleDescription = stringResource(
        if (isRunning) R.string.acc_stop else R.string.acc_start
    )
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 4.dp),
        shape = RoundedCornerShape(16.dp),
        color = colors.surface,
        shadowElevation = 2.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // SaeidNG: the connect control — a power mark in a circle, green when the
            // service runs, grey when it does not. Tapping it toggles the service.
            Surface(
                onClick = onToggle,
                modifier = Modifier
                    .size(44.dp)
                    .semantics { contentDescription = toggleDescription },
                shape = CircleShape,
                color = if (isRunning) colors.tertiary else colors.surfaceContainerHigh,
                shadowElevation = 2.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    PowerMark(
                        color = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            // SaeidNG: the connection status, one size smaller than the old title size so
            // the long "Connection succeeded in ..." text fits the thin bar without
            // truncating to a stub. It invites a tap to check the connection ("Tap to
            // check connection..."), so it is tappable like the ping pill and calls the
            // same onTestCurrent handler.
            Text(
                text = displayText,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).clickable { onTestCurrent() }
            )
            Spacer(modifier = Modifier.width(12.dp))
            // SaeidNG: the selected server's measured ping, tappable to test the current
            // server; green when measured, red when the test failed, grey when untested.
            Surface(
                onClick = onTestCurrent,
                shape = RoundedCornerShape(12.dp),
                color = colors.surfaceContainerHigh
            ) {
                Text(
                    text = pingText,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (selectedServerDelayMillis < 0L) colorPingRed
                    else if (selectedServerDelayMillis == 0L) colors.onSurfaceVariant
                    else colorPing,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }
    }
}

/**
 * SaeidNG: a modern power mark, drawn with Canvas so no asset is needed — an arc with a
 * gap at the top and a vertical line through the gap. Used by the iOS connection bar's
 * connect control; the button's colour, not the mark, shows the connected state.
 */
@Composable
private fun PowerMark(
    color: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val stroke = size.minDimension * 0.10f
        // SaeidNG: the arc is centred slightly below the canvas centre so the line that
        // rises through the gap has room above it.
        val radius = size.minDimension * 0.32f
        val center = Offset(size.width / 2f, size.height * 0.56f)
        // SaeidNG: a 300-degree arc with its 60-degree gap centred at 12 o'clock
        // (270 degrees, where 0 degrees is 3 o'clock and angles run clockwise).
        drawArc(
            color = color,
            startAngle = 300f,
            sweepAngle = 300f,
            useCenter = false,
            topLeft = Offset(center.x - radius, center.y - radius),
            size = Size(radius * 2f, radius * 2f),
            style = Stroke(width = stroke, cap = StrokeCap.Round)
        )
        drawLine(
            color = color,
            start = Offset(center.x, center.y - radius * 0.25f),
            end = Offset(center.x, center.y - radius * 1.30f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

/**
 * SaeidNG: the subscription-group picker as an iOS segmented control — a grey rounded
 * track whose selected segment is a raised card. The segments share the track's width
 * fairly (equal shares when they all fit, like iOS's segmented control); when they
 * genuinely cannot fit, they keep their natural width and the track scrolls
 * horizontally, with the selected segment scrolled into view.
 *
 * The layout is measured, not weighted: the previous weighted Row made the segments
 * invisible on Saeid's device — the track rendered as a bare grey bar, no names and no
 * selected card — so the segments are now measured with fixed widths, the way
 * upstream's own tab bar lays its group tabs out (see EqualOrNaturalTabsLayout). A long
 * group name ellipsizes inside its segment.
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
    // SaeidNG: the track is a plain clipped container; the scroll lives inside it so the
    // segments can never bleed past the rounded frame.
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(colors.surfaceContainerHigh)
            .padding(2.dp)
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val availablePx = constraints.maxWidth
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState())
            ) {
                IosSegmentsLayout(availablePx = availablePx) {
                    groups.forEachIndexed { index, group ->
                        key(group.id) {
                            IosSegment(
                                group = group,
                                selected = index == selectedIndex,
                                mainViewModel = mainViewModel,
                                onTabClick = { onTabClick(index) }
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * SaeidNG: lays the segments out in a row. If every segment fits in an equal share of
 * [availablePx] they all get that share; otherwise, if they still fit together, the
 * spare space is spread evenly; otherwise they keep their natural width (the parent
 * scrolls). Modelled on upstream's EqualOrNaturalTabsLayout, which lays the SaeidNG
 * theme's group tabs out the same way. Every segment is measured with a fixed width,
 * never a weight, and never narrower than 48 dp, so a segment cannot collapse to zero
 * and its name cannot vanish; a single very long name is capped at half the track and
 * ellipsizes inside its segment.
 */
@Composable
private fun IosSegmentsLayout(
    availablePx: Int,
    content: @Composable () -> Unit
) {
    Layout(content = content) { measurables, _ ->
        if (measurables.isEmpty()) return@Layout layout(0, 0) {}

        val spacingPx = 2.dp.roundToPx()
        val count = measurables.size
        val gapsPx = spacingPx * (count - 1)
        val minWidthPx = 48.dp.roundToPx()
        val maxWidthPx = (availablePx / 2).coerceAtLeast(minWidthPx)
        // SaeidNG: the segment height is the tallest segment's intrinsic height, so a
        // larger font still fits; the width is then measured at that height.
        val height = measurables.maxOf {
            it.maxIntrinsicHeight(availablePx.coerceAtLeast(1))
        }.coerceAtLeast(1)
        val natural = measurables.map {
            it.maxIntrinsicWidth(height).coerceIn(minWidthPx, maxWidthPx)
        }
        val equalShare = (availablePx - gapsPx) / count
        val widths = when {
            availablePx <= 0 -> natural
            natural.all { it <= equalShare } -> List(count) { equalShare }
            natural.sum() + gapsPx <= availablePx -> {
                val extra = (availablePx - gapsPx - natural.sum()) / count
                natural.map { it + extra }
            }
            else -> natural
        }

        val placeables = measurables.mapIndexed { i, measurable ->
            measurable.measure(Constraints.fixed(widths[i], height))
        }
        layout(widths.sum() + gapsPx, height) {
            var x = 0
            placeables.forEach { placeable ->
                placeable.placeRelative(x, 0)
                x += placeable.width + spacingPx
            }
        }
    }
}

/**
 * SaeidNG: one segment of the iOS segmented control — a raised card when selected, a plain
 * tappable row otherwise. The selected segment scrolls itself into view, with a margin so
 * it never ends up flush against the track's rounded edge, the way upstream's tab bar
 * does. The segment is measured by IosSegmentsLayout with a fixed width, never a weight.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun IosSegment(
    group: GroupMapItem,
    selected: Boolean,
    mainViewModel: MainViewModel,
    onTabClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    // SaeidNG: stable count from setup, not the asynchronously preloaded page,
    // so segment widths never change under the user's finger.
    val count = group.serverCount
    val bringIntoView = remember { BringIntoViewRequester() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val marginPx = with(LocalDensity.current) { 12.dp.toPx() }
    // SaeidNG: bring the selected segment in with room around it, so its raised card
    // never ends up flush against the track's rounded edge.
    // Only when selection changes — reacting to every size change made the
    // bar fight itself horizontally while counts/pages loaded.
    LaunchedEffect(selected) {
        if (selected) {
            val laidOutSize = snapshotFlow { size }.first { it != IntSize.Zero }
            bringIntoView.bringIntoView(
                Rect(-marginPx, 0f, laidOutSize.width + marginPx, laidOutSize.height.toFloat())
            )
        }
    }
    if (selected) {
        Surface(
            modifier = Modifier
                .bringIntoViewRequester(bringIntoView)
                .onSizeChanged { size = it },
            onClick = onTabClick,
            shape = RoundedCornerShape(10.dp),
            color = colors.surface,
            shadowElevation = 2.dp
        ) {
            // SaeidNG: the inner Box fills the Surface so the name stays centred in the
            // segment's fixed width; fillMaxSize only delegates intrinsic measurement to
            // its child, so the layout's width measurement is unaffected.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                IosSegmentContent(
                    remarks = group.remarks,
                    count = count,
                    selected = true
                )
            }
        }
    } else {
        Box(
            modifier = Modifier
                .bringIntoViewRequester(bringIntoView)
                .onSizeChanged { size = it }
                .clip(RoundedCornerShape(10.dp))
                // SaeidNG: the alternating category shade — one category's
                // segments share it, the next category is a step darker;
                // Favorites/"All" and the first category sit on the track.
                // The selected segment's raised card needs no shade.
                .background(
                    if (group.categoryShade == 1) colors.onSurface.copy(alpha = 0.08f)
                    else Color.Transparent
                )
                .clickable { onTabClick() }
                .padding(horizontal = 10.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            IosSegmentContent(
                remarks = group.remarks,
                count = count,
                selected = false
            )
        }
    }
}

@Composable
private fun IosSegmentContent(remarks: String, count: Int, selected: Boolean) {
    val colors = MaterialTheme.colorScheme
    // SaeidNG: no fillMaxWidth here — the segment is measured at a fixed width by
    // IosSegmentsLayout, and the content is centred inside it by its parent Box, so a
    // fill would only distort the intrinsic width the layout measures from.
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Text(
            modifier = Modifier.weight(1f, fill = false),
            text = remarks,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
            ),
            color = if (selected) colors.onSurface else colors.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
        if (count > 0) {
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) colors.primary else colors.onSurfaceVariant,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

/**
 * SaeidNG: the favorite star on a server row, both themes: filled amber when
 * the config is starred, an outline when not. Tapping toggles it; the config
 * itself stays in its own group and also appears in Favorites.
 */
@Composable
fun FavoriteStarButton(
    isFavorite: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    IconButton(onClick = onToggle, modifier = modifier.size(36.dp)) {
        Icon(
            painter = painterResource(
                if (isFavorite) R.drawable.ic_star_24dp else R.drawable.ic_star_border_24dp
            ),
            contentDescription = stringResource(
                if (isFavorite) R.string.acc_remove_favorite else R.string.acc_add_favorite
            ),
            tint = if (isFavorite) {
                Color(0xFFF5A623)
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
            },
            modifier = Modifier.size(22.dp)
        )
    }
}

/**
 * SaeidNG: the star beside search in the main top bar, both themes. With
 * ~190 subscription tabs the Favorites tab is far from wherever the pager
 * stands, so this jumps straight to it; tapping again returns to the group
 * that was on screen before, see MainViewModel.toggleFavoritesView. While
 * Favorites is on screen the star is filled amber on a highlighted circle;
 * otherwise it is an amber outline, so it stays easy to spot in both themes.
 * The badge carries the resolved favorites count (capped at 99+), and is
 * absent while nothing is starred — the empty Favorites view is still one
 * tap away.
 */
@Composable
fun FavoritesViewButton(
    isActive: Boolean,
    favoriteCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier) {
        IconToggleButton(
            checked = isActive,
            onCheckedChange = { onClick() },
            modifier = Modifier
                .then(
                    if (isActive) {
                        Modifier
                            .clip(CircleShape)
                            .background(Color(0xFFF5A623).copy(alpha = 0.22f))
                    } else {
                        Modifier
                    }
                )
        ) {
            Icon(
                painter = painterResource(
                    if (isActive) R.drawable.ic_star_24dp else R.drawable.ic_star_border_24dp
                ),
                contentDescription = stringResource(R.string.favorites_group),
                tint = if (isActive) Color(0xFFF5A623) else Color(0xFFE69A00)
            )
        }
        if (favoriteCount > 0) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .clearAndSetSemantics {}
                    .padding(top = 2.dp, end = 2.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(MaterialTheme.colorScheme.primary)
                    .widthIn(min = 16.dp)
                    .height(16.dp)
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (favoriteCount > 99) "99+" else favoriteCount.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimary,
                    maxLines = 1,
                    softWrap = false
                )
            }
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
    modifier: Modifier = Modifier,
    isFavorite: Boolean = false,
    hasSpeedTestHistory: Boolean = false,
    speedTestScore: Int? = null,
    onToggleFavorite: () -> Unit = {}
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
            .then(
                // SaeidNG: the active config's whole row is filled and
                // outlined, not just checked — obvious in both themes.
                if (isSelected) {
                    Modifier
                        .background(colors.primaryContainer.copy(alpha = 0.65f))
                        .border(2.dp, colors.primary)
                } else Modifier
            )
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
                ActiveBadge()
                Spacer(modifier = Modifier.width(6.dp))
                Icon(
                    painter = painterResource(R.drawable.ic_fab_check),
                    contentDescription = stringResource(R.string.acc_selected_server),
                    tint = colors.primary,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
            if (hasSpeedTestHistory) {
                SpeedHistoryBadge(speedTestScore)
                Spacer(modifier = Modifier.width(4.dp))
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
            FavoriteStarButton(isFavorite = isFavorite, onToggle = onToggleFavorite)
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
 * SaeidNG: one server cell for the iOS two-column grid — a compact vertical card. The
 * title and the more button share the top row (with the blue checkmark when selected),
 * the statistics sit below them, and the protocol line and the measured delay share the
 * bottom row. The card's rounded shape comes from its wrapper (IosReorderableRow when
 * reordering, a plain Surface otherwise), so this is content only. Tapping the cell
 * selects the server; the ellipsis opens the same share/edit/delete menu.
 */
@Composable
fun IosServerGridCell(
    remarks: String,
    statistics: String,
    typeDescription: String,
    testDelayMillis: Long,
    subscriptionBadge: String,
    isSelected: Boolean,
    onSelect: () -> Unit,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
    isFavorite: Boolean = false,
    hasSpeedTestHistory: Boolean = false,
    speedTestScore: Int? = null,
    onToggleFavorite: () -> Unit = {}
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
            .then(
                if (isSelected) {
                    Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(colors.primaryContainer.copy(alpha = 0.65f))
                        .border(2.dp, colors.primary, RoundedCornerShape(16.dp))
                } else Modifier
            )
            .clickable { onSelect() }
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = remarks,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                ),
                color = if (isSelected) colors.primary else colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (isSelected) {
                ActiveBadge()
                Spacer(modifier = Modifier.width(4.dp))
            }
            FavoriteStarButton(
                isFavorite = isFavorite,
                onToggle = onToggleFavorite,
                modifier = Modifier.size(32.dp)
            )
            IconButton(onClick = onMore, modifier = Modifier.size(32.dp)) {
                Icon(
                    painter = painterResource(R.drawable.ic_more_vert_24dp),
                    contentDescription = stringResource(R.string.acc_more),
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = statistics,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (subscriptionBadge.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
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
            if (hasSpeedTestHistory) {
                Spacer(modifier = Modifier.width(6.dp))
                SpeedHistoryBadge(speedTestScore)
            }
            if (testResult.isNotEmpty()) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = testResult,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (testDelayMillis < 0L) colorPingRed else colorPing,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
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
