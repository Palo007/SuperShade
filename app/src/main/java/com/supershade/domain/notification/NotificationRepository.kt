package com.supershade.domain.notification

import android.service.notification.StatusBarNotification
import com.supershade.domain.notification.model.ShadeCategory
import com.supershade.domain.notification.model.ShadeNotification
import com.supershade.domain.notification.model.toShadeNotification
import com.supershade.plus.PlusSettings
import com.supershade.settings.ClassificationMode
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class DismissedNotificationRecord(
    val key: String,
    val packageName: String,
    val title: String,
    val text: String,
    val postTime: Long,
    val dismissedTime: Long = System.currentTimeMillis(),
    val category: ShadeCategory = ShadeCategory.All,
    val isClearable: Boolean = true,
    val channelId: String? = null,
    /** NotificationListenerService.REASON_* code, or 0 when unknown. */
    val removalReason: Int = 0,
)

data class SnoozeRecord(
    val key: String,
    val packageName: String,
    val title: String,
    val text: String,
    val untilTimestamp: Long,
    val shadeNotification: ShadeNotification? = null,
    /** A media notification: it comes back when its player next plays. */
    val untilPlay: Boolean = false,
)

class NotificationRepository(
    val adaptiveLoop: AdaptivePriorityLoop? = null,
    private val vault: com.supershade.domain.notification.vault.NotificationVault? = null,
    /** Only to compare bitmap icons of a re-post (see [sameDisplayAs]). */
    private val context: android.content.Context? = null,
) {

    companion object {
        /**
         * Packages for voice recorder and audio recording tools.
         * Their ongoing recording notifications are routed to the Media Card instead of the feed.
         */
        val VOICE_RECORDER_PACKAGES = setOf(
            "com.sec.android.app.voicenote",
            "com.samsung.android.voicenote",
            "com.samsung.android.app.voicerecorder",
            "com.samsung.android.voiceserviceplatform",
            "com.google.android.apps.recorder",
        )

        private val MEDIA_ONLY_PACKAGES = VOICE_RECORDER_PACKAGES

        /**
         * How long a dismissed persistent notification stays hidden. Android ignores a listener's
         * cancel of an ongoing / no-clear notification, but it does honour a snooze, which takes it
         * off the status bar and out of the system shade too. It comes back when the user unsnoozes
         * it (History → Snoozed), when the app re-posts it from scratch, or after a reboot.
         */
        const val HIDE_PERSISTENT_MS = 365L * 24 * 60 * 60 * 1000

        /** A snooze found in Android after a restart, whose end time SuperShade doesn't know. */
        const val UNKNOWN_SNOOZE_END = Long.MAX_VALUE

        /** A post arriving this soon after a snooze request may predate it; anything later means Android woke it. */
        private const val SNOOZE_GRACE_MS = 3_000L

        /**
         * How long a notification whose own button was pressed by a swipe (archive, delete, mark as
         * read) may stay in Android before SuperShade cancels it itself.
         */
        const val APP_ACTION_GRACE_MS = 15_000L

        /** How long an app's cancel is held back, in case the app posts the same key again. */
        private const val APP_CANCEL_HOLD_MS = 400L

        /**
         * Returns true if [sbn] is an ongoing notification from a known media/recording app.
         */
        private fun isMediaOnlyNotification(sbn: android.service.notification.StatusBarNotification): Boolean {
            if (sbn.packageName !in MEDIA_ONLY_PACKAGES) return false
            val flags = sbn.notification?.flags ?: return false
            return (flags and android.app.Notification.FLAG_ONGOING_EVENT) != 0
        }
    }

    private val categoryEngine = CategoryEngine()
    private var currentClassificationMode: ClassificationMode = ClassificationMode.ONE_UI
    private var currentAppOverrides: Map<String, ShadeCategory> = emptyMap()
    private val activeSbns = java.util.concurrent.ConcurrentHashMap<String, StatusBarNotification>()

    private val _notifications = MutableStateFlow<List<ShadeNotification>>(emptyList())
    val notifications: StateFlow<List<ShadeNotification>> = _notifications.asStateFlow()

    fun updateClassificationConfig(mode: ClassificationMode, overrides: Map<String, ShadeCategory>) {
        currentClassificationMode = mode
        currentAppOverrides = overrides
        _notifications.update { current ->
            val updated = current.map { note ->
                val sbn = activeSbns[note.key]
                val newCategory = if (sbn != null) {
                    categoryEngine.categorize(sbn, mode, overrides, adaptiveLoop)
                } else {
                    overrides[note.packageName] ?: note.category
                }
                note.copy(category = newCategory)
            }
            sortNotifications(updated)
        }
    }

    private val _dismissedHistory = MutableStateFlow<List<DismissedNotificationRecord>>(emptyList())
    val dismissedHistory: StateFlow<List<DismissedNotificationRecord>> = _dismissedHistory.asStateFlow()

    private val _voiceRecorderNotification = MutableStateFlow<ShadeNotification?>(null)
    val voiceRecorderNotification: StateFlow<ShadeNotification?> = _voiceRecorderNotification.asStateFlow()

    private val _newNotifications = MutableSharedFlow<ShadeNotification>(extraBufferCapacity = 16)
    val newNotifications: SharedFlow<ShadeNotification> = _newNotifications.asSharedFlow()

    // Pinned notifications: user-selected alerts anchored at top of feed, immune to Clear all
    private val _pinnedKeys = MutableStateFlow<Set<String>>(emptySet())
    val pinnedKeys: StateFlow<Set<String>> = _pinnedKeys.asStateFlow()

    // Accidental dismiss undo buffer (holds last user-dismissed notification for instant restore)
    private val _lastDismissed = MutableStateFlow<ShadeNotification?>(null)
    val lastDismissed: StateFlow<ShadeNotification?> = _lastDismissed.asStateFlow()

    // Smart Snoozed records
    private val _snoozedRecords = MutableStateFlow<List<SnoozeRecord>>(emptyList())
    val snoozedRecords: StateFlow<List<SnoozeRecord>> = _snoozedRecords.asStateFlow()

    // Set by NotificationCollector when the listener service is connected.
    var canceller: ((String) -> Unit)? = null
    var snoozer: ((String, Long) -> Unit)? = null
    var clearAller: (() -> Unit)? = null

    // key → timestamp when snooze expires; in-memory only, rebuilt from Android on listener connect
    private val snoozedUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()
    // key → when SuperShade asked Android to snooze it
    private val snoozeRequestedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * Persistent notifications the user dismissed. Some are taken down and posted again from scratch
     * (Android's "displaying over other apps" notice comes back each time an overlay window opens),
     * which ends the snooze, so each new post is snoozed again. Kept in the Vault until unsnoozed.
     */
    private val keptHidden: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Media notifications are not kept hidden like that: they come back when the player plays. */
    private val untilPlay = HiddenUntilPlay()

    /** Keys saved as live in the Vault this boot, until the listener replay confirms them. */
    @Volatile private var vaultLiveKeys: Set<String> = emptySet()

    /**
     * Fills the shade from the Vault: pins, history, and (after a restart) the saved copies of
     * notifications Android dropped. Call once at startup, off the main thread.
     */
    fun restoreFromVault() {
        keptHidden += vault?.keptHiddenKeys().orEmpty()
        // A notification key is "user|package|id|tag|uid".
        vault?.untilPlayKeys().orEmpty().forEach { untilPlay.restore(it, it.split('|').getOrElse(1) { "" }) }
        val snap = vault?.load() ?: return
        vaultLiveKeys = snap.liveKeys
        _pinnedKeys.update { it + snap.pinnedKeys }
        if (snap.history.isNotEmpty()) {
            _dismissedHistory.update { current -> (current + snap.history).distinctBy { it.key }.take(60) }
        }
        if (snap.restored.isNotEmpty()) {
            _notifications.update { current ->
                val fresh = snap.restored.filter { r -> current.none { it.key == r.key || it.sameContentAs(r) } }
                sortNotifications(current + fresh)
            }
        }
    }

    /** The listener replayed what is live: forget Vault rows removed while SuperShade wasn't running. */
    fun onListenerReplayed(activeKeys: Set<String>, pruneMissing: Boolean = false) {
        val newest = synchronized(replayNew) { replayNew.maxByOrNull { it.postTime }.also { replayNew.clear() } }
        newest?.let { _newNotifications.tryEmit(it) }
        // Notifications removed while the listener was away are gone: drop their rows.
        // Restored (Vault) copies and pinned rows stay. Only after a reconnect: an open-time
        // refresh must not take away a row the user just brought back with Undo.
        val pinned = _pinnedKeys.value
        val stale = if (!pruneMissing) emptySet() else _notifications.value.filter { !it.isRestored && it.key !in activeKeys && it.key !in pinned }.map { it.key }.toSet()
        if (stale.isNotEmpty()) {
            stale.forEach { activeSbns.remove(it); sortTimes.remove(it); vault?.delete(it) }
            _notifications.update { list -> list.filterNot { it.key in stale } }
        }
        // A pinned row whose notification went away stays, as a restored copy (as on removal).
        val gonePinned = if (!pruneMissing) emptyList() else _notifications.value.filter {
            !it.isRestored && it.key in pinned && it.key !in activeKeys && it.isVaultable()
        }.map { it.key }.toSet()
        if (gonePinned.isNotEmpty()) {
            gonePinned.forEach { activeSbns.remove(it); vault?.markRestored(it) }
            _notifications.update { list ->
                list.map { if (it.key in gonePinned) it.copy(isRestored = true, actions = emptyList(), contentIntent = null) else it }
            }
        }
        val saved = vaultLiveKeys
        vaultLiveKeys = emptySet()
        vault?.pruneLive(activeKeys, saved)
    }

    private fun ShadeNotification.sameContentAs(other: ShadeNotification) =
        packageName == other.packageName && title == other.title && text == other.text

    /** Kept through a restart: things the user would still want to see. */
    private fun ShadeNotification.isVaultable() =
        isClearable && !isOngoing && !isGroupSummary && packageName != "com.supershade" &&
            !packageName.startsWith("com.supershade.")

    fun saveHistoryToVault() {
        vault?.saveHistory(_dismissedHistory.value)
    }

    /**
     * Plus: when each notification takes its place in the list. An app re-posting a notification
     * (a step counter, a download, music) refreshes its post time every time, which used to throw
     * it to the top and re-animate the whole list. It now keeps its place; only a new notification,
     * or a non-ongoing one with new words, moves up.
     */
    private val sortTimes = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun sortNotifications(list: List<ShadeNotification>): List<ShadeNotification> {
        val pinned = _pinnedKeys.value
        // sortTimes can change while this runs (the Vault restore works off the main thread).
        // A comparator that sees a value change mid-sort breaks TimSort's contract and throws,
        // so sort on a snapshot taken once.
        val t = list.associate { it.key to (sortTimes[it.key] ?: it.postTime) }
        return list.sortedWith(
            compareByDescending<ShadeNotification> { it.key in pinned }
                .thenByDescending { t[it.key] ?: it.postTime }
                // Equal times keep a fixed order, so a burst doesn't swap rows on every update.
                .thenBy { it.key }
        )
    }

    fun togglePin(key: String) {
        val willPin = key !in _pinnedKeys.value
        _pinnedKeys.update { current ->
            if (key in current) current - key else current + key
        }
        _notifications.update { sortNotifications(it) }
        vault?.setPinned(key, willPin)
        val note = _notifications.value.find { it.key == key }
        if (note != null) {
            adaptiveLoop?.recordInteraction(
                note.packageName,
                note.channelId,
                if (willPin) NotificationInteractionType.PIN else NotificationInteractionType.UNPIN,
            )
        }
    }

    fun isPinned(key: String): Boolean = key in _pinnedKeys.value

    fun snooze(key: String, delayMs: Long) {
        // Snoozing a group summary would snooze its whole group in Android.
        if (heldBackSummary(key)) return
        val now = System.currentTimeMillis()
        val until = now + delayMs
        snoozedUntil[key] = until
        snoozeRequestedAt[key] = now
        val note = _notifications.value.find { it.key == key }
        if (note != null) {
            adaptiveLoop?.recordInteraction(
                note.packageName,
                note.channelId,
                NotificationInteractionType.SNOOZE,
            )
            val record = SnoozeRecord(
                key = key,
                packageName = note.packageName,
                title = note.title,
                text = note.text,
                untilTimestamp = until,
                shadeNotification = note,
            )
            _snoozedRecords.update { current ->
                listOf(record) + current.filter { it.key != key }
            }
        }
        snoozer?.invoke(key, delayMs)
        onNotificationRemoved(key)
    }

    fun unsnooze(key: String) {
        val record = _snoozedRecords.value.find { it.key == key }
        snoozedUntil.remove(key)
        snoozeRequestedAt.remove(key)
        if (keptHidden.remove(key)) vault?.setKeptHiddenKeys(keptHidden)
        forgetUntilPlay(key)
        _snoozedRecords.update { it.filter { r -> r.key != key } }
        val wake = snoozer
        if (wake != null) {
            // Android has no public "unsnooze": re-snoozing for 1 ms makes it re-post right away,
            // and the listener then brings the live notification back here.
            wake(key, 1L)
        } else if (record?.shadeNotification != null) {
            cancelPendingRemoval(key)
            _notifications.update { current ->
                sortNotifications(listOf(record.shadeNotification) + current.filter { it.key != key })
            }
        } else {
            refresh()
        }
    }

    private fun forgetUntilPlay(key: String) {
        if (untilPlay.remove(key)) vault?.setUntilPlayKeys(untilPlay.keys)
    }

    private fun hideUntilPlay(key: String, packageName: String) {
        untilPlay.add(key, packageName)
        vault?.setUntilPlayKeys(untilPlay.keys)
    }

    /** From the media sessions: brings back the media notifications whose player started again. */
    fun onPlayback(playing: Set<String>, busy: Set<String>) {
        // Without the listener Android can't be asked to wake them: try again on the next change.
        val due = untilPlay.onPlayback(playing, busy)
        if (snoozer != null) due.forEach(::unsnooze)
    }

    private fun StatusBarNotification.isMedia(): Boolean =
        notification.extras.containsKey(android.app.Notification.EXTRA_MEDIA_SESSION)

    /**
     * Whether a post from Android for [key] should stay hidden. Android doesn't deliver posts for
     * notifications it holds snoozed, so a post well after the snooze request means it woke up
     * (time ran out, unsnoozed elsewhere, or the app posted it again from scratch): show it.
     */
    private fun isSnoozed(key: String): Boolean {
        val until = snoozedUntil[key] ?: return false
        val now = System.currentTimeMillis()
        val requestedAt = snoozeRequestedAt[key] ?: 0L
        return if (now < until && now - requestedAt < SNOOZE_GRACE_MS) true
        else {
            snoozedUntil.remove(key)
            snoozeRequestedAt.remove(key)
            forgetUntilPlay(key)
            _snoozedRecords.update { it.filter { r -> r.key != key } }
            false
        }
    }

    /** A notification the user hid came back as a new post: snooze it again, quietly. */
    private fun rehide(shade: ShadeNotification) {
        val key = shade.key
        val now = System.currentTimeMillis()
        val until = now + HIDE_PERSISTENT_MS
        snoozedUntil[key] = until
        snoozeRequestedAt[key] = now
        val record = SnoozeRecord(
            key = key,
            packageName = shade.packageName,
            title = shade.title,
            text = shade.text,
            untilTimestamp = until,
            shadeNotification = shade,
        )
        _snoozedRecords.update { current -> listOf(record) + current.filter { it.key != key } }
        mutateList { current -> current.filter { it.key != key } }
        snoozer?.invoke(key, HIDE_PERSISTENT_MS)
    }

    /**
     * The listener (re)connected: list what Android holds snoozed, so hidden persistent
     * notifications can still be restored from History after SuperShade restarts.
     */
    fun onSnoozedReplayed(snoozed: List<StatusBarNotification>) {
        val liveKeys = snoozed.map { it.key }.toSet()
        val known = _snoozedRecords.value.associateBy { it.key }
        val records = snoozed.mapNotNull { sbn ->
            // Hidden for good before media notifications got their own rule.
            if (sbn.isMedia() && keptHidden.remove(sbn.key)) {
                vault?.setKeptHiddenKeys(keptHidden)
                hideUntilPlay(sbn.key, sbn.packageName)
            }
            known[sbn.key] ?: run {
                val shade = sbn.toShadeNotification(
                    categoryEngine.categorize(sbn, currentClassificationMode, currentAppOverrides, adaptiveLoop)
                )
                if (shade.title.isBlank() && shade.text.isBlank() && !shade.hasCustomView) return@mapNotNull null
                snoozedUntil.putIfAbsent(sbn.key, UNKNOWN_SNOOZE_END)
                SnoozeRecord(
                    key = sbn.key,
                    packageName = sbn.packageName,
                    title = shade.title,
                    text = shade.text,
                    untilTimestamp = snoozedUntil[sbn.key] ?: UNKNOWN_SNOOZE_END,
                    shadeNotification = shade,
                    untilPlay = sbn.key in untilPlay,
                )
            }
        }
        // Snoozes Android no longer holds have ended, except ones asked for a moment ago,
        // which Android may not have processed yet.
        val now = System.currentTimeMillis()
        val pending = (snoozedUntil.keys - liveKeys).filter { now - (snoozeRequestedAt[it] ?: 0L) < SNOOZE_GRACE_MS }.toSet()
        (snoozedUntil.keys - liveKeys - pending).forEach { snoozedUntil.remove(it); snoozeRequestedAt.remove(it) }
        _snoozedRecords.value = records + pending.mapNotNull { known[it] }
    }

    fun undoLastDismiss() {
        val note = _lastDismissed.value ?: return
        _lastDismissed.value = null
        if (snoozedUntil.containsKey(note.key)) {
            // A persistent notification that was hidden by snoozing: wake it in Android too.
            _dismissedHistory.update { current -> current.filter { it.key != note.key } }
            unsnooze(note.key)
            return
        }
        _dismissedHistory.update { current -> current.filter { it.key != note.key } }
        // A held-back app cancel must not remove the row the user just restored.
        cancelPendingRemoval(note.key)
        _notifications.update { current ->
            sortNotifications(listOf(note) + current.filter { it.key != note.key })
        }
    }

    fun clearLastDismissed() {
        _lastDismissed.value = null
    }

    fun refresh() {
        com.supershade.service.NotificationCollector.instance?.refreshNotifications()
    }

    /** As [refresh], with the binder calls off the main thread. Call from the main thread. */
    suspend fun refreshOffMain() {
        com.supershade.service.NotificationCollector.instance?.refreshNotificationsOffMain()
    }

    /**
     * Plus: the packages running a foreground service, which Android marks on the notification the
     * service must show. This is the list behind "Active apps" when Shizuku isn't there to ask
     * the system for it.
     */
    fun foregroundServicePackages(): List<String> =
        activeSbns.values
            .filter { (it.notification.flags and android.app.Notification.FLAG_FOREGROUND_SERVICE) != 0 }
            .map { it.packageName }
            .distinct()

    /**
     * State of a batch replay running on the current thread. While it is set, list changes made by
     * [onNotificationPosted] go to [view] instead of the StateFlow, and [postAll] publishes once at
     * the end. Thread-local, so a post arriving on another thread meanwhile is not swallowed.
     */
    private class Batch(val base: List<ShadeNotification>) {
        var view: List<ShadeNotification> = base
        val ops = mutableListOf<(List<ShadeNotification>) -> List<ShadeNotification>>()
    }
    private val batch = ThreadLocal<Batch?>()

    private fun currentList(): List<ShadeNotification> = batch.get()?.view ?: _notifications.value

    /** Changes the list: straight into the StateFlow, or into the working copy during a batch. */
    private fun mutateList(fn: (List<ShadeNotification>) -> List<ShadeNotification>) {
        val b = batch.get()
        if (b == null) {
            _notifications.update(fn)
        } else {
            b.view = fn(b.view)
            b.ops += fn
        }
    }

    /**
     * Applies a whole listener replay with a single list emission instead of one per notification
     * (each used to re-sort and re-render the shade while it was opening). Every rule of
     * [onNotificationPosted] still applies to each one.
     */
    /**
     * @param fetchedAt uptime when [sbns] was read from Android, if that was off the main thread:
     * a notification removed or re-posted since then is newer than this copy, which mustn't
     * bring the row back or roll it back to older content.
     */
    fun postAll(sbns: List<StatusBarNotification>, replay: Boolean = true, fetchedAt: Long = 0L) {
        @Suppress("NAME_SHADOWING")
        val sbns = if (fetchedAt <= 0L) sbns else sbns.filterNot { sbn ->
            (removedAt[sbn.key] ?: Long.MIN_VALUE) >= fetchedAt ||
                (activeSbns[sbn.key]?.postTime ?: Long.MIN_VALUE) > sbn.postTime
        }
        if (sbns.isEmpty() || batch.get() != null) {
            sbns.forEach { onNotificationPosted(it, replay) }
            return
        }
        val b = Batch(_notifications.value)
        batch.set(b)
        try {
            sbns.forEach { onNotificationPosted(it, replay) }
        } finally {
            batch.remove()
            if (b.ops.isNotEmpty()) {
                // If the list changed meanwhile (Vault restore on another thread), redo the same
                // changes on the newer list instead of overwriting it.
                if (!_notifications.compareAndSet(b.base, b.view)) {
                    _notifications.update { cur -> b.ops.fold(cur) { list, op -> op(list) } }
                }
            }
        }
    }

    /**
     * Plus: an app cancelling a notification and posting the same key again (a new message) would
     * animate the row out, log it as dismissed, and then count the post as new (a second pop-up).
     * An app cancel is therefore held back for a moment; a post for the key inside that window
     * cancels the removal and is treated as an update.
     */
    private val pendingRemoval = java.util.concurrent.ConcurrentHashMap<String, Runnable>()

    private fun cancelPendingRemoval(key: String): Boolean {
        val r = pendingRemoval.remove(key) ?: return false
        mainHandler.removeCallbacks(r)
        return true
    }

    /** New notifications found by a listener replay; only the newest gets a pop-up. */
    private val replayNew = java.util.Collections.synchronizedList(mutableListOf<ShadeNotification>())

    /** Called before a listener replay: drops leftovers of a replay that failed part-way. */
    fun beginReplay() = replayNew.clear()

    fun onNotificationPosted(sbn: StatusBarNotification, replay: Boolean = false) {
        // A post right after an app cancel of the same key: keep the row and update it in place.
        val hadPending = cancelPendingRemoval(sbn.key)
        val reachedList = handlePost(sbn, replay)
        // The post was dropped (blank, snoozed, hidden...): the cancel still stands.
        if (hadPending && !reachedList) finishRemoval(sbn.key, android.service.notification.NotificationListenerService.REASON_APP_CANCEL)
    }

    /** Returns true when the post was applied to (or matched) the list, false when it was dropped. */
    private fun handlePost(sbn: StatusBarNotification, replay: Boolean): Boolean {
        activeSbns[sbn.key] = sbn
        // A swipe pressed this notification's own button: keep the same post hidden while the
        // app acts on it; a new post from the app (an update) shows as usual.
        val awaited = awaitingApp[sbn.key]
        if (awaited != null) {
            if (awaited == sbn.postTime) return false
            awaitingApp.remove(sbn.key)
        }

        // Apps like Samsung Voice Recorder post an ongoing MediaStyle service notification
        // while also registering a MediaSession. Suppress them from the notification feed;
        // they are routed to the media card.
        if (isMediaOnlyNotification(sbn)) {
            val category = categoryEngine.categorize(sbn, currentClassificationMode, currentAppOverrides, adaptiveLoop)
            val shade = sbn.toShadeNotification(category)
            _voiceRecorderNotification.value = shade
            return false
        }

        val category = categoryEngine.categorize(sbn, currentClassificationMode, currentAppOverrides, adaptiveLoop)
        val shade = sbn.toShadeNotification(category)

        if (shade.title.isBlank() && shade.text.isBlank() && !shade.hasCustomView) return false
        // Checked before isSnoozed: Android re-posts some of these several times in a row (one per
        // overlay window), and every post it delivers is showing in the system shade, so each one
        // must be snoozed again, even inside the grace window.
        if (shade.key in keptHidden && sbn.isMedia()) {
            // Hidden for good before media notifications got their own rule: it may show again.
            keptHidden.remove(shade.key)
            vault?.setKeptHiddenKeys(keptHidden)
            snoozedUntil.remove(shade.key)
            _snoozedRecords.update { it.filter { r -> r.key != shade.key } }
        }
        if (shade.key in keptHidden && snoozer != null) {
            rehide(shade)
            return false
        }
        if (isSnoozed(shade.key)) return false
        // Android delivered it, so it isn't hidden any more (a reboot, or a fresh post).
        forgetUntilPlay(shade.key)

        // Capture whether this key is genuinely new BEFORE updating the list.
        val existing = currentList().firstOrNull { it.key == shade.key }
        val isNew = existing == null

        // Plus: a notification already in the list is updated where it stands. It moves to the top
        // only when it is new, or (not being an ongoing one, or a progress bar) says something new.
        // A restored (Vault) copy being replaced by its live notification counts as new.
        val moveUp = existing == null || existing.isRestored ||
            (!shade.isOngoing && shade.progressMax == 0 && (existing.title != shade.title || existing.text != shade.text))
        if (moveUp) sortTimes[shade.key] = shade.postTime
        else if (!sortTimes.containsKey(shade.key)) sortTimes[shade.key] = existing?.postTime ?: shade.postTime

        // A re-post that changes nothing on screen (Android re-posts a whole app's notifications
        // when it auto-groups them): Icon, Bitmap and RemoteInput compare by identity, so each
        // copy looked "changed", re-rendered the feed and reloaded every avatar. Skip it.
        if (!moveUp && existing != null && existing.sameDisplayAs(shade, context)) return true

        if (shade.isVaultable()) vault?.save(shade, pinned = shade.key in _pinnedKeys.value)

        mutateList { current ->
            if (!moveUp && current.any { it.key == shade.key } &&
                current.none { it.isRestored && it.sameContentAs(shade) }
            ) {
                return@mutateList current.map { if (it.key == shade.key) shade else it }
            }
            // The live notification replaces its restored copy, matched by key or content
            // (some apps repost after a restart under a new id).
            val without = current.filter {
                it.key != shade.key && !(it.isRestored && it.sameContentAs(shade))
            }
            // A group shows its children, not the summary (which repeats them). Worse, dismissing
            // a summary makes Android cancel every child with it. So a summary stays out while
            // its group has children here, and a child arriving after its summary takes it out.
            // Matched on the system group key, which also covers Android's auto-groups.
            fun sameGroup(n: ShadeNotification) =
                n.packageName == shade.packageName && activeSbns[n.key]?.groupKey == sbn.groupKey
            if (shade.isGroupSummary && without.any { !it.isGroupSummary && sameGroup(it) }) {
                without
            } else {
                val rest = if (!shade.isGroupSummary) {
                    without.filterNot { it.isGroupSummary && sameGroup(it) }
                } else without
                sortNotifications(listOf(shade) + rest)
            }
        }

        // Only show a heads-up peek card for genuinely new, non-summary, non-ongoing notifications.
        // Updates to existing notifications or ongoing services shouldn't spam toasts.
        val ownApp = shade.packageName == "com.supershade" || shade.packageName.startsWith("com.supershade.")
        val ownAlert = ownApp && shade.channelId == com.supershade.plus.ShizukuWatch.CHANNEL_ID
        if (isNew && !shade.isGroupSummary && !shade.isOngoing && (!ownApp || ownAlert)) {
            // A replay after the listener reconnects (often at unlock) would pop up everything
            // that came in meanwhile, one after another. Collect them; one pop-up follows.
            if (replay) replayNew += shade else _newNotifications.tryEmit(shade)
        }
        return true
    }

    /** key -> uptime of its last removal, for [postAll]'s off-main replay. Kept small. */
    private val removedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun onNotificationRemoved(key: String, reason: Int = 0) {
        removedAt[key] = android.os.SystemClock.uptimeMillis()
        if (removedAt.size > 128) {
            val cutoff = android.os.SystemClock.uptimeMillis() - 60_000L
            removedAt.entries.removeIf { it.value < cutoff }
        }
        activeSbns.remove(key)
        awaitingApp.remove(key)
        if (_voiceRecorderNotification.value?.key == key) {
            _voiceRecorderNotification.value = null
        }
        // A newer removal of the same key replaces a held-back one.
        cancelPendingRemoval(key)
        // Only an app's own cancel is held back (it may repost at once). A user dismissal,
        // a snooze and the like take effect immediately.
        if (reason == android.service.notification.NotificationListenerService.REASON_APP_CANCEL &&
            _notifications.value.any { it.key == key }
        ) {
            // sortTimes stays until the removal is final, so an update keeps its place.
            val r = Runnable {
                pendingRemoval.remove(key)
                // A listener reconnect in the meantime may have kept the row as a restored copy
                // (a pinned one): that copy stays until the user dismisses it.
                if (currentList().find { it.key == key }?.isRestored == true) return@Runnable
                finishRemoval(key, reason)
            }
            pendingRemoval[key] = r
            mainHandler.postDelayed(r, APP_CANCEL_HOLD_MS)
            return
        }
        finishRemoval(key, reason)
    }

    /** The removal proper: pinned-withdrawal rule, history record, Vault copy, list row. */
    private fun finishRemoval(key: String, reason: Int) {
        sortTimes.remove(key)
        val removed = currentList().find { it.key == key }
        // An app withdrawing a pinned notification (read elsewhere, say) doesn't take it away:
        // it stays as a restored copy until the user dismisses it.
        val appWithdrew = reason == android.service.notification.NotificationListenerService.REASON_APP_CANCEL ||
            reason == android.service.notification.NotificationListenerService.REASON_APP_CANCEL_ALL ||
            reason == android.service.notification.NotificationListenerService.REASON_GROUP_SUMMARY_CANCELED
        if (removed != null && !removed.isRestored && appWithdrew && key in _pinnedKeys.value && removed.isVaultable()) {
            vault?.markRestored(key)
            mutateList { current ->
                current.map { if (it.key == key) it.copy(isRestored = true, actions = emptyList(), contentIntent = null) else it }
            }
            return
        }
        vault?.delete(key)
        if (removed != null && removed.packageName != "com.supershade") {
            val record = DismissedNotificationRecord(
                key = removed.key,
                packageName = removed.packageName,
                title = removed.title,
                text = removed.text,
                postTime = removed.postTime,
                dismissedTime = System.currentTimeMillis(),
                category = removed.category,
                isClearable = removed.isClearable,
                channelId = removed.channelId,
                removalReason = reason,
            )
            _dismissedHistory.update { current ->
                (listOf(record) + current.filter { it.key != key }).take(60)
            }
        }
        mutateList { current -> current.filter { it.key != key } }
    }

    /** Plus: a notification marked to go away once opened goes, as the system shade does it. */
    fun autoCancelAfterLaunch(key: String) {
        if (key in _pinnedKeys.value) return
        val sbn = activeSbns[key] ?: return
        if (sbn.notification.flags and android.app.Notification.FLAG_AUTO_CANCEL != 0 && sbn.isClearable) {
            if (heldBackSummary(key)) return
            canceller?.invoke(key)
        }
    }

    private val StatusBarNotification.isSummary: Boolean
        get() = notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY != 0

    /**
     * The other notifications Android holds in [sbn]'s group. Matched on the system group key,
     * which also covers Android's own auto-groups (an app's ungrouped notifications bundled
     * under a system-made summary).
     */
    private fun liveGroupChildren(sbn: StatusBarNotification): List<StatusBarNotification> =
        activeSbns.values.filter {
            it.key != sbn.key && !it.isSummary &&
                it.packageName == sbn.packageName && it.groupKey == sbn.groupKey
        }

    /**
     * Cancelling (or snoozing) a group summary makes Android take every child in the group with
     * it. So a summary whose group still has live notifications is only taken out of SuperShade's
     * list, never cancelled in Android; it goes when its last child is dismissed. Returns true
     * when [key] was held back like that.
     */
    private fun heldBackSummary(key: String): Boolean {
        val sbn = activeSbns[key] ?: return false
        if (!sbn.isSummary || liveGroupChildren(sbn).isEmpty()) return false
        _notifications.update { current -> current.filter { it.key != key } }
        return true
    }

    /**
     * The user dismissed [child]: if it was the last one in its group, the group's summary goes
     * too, as in the system shade (otherwise it would linger there on its own).
     */
    private fun cancelOrphanedSummary(child: StatusBarNotification) {
        if (child.isSummary || child.notification.group == null && child.overrideGroupKey == null) return
        val rest = activeSbns.values.filter {
            it.key != child.key && it.packageName == child.packageName && it.groupKey == child.groupKey
        }
        val summary = rest.singleOrNull() ?: return
        if (summary.isSummary && summary.isClearable && summary.key !in _pinnedKeys.value) {
            canceller?.invoke(summary.key)
        }
    }

    /** key -> postTime of a notification whose own button a swipe pressed; hidden while the app acts. */
    private val awaitingApp = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val mainHandler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    /**
     * A swipe pressed [key]'s own button (archive, delete, mark as read). The card goes from the
     * shade, but the notification is NOT cancelled in Android: cancelling it fires the app's
     * "notification cleared" intent alongside the action, and Gmail then drops the archive (the
     * mail stays unread in the inbox). The app removes its notification itself once the action
     * runs. If the app posts an update (an "Archived · Undo" notice, say) it shows again; if it
     * leaves the very same notification there for [APP_ACTION_GRACE_MS], it is cancelled then.
     */
    fun removeAfterAppAction(key: String) {
        val sbn = activeSbns[key]
        _notifications.update { current -> current.filter { it.key != key } }
        if (sbn == null) return
        awaitingApp[key] = sbn.postTime
        mainHandler.postDelayed({
            val stamp = awaitingApp[key] ?: return@postDelayed
            val live = activeSbns[key]
            awaitingApp.remove(key)
            if (live != null && live.postTime == stamp) cancelAndRemove(key)
        }, APP_ACTION_GRACE_MS)
    }

    fun cancelAndRemove(key: String) {
        if (heldBackSummary(key)) return
        val target = _notifications.value.find { it.key == key }
        val mediaSwipe = if (activeSbns[key]?.isMedia() == true) context?.let(PlusSettings::mediaSwipe) ?: PlusSettings.MEDIA_SWIPE_UNTIL_PLAY else null
        // "Don't hide" leaves a media notification to the plain cancel below.
        if (target != null && target.isOngoing && !target.isRestored && snoozer != null &&
            mediaSwipe != PlusSettings.MEDIA_SWIPE_DONT_HIDE
        ) {
            // Android ignores a cancel for a persistent notification, so it would stay on the
            // status bar and in the system shade. Snoozing hides it there as well.
            snooze(key, HIDE_PERSISTENT_MS)
            if (mediaSwipe == PlusSettings.MEDIA_SWIPE_UNTIL_PLAY) {
                hideUntilPlay(key, target.packageName)
                _snoozedRecords.update { list -> list.map { if (it.key == key) it.copy(untilPlay = true) else it } }
            } else if (keptHidden.add(key)) {
                vault?.setKeptHiddenKeys(keptHidden)
            }
            _lastDismissed.value = target
            return
        }
        if (target != null) {
            if (target.isClearable) {
                _lastDismissed.value = target
            }
            val elapsed = System.currentTimeMillis() - target.postTime
            val isFast = elapsed in 0..4000L
            adaptiveLoop?.recordInteraction(
                target.packageName,
                target.channelId,
                if (isFast) NotificationInteractionType.FAST_DISMISS else NotificationInteractionType.DISMISS,
            )
        }
        val cancel = canceller
        if (cancel == null) {
            android.util.Log.w("SuperShade/Repo", "Dismiss of $key while the notification listener is disconnected")
        }
        val sbn = activeSbns[key]
        cancel?.invoke(key)
        onNotificationRemoved(key, android.service.notification.NotificationListenerService.REASON_CANCEL)
        if (cancel != null && sbn != null) cancelOrphanedSummary(sbn)
    }

    fun cancelAll() {
        val now = System.currentTimeMillis()
        val pinned = _pinnedKeys.value
        // Pinned and ongoing notifications are immune to Clear all
        val dismissible = _notifications.value.filter { it.isClearable && it.key !in pinned }
        val newRecords = dismissible.map { note ->
            DismissedNotificationRecord(
                key = note.key,
                packageName = note.packageName,
                title = note.title,
                text = note.text,
                postTime = note.postTime,
                dismissedTime = now,
                category = note.category,
                isClearable = note.isClearable,
                channelId = note.channelId,
            )
        }
        _dismissedHistory.update { current ->
            (newRecords + current).distinctBy { it.key }.take(60)
        }
        dismissible.forEach { note ->
            adaptiveLoop?.recordInteraction(note.packageName, note.channelId, NotificationInteractionType.CLEAR_ALL)
        }
        if (clearAller != null) {
            clearAller?.invoke()
        } else {
            dismissible.forEach { note -> canceller?.invoke(note.key) }
        }
        _notifications.update { current -> current.filter { !it.isClearable || it.key in pinned } }
        vault?.deleteAllExcept(pinned)
    }

    fun recordLaunch(note: ShadeNotification) {
        adaptiveLoop?.recordInteraction(
            note.packageName,
            note.channelId,
            NotificationInteractionType.CLICK,
        )
    }

    fun recordReply(note: ShadeNotification) {
        adaptiveLoop?.recordInteraction(
            note.packageName,
            note.channelId,
            NotificationInteractionType.REPLY,
        )
    }

    fun clearAll() {
        val pinned = _pinnedKeys.value
        _notifications.update { current -> current.filter { it.key in pinned } }
    }

    fun clearDismissedHistory() {
        _dismissedHistory.value = emptyList()
    }
}

/**
 * Whether [other] looks the same on screen. Pictures and icons are compared by content (an app
 * may re-post with the real avatar in place of a placeholder); anything not cheap to compare
 * counts as changed.
 */
private fun ShadeNotification.sameDisplayAs(other: ShadeNotification, ctx: android.content.Context?): Boolean =
    key == other.key && title == other.title && text == other.text && subText == other.subText &&
        category == other.category && isGroupSummary == other.isGroupSummary && groupKey == other.groupKey &&
        postTime == other.postTime && isClearable == other.isClearable && isOngoing == other.isOngoing &&
        progress == other.progress && progressMax == other.progressMax &&
        isProgressIndeterminate == other.isProgressIndeterminate && isConversation == other.isConversation &&
        conversationTitle == other.conversationTitle && otpCode == other.otpCode && isVipAlert == other.isVipAlert &&
        isRestored == other.isRestored && isEmail == other.isEmail && channelId == other.channelId &&
        contentIntent == other.contentIntent &&
        // RemoteViews has no content equality; a new one is a new look (a live workout timer...).
        customView === other.customView && customBigView === other.customBigView &&
        sameIcon(largeIcon, other.largeIcon, ctx) && sameIcon(smallIcon, other.smallIcon, ctx) &&
        (picture === other.picture || (picture != null && other.picture != null && picture.sameAs(other.picture))) &&
        actions.size == other.actions.size &&
        actions.indices.all { i ->
            actions[i].label == other.actions[i].label &&
                actions[i].semanticAction == other.actions[i].semanticAction &&
                actions[i].pendingIntent == other.actions[i].pendingIntent &&
                (actions[i].replyInput == null) == (other.actions[i].replyInput == null)
        }

private fun sameIcon(a: android.graphics.drawable.Icon?, b: android.graphics.drawable.Icon?, ctx: android.content.Context?): Boolean {
    if (a === b) return true
    if (a == null || b == null || a.type != b.type) return false
    return try {
        when (a.type) {
            android.graphics.drawable.Icon.TYPE_RESOURCE ->
                a.resId == b.resId && a.resPackage == b.resPackage
            android.graphics.drawable.Icon.TYPE_URI,
            android.graphics.drawable.Icon.TYPE_URI_ADAPTIVE_BITMAP -> a.uri == b.uri
            // A bitmap icon only wraps its bitmap here (no decoding).
            android.graphics.drawable.Icon.TYPE_BITMAP -> {
                val c = ctx ?: return false
                val ba = (a.loadDrawable(c) as? android.graphics.drawable.BitmapDrawable)?.bitmap
                val bb = (b.loadDrawable(c) as? android.graphics.drawable.BitmapDrawable)?.bitmap
                ba != null && bb != null && ba.sameAs(bb)
            }
            else -> false
        }
    } catch (_: Exception) { false }
}
