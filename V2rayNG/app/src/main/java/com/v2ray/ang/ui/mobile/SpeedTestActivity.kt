package com.v2ray.ang.ui.mobile

import android.os.Bundle
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.handler.ConfigSpeedTest
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SpeedTestRunner
import com.v2ray.ang.ui.mobile.base.BaseComponentActivity
import com.v2ray.ang.ui.mobile.compose.AppTopBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * SaeidNG: the speed-test screen, see [ConfigSpeedTest]. Three ways to pick
 * what to test — one config, every config of a subscription, or a
 * checkbox selection — always with the data/time estimate shown before
 * starting, sequential and stoppable, plus the saved history to compare.
 * The subscription and config on screen when the menu item was tapped
 * arrive as extras and are the starting selection.
 */
class SpeedTestActivity : BaseComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    @Composable
    override fun ScreenContent() {
        SpeedTestScreen(
            initialGroupId = intent.getStringExtra(EXTRA_GROUP_ID).orEmpty(),
            initialGuid = intent.getStringExtra(EXTRA_GUID),
            onBackClick = { finish() },
        )
    }

    companion object {
        const val EXTRA_GROUP_ID = "speed_test_group_id"
        const val EXTRA_GUID = "speed_test_guid"
    }
}

private enum class SpeedTestMode { SINGLE, SUBSCRIPTION, SELECTED, HISTORY }

private data class SourceOption(val id: String, val label: String, val count: Int)

private data class ConfigRow(
    val guid: String,
    val name: String,
    val detail: String,
)

/** Configs decoded for the picker list; a bigger subscription is searched within these. */
private const val MAX_LISTED_CONFIGS = 2_000

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeedTestScreen(initialGroupId: String, initialGuid: String?, onBackClick: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var mode by remember { mutableStateOf(SpeedTestMode.SINGLE) }
    var sources by remember { mutableStateOf<List<SourceOption>>(emptyList()) }
    var sourceId by remember { mutableStateOf(initialGroupId) }
    var guids by remember { mutableStateOf<List<String>>(emptyList()) }
    var rows by remember { mutableStateOf<List<ConfigRow>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var search by remember { mutableStateOf("") }
    var singleGuid by remember { mutableStateOf(initialGuid) }
    var selectedGuids by remember { mutableStateOf<Set<String>>(emptySet()) }

    var running by remember { mutableStateOf(false) }
    var runner by remember { mutableStateOf<SpeedTestRunner?>(null) }
    var runJob by remember { mutableStateOf<Job?>(null) }
    var progressLine by remember { mutableStateOf<String?>(null) }
    var runResults by remember { mutableStateOf<List<ConfigSpeedTest.Entry>>(emptyList()) }
    var statusLine by remember { mutableStateOf<String?>(null) }
    // SaeidNG: live gauge state — phase, current rate and ping of the
    // config under test, and the last finished entry for the cards.
    var livePhase by remember { mutableStateOf<ConfigSpeedTest.Phase?>(null) }
    var liveMbps by remember { mutableStateOf<Double?>(null) }
    var livePing by remember { mutableStateOf<Double?>(null) }
    var lastEntry by remember { mutableStateOf<ConfigSpeedTest.Entry?>(null) }
    var confirmStart by remember { mutableStateOf(false) }
    var confirmClearHistory by remember { mutableStateOf(false) }

    var history by remember { mutableStateOf<List<ConfigSpeedTest.Entry>>(emptyList()) }
    var sort by remember { mutableStateOf(ConfigSpeedTest.Sort.NEWEST) }

    val favoritesLabel = stringResource(R.string.favorites_group)
    val allLabel = stringResource(R.string.filter_config_all)
    val runningText = stringResource(R.string.speed_test_running)
    val phasePingText = stringResource(R.string.speed_test_phase_ping)
    val phaseDownloadText = stringResource(R.string.speed_test_phase_download)
    val phaseUploadText = stringResource(R.string.speed_test_phase_upload)
    val stoppedText = stringResource(R.string.speed_test_stopped)
    val doneText = stringResource(R.string.speed_test_done)

    // The pickable sources: Favorites, "All", then every subscription.
    LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.IO) {
            val subscriptions = MmkvManager.decodeSubscriptions()
            listOf(
                SourceOption(
                    AppConfig.FAVORITES_GROUP_ID, favoritesLabel,
                    MmkvManager.decodeFavoriteGuids().size,
                ),
                SourceOption("", allLabel, MmkvManager.decodeVisibleAllServerList().size),
            ) + subscriptions.map { subscription ->
                SourceOption(
                    subscription.guid,
                    subscription.subscription.remarks.ifBlank { subscription.guid },
                    MmkvManager.decodeServerList(subscription.guid).size,
                )
            }
        }
        sources = loaded
        // The selected config may live in another group than the tab on
        // screen; start from its own subscription so Single mode opens on it.
        if (initialGuid != null) {
            val profileSubscription = withContext(Dispatchers.IO) {
                MmkvManager.decodeServerConfig(initialGuid)?.subscriptionId
            }
            val inInitialGroup = withContext(Dispatchers.IO) {
                when (sourceId) {
                    AppConfig.FAVORITES_GROUP_ID -> MmkvManager.decodeFavoriteGuids()
                    "" -> MmkvManager.decodeVisibleAllServerList()
                    else -> MmkvManager.decodeServerList(sourceId)
                }.contains(initialGuid)
            }
            if (!inInitialGroup && !profileSubscription.isNullOrBlank() &&
                loaded.any { it.id == profileSubscription }
            ) {
                sourceId = profileSubscription
            }
        }
        if (loaded.none { it.id == sourceId }) {
            sourceId = loaded.firstOrNull { it.id.isNotEmpty() && it.id != AppConfig.FAVORITES_GROUP_ID }?.id
                ?: loaded.firstOrNull()?.id.orEmpty()
        }
        history = withContext(Dispatchers.IO) { ConfigSpeedTest.loadHistory() }
    }

    // The chosen source's configs: every guid (a whole-subscription run
    // tests them all), with the first MAX_LISTED_CONFIGS decoded for the list.
    LaunchedEffect(sourceId, sources) {
        if (sources.isEmpty()) return@LaunchedEffect
        loading = true
        val (loadedGuids, loadedRows) = withContext(Dispatchers.IO) {
            val allGuids = when (sourceId) {
                AppConfig.FAVORITES_GROUP_ID -> MmkvManager.decodeFavoriteGuids()
                "" -> MmkvManager.decodeVisibleAllServerList()
                else -> MmkvManager.decodeServerList(sourceId)
            }
            val decoded = allGuids.take(MAX_LISTED_CONFIGS).mapNotNull { guid ->
                val profile = MmkvManager.decodeServerConfig(guid) ?: return@mapNotNull null
                val server = listOfNotNull(
                    profile.server?.takeIf { it.isNotBlank() },
                    profile.serverPort?.takeIf { it.isNotBlank() },
                ).joinToString(":")
                ConfigRow(
                    guid = guid,
                    name = profile.remarks.ifBlank { guid },
                    detail = listOf(profile.configType.name, server)
                        .filter { it.isNotBlank() }.joinToString(" · "),
                )
            }
            allGuids to decoded
        }
        guids = loadedGuids
        rows = loadedRows
        selectedGuids = emptySet()
        if (singleGuid !in loadedGuids) singleGuid = loadedRows.firstOrNull()?.guid
        loading = false
    }

    DisposableEffect(Unit) {
        onDispose {
            runner?.cancel()
            runJob?.cancel()
        }
    }

    val shownRows = remember(rows, search) {
        val query = search.trim().lowercase()
        if (query.isEmpty()) rows
        else rows.filter { query in it.name.lowercase() || query in it.detail.lowercase() }
    }
    val targets = when (mode) {
        SpeedTestMode.SINGLE -> listOfNotNull(singleGuid)
        SpeedTestMode.SUBSCRIPTION -> guids
        SpeedTestMode.SELECTED -> guids.filter { it in selectedGuids }
        SpeedTestMode.HISTORY -> emptyList()
    }
    val estimate = ConfigSpeedTest.estimate(targets.size)

    fun startRun() {
        if (running || targets.isEmpty()) return
        val batch = targets
        val namesByGuid = rows.associate { it.guid to it.name }
        val newRunner = SpeedTestRunner(context.applicationContext)
        runner = newRunner
        running = true
        statusLine = null
        runResults = emptyList()
        livePhase = ConfigSpeedTest.Phase.PING
        liveMbps = null
        livePing = null
        lastEntry = null
        runJob = scope.launch {
            var tested = 0
            try {
                for ((index, guid) in batch.withIndex()) {
                    if (newRunner.isCancelled) break
                    val name = namesByGuid[guid]
                        ?: withContext(Dispatchers.IO) {
                            MmkvManager.decodeServerConfig(guid)?.remarks
                        }
                        ?: guid
                    progressLine = runningText.format(index + 1, batch.size, name)
                    val entry = newRunner.test(guid) { progress ->
                        livePhase = progress.phase
                        liveMbps = progress.currentMbps
                        progress.pingMs?.let { livePing = it }
                        progressLine = runningText.format(index + 1, batch.size, name) +
                            "\n" + when (progress.phase) {
                            ConfigSpeedTest.Phase.PING -> phasePingText
                            ConfigSpeedTest.Phase.DOWNLOAD -> phaseDownloadText.format(
                                formatMbps(progress.currentMbps)
                            )
                            ConfigSpeedTest.Phase.UPLOAD -> phaseUploadText.format(
                                formatMbps(progress.currentMbps)
                            )
                        }
                    }
                    if (entry.error == SpeedTestRunner.STOPPED) break
                    tested++
                    lastEntry = entry
                    entry.pingMs?.let { livePing = it }
                    runResults = runResults + entry
                    history = withContext(Dispatchers.IO) { ConfigSpeedTest.loadHistory() }
                }
                statusLine = if (newRunner.isCancelled) stoppedText
                else doneText.format(tested)
            } finally {
                running = false
                progressLine = null
                livePhase = null
            }
        }
    }

    if (confirmStart) {
        AlertDialog(
            onDismissRequest = { confirmStart = false },
            title = { Text(stringResource(R.string.speed_test_confirm_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.speed_test_confirm_body,
                        estimate.configCount,
                        SpeedTestRunner.formatBytes(estimate.maxTotalBytes),
                        SpeedTestRunner.formatDuration(estimate.approxTotalSeconds),
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmStart = false
                    startRun()
                }) { Text(stringResource(R.string.speed_test_start)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmStart = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }
    if (confirmClearHistory) {
        AlertDialog(
            onDismissRequest = { confirmClearHistory = false },
            title = { Text(stringResource(R.string.speed_test_clear_history)) },
            text = { Text(stringResource(R.string.speed_test_clear_history_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClearHistory = false
                    scope.launch(Dispatchers.IO) {
                        ConfigSpeedTest.clearHistory()
                        history = emptyList()
                    }
                }) { Text(stringResource(R.string.speed_test_clear_history)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearHistory = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar(
                title = stringResource(R.string.speed_test_title),
                onBackClick = onBackClick,
                isLoading = running || loading,
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Text(
                    text = stringResource(R.string.speed_test_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = mode == SpeedTestMode.SINGLE,
                        onClick = { mode = SpeedTestMode.SINGLE },
                        label = { Text(stringResource(R.string.speed_test_mode_single)) },
                    )
                    FilterChip(
                        selected = mode == SpeedTestMode.SUBSCRIPTION,
                        onClick = { mode = SpeedTestMode.SUBSCRIPTION },
                        label = { Text(stringResource(R.string.speed_test_mode_subscription)) },
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = mode == SpeedTestMode.SELECTED,
                        onClick = { mode = SpeedTestMode.SELECTED },
                        label = { Text(stringResource(R.string.speed_test_mode_selected)) },
                    )
                    FilterChip(
                        selected = mode == SpeedTestMode.HISTORY,
                        onClick = { mode = SpeedTestMode.HISTORY },
                        label = {
                            Text(
                                stringResource(R.string.speed_test_history) +
                                    if (history.isEmpty()) "" else " (${history.size})"
                            )
                        },
                    )
                }
            }

            if (mode == SpeedTestMode.HISTORY) {
                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SortMenu(sort = sort, onSort = { sort = it })
                        Spacer(Modifier.weight(1f))
                        OutlinedButton(
                            onClick = { confirmClearHistory = true },
                            enabled = history.isNotEmpty() && !running,
                        ) { Text(stringResource(R.string.speed_test_clear_history)) }
                    }
                }
                if (history.isEmpty()) {
                    item { Text(stringResource(R.string.speed_test_history_empty)) }
                }
                items(
                    ConfigSpeedTest.sorted(history, sort),
                    key = { it.id },
                ) { entry -> EntryCard(entry) }
            } else {
                item {
                    SourceMenu(
                        sources = sources,
                        sourceId = sourceId,
                        enabled = !running,
                        onSource = { sourceId = it },
                    )
                }
                item {
                    OutlinedTextField(
                        value = search,
                        onValueChange = { search = it },
                        label = { Text(stringResource(R.string.speed_test_search)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (mode == SpeedTestMode.SELECTED) {
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    selectedGuids = selectedGuids + shownRows.map { it.guid }
                                },
                                enabled = !running && shownRows.isNotEmpty(),
                            ) { Text(stringResource(R.string.speed_test_select_all)) }
                            OutlinedButton(
                                onClick = { selectedGuids = emptySet() },
                                enabled = !running && selectedGuids.isNotEmpty(),
                            ) { Text(stringResource(R.string.speed_test_clear_selection)) }
                        }
                    }
                }
                item {
                    // SaeidNG: the gauge card — big animated dial with the
                    // live rate, GO/STOP in the middle, and the three
                    // result cards under it. Original design, theme-aware.
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(24.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            SpeedGauge(
                                mbps = if (running) liveMbps
                                else lastEntry?.downloadMbps ?: lastEntry?.uploadMbps,
                                phase = livePhase,
                                running = running,
                                enabled = targets.isNotEmpty() && !loading,
                                onGo = {
                                    if (targets.size > 1) confirmStart = true else startRun()
                                },
                                onStop = { runner?.cancel() },
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                MetricCard(
                                    label = stringResource(R.string.speed_test_download),
                                    value = formatMbps(
                                        if (running && livePhase == ConfigSpeedTest.Phase.DOWNLOAD) {
                                            liveMbps
                                        } else {
                                            lastEntry?.downloadMbps
                                        }
                                    ),
                                    unit = stringResource(R.string.speed_test_mbps),
                                    accent = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.weight(1f),
                                )
                                MetricCard(
                                    label = stringResource(R.string.speed_test_upload),
                                    value = formatMbps(
                                        if (running && livePhase == ConfigSpeedTest.Phase.UPLOAD) {
                                            liveMbps
                                        } else {
                                            lastEntry?.uploadMbps
                                        }
                                    ),
                                    unit = stringResource(R.string.speed_test_mbps),
                                    accent = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.weight(1f),
                                )
                                MetricCard(
                                    label = stringResource(R.string.speed_test_ping),
                                    value = (livePing ?: lastEntry?.pingMs)
                                        ?.let { "%.0f".format(it) } ?: "—",
                                    unit = stringResource(R.string.speed_test_ms),
                                    accent = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            Text(
                                text = stringResource(
                                    R.string.speed_test_estimate,
                                    estimate.configCount,
                                    SpeedTestRunner.formatBytes(estimate.maxTotalBytes),
                                    SpeedTestRunner.formatBytes(estimate.maxBytesPerConfig),
                                    SpeedTestRunner.formatDuration(estimate.approxTotalSeconds),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            if (running) {
                                progressLine?.let {
                                    Text(
                                        it,
                                        style = MaterialTheme.typography.bodyMedium,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                            statusLine?.let {
                                Text(
                                    it,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                if (runResults.isNotEmpty()) {
                    items(runResults, key = { it.id }) { entry -> EntryCard(entry) }
                }
                if (guids.size > rows.size) {
                    item {
                        Text(
                            text = stringResource(
                                R.string.speed_test_list_capped, rows.size, guids.size
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (!loading && shownRows.isEmpty()) {
                    item { Text(stringResource(R.string.speed_test_no_configs)) }
                }
                items(shownRows, key = { it.guid }) { row ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !running && mode != SpeedTestMode.SUBSCRIPTION) {
                                when (mode) {
                                    SpeedTestMode.SINGLE -> singleGuid = row.guid
                                    SpeedTestMode.SELECTED -> selectedGuids =
                                        if (row.guid in selectedGuids) {
                                            selectedGuids - row.guid
                                        } else {
                                            selectedGuids + row.guid
                                        }
                                    else -> Unit
                                }
                            }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        when (mode) {
                            SpeedTestMode.SINGLE -> RadioButton(
                                selected = singleGuid == row.guid,
                                onClick = { singleGuid = row.guid },
                                enabled = !running,
                            )
                            SpeedTestMode.SELECTED -> Checkbox(
                                checked = row.guid in selectedGuids,
                                onCheckedChange = { checked ->
                                    selectedGuids = if (checked) {
                                        selectedGuids + row.guid
                                    } else {
                                        selectedGuids - row.guid
                                    }
                                },
                                enabled = !running,
                            )
                            else -> Spacer(Modifier.width(12.dp))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                row.name,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (row.detail.isNotBlank()) {
                                Text(
                                    row.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

/**
 * SaeidNG: the speed dial. A 240° arc with tick marks and a needle on a
 * logarithmic scale (0–500 Mbps), the live number in the middle, and a
 * round GO button that becomes STOP while a run is going. Colours come
 * from the theme, so both light and dark stay readable.
 */
@Composable
private fun SpeedGauge(
    mbps: Double?,
    phase: ConfigSpeedTest.Phase?,
    running: Boolean,
    enabled: Boolean,
    onGo: () -> Unit,
    onStop: () -> Unit,
) {
    val targetFraction = mbps?.let {
        (ln(1.0 + it.coerceAtLeast(0.0)) / ln(501.0)).toFloat().coerceIn(0f, 1f)
    } ?: 0f
    val fraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = tween(durationMillis = 450),
        label = "gaugeFraction",
    )
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val arcColor = when (phase) {
        ConfigSpeedTest.Phase.UPLOAD -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }
    val tickColor = MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = Modifier.size(248.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val stroke = 16.dp.toPx()
            val inset = stroke / 2 + 6.dp.toPx()
            val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
            val topLeft = Offset(inset, inset)
            // Track, then the measured part of it.
            drawArc(
                color = trackColor,
                startAngle = 150f,
                sweepAngle = 240f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
            if (fraction > 0f) {
                drawArc(
                    color = arcColor,
                    startAngle = 150f,
                    sweepAngle = 240f * fraction,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
            }
            // Tick marks every 24 degrees of the dial.
            val center = Offset(size.width / 2, size.height / 2)
            val radius = arcSize.width / 2
            for (tick in 0..10) {
                val angle = Math.toRadians((150.0 + tick * 24.0))
                val inner = radius - stroke - 4.dp.toPx()
                val outer = radius - stroke - 12.dp.toPx()
                drawLine(
                    color = tickColor.copy(alpha = 0.45f),
                    start = Offset(
                        center.x + (inner * cos(angle)).toFloat(),
                        center.y + (inner * sin(angle)).toFloat(),
                    ),
                    end = Offset(
                        center.x + (outer * cos(angle)).toFloat(),
                        center.y + (outer * sin(angle)).toFloat(),
                    ),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
            // Needle.
            val needleAngle = Math.toRadians((150.0 + 240.0 * fraction))
            val needleLength = radius - stroke - 22.dp.toPx()
            drawLine(
                color = arcColor,
                start = center,
                end = Offset(
                    center.x + (needleLength * cos(needleAngle)).toFloat(),
                    center.y + (needleLength * sin(needleAngle)).toFloat(),
                ),
                strokeWidth = 4.dp.toPx(),
                cap = StrokeCap.Round,
            )
            drawCircle(color = arcColor, radius = 7.dp.toPx(), center = center)
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.padding(top = 56.dp),
        ) {
            Text(
                text = formatMbps(mbps),
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = stringResource(R.string.speed_test_mbps),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            if (running) {
                Button(
                    onClick = onStop,
                    shape = CircleShape,
                    modifier = Modifier.size(64.dp),
                ) {
                    Text(
                        stringResource(R.string.action_stop_test),
                        style = MaterialTheme.typography.labelMedium,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                Button(
                    onClick = onGo,
                    enabled = enabled,
                    shape = CircleShape,
                    modifier = Modifier.size(64.dp),
                ) {
                    Text(
                        stringResource(R.string.speed_test_go),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

/** One result card: coloured dot, label, big value and unit. */
@Composable
private fun MetricCard(
    label: String,
    value: String,
    unit: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        ),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(accent),
                )
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    value,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
                Spacer(Modifier.width(3.dp))
                Text(
                    unit,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 3.dp),
                )
            }
        }
    }
}

@Composable
private fun SourceMenu(
    sources: List<SourceOption>,
    sourceId: String,
    enabled: Boolean,
    onSource: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val current = sources.firstOrNull { it.id == sourceId }
    Box {
        OutlinedButton(onClick = { expanded = true }, enabled = enabled && sources.isNotEmpty()) {
            Text(
                stringResource(R.string.speed_test_source) + ": " +
                    (current?.let { "${it.label} (${it.count})" } ?: "…"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.heightIn(max = 420.dp),
        ) {
            sources.forEach { source ->
                DropdownMenuItem(
                    text = { Text("${source.label} (${source.count})") },
                    onClick = {
                        expanded = false
                        onSource(source.id)
                    },
                )
            }
        }
    }
}

@Composable
private fun SortMenu(sort: ConfigSpeedTest.Sort, onSort: (ConfigSpeedTest.Sort) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val labels = mapOf(
        ConfigSpeedTest.Sort.NEWEST to stringResource(R.string.speed_test_sort_newest),
        ConfigSpeedTest.Sort.DOWNLOAD to stringResource(R.string.speed_test_sort_download),
        ConfigSpeedTest.Sort.UPLOAD to stringResource(R.string.speed_test_sort_upload),
        ConfigSpeedTest.Sort.PING to stringResource(R.string.speed_test_sort_ping),
    )
    Box {
        OutlinedButton(onClick = { expanded = true }) {
            Text(labels[sort].orEmpty(), maxLines = 1)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            ConfigSpeedTest.Sort.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(labels[option].orEmpty()) },
                    onClick = {
                        expanded = false
                        onSort(option)
                    },
                )
            }
        }
    }
}

@Composable
private fun EntryCard(entry: ConfigSpeedTest.Entry) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                entry.configName.ifBlank { entry.guid },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val specs = listOfNotNull(
                entry.subscriptionName.takeIf { it.isNotBlank() },
                entry.protocol.takeIf { it.isNotBlank() },
                entry.server.takeIf { it.isNotBlank() },
                entry.network,
                entry.security,
                formatDate(entry.testedAtMillis),
            ).joinToString(" · ")
            Text(
                specs,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (entry.downloadMbps != null || entry.uploadMbps != null || entry.pingMs != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MetricCard(
                        label = stringResource(R.string.speed_test_download),
                        value = formatMbps(entry.downloadMbps),
                        unit = stringResource(R.string.speed_test_mbps),
                        accent = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    MetricCard(
                        label = stringResource(R.string.speed_test_upload),
                        value = formatMbps(entry.uploadMbps),
                        unit = stringResource(R.string.speed_test_mbps),
                        accent = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.weight(1f),
                    )
                    MetricCard(
                        label = stringResource(R.string.speed_test_ping),
                        value = entry.pingMs?.let { "%.0f".format(it) } ?: "—",
                        unit = stringResource(R.string.speed_test_ms),
                        accent = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            val exit = listOfNotNull(entry.exitIp, entry.isp, entry.country, entry.city)
                .filter { it.isNotBlank() }.joinToString(" · ")
            if (exit.isNotBlank()) {
                Text(
                    stringResource(R.string.speed_test_exit_line, exit),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            entry.error?.let { error ->
                Text(
                    error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

private fun formatMbps(mbps: Double?): String =
    mbps?.let { if (it >= 100) "%.0f".format(it) else "%.1f".format(it) } ?: "—"

private fun formatDate(millis: Long): String? =
    if (millis <= 0) null
    else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(millis))
