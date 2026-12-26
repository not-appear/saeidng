package com.v2ray.ang.vm

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.v2ray.ang.AngApplication
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.ConnectionTestResult
import com.v2ray.ang.dto.GroupMapItem
import com.v2ray.ang.dto.LocateTarget
import com.v2ray.ang.dto.RealPingResult
import com.v2ray.ang.dto.TestServiceMessage
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.ServerAffiliationInfo
import com.v2ray.ang.dto.entities.ServersCache
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.extension.delay
import com.v2ray.ang.extension.isComplexType
import com.v2ray.ang.extension.matchesPattern
import com.v2ray.ang.extension.moveItem
import com.v2ray.ang.dto.UrlContentRequest
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.IranPreset
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.SmartSelect
import com.v2ray.ang.handler.SubscriptionCategories
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.ui.mobile.main.MainAction
import com.v2ray.ang.ui.mobile.main.MainServiceEvent
import com.v2ray.ang.ui.mobile.main.MainStatus
import com.v2ray.ang.ui.mobile.main.MainTestRequests
import com.v2ray.ang.ui.mobile.main.MainUiState
import com.v2ray.ang.ui.mobile.main.component.ServerGroupUiState
import com.v2ray.ang.ui.mobile.main.component.ServerRowUiModel
import com.v2ray.ang.ui.mobile.main.component.aetherProtocolLabels
import com.v2ray.ang.ui.mobile.main.component.buildServerRowUiModel
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.regex.PatternSyntaxException

internal fun locateProfileGroupId(subscriptionId: String, groups: List<GroupMapItem>): String? {
    // A blank ID in an imported profile means Default; a blank UI group ID means All.
    val groupId = subscriptionId.ifEmpty { AppConfig.DEFAULT_SUBSCRIPTION_ID }
    return groupId.takeIf { id -> groups.any { it.id == id } }
}

private fun applyTestDelayResults(
    servers: List<ServersCache>,
    updates: Map<String, Long>,
): List<ServersCache> = servers.map { server ->
    val delayMillis = updates[server.guid]
    if (delayMillis == null || delayMillis == server.testDelayMillis) {
        server
    } else {
        server.copy(testDelayMillis = delayMillis)
    }
}

private fun applyTestDelayResultsToRows(
    rows: List<ServerRowUiModel>,
    updates: Map<String, Long>,
): List<ServerRowUiModel> = rows.map { row ->
    val delayMillis = updates[row.guid]
    if (delayMillis == null || delayMillis == row.testDelayMillis) {
        row
    } else {
        row.copy(testDelayMillis = delayMillis)
    }
}

class MainViewModel(
    application: Application,
    private val savedStateHandle: SavedStateHandle,
    // PattNG: the storage and the services, see MainDataSource, which a test replaces.
    private val dataSource: MainDataSource = MainRepository(application as AngApplication),
) : BaseViewModel(application) {

    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default
    private val preloadDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)

    // ---------- UI state ----------
    private val _uiState = MutableStateFlow(
        run {
            val selectedGuid = getSelectServer()
            val (serverRemarks, subscriptionRemarks) =
                selectedServerNames(selectedGuid, emptyList())
            MainUiState(
                selectedGroupId = getSelectedSubscriptionId(),
                selectedGuid = selectedGuid,
                selectedServerRemarks = serverRemarks,
                selectedSubscriptionRemarks = subscriptionRemarks,
                confirmRemove = getConfirmRemove(),
                doubleColumnDisplay = getDoubleColumnDisplay(),
                searchQuery = savedStateHandle[SEARCH_QUERY_KEY] ?: ""
            )
        }
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    // ---------- Keyword filtering ----------
    private var filterJob: Job? = null

    // ---------- Groups & cache ----------
    private val cacheMutex = Mutex()
    private val groupDataCache = mutableMapOf<String, List<ServersCache>>()
    private val groupUiFlows = ConcurrentHashMap<String, MutableStateFlow<ServerGroupUiState>>()
    private val groupServerFlows = ConcurrentHashMap<String, StateFlow<List<ServersCache>>>()
    private val groupLoadMutexes = ConcurrentHashMap<String, Mutex>()
    private val serverOrderPersistenceJobs = mutableMapOf<String, Job>()

    /**
     * PattNG: per group, the moves asked for and not stored yet, and the groups one of whose moves the storage refused,
     * see [moveServer]. Concurrent, as a move's job may end on the thread its store ended on, as under an unconfined
     * dispatcher.
     */
    private val unstoredMoves = ConcurrentHashMap<String, Int>()
    private val refusedMoveGroups: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** PattNG: the number the last refusal of a move to be told got, see [MainUiState.moveRefusal]. */
    private val moveRefusals = AtomicInteger()

    /**
     * PattNG: per group, the moves shown, and those settled, stored or refused, see [storeMove]. A reading of a group
     * taken before every move shown was settled is held back, see [updateGroupUi], and the group is shown anew once its
     * moves are, see [moveServer]; [groupsReadEarly] names the groups waiting for that. A move is shown, and a reading
     * shown or held back, under [groupShowLock], one at a time.
     */
    private val shownMoves = ConcurrentHashMap<String, Int>()
    private val settledMoves = ConcurrentHashMap<String, Int>()
    private val groupsReadEarly: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val groupShowLock = Any()

    /**
     * PattNG: per group, the number the last reading got, in the order the readings were taken, which the cached list,
     * written with it, is too, and the number of the reading shown last: a reading older than the one shown is not
     * shown over it, see [updateGroupUi].
     */
    private val readingNumbers = ConcurrentHashMap<String, Int>()
    private val shownReadings = ConcurrentHashMap<String, Int>()

    /**
     * SaeidNG: per group, whether the cached list is the whole group. A group shown from its first page is cached in
     * part until its background fill completes it, see [loadGroupFirstPage] and [fillGroupRest]; a group read in full
     * is cached whole at once, see [loadGroup].
     */
    private val groupFullyLoaded: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** SaeidNG: the background fill of a group shown from its first page, see [ensureGroupFill]. */
    private val groupFillJobs = ConcurrentHashMap<String, Job>()

    /**
     * SaeidNG: the favorite guids as last read, for the star on each row as
     * rows are built on background dispatchers; [MainUiState.favoriteGuids]
     * is the same list for the UI. Kept in step in setupGroupTab/toggleFavorite.
     */
    @Volatile
    private var favoriteGuidSet: Set<String> = emptySet()
    private val favoriteToggleMutex = Mutex()

    /**
     * SaeidNG: the last non-Favorites group on screen, where the star beside
     * search returns to from Favorites, see [toggleFavoritesView]. Kept in
     * the saved state so it survives process death while Favorites is the
     * persisted selected group; null when none was visited yet. The "All"
     * group's id is the empty string, so null and "" are different answers.
     */
    private var groupBeforeFavorites: String?
        get() = savedStateHandle[GROUP_BEFORE_FAVORITES_KEY]
        set(value) {
            savedStateHandle[GROUP_BEFORE_FAVORITES_KEY] = value
        }

    private var setupGroupJob: Job? = null
    private var preloadJob: Job? = null
    private var selectedGroupLoadJob: Job? = null
    private var reloadJob: Job? = null
    private var testResultFlushJob: Job? = null
    private val pendingTestResults = linkedMapOf<String, Long>()

    private val testRequests = MainTestRequests()
    private var bulkTestJob: Job? = null

    // SaeidNG: smart auto-select + auto-fallback, ported from SaeidN.
    private data class PendingSmartSelect(
        val requestId: String,
        val candidates: List<SmartSelect.Candidate>,
        val remarksByGuid: Map<String, String>
    )

    private var pendingSmartSelect: PendingSmartSelect? = null
    private var autoFallbackJob: Job? = null
    private var autoFallbackCooldownUntil = 0L

    /**
     * SaeidNG: incremented when smart select or auto-fallback chose a server
     * and the screen must (re)connect; MainScreen observes it and dispatches
     * the permission-aware restart/start action.
     */
    private val _connectRequests = MutableStateFlow(0)
    val connectRequests: StateFlow<Int> = _connectRequests.asStateFlow()

    private val initialPageReady = CompletableDeferred<Unit>()

    /**
     * PattNG: the names the Aether editor gives the WARP protocols, which the rows of Aether profiles show. Declared
     * before init, whose work off the main thread reads it: a delegate declared after it may not be there yet.
     */
    private val aetherProtocolLabel by lazy {
        aetherProtocolLabels(
            getStringArray(R.array.aether_protocol_entries),
            getStringArray(R.array.aether_protocol_values),
        )
    }

    internal suspend fun awaitInitialProfilePage() = initialPageReady.await()

    // ---------- Service events ----------
    init {
        collectServiceEvents()
        setupGroupTab()
    }

    private fun collectServiceEvents() {
        viewModelScope.launch {
            dataSource.mainServiceEvent.collect { event ->
                handleServiceEvent(event)
            }
        }
    }

    private fun handleServiceEvent(event: MainServiceEvent) {
        when (event) {
            MainServiceEvent.StateRunning -> updateRunningState(true, clearTestingText = false)
            MainServiceEvent.StateNotRunning -> updateRunningState(false, clearTestingText = false)
            MainServiceEvent.StateStartSuccess -> {
                toastSuccess(R.string.toast_services_success)
                updateRunningState(true)
            }

            is MainServiceEvent.StateStartFailure -> {
                // The daemon attaches a reason only when it is a localized resource string, e.g.
                // the Aether core stopping or missing on this ABI; the generic text is the fallback.
                if (!event.message.isNullOrBlank()) {
                    toastError(event.message)
                } else {
                    toastError(R.string.toast_services_failure)
                }
                updateRunningState(false)
            }

            is MainServiceEvent.StateConnecting -> {
                if (uiState.value.isRunning) {
                    _uiState.update { it.copy(status = MainStatus.Connecting(event.message)) }
                }
            }

            MainServiceEvent.StateStopSuccess -> updateRunningState(false)
            is MainServiceEvent.MeasureDelayResult -> {
                // PattNG: the delay, then the IP lookup, of this request only; a late reply to an older one changes nothing.
                if (!uiState.value.isRunning || !testRequests.answerCurrent(event.requestId)) return
                _uiState.update { it.copy(isTesting = testRequests.isTesting, status = MainStatus.ConnectionTest(event.result)) }
                // SaeidNG: the connected real-ping result must also reach the iOS ping
                // pill, which reads the selected server's stored testDelayMillis — the
                // old code only showed it in the status text, so the pill stayed "—"
                // after a measured test.
                recordCurrentServerDelay(event.result.delayMillis)
            }

            is MainServiceEvent.MeasureConfigSuccess -> {
                val request = testRequests.bulk?.takeIf { it.id == event.requestId } ?: return
                queueTestResult(event.result, request)
            }

            is MainServiceEvent.MeasureConfigNotify -> {
                if (event.requestId == testRequests.bulk?.id) {
                    _uiState.update { it.copy(status = MainStatus.TestProgress(event.progress)) }
                }
            }

            is MainServiceEvent.MeasureConfigFinish -> {
                val request = testRequests.bulk?.takeIf { it.id == event.requestId } ?: return
                val scheduledFlush = testResultFlushJob
                testResultFlushJob = viewModelScope.launch {
                    scheduledFlush?.cancelAndJoin()
                    if (testRequests.bulk?.id != request.id) return@launch
                    flushPendingTestResults(request)
                    onTestsFinished(request.id)
                }
            }

            is MainServiceEvent.MeasureDelayCancelled -> {
                // PattNG: a test cancelled before its delay came in ends; a cancelled IP lookup leaves the delay shown.
                if (testRequests.completeCurrent(event.requestId)) resetTestStatus()
            }

            is MainServiceEvent.MeasureConfigCancelled -> onTestsFinished(event.requestId, cancelled = true)

            MainServiceEvent.ServersChanged -> setupGroupTab(forceRefresh = true)
            MainServiceEvent.SubUpdateFinish -> {
                setupGroupTab(forceRefresh = true)
            }
        }
    }

    private fun queueTestResult(result: RealPingResult, request: MainTestRequests.Bulk) {
        pendingTestResults[result.guid] = result.delayMillis
        if (testResultFlushJob?.isActive == true) return

        testResultFlushJob = viewModelScope.launch {
            while (pendingTestResults.isNotEmpty()) {
                delay(TEST_RESULT_FLUSH_INTERVAL_MS)
                flushPendingTestResults(request)
            }
        }
    }

    private suspend fun flushPendingTestResults(request: MainTestRequests.Bulk) {
        if (pendingTestResults.isEmpty()) return
        if (testRequests.bulk?.id != request.id) return

        val updates = cacheMutex.withLock {
            val drained = pendingTestResults.toMap()
            pendingTestResults.clear()
            // SaeidNG: a config can be on screen in its own group, "All", and
            // Favorites at once; every cached copy takes the result, not only
            // the group the test was started from.
            groupDataCache.keys.forEach { groupId ->
                groupDataCache[groupId]?.let { cached ->
                    groupDataCache[groupId] = applyTestDelayResults(cached, drained)
                }
            }
            drained
        }
        if (updates.isEmpty()) return
        if (testRequests.bulk?.id != request.id) return
        groupUiFlows.values.forEach { flow ->
            flow.update { current ->
                current.copy(
                    servers = applyTestDelayResults(current.servers, updates),
                    rows = applyTestDelayResultsToRows(current.rows, updates),
                )
            }
        }
    }

    internal fun formatStatus(status: MainStatus): String = when (status) {
        MainStatus.Disconnected -> getString(R.string.connection_not_connected)
        MainStatus.Connected -> getString(R.string.connection_connected)
        is MainStatus.Connecting -> status.message
        MainStatus.Testing -> getString(R.string.connection_test_testing)
        is MainStatus.TestProgress -> getString(
            R.string.connection_running_task_left,
            status.progress
        )

        is MainStatus.ConnectionTest -> formatConnectionTestResult(status.result)
    }

    private fun formatConnectionTestResult(result: ConnectionTestResult): String {
        val status = if (result.delayMillis >= 0) {
            val delay = getString(R.string.server_test_delay_value, result.delayMillis)
            getString(R.string.connection_test_available, delay)
        } else {
            val detail = result.errorMessage.ifBlank {
                getString(R.string.connection_test_empty_message)
            }
            getString(R.string.connection_test_error, detail)
        }

        if (result.delayMillis < 0 || (result.country == null && result.ipAddress == null)) {
            return status
        }

        val unknown = getString(R.string.value_unknown)
        return "$status\n(${result.country ?: unknown}) ${result.ipAddress ?: unknown}"
    }

    // ---------- Public state accessors ----------
    fun serversForGroup(groupId: String): StateFlow<List<ServersCache>> =
        groupServerFlows.computeIfAbsent(groupId) {
            val groupState = mutableServerGroupState(groupId)
            groupState
                .map { it.servers }
                .stateIn(
                    scope = viewModelScope,
                    started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000),
                    initialValue = groupState.value.servers,
                )
        }

    internal fun serverGroupState(groupId: String): StateFlow<ServerGroupUiState> =
        mutableServerGroupState(groupId).asStateFlow()

    private fun mutableServerGroupState(groupId: String): MutableStateFlow<ServerGroupUiState> =
        groupUiFlows.computeIfAbsent(groupId) { MutableStateFlow(ServerGroupUiState()) }

    private fun currentServers(): List<ServersCache> =
        mutableServerGroupState(uiState.value.selectedGroupId).value.servers

    // ---------- Action handler ----------
    fun onAction(action: MainAction) {
        when (action) {
            MainAction.Initialize -> initialize()
            // SaeidNG: also re-read the selection, so the active-config bar
            // follows a selection changed outside this screen (tile, widget).
            MainAction.RefreshServiceState -> {
                queryServiceState()
                refreshSelectedGuid()
            }
            MainAction.RefreshGroups -> setupGroupTab(forceRefresh = true)
            MainAction.TestAllServers -> testAllRealPing(true)
            MainAction.TestRealAllServers -> testAllRealPing()
            MainAction.StopTest -> cancelAllPing()
            MainAction.SmartSelect -> smartSelect()
            MainAction.ToggleIranPreset -> toggleIranPreset()
            // SaeidNG: handled in MainActivity, which opens the speed test.
            is MainAction.SpeedTestServer -> Unit
            is MainAction.SpeedTestHistoryServer -> Unit
            MainAction.RemoveAllServers -> removeAllServerAsync()
            MainAction.RemoveDuplicateServers -> removeDuplicateServerAsync()
            MainAction.RemoveInvalidServers -> removeInvalidServerAsync()
            MainAction.SortByTestResults -> sortByTestResultsAsync()
            MainAction.SortBySpeedScore -> sortBySpeedScoreAsync()
            // SaeidNG: Favorites is no subscription to update; like "All", it updates them all.
            MainAction.UpdateSubscriptions -> updateSubscriptionsOnly(
                uiState.value.selectedGroupId
                    .takeIf { it.isNotEmpty() && it != AppConfig.FAVORITES_GROUP_ID }
            )
            MainAction.ExportAll -> exportAllAsync()
            is MainAction.SelectGroup -> subscriptionIdChanged(action.groupId)
            is MainAction.SelectServer -> updateSelectedGuid(action.guid)
            is MainAction.ToggleFavorite -> toggleFavorite(action.guid)
            MainAction.ToggleFavoritesView -> toggleFavoritesView()
            is MainAction.RemoveServer -> removeServerAndRefresh(action.guid)
            is MainAction.MoveServer -> moveServer(action.groupId, action.fromGuid, action.toGuid)
            is MainAction.Search -> filterConfig(action.query)
            is MainAction.ImportBatchConfig -> importBatchConfig(action.configText)
            MainAction.ImportClipboard -> importClipboardAsync()
            is MainAction.ShareClipboard -> {
                AngConfigManager.share2Clipboard(app, action.guid)
            }

            is MainAction.ShareFullContent -> shareFullContentAsync(action.guid)
            is MainAction.LocateHandled -> consumeLocateTarget(action.target)
            is MainAction.MoveRefusalShown -> _uiState.update {
                if (it.moveRefusal == action.refusal) it.copy(moveRefusal = null) else it
            }
            is MainAction.ShareQRCode -> {
                val bitmap = share2QRCode(action.guid)
                _uiState.update { it.copy(shareQRCodeBitmap = bitmap) }
            }

            MainAction.DismissQRCodeDialog -> {
                _uiState.update { it.copy(shareQRCodeBitmap = null) }
            }

            MainAction.Exit,
            MainAction.ToggleService,
            MainAction.TestCurrentServer,
            MainAction.ImportQRcode,
            MainAction.ImportConfigLocal,
            is MainAction.ImportManually,
            MainAction.RestartService,
            MainAction.LocateSelectedServer,
            is MainAction.EditServer,
            is MainAction.CopyDonationAddress,
            MainAction.OpenAuthorTelegram -> {
                // Handled by Activity via its onAction lambda
            }
        }
    }

    // ---------- Initialization ----------
    fun initialize() {
        viewModelScope.launch(preloadDispatcher) {
            try {
                initialPageReady.await()
                delay(32)
                initAssets()
                syncSubscriptions()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LogUtil.e(AppConfig.TAG, "Main background initialization failed", error)
            }
        }
    }

    /** SaeidNG: re-read speed-test scores into already-built rows (returning from Speed test). */
    fun refreshSpeedTestBadges() {
        // SaeidNG: with speed-score sorting kept on, new results re-order
        // the group on screen before its badges refresh.
        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_SORT_BY_SPEED_SCORE, false)) {
            sortBySpeedScoreInternal()
            viewModelScope.launch(ioDispatcher) {
                cacheMutex.withLock { groupDataCache.clear() }
                setupGroupTab(forceRefresh = true).join()
            }
        }
        val guids = com.v2ray.ang.handler.ConfigSpeedTest.storedGuidsWithHistory()
        val scores = com.v2ray.ang.handler.ConfigSpeedTest.storedBestScores()
        groupUiFlows.values.forEach { flow ->
            flow.update { current ->
                current.copy(rows = current.rows.map { row ->
                    val has = row.guid in guids
                    val score = scores[row.guid]
                    if (row.hasSpeedTestHistory == has && row.speedTestScore == score) row
                    else row.copy(hasSpeedTestHistory = has, speedTestScore = score)
                })
            }
        }
    }

    fun refreshUiSettings() {
        _uiState.update {
            it.copy(
                confirmRemove = getConfirmRemove(),
                doubleColumnDisplay = getDoubleColumnDisplay()
            )
        }
    }

    // ---------- Group & server loading ----------
    private suspend fun buildServersCache(guids: List<String>): List<ServersCache> =
        guids.mapNotNull { guid ->
            currentCoroutineContext().ensureActive()
            val profile = decodeServerConfig(guid) ?: return@mapNotNull null
            val affiliation = decodeAffiliationInfo(guid)
            ServersCache(
                guid = guid,
                profile = profile.copy(),
                testDelayMillis = affiliation?.testDelayMillis ?: 0L
            )
        }

    /**
     * PattNG: the servers of a group as read, with how many of its moves were settled then, and the number of the reading,
     * see [updateGroupUi].
     */
    private class GroupReading(val servers: List<ServersCache>, val settledMoves: Int, val number: Int)

    /**
     * SaeidNG: the servers of the group [groupId] as read, with how many of its moves were settled then, and the number
     * of the reading, see [updateGroupUi]. A group already read in full is returned from its cached list; a group read
     * only to its first page waits for its background fill, so a caller always sees the whole group.
     */
    private suspend fun loadGroup(
        groupId: String,
        forceRefresh: Boolean = false
    ): GroupReading {
        if (!forceRefresh) {
            val cached = cacheMutex.withLock { groupDataCache[groupId] }
            if (cached != null) {
                if (groupFullyLoaded.contains(groupId)) {
                    return GroupReading(cached, settledMoves.getOrDefault(groupId, 0), readingNumbers.getOrDefault(groupId, 0))
                }
                groupFillJobs[groupId]?.join()
                val full = cacheMutex.withLock { groupDataCache[groupId] }
                if (full != null && groupFullyLoaded.contains(groupId)) {
                    return GroupReading(full, settledMoves.getOrDefault(groupId, 0), readingNumbers.getOrDefault(groupId, 0))
                }
            }
        }
        val loadMutex = groupLoadMutexes.computeIfAbsent(groupId) { Mutex() }
        return loadMutex.withLock {
            if (!forceRefresh) {
                // PattNG: as a reading, with how many of the group's moves were settled when it was cached, and the number of
                // the reading it is, as [filterConfig] takes it. SaeidNG: only when the cached list is the whole group; a
                // first-page cache waits for its background fill instead, see [loadGroupFirstPage].
                val cached = cacheMutex.withLock { groupDataCache[groupId] }
                if (cached != null && groupFullyLoaded.contains(groupId)) {
                    return@withLock GroupReading(cached, settledMoves.getOrDefault(groupId, 0), readingNumbers.getOrDefault(groupId, 0))
                }
            }
            val servers = buildServersCache(getServerGuidList(groupId))
            currentCoroutineContext().ensureActive()
            // PattNG: under the group's load lock, which a move is stored under too, see [storeMove], and numbered in turn.
            cacheMutex.withLock {
                groupDataCache[groupId] = servers
                groupFullyLoaded += groupId
                val number = readingNumbers.merge(groupId, 1, Int::plus)!!
                GroupReading(servers, settledMoves.getOrDefault(groupId, 0), number)
            }
        }
    }

    /**
     * SaeidNG: the first page of the group [groupId], so a large group is usable before the rest is read. A group
     * already read in full is returned whole; a group read in part is returned as read, its fill already running, see
     * [ensureGroupFill]. The cached list is the part read until the fill completes it.
     */
    private suspend fun loadGroupFirstPage(
        groupId: String,
        forceRefresh: Boolean = false
    ): GroupReading {
        if (!forceRefresh) {
            val cached = cacheMutex.withLock { groupDataCache[groupId] }
            if (cached != null) {
                return GroupReading(cached, settledMoves.getOrDefault(groupId, 0), readingNumbers.getOrDefault(groupId, 0))
            }
        }
        val loadMutex = groupLoadMutexes.computeIfAbsent(groupId) { Mutex() }
        return loadMutex.withLock {
            if (!forceRefresh) {
                val cached = cacheMutex.withLock { groupDataCache[groupId] }
                if (cached != null) {
                    return@withLock GroupReading(cached, settledMoves.getOrDefault(groupId, 0), readingNumbers.getOrDefault(groupId, 0))
                }
            }
            val guids = getServerGuidList(groupId)
            val firstPage = buildServersCache(guids.take(FIRST_PAGE_SIZE))
            currentCoroutineContext().ensureActive()
            val reading = cacheMutex.withLock {
                groupDataCache[groupId] = firstPage
                if (guids.size <= FIRST_PAGE_SIZE) {
                    groupFullyLoaded += groupId
                } else {
                    groupFullyLoaded -= groupId
                }
                val number = readingNumbers.merge(groupId, 1, Int::plus)!!
                GroupReading(firstPage, settledMoves.getOrDefault(groupId, 0), number)
            }
            if (guids.size > FIRST_PAGE_SIZE) {
                ensureGroupFill(groupId, guids)
            }
            reading
        }
    }

    /** SaeidNG: starts the background fill of the group [groupId] whose first page is shown, see [fillGroupRest]. */
    private fun ensureGroupFill(groupId: String, guids: List<String>) {
        val running = groupFillJobs[groupId]
        if (running != null && running.isActive) return
        groupFillJobs[groupId] = viewModelScope.launch(preloadDispatcher) {
            try {
                fillGroupRest(groupId, guids)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to finish loading group: $groupId", error)
            }
        }
    }

    /**
     * SaeidNG: reads the rest of the group [groupId] after its first page and shows the whole group, see
     * [loadGroupFirstPage]. Only appends when the cache is still the first page it started from; a fresh read meanwhile
     * takes over instead, and the group is then read in full by it. The first page consumed [FIRST_PAGE_SIZE] guids
     * whether or not each decoded, so the rest starts after them and no server is read twice.
     */
    private suspend fun fillGroupRest(groupId: String, guids: List<String>) {
        val loadMutex = groupLoadMutexes.computeIfAbsent(groupId) { Mutex() }
        val reading = loadMutex.withLock {
            val cached = cacheMutex.withLock { groupDataCache[groupId] }
            if (cached == null || groupFullyLoaded.contains(groupId)) return
            val consumed = minOf(guids.size, FIRST_PAGE_SIZE)
            if (consumed >= guids.size) {
                cacheMutex.withLock { groupFullyLoaded += groupId }
                return
            }
            val rest = buildServersCache(guids.drop(consumed))
            currentCoroutineContext().ensureActive()
            cacheMutex.withLock {
                val current = groupDataCache[groupId]
                if (current == null || groupFullyLoaded.contains(groupId)) return@withLock null
                val combined = current + rest
                groupDataCache[groupId] = combined
                groupFullyLoaded += groupId
                val number = readingNumbers.merge(groupId, 1, Int::plus)!!
                GroupReading(combined, settledMoves.getOrDefault(groupId, 0), number)
            }
        }
        reading?.let { updateGroupUi(groupId, it) }
    }

    /**
     * SaeidNG: waits until the group [groupId] is read in full, so a bulk action sees every server, see
     * [loadGroupFirstPage].
     */
    private suspend fun awaitGroupFullyLoaded(groupId: String) {
        groupFillJobs[groupId]?.join()
    }

    private fun applyKeywordFilter(servers: List<ServersCache>, filter: String): List<ServersCache> {
        val keyword = filter.trim()
        if (keyword.isEmpty()) return servers
        val regex = try {
            Regex(keyword, RegexOption.IGNORE_CASE)
        } catch (_: PatternSyntaxException) {
            return servers
        }
        return servers.filter { cache ->
            val profile = cache.profile
            profile.remarks.matchesPattern(regex, keyword) ||
                    profile.description.orEmpty().matchesPattern(regex, keyword) ||
                    profile.server.orEmpty().matchesPattern(regex, keyword) ||
                    profile.configType.name.matchesPattern(regex, keyword)
        }
    }

    /**
     * Shows [reading] of the group [groupId]. PattNG: as [readingFate] decides: not over a newer reading shown, and not
     * when a move of the group was shown that was not settled when the group was read, which the reading would undo on
     * the screen; the group is then shown anew once its moves are settled, see [moveServer], or at once when they are
     * by now. Nor when the search changed while it was filtered: the group is then read and filtered anew.
     */
    private fun updateGroupUi(groupId: String, reading: GroupReading) {
        val filter = uiState.value.searchQuery
        val filteredServers = applyKeywordFilter(reading.servers, filter)
        val state = ServerGroupUiState(
            servers = filteredServers,
            rows = buildServerRows(groupId, filteredServers),
            isFiltered = filter.trim().isNotEmpty()
        )
        val readAgain = synchronized(groupShowLock) {
            val fate = readingFate(
                number = reading.number,
                lastShown = shownReadings.getOrDefault(groupId, 0),
                settledWhenRead = reading.settledMoves,
                shownMoves = shownMoves.getOrDefault(groupId, 0),
                unsettledMoves = unstoredMoves.getOrDefault(groupId, 0),
                filteredAsSearched = filter == uiState.value.searchQuery,
            )
            when (fate) {
                ReadingFate.SHOW -> {
                    shownReadings[groupId] = reading.number
                    mutableServerGroupState(groupId).value = state
                }
                ReadingFate.HOLD_UNTIL_SETTLED -> groupsReadEarly += groupId
                ReadingFate.OVERTAKEN, ReadingFate.READ_AGAIN -> Unit
            }
            fate == ReadingFate.READ_AGAIN
        }
        if (readAgain) viewModelScope.launch { showGroupAnew(groupId) }
    }

    /** PattNG: reads the group [groupId] anew and shows it, see [updateGroupUi]. */
    private suspend fun showGroupAnew(groupId: String) {
        val reading = withContext(ioDispatcher) { loadGroup(groupId) }
        withContext(defaultDispatcher) { updateGroupUi(groupId, reading) }
    }

    private fun buildServerRows(groupId: String, servers: List<ServersCache>): List<ServerRowUiModel> {
        // SaeidNG: "All" and Favorites mix subscriptions, so their rows name
        // the subscription (badge) each config belongs to.
        val subscriptionRemarks = if (groupId.isEmpty() || groupId == AppConfig.FAVORITES_GROUP_ID) {
            servers.asSequence()
                .map { it.profile.subscriptionId }
                .filter { it.isNotEmpty() }
                .distinct()
                .associateWith { subscriptionId ->
                    decodeSubscription(subscriptionId)?.remarks.orEmpty()
                }
        } else {
            emptyMap()
        }
        val speedTestedGuids =
            com.v2ray.ang.handler.ConfigSpeedTest.storedGuidsWithHistory()
        val speedTestScores =
            com.v2ray.ang.handler.ConfigSpeedTest.storedBestScores()
        return servers.map { server ->
            buildServerRowUiModel(
                server = server,
                subscriptionRemarks = subscriptionRemarks[server.profile.subscriptionId].orEmpty(),
                aetherProtocolLabel = aetherProtocolLabel,
                isFavorite = server.guid in favoriteGuidSet,
                // SaeidNG: mark configs that already have speed-test history.
                hasSpeedTestHistory = server.guid in speedTestedGuids,
                speedTestScore = speedTestScores[server.guid],
            )
        }
    }

    private fun resolveSelectedGroup(groups: List<GroupMapItem>): String {
        val current = uiState.value.selectedGroupId
        val resolved = when {
            groups.isEmpty() -> ""
            groups.any { it.id == current } -> current
            // SaeidNG: Favorites stands first but is not where a fresh or
            // invalid selection lands; the first real group is, as before.
            else -> groups.firstOrNull { it.id != AppConfig.FAVORITES_GROUP_ID }?.id
                ?: groups.first().id
        }
        if (resolved != current) {
            setSelectedSubscriptionId(resolved)
        }
        return resolved
    }

    private fun radialPreloadOrder(groups: List<GroupMapItem>, selectedIndex: Int): List<String> {
        if (groups.isEmpty()) return emptyList()
        val result = ArrayList<String>((groups.size - 1).coerceAtLeast(0))
        for (distance in 1 until groups.size) {
            val right = selectedIndex + distance
            val left = selectedIndex - distance
            if (right in groups.indices) result += groups[right].id
            if (left in groups.indices) result += groups[left].id
        }
        return result
    }

    fun setupGroupTab(forceRefresh: Boolean = false): Job {
        setupGroupJob?.cancel()
        preloadJob?.cancel()
        selectedGroupLoadJob?.cancel()

        return viewModelScope.launch(ioDispatcher) {
            try {
                if (forceRefresh) {
                    cacheMutex.withLock {
                        groupDataCache.clear()
                        groupFullyLoaded.clear()
                    }
                    groupFillJobs.values.forEach { it.cancel() }
                    groupFillJobs.clear()
                }
                // SaeidNG: subscriptions in a hidden category get no top tab; they stay in
                // the subscription list, and a selected config among them keeps working
                // (the active-config bar reads its names from storage, see below). The
                // category order drives the tab order (first category's subscriptions
                // first, uncategorized last, "All" at the front), so reordering
                // categories or changing a subscription's category reorders the tabs
                // on the refresh that follows, with the selected group kept by id.
                // SaeidNG: favorites first, re-matched after any update that
                // replaced their guids; the virtual Favorites tab stands at
                // the top alongside the groups, even while still empty, so
                // starring a config has a visible home. Its count is the
                // resolved favorites only.
                val favoriteGuids = dataSource.getFavoriteGuids()
                favoriteGuidSet = favoriteGuids.toSet()
                val tabSubscriptions = SubscriptionCategories.tabSubscriptions(
                    dataSource.getSubscriptionCategories(),
                    getSubscriptions(),
                    dataSource.getHiddenSubscriptionCategories()
                )
                // SaeidNG: alternating light/dark shade per category along
                // the tab bar, so each category's subscriptions read as one
                // block; Favorites and "All" carry no shade (-1).
                val tabShades = SubscriptionCategories.tabCategoryShades(tabSubscriptions)
                val groups = listOf(
                    GroupMapItem(
                        id = AppConfig.FAVORITES_GROUP_ID,
                        remarks = dataSource.getFavoritesGroupName(),
                        serverCount = favoriteGuids.size,
                    )
                ) + tabSubscriptions.mapIndexed { index, subscription ->
                    GroupMapItem(
                        id = subscription.guid,
                        remarks = subscription.subscription.remarks,
                        serverCount = dataSource.getServerCount(subscription.guid),
                        categoryShade = tabShades.getOrElse(index) { -1 },
                    )
                }
                val selectedGroup = resolveSelectedGroup(groups)
                // SaeidNG: the real group on screen is where the star beside
                // search returns to, even if Favorites is reached by swipe.
                if (selectedGroup != AppConfig.FAVORITES_GROUP_ID) {
                    groupBeforeFavorites = selectedGroup
                }
                val validIds = groups.mapTo(HashSet()) { it.id }
                groupUiFlows.keys.removeAll { it !in validIds }
                groupServerFlows.keys.removeAll { it !in validIds }
                groupLoadMutexes.keys.removeAll { it !in validIds }

                val selectedGuid = getSelectServer()
                val (serverRemarks, subscriptionRemarks) =
                    selectedServerNames(selectedGuid, groups)
                _uiState.update {
                    it.copy(
                        groups = groups,
                        selectedGroupId = selectedGroup,
                        selectedGuid = selectedGuid,
                        selectedServerRemarks = serverRemarks,
                        selectedSubscriptionRemarks = subscriptionRemarks,
                        favoriteGuids = favoriteGuids,
                    )
                }
                groups.forEach { mutableServerGroupState(it.id) }
                // SaeidNG: the selected config may live in a hidden category, with no tab:
                // read its group anyway (not shown as a page) so the ping pill has its delay.
                val selectedGroupId = selectedGuid?.let { decodeServerConfig(it)?.subscriptionId }
                if (!selectedGroupId.isNullOrEmpty() && groups.none { it.id == selectedGroupId } &&
                    decodeSubscription(selectedGroupId) != null
                ) {
                    updateGroupUi(selectedGroupId, loadGroupFirstPage(selectedGroupId, forceRefresh))
                }

                if (groups.isEmpty()) {
                    cacheMutex.withLock { groupDataCache.clear() }
                    return@launch
                }

                val selectedServers = loadGroupFirstPage(selectedGroup, forceRefresh)
                updateGroupUi(selectedGroup, selectedServers)

                if (!initialPageReady.isCompleted) {
                    initialPageReady.complete(Unit)
                }

                val selectedIndex =
                    groups.indexOfFirst { it.id == selectedGroup }.coerceAtLeast(0)
                // SaeidNG: only the groups next to the selected one are preloaded; the rest are read on demand, so
                // launch does not decode every subscription first, see [loadGroupFirstPage].
                val preloadOrder = radialPreloadOrder(groups, selectedIndex).take(NEIGHBOR_PRELOAD_COUNT)
                preloadJob = viewModelScope.launch(preloadDispatcher) {
                    preloadOrder.forEach { groupId ->
                        ensureActive()
                        delay(32)
                        val servers = loadGroupFirstPage(groupId, forceRefresh)
                        updateGroupUi(groupId, servers)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to set up group tabs", error)
            } finally {
                if (!initialPageReady.isCompleted) {
                    initialPageReady.complete(Unit)
                }
            }
        }.also { setupGroupJob = it }
    }

    // ---------- Business actions (coroutine-based) ----------
    private fun importClipboardAsync() {
        try {
            val text = Utils.getClipboard(app)
            importBatchConfig(text)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to import config from clipboard", e)
            toastError(R.string.toast_failure)
        }
    }

    private fun shareFullContentAsync(guid: String) {
        launchLoading {
            val result = withContext(ioDispatcher) {
                AngConfigManager.shareFullContent2Clipboard(app, guid)
            }
            if (result == 0) toastSuccess(R.string.toast_success)
            else toastError(R.string.toast_failure)
        }
    }

    private fun importBatchConfig(configText: String) {
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    // SaeidNG: importing while Favorites is on screen goes to
                    // the default group, as from "All"; Favorites holds no
                    // configs of its own to import into.
                    val targetGroupId = uiState.value.selectedGroupId
                        .takeIf { it != AppConfig.FAVORITES_GROUP_ID }.orEmpty()
                    val (count, countSub) = importBatchConfigFromText(
                        configText, targetGroupId, true
                    )
                    when {
                        count > 0 -> {
                            toast(getString(R.string.title_import_config_count, count))
                            setupGroupTab(forceRefresh = true)
                        }

                        countSub > 0 -> setupGroupTab(forceRefresh = true)
                        else -> toastError(R.string.toast_failure)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Failed to import batch config", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    fun updateSubscriptionsOnly(subId: String? = null) {
        SubscriptionUpdateViewModel(app).updateSubscriptionsOnly(
            subId = subId,
            onLoadingStateChanged = { loading -> setLoading(loading) },
            onUpdated = {
                onAction(MainAction.RefreshGroups)
                refreshSelectedGuid()
            }
        )
    }

    private fun exportAllAsync() {
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    val groupId = uiState.value.selectedGroupId
                    if (groupId.isNotEmpty()) {
                        // SaeidNG: waits for the group's background fill, so the export covers every server.
                        awaitGroupFullyLoaded(groupId)
                    }
                    val list = if (groupId.isEmpty() && uiState.value.searchQuery.isEmpty()) {
                        getServerGuidList("")
                    } else {
                        currentServers().map { it.guid }
                    }
                    val ret = shareNonCustomConfigsToClipboard(list)
                    if (ret > 0) {
                        toast(getString(R.string.title_export_config_count, ret))
                    } else {
                        toastError(R.string.toast_failure)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Export failed", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    private fun removeAllServerAsync() {
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    // SaeidNG: waits for the group's background fill, so every server is removed, not only the first page.
                    awaitGroupFullyLoaded(uiState.value.selectedGroupId)
                    val count =
                        if (uiState.value.selectedGroupId == AppConfig.FAVORITES_GROUP_ID) {
                            // SaeidNG: "delete all" in the virtual Favorites
                            // group unstars everything; the configs stay in
                            // their own groups.
                            dataSource.clearFavorites()
                        } else if (uiState.value.selectedGroupId.isEmpty() && uiState.value.searchQuery.isEmpty()) {
                            removeAllServer()
                        } else {
                            // PattNG: what the storage removed, a profile it refused to remove staying.
                            currentServers().count { removeServer(it.guid) }
                        }
                    viewModelScope.launch(ioDispatcher) {
                        cacheMutex.withLock { groupDataCache.clear() }
                    }
                    setupGroupTab(forceRefresh = true)
                    toast(getString(R.string.title_del_config_count, count))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Delete all failed", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    private fun removeDuplicateServerAsync() {
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    // SaeidNG: waits for the group's background fill, so duplicates are found in every server.
                    awaitGroupFullyLoaded(uiState.value.selectedGroupId)
                    // SaeidNG: Favorites holds each config once by guid; its
                    // duplicates are the original groups' to delete, not this
                    // virtual view's.
                    val servers = if (uiState.value.selectedGroupId == AppConfig.FAVORITES_GROUP_ID) {
                        emptyList()
                    } else {
                        currentServers()
                    }
                    val seen = HashSet<ProfileItem>()
                    val duplicates = ArrayList<String>()
                    servers.forEach { server ->
                        val profile = server.profile
                        if (!profile.configType.isComplexType()) {
                            val identity = profile.duplicateIdentity()
                            if (!seen.add(identity)) duplicates += server.guid
                        }
                    }
                    // PattNG: what the storage removed, a profile it refused to remove staying.
                    val removed = duplicates.count { removeServer(it) }
                    setupGroupTab(forceRefresh = true)
                    toast(getString(R.string.title_del_duplicate_config_count, removed))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Delete duplicate failed", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    private fun removeInvalidServerAsync() {
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    // SaeidNG: waits for the group's background fill, so invalid servers are found in every server.
                    awaitGroupFullyLoaded(uiState.value.selectedGroupId)
                    val count = removeInvalidServerInternal()
                    viewModelScope.launch(ioDispatcher) {
                        cacheMutex.withLock { groupDataCache.clear() }
                        setupGroupTab(forceRefresh = true)
                    }
                    toast(getString(R.string.title_del_config_count, count))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Delete invalid failed", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    private fun removeInvalidServerInternal(): Int {
        // SaeidNG: as with duplicates, the virtual Favorites view deletes no
        // underlying config in bulk.
        if (uiState.value.selectedGroupId == AppConfig.FAVORITES_GROUP_ID) return 0
        val visibleServersOnly =
            uiState.value.selectedGroupId.isNotEmpty() || uiState.value.searchQuery.isNotBlank()
        return if (visibleServersOnly) {
            currentServers().sumOf { server ->
                removeInvalidServer(server.guid)
            }
        } else {
            removeInvalidServersInGroup("")
        }
    }

    private fun sortByTestResultsAsync() {
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    sortByTestResultsInternal()
                    cacheMutex.withLock { groupDataCache.clear() }
                    setupGroupTab(forceRefresh = true).join()
                    val selectedGroup = uiState.value.selectedGroupId
                    // PattNG: a GroupReading, only looked at here and not shown, see updateGroupUi
                    val firstServer = loadGroup(selectedGroup).servers.firstOrNull()?.guid
                    if (firstServer != null) {
                        val target = LocateTarget(selectedGroup, firstServer)
                        _uiState.update { it.copy(locateTarget = target) }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Sort by test results failed", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    private fun sortByTestResultsInternal() {
        // SaeidNG: in Favorites the starred order itself is sorted by delay;
        // no subscription list moves.
        if (uiState.value.selectedGroupId == AppConfig.FAVORITES_GROUP_ID) {
            dataSource.sortFavoritesByTestResults()
            return
        }
        val subs = if (uiState.value.selectedGroupId.isEmpty()) {
            getSubsList()
        } else {
            listOf(uiState.value.selectedGroupId)
        }
        subs.forEach { sortByTestResultsForSub(it) }
    }

    /**
     * SaeidNG: toggles keeping subscriptions sorted by best speed-test
     * score (highest first, untested last). The choice persists; turning
     * it on sorts now, and returning from Speed test re-sorts with the
     * new scores. Turning it off leaves the current order as it stands.
     */
    private fun sortBySpeedScoreAsync() {
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    val enabled = !MmkvManager.decodeSettingsBool(
                        AppConfig.PREF_SORT_BY_SPEED_SCORE, false
                    )
                    MmkvManager.encodeSettings(AppConfig.PREF_SORT_BY_SPEED_SCORE, enabled)
                    if (enabled) sortBySpeedScoreInternal()
                    cacheMutex.withLock { groupDataCache.clear() }
                    setupGroupTab(forceRefresh = true).join()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Sort by speed score failed", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    private fun sortBySpeedScoreInternal() {
        if (uiState.value.selectedGroupId == AppConfig.FAVORITES_GROUP_ID) {
            dataSource.sortFavoritesBySpeedScore()
            return
        }
        val subs = if (uiState.value.selectedGroupId.isEmpty()) {
            getSubsList()
        } else {
            listOf(uiState.value.selectedGroupId)
        }
        subs.forEach { dataSource.sortBySpeedScoreForSub(it) }
    }

    fun subscriptionIdChanged(id: String) {
        if (_uiState.value.groups.none { it.id == id }) return
        // SaeidNG: wherever a real group lands on screen — tab tap, pager
        // swipe, or the star's return — it is where the star beside search
        // comes back to from Favorites, see toggleFavoritesView.
        if (id != AppConfig.FAVORITES_GROUP_ID) {
            groupBeforeFavorites = id
        }
        mutableServerGroupState(id)
        if (uiState.value.selectedGroupId != id) {
            setSelectedSubscriptionId(id)
            _uiState.update { it.copy(selectedGroupId = id) }
        }
        selectedGroupLoadJob?.cancel()
        selectedGroupLoadJob = viewModelScope.launch(ioDispatcher) {
            try {
                updateGroupUi(id, loadGroupFirstPage(id))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to load selected group: $id", error)
            }
        }
    }

    /**
     * SaeidNG: the star beside search. From any group it goes to the
     * Favorites view — the Favorites tab itself stands at one end of ~190
     * subscription tabs, far from wherever the pager is — remembering the
     * group on screen; from Favorites (however it was reached: star, tab,
     * or swipe) it returns to the last real group on screen. That group may
     * be gone by then (deleted, or its category hidden), so it is checked
     * against the tabs as they now stand and the first real group takes its
     * place; with no real group at all the star stays in Favorites, whose
     * empty state is still reachable this way.
     */
    fun toggleFavoritesView() {
        val state = uiState.value
        if (state.groups.none { it.id == AppConfig.FAVORITES_GROUP_ID }) return
        if (state.selectedGroupId != AppConfig.FAVORITES_GROUP_ID) {
            if (state.groups.any { it.id == state.selectedGroupId }) {
                groupBeforeFavorites = state.selectedGroupId
            }
            subscriptionIdChanged(AppConfig.FAVORITES_GROUP_ID)
        } else {
            val target = groupBeforeFavorites
                ?.takeIf { previous ->
                    previous != AppConfig.FAVORITES_GROUP_ID &&
                        state.groups.any { it.id == previous }
                }
                ?: state.groups.firstOrNull { it.id != AppConfig.FAVORITES_GROUP_ID }?.id
                ?: return
            subscriptionIdChanged(target)
        }
    }

    fun reloadAllGroups(groupIds: List<String>) {
        reloadJob?.cancel()
        reloadJob = viewModelScope.launch(preloadDispatcher) {
            val selected = uiState.value.selectedGroupId
            val order = buildList {
                if (selected in groupIds) add(selected)
                addAll(groupIds.filter { it != selected })
            }
            order.forEachIndexed { index, groupId ->
                ensureActive()
                if (index > 0) delay(32)
                updateGroupUi(groupId, loadGroup(groupId, forceRefresh = true))
            }
        }
    }

    fun filterConfig(keyword: String) {
        if (keyword == uiState.value.searchQuery) return
        savedStateHandle[SEARCH_QUERY_KEY] = keyword
        _uiState.update { it.copy(searchQuery = keyword) }
        filterJob?.cancel()
        filterJob = viewModelScope.launch(defaultDispatcher) {
            delay(300)
            // PattNG: with how many of each group's moves were settled when it was cached, and the number of the reading it
            // is, see [updateGroupUi].
            val snapshot = cacheMutex.withLock {
                groupDataCache.mapValues { (groupId, servers) ->
                    GroupReading(servers, settledMoves.getOrDefault(groupId, 0), readingNumbers.getOrDefault(groupId, 0))
                }
            }
            ensureActive()
            snapshot.forEach { (groupId, reading) ->
                ensureActive()
                updateGroupUi(groupId, reading)
            }
        }
    }

    fun updateSelectedGuid(guid: String) {
        setSelectServer(guid)
        val (serverRemarks, subscriptionRemarks) =
            selectedServerNames(guid, uiState.value.groups)
        _uiState.update {
            it.copy(
                selectedGuid = guid,
                selectedServerRemarks = serverRemarks,
                selectedSubscriptionRemarks = subscriptionRemarks,
            )
        }
    }

    fun refreshSelectedGuid() {
        val selectedGuid = getSelectServer()
        val (serverRemarks, subscriptionRemarks) =
            selectedServerNames(selectedGuid, uiState.value.groups)
        _uiState.update {
            it.copy(
                selectedGuid = selectedGuid,
                selectedServerRemarks = serverRemarks,
                selectedSubscriptionRemarks = subscriptionRemarks,
            )
        }
    }

    fun removeServerAndRefresh(guid: String) {
        if (guid == uiState.value.selectedGuid) {
            toast(R.string.toast_action_not_allowed)
            return
        }
        viewModelScope.launch(ioDispatcher) {
            // PattNG: a removal the storage refused is told; the list, shown anew, keeps the profile.
            if (!removeServer(guid)) toastError(R.string.toast_failure)
            cacheMutex.withLock { groupDataCache.clear() }
            setupGroupTab(forceRefresh = true).join()
        }
    }

    /**
     * SaeidNG: stars the config [guid] names, or unstars it. The config does
     * not move; it also appears in (or leaves) the virtual Favorites group.
     * Every loaded group's row star follows at once, the Favorites tab count
     * and list are refreshed, and a refusal is told with the list unchanged.
     */
    fun toggleFavorite(guid: String) {
        viewModelScope.launch(ioDispatcher) {
            favoriteToggleMutex.withLock {
                val favorite = guid !in favoriteGuidSet
                if (!dataSource.setFavorite(guid, favorite)) {
                    toastError(R.string.toast_failure)
                    return@withLock
                }
                val favoriteGuids = dataSource.getFavoriteGuids()
                favoriteGuidSet = favoriteGuids.toSet()
                _uiState.update { state ->
                    state.copy(
                        favoriteGuids = favoriteGuids,
                        groups = state.groups.map { group ->
                            if (group.id == AppConfig.FAVORITES_GROUP_ID) {
                                group.copy(serverCount = favoriteGuids.size)
                            } else {
                                group
                            }
                        },
                    )
                }
                groupUiFlows.values.forEach { flow ->
                    flow.update { current ->
                        current.copy(
                            rows = current.rows.map { row ->
                                if (row.guid == guid && row.isFavorite != favorite) {
                                    row.copy(isFavorite = favorite)
                                } else {
                                    row
                                }
                            }
                        )
                    }
                }
                updateGroupUi(
                    AppConfig.FAVORITES_GROUP_ID,
                    loadGroup(AppConfig.FAVORITES_GROUP_ID, forceRefresh = true)
                )
            }
        }
    }

    /**
     * Shows the profile [fromGuid] names where the one [toGuid] names stands, and stores it there; the job storing it,
     * null when nothing moved. PattNG: by the two guids, see [storeMove], even when the screen closes right after. A
     * move the storage refused is told, see [MainUiState.moveRefusal], once, when the group's last move asked for is
     * stored, and the groups are shown anew, as stored, so that the reading comes after every move queued behind the
     * refused one. Not in the list of every group, [groupId] empty, which is no stored list.
     */
    fun moveServer(groupId: String, fromGuid: String, toGuid: String): Job? {
        // SaeidNG: "All" and Favorites are virtual views with no stored list
        // to reorder; favorites order by starred order / sort-by-delay.
        if (groupId.isEmpty() || groupId == AppConfig.FAVORITES_GROUP_ID) return null
        synchronized(groupShowLock) {
            val groupState = mutableServerGroupState(groupId).value
            val servers = groupState.servers.toMutableList()
            val fromPosition = servers.indexOfFirst { it.guid == fromGuid }
            val toPosition = servers.indexOfFirst { it.guid == toGuid }
            if (!servers.moveItem(fromPosition, toPosition)) return null
            val rows = groupState.rows.toMutableList()
            rows.moveItem(fromPosition, toPosition)
            mutableServerGroupState(groupId).value = groupState.copy(servers = servers, rows = rows)
            shownMoves.merge(groupId, 1, Int::plus)
            unstoredMoves.merge(groupId, 1, Int::plus)
        }
        // A drag emits several moves; each is stored once the one before it is, in the order they were made.
        val previousPersistenceJob = serverOrderPersistenceJobs[groupId]
        // PattNG: begun at once, on the main thread the move comes on, and the store kept from cancellation, so that a
        // screen closing right after neither stops it nor keeps it from starting.
        return viewModelScope.launch {
            val moved = withContext(NonCancellable + ioDispatcher) {
                previousPersistenceJob?.join()
                storeMove(groupId, fromGuid, toGuid)
            }
            if (!moved) refusedMoveGroups += groupId
            // PattNG: once the group's last move asked for is settled: a refusal among them told, and the groups read anew;
            // or else a reading held back for them taken anew, see [updateGroupUi].
            val (refused, readEarly) = synchronized(groupShowLock) {
                if (unstoredMoves.merge(groupId, -1, Int::plus) != 0) {
                    false to false
                } else {
                    refusedMoveGroups.remove(groupId) to groupsReadEarly.remove(groupId)
                }
            }
            if (refused) {
                val refusal = moveRefusals.incrementAndGet()
                _uiState.update { it.copy(moveRefusal = refusal) }
                setupGroupTab(forceRefresh = true)
            } else if (readEarly) {
                showGroupAnew(groupId)
            }
        }.also { serverOrderPersistenceJobs[groupId] = it }
    }

    /**
     * PattNG: stores the move of the profile [fromGuid] names to where the one [toGuid] names stands, in the list of
     * [groupId] as stored then, see [moveServerInGroup], so that a profile an update stored, or a removal took
     * away, meanwhile is not undone, and makes it in the group's cached list too, under the group's load lock, see
     * [loadGroup]: a reading of the group comes before the move is stored or after it is cached, so the cached list stays
     * the stored one; and counts it settled, see [settledMoves]; then drops the cached list of every group, whose order
     * it changes. Whether the storage took it.
     */
    private suspend fun storeMove(groupId: String, fromGuid: String, toGuid: String): Boolean =
        groupLoadMutexes.computeIfAbsent(groupId) { Mutex() }.withLock {
            val moved = moveServerInGroup(groupId, fromGuid, toGuid)
            cacheMutex.withLock {
                if (moved) {
                    groupDataCache[groupId]?.toMutableList()?.let { cached ->
                        if (cached.moveItem(cached.indexOfFirst { it.guid == fromGuid }, cached.indexOfFirst { it.guid == toGuid })) {
                            groupDataCache[groupId] = cached
                        }
                    }
                }
                // PattNG: settled, stored or refused: a reading from now on has it as stored, see [updateGroupUi].
                settledMoves.merge(groupId, 1, Int::plus)
            }
            moved
        }.also {
            // Let an in-flight All preload finish before invalidating its old order.
            groupLoadMutexes[""]?.withLock {
                cacheMutex.withLock { groupDataCache.remove("") }
            }
        }

    // ---------- Testing ----------
    fun cancelAllPing() {
        pendingSmartSelect = null
        bulkTestJob?.cancel()
        bulkTestJob = null
        testRequests.cancelBulk()
        testRequests.invalidateCurrent()
        cancelPendingTestResults()
        resetTestStatus()
        cancelAllPingService()
    }

    private fun resetTestStatus() {
        _uiState.update {
            it.copy(
                isTesting = testRequests.isTesting,
                status = if (testRequests.isTesting) MainStatus.Testing
                else if (it.isRunning) MainStatus.Connected else MainStatus.Disconnected
            )
        }
    }

    fun testAllRealPing(onlyTcp: Boolean = false) {
        cancelAllPing()
        val groupId = uiState.value.selectedGroupId
        // SaeidNG: waits for the group's background fill, so the test covers every server, see [awaitGroupFullyLoaded].
        viewModelScope.launch {
            awaitGroupFullyLoaded(groupId)
            val servers = currentServers()
            if (servers.isEmpty()) return@launch
            val serverGuids = servers.map { it.guid }
            mutableServerGroupState(groupId).update { current ->
                current.copy(
                    servers = current.servers.map { server ->
                        if (server.testDelayMillis == 0L) server
                        else server.copy(testDelayMillis = 0L)
                    },
                    rows = current.rows.map { row ->
                        if (row.testDelayMillis == 0L) row
                        else row.copy(testDelayMillis = 0L)
                    }
                )
            }
            val request = testRequests.beginBulk(groupId)
            // SaeidNG: Favorites has no stored list for the test service to
            // read by subscription id, so its guids go explicitly and no
            // subscription is named (its finish-time auto-sort/remove then
            // touches no list either).
            val isFavorites = groupId == AppConfig.FAVORITES_GROUP_ID
            val message = TestServiceMessage(
                key = AppConfig.MSG_MEASURE_CONFIG_START,
                subscriptionId = if (isFavorites) "" else groupId,
                serverGuids = if (isFavorites || uiState.value.searchQuery.isNotEmpty()) {
                    serverGuids
                } else {
                    emptyList()
                },
                onlyTcp = onlyTcp
            )
            _uiState.update {
                it.copy(
                    isTesting = true,
                    status = MainStatus.Testing
                )
            }
            bulkTestJob = viewModelScope.launch {
                withContext(ioDispatcher) {
                    clearAllTestDelayResults(serverGuids)
                    val resetGuids = serverGuids.toHashSet()
                    cacheMutex.withLock {
                        groupDataCache[groupId]?.let { cached ->
                            groupDataCache[groupId] = cached.map { server ->
                                if (server.guid !in resetGuids || server.testDelayMillis == 0L) server
                                else server.copy(testDelayMillis = 0L)
                            }
                        }
                    }
                }
                sendMsg2TestService(message, request.id)
            }
        }
    }

    // SaeidNG: the selected server's name and its subscription's name for the
    // always-visible active-config bar, resolved from storage so the bar stays
    // right when the selected server lives in a group other than the one on
    // screen. Both null when nothing is selected or the profile is gone (e.g. a
    // subscription update replaced it), so the bar shows its no-selection text
    // instead of a stale name. The subscription name comes from the loaded
    // groups when available, else straight from storage (launch, before the
    // groups load).
    private fun selectedServerNames(
        guid: String?,
        groups: List<GroupMapItem>,
    ): Pair<String?, String?> {
        val profile = guid?.let { decodeServerConfig(it) } ?: return null to null
        val groupId = locateProfileGroupId(profile.subscriptionId, groups)
        val subscriptionRemarks = groups.firstOrNull { it.id == groupId }?.remarks
            ?: decodeSubscription(profile.subscriptionId)?.remarks
        return profile.remarks.takeIf { it.isNotBlank() } to
            subscriptionRemarks?.takeIf { it.isNotBlank() }
    }

    // SaeidNG: the group holding the selected server, which may differ from the group
    // on screen — the user can view one group while the selected server lives in
    // another. Both the iOS ping pill and its tap must use this group, not the
    // displayed one, or the pill shows "—" and the tap silently finds nothing.
    internal fun selectedServerGroupId(): String? {
        val guid = uiState.value.selectedGuid ?: return null
        val profile = decodeServerConfig(guid) ?: return null
        // SaeidNG: a selected config in a hidden category has no tab, but its group is
        // still its group for the ping pill and delay recording.
        return locateProfileGroupId(profile.subscriptionId, uiState.value.groups)
            ?: profile.subscriptionId.takeIf { it.isNotEmpty() && decodeSubscription(it) != null }
    }

    // SaeidNG: tests only the selected server's delay through the test service, the
    // same path that fills the per-server delays the iOS connection bar's ping pill
    // shows. Unlike [testCurrentServerRealPing], which measures through the running
    // service and does nothing while disconnected, this works while the service is
    // stopped — the pill is tappable exactly then, so a tap must start a test.
    fun testSelectedServerDelay() {
        cancelAllPing()
        val selectedGuid = uiState.value.selectedGuid ?: return
        // SaeidNG: the selected server may live in a group other than the one on
        // screen (the user can view CUSTOM while the selected server is in all_ZE2).
        // The old code used the displayed group, so when they differed the lookup
        // below found nothing and the tap silently did nothing.
        val groupId = selectedServerGroupId() ?: return
        // SaeidNG: read the server's own group (the preload pattern), so its row
        // exists before its delay is reset even when that group is not on screen,
        // then wait for its background fill, see [awaitGroupFullyLoaded].
        viewModelScope.launch {
            updateGroupUi(groupId, loadGroupFirstPage(groupId))
            awaitGroupFullyLoaded(groupId)
            val servers = mutableServerGroupState(groupId).value.servers
            if (servers.none { it.guid == selectedGuid }) return@launch
            // SaeidNG: reset only the selected server's delay, so the pill shows "—"
            // while its test runs; the rest of the group's delays stay as measured.
            mutableServerGroupState(groupId).update { current ->
                current.copy(
                    servers = current.servers.map { server ->
                        if (server.guid != selectedGuid || server.testDelayMillis == 0L) server
                        else server.copy(testDelayMillis = 0L)
                    },
                    rows = current.rows.map { row ->
                        if (row.guid != selectedGuid || row.testDelayMillis == 0L) row
                        else row.copy(testDelayMillis = 0L)
                    }
                )
            }
            val request = testRequests.beginBulk(groupId)
            val message = TestServiceMessage(
                key = AppConfig.MSG_MEASURE_CONFIG_START,
                subscriptionId = groupId,
                serverGuids = listOf(selectedGuid)
            )
            _uiState.update {
                it.copy(
                    isTesting = true,
                    status = MainStatus.Testing
                )
            }
            bulkTestJob = viewModelScope.launch {
                withContext(ioDispatcher) {
                    clearAllTestDelayResults(listOf(selectedGuid))
                    cacheMutex.withLock {
                        groupDataCache[groupId]?.let { cached ->
                            groupDataCache[groupId] = cached.map { server ->
                                if (server.guid != selectedGuid || server.testDelayMillis == 0L) server
                                else server.copy(testDelayMillis = 0L)
                            }
                        }
                    }
                }
                sendMsg2TestService(message, request.id)
            }
        }
    }

    private fun cancelPendingTestResults() {
        testResultFlushJob?.cancel()
        testResultFlushJob = null
        pendingTestResults.clear()
    }

    fun testCurrentServerRealPing() {
        if (!uiState.value.isRunning) return
        val requestId = testRequests.beginCurrent()
        _uiState.update { it.copy(isTesting = true, status = MainStatus.Testing) }
        testCurrentServerRealPingService(requestId)
    }

    // SaeidNG: stores a connected real-ping result the way the test-service
    // results are stored, so the iOS ping pill shows it: the selected server's
    // own group state (what the pill reads now), the group cache, and the
    // persisted delay (what a later group read shows). A failed test stores the
    // negative delay, which the pill shows in red; the second reply to the same
    // request carries the same delay, so storing it again changes nothing.
    private fun recordCurrentServerDelay(delayMillis: Long) {
        val guid = uiState.value.selectedGuid ?: return
        if (selectedServerGroupId() == null) return
        val updates = mapOf(guid to delayMillis)
        // SaeidNG: every group showing the config (its own, "All", Favorites)
        // takes the result, as in flushPendingTestResults.
        groupUiFlows.values.forEach { flow ->
            flow.update { current ->
                current.copy(
                    servers = applyTestDelayResults(current.servers, updates),
                    rows = applyTestDelayResultsToRows(current.rows, updates),
                )
            }
        }
        viewModelScope.launch(ioDispatcher) {
            dataSource.recordServerTestDelay(guid, delayMillis)
            cacheMutex.withLock {
                groupDataCache.keys.forEach { groupId ->
                    groupDataCache[groupId]?.let { cached ->
                        groupDataCache[groupId] = applyTestDelayResults(cached, updates)
                    }
                }
            }
        }
    }

    private fun onTestsFinished(requestId: String, cancelled: Boolean = false) {
        if (testRequests.completeBulk(requestId) == null) return
        // The service may have saved results that the UI hasn't flushed yet.
        if (cancelled) cancelPendingTestResults()
        resetTestStatus()
        // SaeidNG: a smart-select test just finished: pick and connect.
        pendingSmartSelect?.takeIf { it.requestId == requestId }?.let { pending ->
            pendingSmartSelect = null
            finishSmartSelect(pending)
        }
        viewModelScope.launch(ioDispatcher) {
            cacheMutex.withLock { groupDataCache.clear() }
            reloadAllGroups(_uiState.value.groups.map { it.id })
        }
    }


    // ---------- SaeidNG: smart auto-select, Iran preset, auto-fallback ----------

    /**
     * SaeidNG: health-scores the current group from stored delays and
     * protocol family (diagnostics verdicts deprioritize suspected
     * families), real-tests the best candidates through the existing delay
     * test service, then selects the winner and asks the screen to connect.
     * Stopping the test cancels the selection; partial results stay stored.
     */
    fun smartSelect() {
        cancelAllPing()
        val groupId = uiState.value.selectedGroupId
        viewModelScope.launch {
            awaitGroupFullyLoaded(groupId)
            val servers = currentServers()
            if (servers.isEmpty()) {
                toast(R.string.smart_select_none)
                return@launch
            }
            val lastWinner = lastSmartWinner()
            val candidates = servers.map { server ->
                SmartSelect.Candidate(
                    guid = server.guid,
                    delayMillis = server.testDelayMillis,
                    family = SmartSelect.familyOf(server.profile),
                    isLastWinner = server.guid == lastWinner
                )
            }
            val ranked = SmartSelect.rank(
                candidates,
                udpSuspected = MmkvManager.decodeSettingsBool(AppConfig.PREF_DIAG_UDP_SUSPECTED, false),
                plainSuspected = MmkvManager.decodeSettingsBool(AppConfig.PREF_DIAG_PLAIN_SUSPECTED, false),
                limit = 15
            )
            val guids = ranked.map { it.guid }
            val request = testRequests.beginBulk(groupId)
            pendingSmartSelect = PendingSmartSelect(
                requestId = request.id,
                candidates = ranked,
                remarksByGuid = servers.associate { it.guid to it.profile.remarks }
            )
            _uiState.update { it.copy(isTesting = true, status = MainStatus.Testing) }
            toast(R.string.smart_select_testing)
            val message = TestServiceMessage(
                key = AppConfig.MSG_MEASURE_CONFIG_START,
                // SaeidNG: as in testAllRealPing, Favorites names no subscription.
                subscriptionId = if (groupId == AppConfig.FAVORITES_GROUP_ID) "" else groupId,
                serverGuids = guids
            )
            bulkTestJob = viewModelScope.launch {
                withContext(ioDispatcher) { clearAllTestDelayResults(guids) }
                sendMsg2TestService(message, request.id)
            }
        }
    }

    private fun finishSmartSelect(pending: PendingSmartSelect) {
        viewModelScope.launch(ioDispatcher) {
            val measured = pending.candidates.map { candidate ->
                candidate.copy(
                    delayMillis = decodeAffiliationInfo(candidate.guid)?.testDelayMillis ?: 0L
                )
            }
            val winner = SmartSelect.winner(
                measured,
                udpSuspected = MmkvManager.decodeSettingsBool(AppConfig.PREF_DIAG_UDP_SUSPECTED, false),
                plainSuspected = MmkvManager.decodeSettingsBool(AppConfig.PREF_DIAG_PLAIN_SUSPECTED, false)
            )
            withContext(Dispatchers.Main) {
                if (winner == null) {
                    toast(R.string.smart_select_none)
                } else {
                    updateSelectedGuid(winner.guid)
                    rememberSmartWinner(winner.guid)
                    toast(
                        getString(
                            R.string.smart_select_done,
                            pending.remarksByGuid[winner.guid].orEmpty(),
                            winner.delayMillis
                        )
                    )
                    _connectRequests.update { it + 1 }
                }
            }
        }
    }

    /** SaeidNG: per-network memory of the last smart-select winner. */
    private fun networkKey(): String {
        val connectivity = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val capabilities = connectivity?.activeNetwork?.let { connectivity.getNetworkCapabilities(it) }
        val type = when {
            capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "wifi"
            capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "cell"
            capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "eth"
            else -> "other"
        }
        val ssid = try {
            val wifi = app.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wifi?.connectionInfo?.ssid?.trim('"')?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
        } catch (e: Exception) {
            null
        }
        val raw = if (ssid != null) "$type:$ssid" else type
        val hash = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return hash.take(16)
    }

    private fun lastSmartWinner(): String? =
        MmkvManager.decodeSettingsString(AppConfig.PREF_SMART_WINNER_PREFIX + networkKey())

    private fun rememberSmartWinner(guid: String) {
        MmkvManager.encodeSettings(AppConfig.PREF_SMART_WINNER_PREFIX + networkKey(), guid)
    }

    /**
     * SaeidNG: cycle the Iran preset own → iran → global → own; a running
     * tunnel restarts to apply it. The toast names the mode just entered,
     * including «روتینگ خودم» when the user's own rules take over again.
     */
    fun toggleIranPreset() {
        val mode = IranPreset.next(SettingsManager.getIranPresetMode())
        SettingsManager.setIranPresetMode(mode)
        toast(
            when (mode) {
                IranPreset.MODE_IRAN -> R.string.toast_iran_preset_on
                IranPreset.MODE_GLOBAL -> R.string.toast_iran_preset_off
                else -> R.string.toast_iran_preset_own
            }
        )
        if (uiState.value.isRunning) _connectRequests.update { it + 1 }
    }

    /**
     * SaeidNG: while connected and enabled, fetch through the local proxy
     * every minute; after two failures in a row switch to the next best
     * server of the current group and reconnect, with a five-minute
     * cooldown so a bad network cannot make it flap.
     */
    private fun startAutoFallbackIfEnabled() {
        if (!MmkvManager.decodeSettingsBool(AppConfig.PREF_AUTO_FALLBACK_ENABLED, false)) return
        if (autoFallbackJob?.isActive == true) return
        autoFallbackJob = viewModelScope.launch {
            var failures = 0
            while (uiState.value.isRunning) {
                delay(60_000)
                if (!uiState.value.isRunning || uiState.value.isTesting) continue
                val ok = withContext(ioDispatcher) {
                    HttpUtil.getUrlContent(
                        UrlContentRequest(
                            url = SettingsManager.getDelayTestUrl(),
                            timeout = 8000,
                            httpPort = SettingsManager.getHttpPort(),
                            proxyUsername = SettingsManager.getSocksUsername(),
                            proxyPassword = SettingsManager.getSocksPassword()
                        )
                    ) != null
                }
                if (ok) {
                    failures = 0
                    continue
                }
                failures++
                if (failures < 2 || System.currentTimeMillis() < autoFallbackCooldownUntil) continue
                failures = 0
                autoFallbackCooldownUntil = System.currentTimeMillis() + 5 * 60_000
                switchToNextBest()
            }
        }
    }

    private fun stopAutoFallback() {
        autoFallbackJob?.cancel()
        autoFallbackJob = null
    }

    private fun switchToNextBest() {
        val selected = uiState.value.selectedGuid
        val candidates = currentServers()
            .filter { it.guid != selected }
            .map { server ->
                SmartSelect.Candidate(
                    guid = server.guid,
                    delayMillis = server.testDelayMillis,
                    family = SmartSelect.familyOf(server.profile)
                )
            }
        val next = SmartSelect.winner(candidates)
            ?: SmartSelect.rank(candidates, limit = 1).firstOrNull()
            ?: return
        LogUtil.w(AppConfig.TAG, "Auto-fallback: switching server after repeated health-check failures")
        updateSelectedGuid(next.guid)
        rememberSmartWinner(next.guid)
        toast(R.string.toast_auto_fallback_switched)
        _connectRequests.update { it + 1 }
    }

    fun triggerLocateSelectedServer() {
        viewModelScope.launch(ioDispatcher) {
            val selected = getSelectServer() ?: return@launch
            val profile = decodeServerConfig(selected) ?: return@launch
            val groupId = locateProfileGroupId(profile.subscriptionId, uiState.value.groups)
                // SaeidNG: its own tab is hidden, but a starred config can
                // still be jumped to in Favorites.
                ?: AppConfig.FAVORITES_GROUP_ID.takeIf { selected in favoriteGuidSet }
            if (groupId == null) {
                // SaeidNG: no tab to jump to when its category is hidden; say so instead
                // of silently doing nothing. The config itself keeps working.
                val category = decodeSubscription(profile.subscriptionId)?.category
                if (SubscriptionCategories.isHidden(dataSource.getHiddenSubscriptionCategories(), category)) {
                    toast(R.string.toast_category_hidden)
                }
                return@launch
            }
            updateGroupUi(groupId, loadGroup(groupId))
            // SaeidNG: a jump to a real group is where the star beside search
            // returns to; a jump into Favorites keeps the group it came from.
            if (groupId != AppConfig.FAVORITES_GROUP_ID) {
                groupBeforeFavorites = groupId
            } else if (_uiState.value.selectedGroupId != AppConfig.FAVORITES_GROUP_ID &&
                _uiState.value.groups.any { it.id == _uiState.value.selectedGroupId }
            ) {
                groupBeforeFavorites = _uiState.value.selectedGroupId
            }
            if (_uiState.value.selectedGroupId != groupId) {
                setSelectedSubscriptionId(groupId)
            }
            val target = LocateTarget(groupId, selected)
            _uiState.update {
                it.copy(selectedGroupId = groupId, locateTarget = target)
            }
        }
    }

    private fun consumeLocateTarget(target: LocateTarget) {
        _uiState.update { state ->
            if (state.locateTarget == target) state.copy(locateTarget = null) else state
        }
    }

    // ---------- Running state ----------
    private fun updateRunningState(running: Boolean, clearTestingText: Boolean = true) {
        if (!running || clearTestingText) testRequests.invalidateCurrent()
        // SaeidNG: auto-fallback watches only while connected.
        if (running) startAutoFallbackIfEnabled() else stopAutoFallback()
        _uiState.update { state ->
            state.copy(
                isRunning = running,
                isTesting = testRequests.isTesting,
                status = runningStatus(state.status, state.isRunning, running, clearTestingText)
            )
        }
    }

    override fun onCleared() {
        setupGroupJob?.cancel()
        preloadJob?.cancel()
        selectedGroupLoadJob?.cancel()
        reloadJob?.cancel()
        filterJob?.cancel()
        groupFillJobs.values.forEach { it.cancel() }
        stopAutoFallback()
        cancelAllPing()
        dataSource.close()
        super.onCleared()
    }

    // ---------- Encapsulated Storage Helpers ----------
    // PattNG: through [dataSource], which a test replaces, see MainViewModelServersChangedTest.
    private fun getSelectedSubscriptionId(): String =
        dataSource.getSelectedSubscriptionId()

    private fun setSelectedSubscriptionId(id: String) {
        dataSource.setSelectedSubscriptionId(id)
    }

    private fun getSelectServer(): String? =
        dataSource.getSelectServer()

    private fun setSelectServer(guid: String) {
        dataSource.setSelectServer(guid)
    }

    private fun getConfirmRemove(): Boolean =
        dataSource.getConfirmRemove()

    private fun getDoubleColumnDisplay(): Boolean =
        dataSource.getDoubleColumnDisplay()

    private fun decodeServerConfig(guid: String): ProfileItem? =
        dataSource.decodeServerConfig(guid)

    private fun decodeAffiliationInfo(guid: String): ServerAffiliationInfo? =
        dataSource.decodeAffiliationInfo(guid)

    private fun decodeSubscription(id: String) =
        dataSource.getSubscriptionItem(id)

    /** PattNG: false when the storage refused it, which leaves the profile as it was. */
    private fun removeServer(guid: String): Boolean =
        dataSource.removeServer(guid)

    private fun removeAllServer(): Int =
        dataSource.removeAllServer()

    private fun removeInvalidServer(guid: String): Int =
        dataSource.removeInvalidServerByGuid(guid)

    /**
     * PattNG: moves the profile [fromGuid] names to where the one [toGuid] names stands in the stored list of [groupId];
     * false when the storage refused it, which leaves the list as it was.
     */
    private fun moveServerInGroup(groupId: String, fromGuid: String, toGuid: String): Boolean =
        dataSource.moveServer(groupId, fromGuid, toGuid)

    private fun clearAllTestDelayResults(guids: List<String>) =
        dataSource.clearAllTestDelayResults(guids)

    private fun getSubsList(): List<String> =
        dataSource.getSubsList()

    private fun initAssets() {
        dataSource.initAssets()
    }

    private fun syncSubscriptions() {
        dataSource.syncSubscriptions()
    }

    private fun getSubscriptions(): List<SubscriptionCache> =
        dataSource.getSubscriptions()

    private fun getServerGuidList(groupId: String): List<String> =
        dataSource.getServerGuidList(groupId)

    private fun removeInvalidServersInGroup(groupId: String): Int =
        dataSource.removeInvalidServersInGroup(groupId)

    private fun sortByTestResultsForSub(subId: String) {
        dataSource.sortByTestResultsForSub(subId)
    }

    private suspend fun importBatchConfigFromText(
        server: String?,
        subscriptionId: String,
        updateUI: Boolean
    ): Pair<Int, Int> = dataSource.importBatchConfig(server, subscriptionId, updateUI)


    private fun shareNonCustomConfigsToClipboard(guids: List<String>): Int =
        dataSource.shareNonCustomConfigsToClipboard(guids)

    private fun share2QRCode(guid: String): Bitmap? =
        dataSource.share2QRCode(guid)

    private fun sendMsg2TestService(msg: TestServiceMessage, requestId: String? = null) {
        dataSource.sendMsg2TestService(msg, requestId)
    }

    private fun cancelAllPingService() {
        dataSource.cancelAllPing()
    }

    /** PattNG: the items of the string array [resId], as the app's language has them. */
    private fun getStringArray(resId: Int): List<String> =
        dataSource.getStringArray(resId)

    /** PattNG: asks the service for its state, see [MainDataSource.queryServiceState]. */
    private fun queryServiceState() {
        dataSource.queryServiceState()
    }

    /** PattNG: a test nobody took is told as cancelled, and as a service that is not running, see MainRepository. */
    private fun testCurrentServerRealPingService(requestId: String) {
        dataSource.testCurrentServerRealPing(requestId)
    }

    // ---------- Factory ----------
    class Factory(private val application: Application) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
            if (modelClass.isAssignableFrom(MainViewModel::class.java)) {
                return MainViewModel(application, extras.createSavedStateHandle()) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class")
        }
    }

    /** PattNG: what becomes of a reading of a group, see [readingFate]. */
    internal enum class ReadingFate { SHOW, OVERTAKEN, HOLD_UNTIL_SETTLED, READ_AGAIN }

    companion object {
        private const val SEARCH_QUERY_KEY = "main_search_query"
        private const val GROUP_BEFORE_FAVORITES_KEY = "main_group_before_favorites"
        private const val TEST_RESULT_FLUSH_INTERVAL_MS = 500L

        /**
         * SaeidNG: the servers of a group shown at once, so a large group is usable before the rest is read, see
         * [loadGroupFirstPage].
         */
        private const val FIRST_PAGE_SIZE = 50

        /** SaeidNG: the groups preloaded around the selected one at launch, see [setupGroupTab]. */
        private const val NEIGHBOR_PRELOAD_COUNT = 2

        /**
         * PattNG: what becomes of a reading of a group numbered [number] when the one shown last is [lastShown], taken
         * when [settledWhenRead] of the group's moves were settled, now that [shownMoves] were shown and [unsettledMoves]
         * of them are not settled yet, and filtered as the search stands now or not, [filteredAsSearched]: one older than
         * the one shown is not shown over it; one that a move shown since it was taken overtook waits until the group's
         * moves are settled, or, when they are by now, is taken anew, as one filtered for a search changed since is;
         * else it is shown.
         */
        internal fun readingFate(
            number: Int,
            lastShown: Int,
            settledWhenRead: Int,
            shownMoves: Int,
            unsettledMoves: Int,
            filteredAsSearched: Boolean,
        ): ReadingFate =
            when {
                number < lastShown -> ReadingFate.OVERTAKEN
                settledWhenRead < shownMoves && unsettledMoves > 0 -> ReadingFate.HOLD_UNTIL_SETTLED
                settledWhenRead < shownMoves || !filteredAsSearched -> ReadingFate.READ_AGAIN
                else -> ReadingFate.SHOW
            }

        /**
         * The status after a running or stopped signal. A test text survives a repeated signal
         * that changes nothing, but a connecting status does not: the daemon repeats the
         * connecting signal right after a running one whenever the tunnel is still on its way.
         */
        internal fun runningStatus(
            current: MainStatus,
            wasRunning: Boolean,
            running: Boolean,
            clearTestingText: Boolean,
        ): MainStatus =
            if (!clearTestingText && wasRunning == running && current !is MainStatus.Connecting) current
            else if (running) MainStatus.Connected else MainStatus.Disconnected
    }
}
