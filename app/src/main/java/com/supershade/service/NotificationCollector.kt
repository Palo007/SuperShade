package com.supershade.service

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.supershade.domain.notification.NotificationRepository
import com.supershade.settings.ShadeSettings
import com.supershade.settings.isNotificationHidden
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

/**
 * Listens for posted/removed notifications from the system and forwards them
 * to [NotificationRepository], which owns the authoritative in-memory list.
 *
 * The service must be enabled by the user via Settings → Notification Access.
 * Once connected, [onListenerConnected] replays all currently active notifications
 * so the shade starts fully populated.
 */
class NotificationCollector : NotificationListenerService() {

    companion object {
        private const val TAG = "SuperShade/NLS"
        @Volatile var instance: NotificationCollector? = null
            private set
        private val _connected = kotlinx.coroutines.flow.MutableStateFlow(false)
        /** Whether the system has SuperShade's listener bound (it can read notifications). */
        val connected: kotlinx.coroutines.flow.StateFlow<Boolean> = _connected
    }

    private val repository: NotificationRepository by inject()
    private val settings: ShadeSettings by inject()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var hiddenJob: Job? = null
    private var activeJob: Job? = null

    /**
     * Channels and apps turned off from the shade's long-press menu. SuperShade's own list
     * filters them, but the system still has them (status bar icon, HyperOS's shade), so the
     * listener clears them there as well. Ongoing ones can't be cleared by a listener and stay.
     */
    @Volatile private var hidden: Set<String> = emptySet()

    private fun isTurnedOff(sbn: StatusBarNotification): Boolean =
        sbn.isClearable && isNotificationHidden(sbn.packageName, sbn.notification?.channelId, hidden)

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (isTurnedOff(sbn)) {
            try { cancelNotification(sbn.key) } catch (e: Exception) {
                android.util.Log.w(TAG, "cancel of turned-off ${sbn.key} failed", e)
            }
            return
        }
        repository.onNotificationPosted(sbn)
        com.supershade.plus.SystemPopupApps.onPosted(this, sbn)
    }

    /** Only reaches a privileged listener (companion link): lets new channels be lowered before they pop. */
    override fun onNotificationChannelModified(
        pkg: String,
        user: android.os.UserHandle,
        channel: android.app.NotificationChannel,
        modificationType: Int,
    ) {
        com.supershade.plus.SystemPopupApps.onChannelModified(this, pkg, user, channel, modificationType)
    }

    /** Clears every active notification the turned-off list now covers. */
    private fun clearTurnedOff() {
        if (hidden.isEmpty()) return
        val active = try { activeNotifications } catch (_: Exception) { null } ?: return
        for (sbn in active) {
            if (isTurnedOff(sbn)) {
                try { cancelNotification(sbn.key) } catch (e: Exception) {
                    android.util.Log.w(TAG, "cancel of turned-off ${sbn.key} failed", e)
                }
            }
        }
    }

    /**
     * The 3-argument form carries why the notification went away (user dismiss, app cancel,
     * snooze, and so on). The Vault needs that to tell "the app withdrew this" apart from
     * "the user cleared it". Overriding this one means the shorter overloads aren't called.
     */
    override fun onNotificationRemoved(
        sbn: StatusBarNotification,
        rankingMap: RankingMap?,
        reason: Int,
    ) {
        repository.onNotificationRemoved(sbn.key, reason)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        _connected.value = true
        repository.canceller = { key ->
            try {
                cancelNotification(key)
            } catch (e: Exception) {
                android.util.Log.w(TAG, "cancelNotification failed for $key", e)
            }
        }
        repository.snoozer = { key, durationMs ->
            try {
                snoozeNotification(key, durationMs)
            } catch (e: Exception) {
                android.util.Log.w(TAG, "snoozeNotification failed for $key", e)
            }
        }
        repository.clearAller = {
            try {
                cancelAllNotifications()
            } catch (e: Exception) {
                android.util.Log.w(TAG, "cancelAllNotifications failed", e)
            }
        }
        refreshNotifications(reconnected = true)
        com.supershade.plus.SystemPopupApps.onListenerConnected(this)
        activeJob?.cancel()
        activeJob = scope.launch {
            settings.isActive.distinctUntilChanged().collect { on ->
                com.supershade.plus.SystemPopupApps.setShadeActive(this@NotificationCollector, on)
            }
        }
        hiddenJob?.cancel()
        hiddenJob = scope.launch {
            settings.hiddenChannels.distinctUntilChanged().collect { set ->
                hidden = set
                clearTurnedOff()
            }
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        instance = null
        _connected.value = false
        com.supershade.plus.SystemPopupApps.onListenerDisconnected()
        activeJob?.cancel()
        activeJob = null
        hiddenJob?.cancel()
        hiddenJob = null
        repository.canceller = null
        repository.snoozer = null
        repository.clearAller = null
    }

    /**
     * The shade-open refresh: the two binder calls (the whole active list, a large parcel, and the
     * snoozed list) run off the main thread, so the first frame of the pull isn't held up by
     * them. The results are applied on the main thread, as every other listener callback is.
     */
    suspend fun refreshNotificationsOffMain() {
        val fetchedAt = android.os.SystemClock.uptimeMillis()
        val (current, snoozed) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val a = try { activeNotifications?.toList() } catch (_: Exception) { null }
            val s = try { snoozedNotifications?.toList() } catch (_: Exception) { null }
            a to s
        }
        if (current != null) {
            try {
                repository.beginReplay()
                repository.postAll(current, replay = true, fetchedAt = fetchedAt)
                repository.onListenerReplayed(current.map { it.key }.toSet(), pruneMissing = false)
            } catch (_: Exception) {}
        }
        if (snoozed != null) {
            try { repository.onSnoozedReplayed(snoozed) } catch (_: Exception) {}
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    fun refreshNotifications(reconnected: Boolean = false) {
        try {
            val current = activeNotifications ?: return
            repository.beginReplay()
            // One list emission for the whole replay, not one per notification.
            repository.postAll(current.toList(), replay = true)
            repository.onListenerReplayed(current.map { it.key }.toSet(), pruneMissing = reconnected)
        } catch (_: Exception) {}
        try {
            val snoozed = snoozedNotifications?.toList().orEmpty()
            repository.onSnoozedReplayed(snoozed)
        } catch (e: Exception) {
            android.util.Log.w(TAG, "getSnoozedNotifications failed", e)
        }
    }
}
