package com.v2ray.ang.ui.subscription

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import com.v2ray.ang.vm.SubscriptionListSource
import com.v2ray.ang.vm.SubscriptionUpdateOption
import com.v2ray.ang.vm.SubscriptionUpdateOptions
import com.v2ray.ang.vm.SubscriptionsViewModel
import com.v2ray.ang.vm.SubscriptionUpdateViewModel

class SubscriptionsViewModelTest {

    /** The stored subscriptions, in memory, with what the list asked to store of them. */
    private class FakeSource : SubscriptionListSource {
        var stored: List<SubscriptionCache> = emptyList()
        var confirmRemove = false
        var loads = 0

        /** When set, a read waits for it, as one off the main thread takes its time. */
        var loadGate: CompletableDeferred<Unit>? = null

        /** When set, a write waits for it before it is done. */
        var writeGate: CompletableDeferred<Unit>? = null

        /** When set, the storage refuses every write: nothing is written. */
        var refuseWrites = false

        /** Each write as it started, and as it was done. */
        val started = mutableListOf<String>()
        val done = mutableListOf<String>()

        /** How many times the main screen was told the groups changed, and how many times it was by the start of each write. */
        var announcements = 0
        val announcedAtStart = mutableListOf<Int>()

        override fun announceGroupsChanged() {
            announcements++
        }

        var options = SubscriptionUpdateOptions()
        var optionLoads = 0

        /** When set, a read of the options waits for it; when set, a write of one waits for it. */
        var optionLoadGate: CompletableDeferred<Unit>? = null
        var optionWriteGate: CompletableDeferred<Unit>? = null

        /** Each option write as it started, and as it was done. */
        val optionsStarted = mutableListOf<String>()
        val optionsDone = mutableListOf<String>()

        override suspend fun loadUpdateOptions(): SubscriptionUpdateOptions {
            optionLoads++
            optionLoadGate?.await()
            return options
        }

        override suspend fun saveUpdateOption(option: SubscriptionUpdateOption, value: Boolean): Boolean {
            optionsStarted += "$option $value"
            optionWriteGate?.await()
            if (refuseWrites) return false
            options = options.with(option, value)
            optionsDone += "$option $value"
            return true
        }

        var categories: List<String> = emptyList()

        override suspend fun loadCategories(): List<String> = categories

        override suspend fun setSubscriptionCategory(subId: String, category: String?): Boolean =
            write("category $subId $category") {
                if (category != null && category !in categories) categories = categories + category
                stored = stored.map {
                    if (it.guid == subId) it.copy(subscription = it.subscription.copy(category = category)) else it
                }
            }

        override suspend fun createCategory(name: String): Boolean = write("createCategory $name") {
            if (name !in categories) categories = categories + name
        }

        override suspend fun saveCategoryOrder(categories: List<String>): Boolean =
            write("categoryOrder ${categories.joinToString(",")}") { this.categories = categories }

        var hiddenCategories: List<String> = emptyList()

        override suspend fun loadHiddenCategories(): List<String> = hiddenCategories

        override suspend fun setCategoryHidden(name: String, hidden: Boolean): Boolean =
            write("categoryHidden $name $hidden") {
                hiddenCategories = if (hidden) hiddenCategories + name else hiddenCategories - name
                // As the real storage: hiding collapses the section, showing expands it.
                collapsedCategories = if (hidden) {
                    if (name in collapsedCategories) collapsedCategories else collapsedCategories + name
                } else collapsedCategories - name
            }

        var collapsedCategories: List<String> = emptyList()

        override suspend fun loadCollapsedCategories(): List<String> = collapsedCategories

        override suspend fun setCategoryCollapsed(name: String?, collapsed: Boolean): Boolean =
            write("categoryCollapsed $name $collapsed") {
                val key = name ?: ""
                collapsedCategories = if (collapsed) {
                    if (key in collapsedCategories) collapsedCategories else collapsedCategories + key
                } else collapsedCategories - key
            }

        override suspend fun renameCategory(old: String, new: String): Boolean = write("renameCategory $old $new") {
            categories = categories.map { if (it == old) new else it }
            hiddenCategories = hiddenCategories.map { if (it == old) new else it }
            collapsedCategories = collapsedCategories.map { if (it == old) new else it }
            stored = stored.map {
                if (it.subscription.category == old) it.copy(subscription = it.subscription.copy(category = new)) else it
            }
        }

        override suspend fun deleteCategory(name: String): Boolean = write("deleteCategory $name") {
            categories = categories - name
            hiddenCategories = hiddenCategories - name
            collapsedCategories = collapsedCategories - name
            stored = stored.map {
                if (it.subscription.category == name) it.copy(subscription = it.subscription.copy(category = null)) else it
            }
        }

        override suspend fun loadSubscriptions(): List<SubscriptionCache> {
            loads++
            loadGate?.await()
            // Fresh copies, as real reads give.
            return stored.map { it.copy(subscription = it.subscription.copy()) }
        }

        override suspend fun confirmsRemove(): Boolean = confirmRemove

        override suspend fun deleteSubscription(subId: String): Boolean = write("delete $subId") {
            stored = stored.filter { it.guid != subId }
        }

        override suspend fun setSubscriptionEnabled(subId: String, enabled: Boolean): Boolean = write("enable $subId $enabled") {
            stored = stored.map { if (it.guid == subId) it.copy(subscription = it.subscription.copy(enabled = enabled)) else it }
        }

        override suspend fun moveSubscription(fromId: String, toId: String): Boolean = write("move $fromId $toId") {
            val ids = stored.map { it.guid }
            val moved = stored.toMutableList().apply { add(ids.indexOf(toId), removeAt(ids.indexOf(fromId))) }
            stored = moved
        }

        private suspend fun write(what: String, change: () -> Unit): Boolean {
            started += what
            announcedAtStart += announcements
            writeGate?.await()
            if (refuseWrites) return false
            change()
            done += what
            return true
        }
    }

    private val source = FakeSource()
    private val a = SubscriptionCache("a", SubscriptionItem(remarks = "Alpha"))
    private val b = SubscriptionCache("b", SubscriptionItem(remarks = "Beta"))
    private val c = SubscriptionCache("c", SubscriptionItem(remarks = "Gamma"))

    @OptIn(ExperimentalCoroutinesApi::class)
    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        source.stored = listOf(a, b, c)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel() = SubscriptionsViewModel(mock<Application>(), source)

    /** The update's options, which the update dialog shows, see SubscriptionUpdateViewModel. */
    private fun updateViewModel() = SubscriptionUpdateViewModel(mock<Application>(), source)

    private fun SubscriptionsViewModel.shown(): List<String> = subsFlow.value.map { it.guid }

    /** What the list shows: each subscription's key, and whether it is on. */
    private fun List<SubscriptionCache>.described(): List<String> = map { "${it.guid}:${it.subscription.enabled}" }

    @Test
    fun theSubscriptionsAreShownOnceReadWithWhetherADeleteIsConfirmedFirst() {
        source.confirmRemove = true
        val gate = CompletableDeferred<Unit>()
        source.loadGate = gate
        val viewModel = viewModel()

        viewModel.reload()
        assertTrue(viewModel.subsFlow.value.isEmpty())
        assertFalse(viewModel.confirmRemove.value)
        gate.complete(Unit)

        assertEquals(listOf("a", "b", "c"), viewModel.shown())
        assertTrue(viewModel.confirmRemove.value)
    }

    @Test
    fun aDeleteShowsTheSubscriptionGoneAtOnceAndStoresItByItsKey() {
        val viewModel = viewModel()
        viewModel.reload()
        val gate = CompletableDeferred<Unit>()
        source.writeGate = gate

        assertTrue(viewModel.remove("b"))

        // Shown before it is stored.
        assertEquals(listOf("a", "c"), viewModel.shown())
        assertTrue(source.done.isEmpty())
        gate.complete(Unit)
        assertEquals(listOf("delete b"), source.done)
        assertNull(viewModel.refused.value)
        // One delete asked for a subscription no longer shown asks nothing.
        assertFalse(viewModel.remove("b"))
        assertEquals(listOf("delete b"), source.started)
    }

    @Test
    fun aDeleteTheStorageRefusesIsToldOnceAndTheListShowsTheSubscriptionsAsStored() {
        val viewModel = viewModel()
        viewModel.reload()
        source.refuseWrites = true

        viewModel.remove("b")

        val refusal = checkNotNull(viewModel.refused.value)
        assertEquals(listOf("a", "b", "c"), viewModel.shown())
        assertEquals(2, source.loads)
        viewModel.onRefusalShown(refusal)
        assertNull(viewModel.refused.value)
    }

    @Test
    fun aRefusalSetAgainRightAfterTheLastWasToldIsToldToo() {
        val viewModel = viewModel()
        viewModel.reload()
        source.refuseWrites = true

        viewModel.remove("b")
        val first = checkNotNull(viewModel.refused.value)
        viewModel.setEnabled("a", false)
        val second = checkNotNull(viewModel.refused.value)

        // A number of its own, so the screen tells it, and the first one's late acknowledgement does not clear it.
        assertNotEquals(first, second)
        viewModel.onRefusalShown(first)
        assertEquals(second, viewModel.refused.value)
        viewModel.onRefusalShown(second)
        assertNull(viewModel.refused.value)
    }

    @Test
    fun aSwitchTurnsTheSubscriptionOnOrOffAtOnceAndStoresItByItsKey() {
        val viewModel = viewModel()
        viewModel.reload()
        val before = viewModel.subsFlow.value
        val gate = CompletableDeferred<Unit>()
        source.writeGate = gate

        viewModel.setEnabled("a", false)

        // Shown before it is stored, as a new list of a new subscription: the list shown before is left as it was.
        assertFalse(viewModel.subsFlow.value.first { it.guid == "a" }.subscription.enabled)
        assertTrue(before.first { it.guid == "a" }.subscription.enabled)
        assertTrue(source.done.isEmpty())
        gate.complete(Unit)
        assertEquals(listOf("enable a false"), source.done)
    }

    @Test
    fun aSwitchTheStorageRefusesIsToldAndTheListShowsTheSubscriptionAsStored() {
        val viewModel = viewModel()
        viewModel.reload()
        source.refuseWrites = true

        viewModel.setEnabled("a", false)

        assertNotNull(viewModel.refused.value)
        assertTrue(viewModel.subsFlow.value.first { it.guid == "a" }.subscription.enabled)
    }

    @Test
    fun aMoveShowsTheNewOrderAtOnceAndStoresItByTheKeys() {
        val viewModel = viewModel()
        viewModel.reload()
        val gate = CompletableDeferred<Unit>()
        source.writeGate = gate

        viewModel.moveById("c", "a")

        // Shown before it is stored, as the dragged list needs.
        assertEquals(listOf("c", "a", "b"), viewModel.shown())
        assertTrue(source.done.isEmpty())
        gate.complete(Unit)
        assertEquals(listOf("move c a"), source.done)
        assertEquals(listOf("c", "a", "b"), source.stored.map { it.guid })
    }

    @Test
    fun aMoveTheStorageRefusesIsToldAndTheListShowsTheStoredOrder() {
        val viewModel = viewModel()
        viewModel.reload()
        source.refuseWrites = true

        viewModel.moveById("c", "a")

        assertNotNull(viewModel.refused.value)
        assertEquals(listOf("a", "b", "c"), viewModel.shown())
    }

    @Test
    fun aMoveOfASubscriptionNotShownAsksNothing() {
        val viewModel = viewModel()
        viewModel.reload()

        viewModel.moveById("gone", "a")
        viewModel.moveById("a", "a")
        viewModel.setEnabled("gone", false)

        assertTrue(source.started.isEmpty())
        assertEquals(listOf("a", "b", "c"), viewModel.shown())
    }

    /**
     * Asks for [change] while the list is read anew, and checks that it is shown at once, as [shownAfter] describes it,
     * and stored after that reading, which is never shown: the list is read again after the change.
     */
    private fun changeWhileTheListIsRead(change: (SubscriptionsViewModel) -> Unit, shownAfter: List<String>, stored: String) {
        val viewModel = viewModel()
        viewModel.reload()
        val gate = CompletableDeferred<Unit>()
        source.loadGate = gate
        viewModel.reload()

        change(viewModel)
        // Everything the list shows from now on.
        val seen = mutableListOf<List<String>>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch {
            viewModel.subsFlow.collect { seen += it.described() }
        }
        assertEquals(listOf(shownAfter), seen)
        // Stored after the reading that runs.
        assertTrue(source.started.isEmpty())
        source.loadGate = null
        gate.complete(Unit)
        collector.cancel()

        assertEquals(listOf(stored), source.done)
        assertEquals(3, source.loads)
        // The reading taken before the change was stored never showed.
        assertTrue(seen.all { it == shownAfter }, "shown: $seen")
    }

    @Test
    fun aDeleteAskedForWhileTheListIsReadIsShownStoredAndTheListReadAgainAfterIt() =
        changeWhileTheListIsRead({ it.remove("a") }, listOf("b:true", "c:true"), "delete a")

    @Test
    fun aSwitchAskedForWhileTheListIsReadIsShownStoredAndTheListReadAgainAfterIt() =
        changeWhileTheListIsRead({ it.setEnabled("b", false) }, listOf("a:true", "b:false", "c:true"), "enable b false")

    @Test
    fun aMoveAskedForWhileTheListIsReadIsShownStoredAndTheListReadAgainAfterIt() =
        changeWhileTheListIsRead({ it.moveById("c", "a") }, listOf("c:true", "a:true", "b:true"), "move c a")

    @Test
    fun theWritesRunOneAtATimeInTheOrderAskedForAndAReadWaitsForThem() {
        val viewModel = viewModel()
        viewModel.reload()
        val gate = CompletableDeferred<Unit>()
        source.writeGate = gate

        viewModel.moveById("c", "a")
        viewModel.setEnabled("b", false)
        assertEquals(listOf("move c a"), source.started)
        viewModel.reload()
        assertEquals(1, source.loads)
        gate.complete(Unit)

        assertEquals(listOf("move c a", "enable b false"), source.done)
        assertEquals(2, source.loads)
        assertEquals(listOf("c", "a", "b"), viewModel.shown())
    }

    @Test
    fun aChangeShownIsStoredEvenWhenTheScreenClosesBeforeItIsWritten() {
        val viewModel = viewModel()
        viewModel.reload()
        val gate = CompletableDeferred<Unit>()
        source.writeGate = gate

        // One being written, one waiting for its turn.
        viewModel.remove("a")
        viewModel.moveById("c", "b")
        viewModel.viewModelScope.cancel()
        gate.complete(Unit)

        assertEquals(listOf("delete a", "move c b"), source.done)
    }

    @Test
    fun aReloadALaterOneReplacesShowsNothing() {
        val gate = CompletableDeferred<Unit>()
        source.loadGate = gate
        val viewModel = viewModel()
        viewModel.reload()

        source.loadGate = null
        source.stored = listOf(c)
        viewModel.reload()
        // Shown at once: the reading it replaced stopped, and holds the storage no longer.
        assertEquals(listOf("c"), viewModel.shown())
        gate.complete(Unit)

        assertEquals(listOf("c"), viewModel.shown())
        assertEquals(2, source.loads)
    }

    @Test
    fun anEmptyListIsShownEmpty() {
        val viewModel = viewModel()
        viewModel.reload()
        source.stored = emptyList()

        viewModel.reload()

        assertTrue(viewModel.subsFlow.value.isEmpty())
        assertEquals(2, source.loads)
    }

    @Test
    fun aDeleteOrAMoveStoredWhileTheScreenIsOutOfSightIsToldToTheMainScreenOnceTheLastWriteIsDone() {
        val viewModel = viewModel()
        viewModel.reload()
        val gate = CompletableDeferred<Unit>()
        source.writeGate = gate

        viewModel.remove("a")
        viewModel.moveById("c", "b")
        viewModel.setEnabled("b", false)
        viewModel.onScreenHidden()
        assertEquals(0, source.announcements)
        gate.complete(Unit)

        assertEquals(listOf("delete a", "move c b", "enable b false"), source.done)
        // Told once, after the last write: not before the move and the switch were stored.
        assertEquals(listOf(0, 0, 0), source.announcedAtStart)
        assertEquals(1, source.announcements)
    }

    @Test
    fun aWriteStoredOnceTheScreenIsInSightAgainIsLeftToItsReturn() {
        val viewModel = viewModel()
        viewModel.reload()
        val gate = CompletableDeferred<Unit>()
        source.writeGate = gate

        viewModel.remove("a")
        viewModel.onScreenHidden()
        viewModel.onScreenShown()
        gate.complete(Unit)

        assertEquals(listOf("delete a"), source.done)
        assertEquals(0, source.announcements)
    }

    @Test
    fun nothingIsToldForWhatIsStoredWhileTheScreenIsOpenForASwitchOrForARefusal() {
        val viewModel = viewModel()
        viewModel.reload()

        // Stored while the screen is open: its return reports it.
        viewModel.remove("a")
        viewModel.moveById("c", "b")
        val gate = CompletableDeferred<Unit>()
        source.writeGate = gate
        // A switch changes no group.
        viewModel.setEnabled("b", false)
        viewModel.onScreenHidden()
        gate.complete(Unit)
        assertEquals(0, source.announcements)

        // A delete refused changes nothing.
        val refusal = viewModel()
        refusal.reload()
        val held = CompletableDeferred<Unit>()
        source.writeGate = held
        source.refuseWrites = true
        refusal.remove("b")
        refusal.onScreenHidden()
        held.complete(Unit)
        assertEquals(0, source.announcements)
    }

    @Test
    fun theUpdateOptionsAreShownOnceRead() {
        source.options = SubscriptionUpdateOptions(setOf(SubscriptionUpdateOption.UPDATE))
        val gate = CompletableDeferred<Unit>()
        source.optionLoadGate = gate
        val viewModel = updateViewModel()

        viewModel.loadUpdateOptions()
        assertEquals(null, viewModel.updateOptions.value)
        gate.complete(Unit)

        assertEquals(SubscriptionUpdateOptions(setOf(SubscriptionUpdateOption.UPDATE)), viewModel.updateOptions.value)
    }

    @Test
    fun anUpdateOptionIsShownAtOnceAndStoredInItsTurn() {
        val viewModel = updateViewModel()
        viewModel.loadUpdateOptions()
        val gate = CompletableDeferred<Unit>()
        source.optionWriteGate = gate

        viewModel.setUpdateOption(SubscriptionUpdateOption.TEST_AFTER, true)
        viewModel.setUpdateOption(SubscriptionUpdateOption.SORT_AFTER_TEST, true)

        assertEquals(
            SubscriptionUpdateOptions(setOf(SubscriptionUpdateOption.TEST_AFTER, SubscriptionUpdateOption.SORT_AFTER_TEST)),
            viewModel.updateOptions.value,
        )
        assertTrue(source.optionsDone.isEmpty())
        // One at a time: the second waits for the first.
        assertEquals(listOf("TEST_AFTER true"), source.optionsStarted)
        gate.complete(Unit)
        assertEquals(listOf("TEST_AFTER true", "SORT_AFTER_TEST true"), source.optionsDone)
    }

    @Test
    fun anUpdateOptionTheStorageRefusesIsToldAndTheOptionsReadAgain() {
        val viewModel = updateViewModel()
        viewModel.loadUpdateOptions()
        source.refuseWrites = true

        viewModel.setUpdateOption(SubscriptionUpdateOption.UPDATE, true)

        assertNotNull(viewModel.refused.value)
        assertEquals(SubscriptionUpdateOptions(), viewModel.updateOptions.value)
        assertEquals(2, source.optionLoads)
    }

    @Test
    fun anOptionChangeAskedForWhileTheOptionsAreReadIsShownAndTheyAreReadAgainAfterIt() {
        val viewModel = updateViewModel()
        viewModel.loadUpdateOptions()
        val gate = CompletableDeferred<Unit>()
        source.optionLoadGate = gate
        viewModel.loadUpdateOptions()

        viewModel.setUpdateOption(SubscriptionUpdateOption.UPDATE, true)
        val changed = SubscriptionUpdateOptions(setOf(SubscriptionUpdateOption.UPDATE))
        // Everything shown from now on.
        val seen = mutableListOf<SubscriptionUpdateOptions?>()
        val collector = CoroutineScope(Dispatchers.Unconfined).launch {
            viewModel.updateOptions.collect { seen += it }
        }
        source.optionLoadGate = null
        gate.complete(Unit)
        collector.cancel()

        // The reading taken before the change was stored never showed; the one after it did.
        assertEquals(listOf("UPDATE true"), source.optionsDone)
        assertEquals(3, source.optionLoads)
        assertTrue(seen.all { it == changed }, "shown: $seen")
        assertEquals(changed, viewModel.updateOptions.value)
    }

    @Test
    fun noOptionChangeIsAskedBeforeTheOptionsAreRead() {
        val viewModel = updateViewModel()

        viewModel.setUpdateOption(SubscriptionUpdateOption.UPDATE, true)

        assertEquals(null, viewModel.updateOptions.value)
        assertTrue(source.optionsDone.isEmpty())
    }

    @Test
    fun theOptionsAreReadOnceWhatTheScreenAskedToStoreOfThemIsStored() {
        val viewModel = updateViewModel()
        viewModel.loadUpdateOptions()
        val gate = CompletableDeferred<Unit>()
        source.optionWriteGate = gate
        viewModel.setUpdateOption(SubscriptionUpdateOption.UPDATE, true)

        viewModel.loadUpdateOptions()
        // Read after the write, which is held.
        assertEquals(1, source.optionLoads)
        gate.complete(Unit)

        assertEquals(2, source.optionLoads)
        assertEquals(SubscriptionUpdateOptions(setOf(SubscriptionUpdateOption.UPDATE)), viewModel.updateOptions.value)
    }

    @Test
    fun theStoredUpdateOptionsAreReadOnceTheChangesAskedForAreStored() = runBlocking {
        val viewModel = updateViewModel()
        viewModel.loadUpdateOptions()
        val gate = CompletableDeferred<Unit>()
        source.optionWriteGate = gate
        viewModel.setUpdateOption(SubscriptionUpdateOption.TEST_AFTER, true)

        val stored = async(Dispatchers.Unconfined) { viewModel.storedUpdateOptions() }
        // Read after the change, which is held.
        assertFalse(stored.isCompleted)
        gate.complete(Unit)

        assertEquals(SubscriptionUpdateOptions(setOf(SubscriptionUpdateOption.TEST_AFTER)), stored.await())
    }

    @Test
    fun theStoredUpdateOptionsAreTheStoredOnesNotTheShownAfterARefusal() = runBlocking {
        val viewModel = updateViewModel()
        viewModel.loadUpdateOptions()
        val gate = CompletableDeferred<Unit>()
        source.optionWriteGate = gate
        source.refuseWrites = true
        viewModel.setUpdateOption(SubscriptionUpdateOption.TEST_AFTER, true)
        // Shown on, while the write the storage refuses runs.
        assertEquals(SubscriptionUpdateOptions(setOf(SubscriptionUpdateOption.TEST_AFTER)), viewModel.updateOptions.value)

        val stored = async(Dispatchers.Unconfined) { viewModel.storedUpdateOptions() }
        gate.complete(Unit)

        assertEquals(SubscriptionUpdateOptions(), stored.await())
    }

    @Test
    fun categoriesAreAssignedCreatedRenamedAndDeletedWithoutDeletingSubscriptions() {
        val viewModel = viewModel()
        viewModel.reload()

        viewModel.setCategory("a", "Cloudflare Subs")
        assertEquals(listOf("Cloudflare Subs"), viewModel.categoriesFlow.value)
        assertEquals("Cloudflare Subs", viewModel.subsFlow.value.first { it.guid == "a" }.subscription.category)
        assertEquals("Cloudflare Subs", source.stored.first { it.guid == "a" }.subscription.category)

        viewModel.createCategory("My Host")
        viewModel.setCategory("b", "My Host")
        viewModel.renameCategory("My Host", "My Server")
        assertEquals(listOf("Cloudflare Subs", "My Server"), viewModel.categoriesFlow.value)
        assertEquals("My Server", source.stored.first { it.guid == "b" }.subscription.category)

        viewModel.deleteCategory("Cloudflare Subs")
        assertEquals(listOf("My Server"), viewModel.categoriesFlow.value)
        // The subscription stays, uncategorized.
        assertEquals(listOf("a", "b", "c"), viewModel.shown())
        assertEquals(null, source.stored.first { it.guid == "a" }.subscription.category)
    }

    @Test
    fun categoriesMoveUpAndDownAndTheOrderIsStored() {
        source.categories = listOf("Cloudflare Subs", "My Host", "Free Subs")
        val viewModel = viewModel()
        viewModel.reload()

        viewModel.moveCategory("Free Subs", -1)
        assertEquals(listOf("Cloudflare Subs", "Free Subs", "My Host"), viewModel.categoriesFlow.value)
        assertEquals(listOf("Cloudflare Subs", "Free Subs", "My Host"), source.categories)

        viewModel.moveCategory("Cloudflare Subs", 1)
        assertEquals(listOf("Free Subs", "Cloudflare Subs", "My Host"), source.categories)

        // At either end nothing is stored again.
        val writes = source.done.size
        viewModel.moveCategory("Free Subs", -1)
        viewModel.moveCategory("My Host", 1)
        assertEquals(writes, source.done.size)
        assertEquals(listOf("Free Subs", "Cloudflare Subs", "My Host"), viewModel.categoriesFlow.value)
    }

    @Test
    fun aSubscriptionMovesWithinItsCategoryOnly() {
        source.categories = listOf("Cloudflare Subs", "My Host")
        source.stored = listOf(
            SubscriptionCache("a", SubscriptionItem(remarks = "Alpha", category = "Cloudflare Subs")),
            SubscriptionCache("b", SubscriptionItem(remarks = "Beta", category = "My Host")),
            SubscriptionCache("c", SubscriptionItem(remarks = "Gamma", category = "Cloudflare Subs")),
        )
        val viewModel = viewModel()
        viewModel.reload()

        // Onto another category's subscription: nothing moves, nothing is stored.
        viewModel.moveById("c", "b")
        assertEquals(listOf("a", "b", "c"), viewModel.shown())
        assertTrue(source.done.isEmpty())

        // Within the category (the shown neighbour, past the other category's row): stored.
        viewModel.moveById("c", "a")
        assertEquals(listOf("c", "a", "b"), viewModel.shown())
        assertEquals(listOf("c", "a", "b"), source.stored.map { it.guid })
        assertEquals(listOf("move c a"), source.done)
    }

    @Test
    fun aSubscriptionMovesToTheTopAndBottomOfItsCategoryOnly() {
        source.categories = listOf("Cloudflare Subs", "My Host")
        source.stored = listOf(
            SubscriptionCache("a", SubscriptionItem(remarks = "Alpha", category = "Cloudflare Subs")),
            SubscriptionCache("b", SubscriptionItem(remarks = "Beta", category = "My Host")),
            SubscriptionCache("c", SubscriptionItem(remarks = "Gamma", category = "Cloudflare Subs")),
            SubscriptionCache("d", SubscriptionItem(remarks = "Delta", category = "Cloudflare Subs")),
            SubscriptionCache("e", SubscriptionItem(remarks = "Epsilon")),
            SubscriptionCache("f", SubscriptionItem(remarks = "Zeta")),
        )
        val viewModel = viewModel()
        viewModel.reload()

        // Bottom of Cloudflare Subs: past c and d, the other rows untouched.
        viewModel.moveWithinCategoryToEdge("a", top = false)
        assertEquals(listOf("b", "c", "d", "a", "e", "f"), viewModel.shown())
        assertEquals(listOf("b", "c", "d", "a", "e", "f"), source.stored.map { it.guid })

        // Top of Cloudflare Subs again, from the bottom: first among its
        // category again (b, of another category, keeps its stored place).
        viewModel.moveWithinCategoryToEdge("a", top = true)
        assertEquals(listOf("b", "a", "c", "d", "e", "f"), viewModel.shown())
        assertEquals(listOf("b", "a", "c", "d", "e", "f"), source.stored.map { it.guid })

        // Already at that end, or alone in its category: nothing is stored.
        val writes = source.done.size
        viewModel.moveWithinCategoryToEdge("a", top = true)
        viewModel.moveWithinCategoryToEdge("d", top = false)
        viewModel.moveWithinCategoryToEdge("b", top = true)
        viewModel.moveWithinCategoryToEdge("b", top = false)
        viewModel.moveWithinCategoryToEdge("gone", top = true)
        assertEquals(writes, source.done.size)
        assertEquals(listOf("b", "a", "c", "d", "e", "f"), viewModel.shown())

        // The uncategorized section is its own: top/bottom works among them.
        viewModel.moveWithinCategoryToEdge("f", top = true)
        assertEquals(listOf("b", "a", "c", "d", "f", "e"), viewModel.shown())
        assertEquals(listOf("b", "a", "c", "d", "f", "e"), source.stored.map { it.guid })
    }

    @Test
    fun aCategoryReorderOrAssignmentStoredWhileOutOfSightIsToldToTheMainScreen() {
        // SaeidNG: the category order is the tab order, so a reorder or a
        // category change that lands after the list closed must still reach
        // the main screen, or the tabs would keep the old order until restart.
        source.categories = listOf("Cloudflare Subs", "My Host")
        val viewModel = viewModel()
        viewModel.reload()
        val gate = CompletableDeferred<Unit>()
        source.writeGate = gate

        viewModel.moveCategory("My Host", -1)
        viewModel.setCategory("a", "My Host")
        viewModel.onScreenHidden()
        assertEquals(0, source.announcements)
        gate.complete(Unit)

        assertEquals(listOf("My Host", "Cloudflare Subs"), source.categories)
        assertEquals("My Host", source.stored.first { it.guid == "a" }.subscription.category)
        assertEquals(1, source.announcements)
    }

    @Test
    fun aCategoryIsHiddenAndShownAgainAndRenameAndDeleteFollowIt() {
        source.categories = listOf("Cloudflare Subs", "Suspended CF Subs")
        val viewModel = viewModel()
        viewModel.reload()
        assertTrue(viewModel.hiddenCategoriesFlow.value.isEmpty())

        viewModel.setCategoryHidden("Suspended CF Subs", hidden = true)
        assertEquals(listOf("Suspended CF Subs"), viewModel.hiddenCategoriesFlow.value)
        assertEquals(listOf("Suspended CF Subs"), source.hiddenCategories)
        // Its subscriptions stay in this list.
        assertEquals(listOf("a", "b", "c"), viewModel.shown())

        // Renaming a hidden category keeps it hidden under the new name.
        viewModel.renameCategory("Suspended CF Subs", "Suspended")
        assertEquals(listOf("Suspended"), viewModel.hiddenCategoriesFlow.value)
        assertEquals(listOf("Suspended"), source.hiddenCategories)

        viewModel.setCategoryHidden("Suspended", hidden = false)
        assertTrue(viewModel.hiddenCategoriesFlow.value.isEmpty())
        assertTrue(source.hiddenCategories.isEmpty())

        // Deleting a hidden category forgets the hidden state with it.
        viewModel.setCategoryHidden("Cloudflare Subs", hidden = true)
        viewModel.deleteCategory("Cloudflare Subs")
        assertTrue(viewModel.hiddenCategoriesFlow.value.isEmpty())
        assertTrue(source.hiddenCategories.isEmpty())
    }

    @Test
    fun collapsedCategoriesPersistAndHidingCollapsesTheSection() {
        source.categories = listOf("Cloudflare Subs", "Free Subs")
        source.collapsedCategories = listOf("Free Subs")
        val viewModel = viewModel()
        viewModel.reload()
        // Read back as stored: the section starts collapsed on a fresh visit.
        assertEquals(listOf("Free Subs"), viewModel.collapsedCategoriesFlow.value)

        viewModel.setCategoryCollapsed("Cloudflare Subs", collapsed = true)
        viewModel.setCategoryCollapsed(null, collapsed = true)
        assertEquals(listOf("Free Subs", "Cloudflare Subs", ""), source.collapsedCategories)

        viewModel.setCategoryCollapsed("Free Subs", collapsed = false)
        assertEquals(listOf("Cloudflare Subs", ""), viewModel.collapsedCategoriesFlow.value)

        // Hiding a category collapses its section here too; showing it expands it again.
        viewModel.setCategoryHidden("Free Subs", hidden = true)
        assertEquals(listOf("Cloudflare Subs", "", "Free Subs"), viewModel.collapsedCategoriesFlow.value)
        assertEquals(viewModel.collapsedCategoriesFlow.value, source.collapsedCategories)
        viewModel.setCategoryHidden("Free Subs", hidden = false)
        assertEquals(listOf("Cloudflare Subs", ""), source.collapsedCategories)

        // Rename and delete carry the collapsed state with the category.
        viewModel.renameCategory("Cloudflare Subs", "CF")
        assertEquals(listOf("CF", ""), source.collapsedCategories)
        viewModel.deleteCategory("CF")
        assertEquals(listOf(""), source.collapsedCategories)
        assertEquals(listOf(""), viewModel.collapsedCategoriesFlow.value)
    }
}
