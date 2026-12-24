package com.v2ray.ang.vm

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.extension.moveItem
import com.v2ray.ang.handler.SubscriptionCategories
import com.v2ray.ang.util.QRCodeDecoder
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

class SubscriptionsViewModel(
    application: Application,
    private val source: SubscriptionListSource,
) : BaseViewModel(application) {

    companion object {
        /** PattNG: the list over the stored subscriptions; it reads them when the screen asks, see [reloadInBackground]. */
        internal val deferredLoadFactory = viewModelFactory {
            initializer { SubscriptionsViewModel(checkNotNull(this[APPLICATION_KEY]), SubEditRepository()) }
        }
    }

    private var qrCodeJob: Job? = null
    private val _qrCode = MutableStateFlow<Bitmap?>(null)
    internal val qrCode = _qrCode.asStateFlow()
    private val subscriptions: MutableList<SubscriptionCache> = mutableListOf()

    private val _subsFlow = MutableStateFlow(subscriptions.toList())
    val subsFlow: StateFlow<List<SubscriptionCache>> = _subsFlow.asStateFlow()

    /** SaeidNG: the categories the user created, in the user's order, read with the subscriptions, see [reload]. */
    private val _categoriesFlow = MutableStateFlow<List<String>>(emptyList())
    val categoriesFlow: StateFlow<List<String>> = _categoriesFlow.asStateFlow()

    /** SaeidNG: categories hidden from the main screen's top tabs, read with the subscriptions. */
    private val _hiddenCategoriesFlow = MutableStateFlow<List<String>>(emptyList())
    val hiddenCategoriesFlow: StateFlow<List<String>> = _hiddenCategoriesFlow.asStateFlow()

    /** SaeidNG: categories collapsed in this list ("" = uncategorized), read with the subscriptions. */
    private val _collapsedCategoriesFlow = MutableStateFlow<List<String>>(emptyList())
    val collapsedCategoriesFlow: StateFlow<List<String>> = _collapsedCategoriesFlow.asStateFlow()

    /** PattNG: whether a delete is confirmed first, as the settings have it, read with the subscriptions, see [reload]. */
    private val _confirmRemove = MutableStateFlow(false)
    val confirmRemove: StateFlow<Boolean> = _confirmRemove.asStateFlow()

    /**
     * PattNG: a change the list asked for that the storage refused, still to be told once, by a number of its own, so that
     * a refusal set again right after the last one was told is told too; null when none, see [onRefusalShown]. The list
     * shows the subscriptions as stored by then.
     */
    private val _refused = MutableStateFlow<Int?>(null)
    val refused: StateFlow<Int?> = _refused.asStateFlow()

    /** PattNG: the number the last refusal got, see [refused]. */
    private val refusals = AtomicInteger()

    /** PattNG: the reads and writes of the stored subscriptions, off the main thread, one at a time, in the order asked for. */
    private val storage = Mutex()

    /** PattNG: the reading of the subscriptions the screen asked for last, see [reload]. */
    private var reloadJob: Job? = null

    /** PattNG: how many changes the list has asked for, so that a reading one of them overtook is not shown, see [reload]. */
    private var changes = 0

    /** PattNG: the writes asked for and not done yet, counted on the main thread, see [store]. */
    private var pendingWrites = 0

    /** PattNG: whether the screen is out of sight, see [onScreenHidden]. */
    private var hidden = false

    /** PattNG: whether a delete or a move stored while the screen was out of sight is still to be told, see [store]. */
    private var groupsChangedWhileHidden = false

    fun getAll(): List<SubscriptionCache> = subscriptions.toList()

    /** Reads the subscriptions anew and shows them, see [reloadInBackground]. */
    fun reload() {
        reloadInBackground()
    }

    /**
     * Reads the subscriptions anew and shows them. Gives the reading, done once they are shown or a later reading
     * replaced it. PattNG: off the main thread, once what the list asked to store before is stored, with whether a delete
     * is confirmed first; a reload a later one replaces stops. A change asked for while it runs is shown, and stored
     * after this reading: the list is read again once it is, rather than this reading shown.
     */
    internal fun reloadInBackground(): Job {
        reloadJob?.cancel()
        var asked = changes
        return viewModelScope.launch {
            suspend fun readAll() = storage.withLock {
                Triple(source.loadSubscriptions(), source.confirmsRemove(), source.loadCategories()) to
                    (source.loadHiddenCategories() to source.loadCollapsedCategories())
            }
            var read = readAll()
            // The writes of the changes asked for meanwhile wait for the storage, and have it before the next reading.
            while (changes != asked) {
                asked = changes
                read = readAll()
            }
            val (loaded, confirm, categories) = read.first
            _categoriesFlow.value = categories
            _hiddenCategoriesFlow.value = read.second.first
            _collapsedCategoriesFlow.value = read.second.second
            _confirmRemove.value = confirm
            subscriptions.clear()
            subscriptions.addAll(loaded)
            _subsFlow.value = subscriptions.toList()
        }.also { reloadJob = it }
    }

    /** As [removeInBackground]; whether the list showed the subscription. */
    fun remove(subId: String): Boolean {
        if (subscriptions.none { it.guid == subId }) return false
        removeInBackground(subId)
        return true
    }

    /**
     * Deletes the subscription [subId] names, with its profiles: shown gone at once, and stored so, by its key, even when
     * the screen closes right after; the write, done once it is stored. PattNG: a delete the storage refused is told,
     * see [refused], and the write is done once the subscriptions are read anew.
     */
    internal fun removeInBackground(subId: String): Job {
        if (!subscriptions.removeAll { it.guid == subId }) return Job().apply { complete() }
        changes++
        _subsFlow.value = subscriptions.toList()
        return store(changesGroups = true) { source.deleteSubscription(subId) }
    }

    /**
     * Turns the subscription [subId] names on or off: shown at once, and stored so, by its key, on the subscription as
     * stored then, so that what an update wrote meanwhile, as its update time, stays. PattNG: a change the storage
     * refused is told, see [refused].
     */
    fun setEnabled(subId: String, enabled: Boolean) {
        val index = subscriptions.indexOfFirst { it.guid == subId }
        if (index < 0) return
        changes++
        val shown = subscriptions[index]
        subscriptions[index] = shown.copy(subscription = shown.subscription.copy(enabled = enabled))
        _subsFlow.value = subscriptions.toList()
        store(changesGroups = false) { source.setSubscriptionEnabled(subId, enabled) }
    }

    /**
     * SaeidNG: puts the subscription [subId] names into [category] (null = uncategorized), shown at once and
     * stored so, creating the category when it is new. A change the storage refused is told, see [refused].
     */
    fun setCategory(subId: String, category: String?) {
        val index = subscriptions.indexOfFirst { it.guid == subId }
        if (index < 0) return
        val normalized = SubscriptionCategories.normalize(category)
        val shown = subscriptions[index]
        if (shown.subscription.category == normalized) return
        changes++
        _categoriesFlow.value = SubscriptionCategories.add(_categoriesFlow.value, normalized)
        val stored = normalized?.let { name ->
            _categoriesFlow.value.firstOrNull { it.equals(name, ignoreCase = true) } ?: name
        }
        subscriptions[index] = shown.copy(subscription = shown.subscription.copy(category = stored))
        _subsFlow.value = subscriptions.toList()
        // SaeidNG: the category decides where the subscription's tab stands, so the main
        // screen is told even when this write lands after the list has closed.
        store(changesGroups = true) { source.setSubscriptionCategory(subId, stored) }
    }

    /** SaeidNG: creates the empty category [name] names, shown at once and stored so. */
    fun createCategory(name: String) {
        val normalized = SubscriptionCategories.normalize(name) ?: return
        if (SubscriptionCategories.contains(_categoriesFlow.value, normalized)) return
        changes++
        _categoriesFlow.value = _categoriesFlow.value + normalized
        store(changesGroups = false) { source.createCategory(normalized) }
    }

    /** SaeidNG: renames the category [old] to [new], its subscriptions following, shown at once and stored so. */
    fun renameCategory(old: String, new: String) {
        val normalized = SubscriptionCategories.normalize(new) ?: return
        val renamed = SubscriptionCategories.rename(_categoriesFlow.value, old, normalized)
        // Refused only when another created category already has the new name; a category found only on
        // subscriptions (as a restored backup could hold) renames on them and joins the created list.
        if (renamed == _categoriesFlow.value && normalized != old &&
            SubscriptionCategories.contains(_categoriesFlow.value, normalized)
        ) return
        val shown = if (old in renamed) renamed else SubscriptionCategories.add(renamed, normalized)
        changes++
        _categoriesFlow.value = shown
        _hiddenCategoriesFlow.value = _hiddenCategoriesFlow.value.map { if (it == old) normalized else it }
        _collapsedCategoriesFlow.value = _collapsedCategoriesFlow.value.map { if (it == old) normalized else it }
        subscriptions.replaceAll {
            if (it.subscription.category == old) it.copy(subscription = it.subscription.copy(category = normalized)) else it
        }
        _subsFlow.value = subscriptions.toList()
        store(changesGroups = false) { source.renameCategory(old, normalized) }
    }

    /**
     * SaeidNG: deletes the category [name], shown at once and stored so; its subscriptions become uncategorized,
     * none is deleted.
     */
    fun deleteCategory(name: String) {
        changes++
        _categoriesFlow.value = SubscriptionCategories.remove(_categoriesFlow.value, name)
        _hiddenCategoriesFlow.value = _hiddenCategoriesFlow.value - name
        _collapsedCategoriesFlow.value = _collapsedCategoriesFlow.value - name
        subscriptions.replaceAll {
            if (it.subscription.category == name) it.copy(subscription = it.subscription.copy(category = null)) else it
        }
        _subsFlow.value = subscriptions.toList()
        // SaeidNG: its subscriptions become uncategorized, so their tabs move to the end.
        store(changesGroups = true) { source.deleteCategory(name) }
    }

    /**
     * SaeidNG: moves the category [name] one place [delta] (-1 = up, +1 = down) among the named
     * categories as the list shows them, shown at once and stored so; the uncategorized section
     * is not a category and always stays last. A category found only on subscriptions joins the
     * stored list at its shown place. Nothing at either end. A refusal is told, see [refused].
     */
    fun moveCategory(name: String, delta: Int) {
        val shown = SubscriptionCategories.orderedNames(_categoriesFlow.value, subscriptions)
        val moved = SubscriptionCategories.move(shown, name, delta)
        if (moved == shown) return
        changes++
        _categoriesFlow.value = moved
        // SaeidNG: the category order is the top tab order, so the main screen is told
        // even when this write lands after the list has closed.
        store(changesGroups = true) { source.saveCategoryOrder(moved) }
    }

    /**
     * SaeidNG: hides the category [name] from the main screen's top tabs, or shows it again,
     * shown at once and stored so. Its subscriptions stay in this list either way.
     */
    fun setCategoryHidden(name: String, hidden: Boolean) {
        val updated = SubscriptionCategories.withHidden(_hiddenCategoriesFlow.value, name, hidden)
        if (updated == _hiddenCategoriesFlow.value) return
        changes++
        _hiddenCategoriesFlow.value = updated
        // Hiding also collapses the section here, showing expands it (storage does the same).
        _collapsedCategoriesFlow.value =
            SubscriptionCategories.withCollapsed(_collapsedCategoriesFlow.value, name, collapse = hidden)
        store(changesGroups = true) { source.setCategoryHidden(name, hidden) }
    }

    /**
     * SaeidNG: collapses the category [name] in this list, or expands it (null = the
     * uncategorized section), shown at once and stored so, across visits and restarts.
     */
    fun setCategoryCollapsed(name: String?, collapsed: Boolean) {
        val updated = SubscriptionCategories.withCollapsed(_collapsedCategoriesFlow.value, name, collapsed)
        if (updated == _collapsedCategoriesFlow.value) return
        changes++
        _collapsedCategoriesFlow.value = updated
        store(changesGroups = false) { source.setCategoryCollapsed(name, collapsed) }
    }

    internal fun shareQRCode(url: String) {
        dismissQRCode()
        qrCodeJob = viewModelScope.launch {
            val bitmap = withContext(Dispatchers.Default) { QRCodeDecoder.createQRCode(url) }
            if (bitmap == null) toastError(R.string.toast_failure)
            _qrCode.value = bitmap
        }
    }

    fun shareClipboard(url: String) {
        Utils.setClipboard(app, url)
        toastSuccess(R.string.toast_success)
    }

    internal fun dismissQRCode() {
        qrCodeJob?.cancel()
        qrCodeJob = null
        _qrCode.value = null
    }

    /**
     * Shows the subscription [fromId] names where the one [toId] names stands, and stores it there by their keys as well,
     * so that a subscription another writer listed meanwhile, as an import, is not written out of the list. PattNG: a
     * move the storage refused is told, see [refused].
     */
    internal fun moveById(fromId: String, toId: String) {
        // SaeidNG: reordering stays inside one category; dragging onto another category's
        // subscription moves nothing (changing category is the chip / "Set category" menu).
        val from = subscriptions.firstOrNull { it.guid == fromId } ?: return
        val to = subscriptions.firstOrNull { it.guid == toId } ?: return
        if (SubscriptionCategories.normalize(from.subscription.category) !=
            SubscriptionCategories.normalize(to.subscription.category)
        ) return
        if (!subscriptions.moveItem(subscriptions.indexOfFirst { it.guid == fromId }, subscriptions.indexOfFirst { it.guid == toId })) return
        changes++
        _subsFlow.value = subscriptions.toList()
        store(changesGroups = true) { source.moveSubscription(fromId, toId) }
    }

    /**
     * SaeidNG: moves the subscription [subId] names to the top ([top] true) or the bottom
     * of its own category — the first or last place among the subscriptions of that
     * category in the whole list, not only among the ones a search is showing — shown at
     * once and stored so, like [moveById]. Already at that end (or alone in its
     * category): nothing moves, nothing is stored. The uncategorized subscriptions are
     * their own section, so top/bottom works among them too.
     */
    fun moveWithinCategoryToEdge(subId: String, top: Boolean) {
        val sub = subscriptions.firstOrNull { it.guid == subId } ?: return
        val category = SubscriptionCategories.normalize(sub.subscription.category)
        val peers = subscriptions.filter {
            SubscriptionCategories.normalize(it.subscription.category) == category
        }
        val target = if (top) peers.firstOrNull() else peers.lastOrNull()
        if (target == null || target.guid == subId) return
        moveById(subId, target.guid)
    }

    /** PattNG: the refusal numbered [refusal] is told, see [refused]; a later one stays to be told. */
    fun onRefusalShown(refusal: Int) {
        _refused.update { if (it == refusal) null else it }
    }

    /**
     * PattNG: the screen goes out of sight, as when it closes, whoever closes it. The main screen sets its groups up again
     * when the list returns to it, on what the list stored by then; of a delete or a move stored while the list is out
     * of sight, it is told once the last write is done, see [SubscriptionListSource.announceGroupsChanged].
     */
    fun onScreenHidden() {
        hidden = true
    }

    /** PattNG: the screen is in sight again: what it stores now, its return to the main screen reports. */
    fun onScreenShown() {
        hidden = false
    }

    /**
     * PattNG: runs [write] in its turn, to its end even when the screen is gone by then, which a change shown is owed. A
     * write the storage refused is told, and the subscriptions are read anew, for the list to show them as stored. A
     * write that [changesGroups], stored while the screen is out of sight, is told to the main screen once the last
     * write is done, see [onScreenHidden]. Gives the write, done once it is stored, or refused and the subscriptions read
     * anew.
     */
    private fun store(changesGroups: Boolean, write: suspend () -> Boolean): Job {
        pendingWrites++
        return viewModelScope.launch {
            val taken = withContext(NonCancellable) {
                storage.withLock { write() }.also { taken ->
                    pendingWrites--
                    if (taken && changesGroups && hidden) groupsChangedWhileHidden = true
                    if (pendingWrites == 0 && groupsChangedWhileHidden) {
                        groupsChangedWhileHidden = false
                        source.announceGroupsChanged()
                    }
                }
            }
            if (!taken) {
                _refused.value = refusals.incrementAndGet()
                reloadInBackground().join()
            }
        }
    }

    /**
     * PattNG: the subscriptions as stored once what the list asked to store before is, read off the main thread, for an
     * update the list starts and for the update dialog to read, see [SubscriptionUpdateViewModel.updateSubscriptionsOnly]
     * and [SubscriptionUpdateViewModel.loadUpdatableSubscriptions].
     */
    suspend fun storedSubscriptions(): List<SubscriptionCache> = storage.withLock { source.loadSubscriptions() }

    fun updateSubscriptionsOnly(subId: String? = null) {
        SubscriptionUpdateViewModel(app).updateSubscriptionsOnly(
            subId = subId,
            onLoadingStateChanged = { loading -> setLoading(loading) },
            onUpdated = { reload() },
            storedSubscriptions = ::storedSubscriptions
        )
    }
}
