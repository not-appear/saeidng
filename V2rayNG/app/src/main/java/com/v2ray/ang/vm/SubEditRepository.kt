package com.v2ray.ang.vm

import com.v2ray.ang.AngApplication
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.ByName
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsChangeManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.SubscriptionUpdater
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * PattNG: where the subscription editor reads what it opens on, finds the profiles it names and stores, or deletes, its
 * subscription.
 */
interface SubEditSource : ProfileNameSource {
    /** The subscription [subId] names, read off the main thread; null when it names none. */
    suspend fun loadSubscription(subId: String): SubscriptionItem?

    /** The names of the stored profiles but those of [excluded] types, read off the main thread, see [storedProfileNames]. */
    suspend fun profileNames(excluded: Set<EConfigType>): List<String>

    /** Whether a delete is confirmed first, as the settings have it, read off the main thread. */
    suspend fun confirmsRemove(): Boolean

    /**
     * Stores the subscription [subId] names with [edit] made on it as stored then, so that what a background update
     * wrote meanwhile, as its update time, stays, or, when [subId] is blank, a new one; schedules its updates as it
     * has them now; gives the key it is stored as, or null, with nothing stored, when the storage refused it.
     */
    suspend fun saveSubscription(subId: String, edit: (SubscriptionItem) -> Unit): String?

    /** Deletes the subscription [subId] names, with its profiles. False, with nothing deleted, when the storage refused it. */
    suspend fun deleteSubscription(subId: String): Boolean
}

/** PattNG: an option of an update of the subscriptions the list starts, by the setting that holds it. */
enum class SubscriptionUpdateOption(val key: String) {
    UPDATE(AppConfig.PREF_UPDATE_SUBSCRIPTION),
    TEST_AFTER(AppConfig.PREF_AUTO_TEST_AFTER_UPDATE_SUBSCRIPTION),
    REMOVE_INVALID_AFTER_TEST(AppConfig.PREF_AUTO_REMOVE_INVALID_AFTER_TEST),
    SORT_AFTER_TEST(AppConfig.PREF_AUTO_SORT_AFTER_TEST),
}

/** PattNG: the options of an update of the subscriptions: those [on]; the others are off. */
data class SubscriptionUpdateOptions(val on: Set<SubscriptionUpdateOption> = emptySet()) {
    operator fun get(option: SubscriptionUpdateOption): Boolean = option in on

    /** These options with [option] turned on or off, as [value] says. */
    fun with(option: SubscriptionUpdateOption, value: Boolean) = copy(on = if (value) on + option else on - option)
}

/**
 * PattNG: where the subscription list reads the subscriptions and stores what it changes of them, each off the main
 * thread and by the key of the subscription: deletes one, turns one on or off, or moves one; and the options of an
 * update it starts. A change the storage refused is told.
 */
interface SubscriptionListSource {
    /** The subscriptions, in their order. */
    suspend fun loadSubscriptions(): List<SubscriptionCache>

    /** Whether a delete is confirmed first, as the settings have it. */
    suspend fun confirmsRemove(): Boolean

    /** Deletes the subscription [subId] names, with its profiles. False, with nothing deleted, when the storage refused it. */
    suspend fun deleteSubscription(subId: String): Boolean

    /**
     * Turns the subscription [subId] names on or off, as stored then, so that what an update wrote meanwhile stays;
     * nothing when it is gone. False, with nothing written, when the storage refused it.
     */
    suspend fun setSubscriptionEnabled(subId: String, enabled: Boolean): Boolean

    /**
     * Moves the subscription [fromId] names to where the one [toId] names stands, in the list as stored then; nothing
     * when either is gone. False, with nothing moved, when the storage refused it.
     */
    suspend fun moveSubscription(fromId: String, toId: String): Boolean

    /** SaeidNG: the categories the user created, in the user's order. */
    suspend fun loadCategories(): List<String>

    /**
     * SaeidNG: puts the subscription [subId] names into [category] (null = uncategorized), creating the category
     * when it is new. False, with nothing written, when the storage refused it.
     */
    suspend fun setSubscriptionCategory(subId: String, category: String?): Boolean

    /** SaeidNG: creates the empty category [name] names. False when the storage refused it. */
    suspend fun createCategory(name: String): Boolean

    /** SaeidNG: stores [categories] as the created categories in that order. False when refused. */
    suspend fun saveCategoryOrder(categories: List<String>): Boolean

    /** SaeidNG: the categories hidden from the main screen's top tabs. */
    suspend fun loadHiddenCategories(): List<String>

    /** SaeidNG: hides/shows [name] in the top tabs. False when the storage refused it. */
    suspend fun setCategoryHidden(name: String, hidden: Boolean): Boolean

    /** SaeidNG: the categories collapsed in the subscription list ("" = uncategorized). */
    suspend fun loadCollapsedCategories(): List<String>

    /** SaeidNG: collapses/expands [name] in the list (null = uncategorized). False when refused. */
    suspend fun setCategoryCollapsed(name: String?, collapsed: Boolean): Boolean

    /** SaeidNG: renames the category [old] to [new], its subscriptions following. False when the storage refused it. */
    suspend fun renameCategory(old: String, new: String): Boolean

    /**
     * SaeidNG: deletes the category [name]; its subscriptions become uncategorized, none is deleted.
     * False when the storage refused it.
     */
    suspend fun deleteCategory(name: String): Boolean

    /**
     * Tells the main screen the groups of the subscriptions changed, for it to set them up again at once. SaeidNG:
     * sent for every taken group-changing write once the last pending one is stored, open list or closed, so the
     * top tabs never wait on the list's return (whose flag is consumed whenever it closes, possibly before a
     * queued write lands) or on a restart.
     */
    fun announceGroupsChanged()

    /** The options of an update of the subscriptions, as the settings have them. */
    suspend fun loadUpdateOptions(): SubscriptionUpdateOptions

    /**
     * Stores [value] as the setting of [option], as a switch of the settings does, the screens that depend on it told.
     * False, with nothing written, when the storage refused it.
     */
    suspend fun saveUpdateOption(option: SubscriptionUpdateOption, value: Boolean): Boolean
}

/**
 * PattNG: [SubEditSource] and [SubscriptionListSource] over [MmkvManager] and [SettingsManager], which own the
 * subscriptions: it only moves their reads and writes off the main thread, and lets the editor's and the list's view
 * models be tested without them.
 */
class SubEditRepository : SubEditSource, SubscriptionListSource {

    override suspend fun <T> withProfileNames(takes: (ProfileItem) -> Boolean, check: (find: (String) -> ByName<ProfileItem>) -> T): T =
        withStoredProfileNames(takes, check)

    override suspend fun loadSubscription(subId: String): SubscriptionItem? =
        withContext(Dispatchers.IO) { MmkvManager.decodeSubscription(subId) }

    override suspend fun profileNames(excluded: Set<EConfigType>): List<String> = storedProfileNames(excluded)

    override suspend fun confirmsRemove(): Boolean =
        withContext(Dispatchers.IO) { MmkvManager.decodeSettingsBool(AppConfig.PREF_CONFIRM_REMOVE, false) }

    override suspend fun loadSubscriptions(): List<SubscriptionCache> =
        withContext(Dispatchers.IO) { MmkvManager.decodeSubscriptions() }

    // A refusal is logged by tryEncodeSubscription; its updates are scheduled only once it is stored.
    override suspend fun saveSubscription(subId: String, edit: (SubscriptionItem) -> Unit): String? =
        withContext(Dispatchers.IO) {
            // A new subscription gets its key here, so that its updates are scheduled under it.
            val key = subId.ifBlank { Utils.getUuid() }
            val subItem = MmkvManager.decodeSubscription(key) ?: SubscriptionItem()
            edit(subItem)
            MmkvManager.tryEncodeSubscription(key, subItem) ?: return@withContext null
            SubscriptionUpdater.syncOne(subId = key)
            SettingsChangeManager.makeSetupGroupTab()
            key
        }

    // A refusal is logged by MmkvManager.tryRemoveSubscription.
    override suspend fun deleteSubscription(subId: String): Boolean =
        withContext(Dispatchers.IO) {
            SettingsManager.tryRemoveSubscriptionWithDefault(subId).also { removed ->
                if (removed) SettingsChangeManager.makeSetupGroupTab()
            }
        }

    // A refusal is logged by MmkvManager.trySetSubscriptionEnabled.
    override suspend fun setSubscriptionEnabled(subId: String, enabled: Boolean): Boolean =
        withContext(Dispatchers.IO) { MmkvManager.trySetSubscriptionEnabled(subId, enabled) }

    // A refusal is logged by MmkvManager.tryMoveSubscription.
    override suspend fun moveSubscription(fromId: String, toId: String): Boolean =
        withContext(Dispatchers.IO) {
            MmkvManager.tryMoveSubscription(fromId, toId).also { moved ->
                if (moved) SettingsChangeManager.makeSetupGroupTab()
            }
        }

    override suspend fun loadCategories(): List<String> =
        withContext(Dispatchers.IO) { MmkvManager.decodeSubscriptionCategories() }

    // A refusal is logged by MmkvManager.trySetSubscriptionCategory.
    // SaeidNG: the category decides where the tab stands, so the main screen
    // sets its tabs up again on return, in the new order.
    override suspend fun setSubscriptionCategory(subId: String, category: String?): Boolean =
        withContext(Dispatchers.IO) {
            MmkvManager.trySetSubscriptionCategory(subId, category).also { taken ->
                if (taken) SettingsChangeManager.makeSetupGroupTab()
            }
        }

    override suspend fun createCategory(name: String): Boolean =
        withContext(Dispatchers.IO) { MmkvManager.tryCreateSubscriptionCategory(name) }

    // SaeidNG: the category order is the top tab order; see setSubscriptionCategory.
    override suspend fun saveCategoryOrder(categories: List<String>): Boolean =
        withContext(Dispatchers.IO) {
            MmkvManager.trySaveSubscriptionCategoryOrder(categories).also { taken ->
                if (taken) SettingsChangeManager.makeSetupGroupTab()
            }
        }

    override suspend fun loadHiddenCategories(): List<String> =
        withContext(Dispatchers.IO) { MmkvManager.decodeHiddenSubscriptionCategories() }

    // SaeidNG: hiding/showing decides which tabs stand, so the main screen sets
    // them up again on return too, like the other group changes above.
    override suspend fun setCategoryHidden(name: String, hidden: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            MmkvManager.trySetSubscriptionCategoryHidden(name, hidden).also { taken ->
                if (taken) SettingsChangeManager.makeSetupGroupTab()
            }
        }

    override suspend fun loadCollapsedCategories(): List<String> =
        withContext(Dispatchers.IO) { MmkvManager.decodeCollapsedSubscriptionCategories() }

    override suspend fun setCategoryCollapsed(name: String?, collapsed: Boolean): Boolean =
        withContext(Dispatchers.IO) { MmkvManager.trySetSubscriptionCategoryCollapsed(name, collapsed) }

    override suspend fun renameCategory(old: String, new: String): Boolean =
        withContext(Dispatchers.IO) { MmkvManager.tryRenameSubscriptionCategory(old, new) }

    // SaeidNG: its subscriptions become uncategorized and their tabs move to the end.
    override suspend fun deleteCategory(name: String): Boolean =
        withContext(Dispatchers.IO) {
            MmkvManager.tryDeleteSubscriptionCategory(name).also { taken ->
                if (taken) SettingsChangeManager.makeSetupGroupTab()
            }
        }

    // The main screen sets its groups up again on this message, as after an update, see MainViewModel.
    override fun announceGroupsChanged() {
        MessageHelper.sendMsg2UI(AngApplication.application, AppConfig.MSG_SERVERS_CHANGED, "")
    }

    override suspend fun loadUpdateOptions(): SubscriptionUpdateOptions =
        withContext(Dispatchers.IO) {
            SubscriptionUpdateOptions(SubscriptionUpdateOption.entries.filter { MmkvManager.decodeSettingsBool(it.key, false) }.toSet())
        }

    // As MmkvManager.rememberMmkvBool stores a switch of the settings, which the dialog used before.
    override suspend fun saveUpdateOption(option: SubscriptionUpdateOption, value: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            MmkvManager.encodeSettings(option.key, value).also { taken ->
                if (taken) {
                    SettingsChangeManager.notifySettingChanged(option.key)
                } else {
                    LogUtil.e(AppConfig.TAG, "Subscriptions: the storage refused the update option ${option.key}")
                }
            }
        }
}
