package com.supershade.plus

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.supershade.MainActivity
import com.supershade.R
import com.supershade.settings.ShadeSettings
import com.supershade.shizuku.ShizukuPlusConnector
import com.supershade.shizuku.StatusBarGovernor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Posts a notification when a setting that needs Shizuku (or a fork such as ShizukuPlus or
 * Shevery) is on, but Shizuku isn't installed, isn't running or hasn't allowed SuperShade.
 * The notification goes away by itself once Shizuku is back or those settings are off.
 * Runs for the lifetime of [com.supershade.service.ShadeService].
 */
class ShizukuWatch(
    private val context: Context,
    private val connector: ShizukuPlusConnector,
    private val governor: StatusBarGovernor,
    private val settings: ShadeSettings,
) {
    enum class Problem { NOT_INSTALLED, NOT_RUNNING, NO_PERMISSION, HELPER_NOT_CONNECTED }

    private val manager = context.getSystemService(NotificationManager::class.java)
    private val tick = MutableStateFlow(0)
    private var pollJob: Job? = null
    private var receiver: BroadcastReceiver? = null
    private var shownProblem: Problem? = null

    fun start(scope: CoroutineScope) {
        createChannel()

        // "Don't warn again" from the notification. Registered only while the service runs,
        // which is the only time the notification exists.
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                when (intent.action) {
                    ACTION_MUTE -> PlusSettings.put(context, PlusSettings.SHIZUKU_WARNING, false)
                    else -> tick.value++ // screen on / unlocked: look again now
                }
            }
        }
        receiver = r
        ContextCompat.registerReceiver(
            context, r,
            IntentFilter(ACTION_MUTE).apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        // Shizuku's permission can be granted from its own app without telling us, so
        // look again now and then; pingBinder is cheap.
        pollJob = scope.launch {
            while (isActive) {
                delay(POLL_MS)
                // Nobody can act on a warning with the screen off; screen-on looks again anyway.
                val power = context.getSystemService(android.os.PowerManager::class.java)
                if (power?.isInteractive != false) tick.value++
            }
        }

        val plusChanges: Flow<Unit> = PlusSettings.changes(context)
            .filter { it in WATCHED_KEYS }
            .map { }
            .onStart { emit(Unit) }

        var pending: Job? = null
        val shizukuState = combine(
            connector.isConnected,
            connector.hasPermissionFlow,
            governor.isCommanderConnected,
            tick,
        ) { _, _, helper, _ -> helper }
        combine(settings.blockSystemShade, plusChanges, shizukuState) { blockShade, _, helper ->
            connector.updatePermissionState()
            val features = neededBy(blockShade)
            if (features.isEmpty() || !PlusSettings.shizukuWarning(context)) null
            else problem(helper)?.let { p ->
                // Only the home swipe needs the helper; the rest still work without it.
                p to if (p == Problem.HELPER_NOT_CONNECTED) helperFeatures() else features
            }
        }
            // Shizuku and package-manager calls: keep them off the main thread.
            .flowOn(Dispatchers.IO)
            .distinctUntilChanged()
            .onEach { result ->
                pending?.cancel()
                if (result == null) {
                    clear()
                } else if (shownProblem != null) {
                    // Already warning: just keep the text current.
                    show(result.first, result.second)
                } else {
                    // Give Shizuku a moment (it may still be connecting after a boot or restart).
                    pending = scope.launch {
                        delay(GRACE_MS)
                        show(result.first, result.second)
                    }
                }
            }
            .launchIn(scope)
    }

    fun stop() {
        pollJob?.cancel()
        pollJob = null
        receiver?.let { runCatching { context.unregisterReceiver(it) } }
        receiver = null
        clear()
    }

    private fun problem(helperConnected: Boolean): Problem? = when {
        // The home swipe and volume skip run only through SuperShade's Shizuku helper; the rest fall back
        // to plain Shizuku shell commands.
        connector.hasPermission() ->
            if (!helperConnected && helperFeatures().isNotEmpty()) Problem.HELPER_NOT_CONNECTED else null
        runCatching { rikka.shizuku.Shizuku.pingBinder() }.getOrDefault(false) -> Problem.NO_PERMISSION
        !connector.isInstalled() -> Problem.NOT_INSTALLED
        else -> Problem.NOT_RUNNING
    }

    /** The enabled features that need Shizuku, as short names for the notification. */
    private fun neededBy(blockShade: Boolean): List<String> = buildList {
        if (blockShade) add("blocking the system shade")
        if (PlusSettings.strictBlock(context)) add("never letting the system shade open")
        if (homeSwipeWanted()) add("the home screen swipe")
        if (PlusSettings.hideSystemPopups(context)) add("hiding the system's pop-ups")
        if (PlusSettings.volumeSkip(context)) add("long-press track skip with the screen off")
    }

    /** The enabled features that run only through SuperShade's Shizuku helper. */
    private fun helperFeatures(): List<String> = buildList {
        if (homeSwipeWanted()) add("the home screen swipe")
        if (PlusSettings.volumeSkip(context)) add("long-press track skip with the screen off")
    }

    /** Same conditions as [HomeSwipe.refresh], minus the helper. */
    private fun homeSwipeWanted() = PlusSettings.homeSwipeDirect(context) &&
        (PlusSettings.shadePanelAction(context) != PlusSettings.PANEL_SYSTEM ||
            PlusSettings.controlCenterAction(context) != PlusSettings.PANEL_SYSTEM)

    private fun show(problem: Problem, features: List<String>) {
        shownProblem = problem
        val title = when (problem) {
            Problem.NOT_INSTALLED -> "Shizuku isn't installed"
            Problem.NOT_RUNNING -> "Shizuku isn't running"
            Problem.NO_PERMISSION -> "SuperShade isn't allowed to use Shizuku"
            Problem.HELPER_NOT_CONNECTED -> "SuperShade's Shizuku helper isn't connected"
        }
        val fix = when (problem) {
            Problem.NOT_INSTALLED -> "Install Shizuku (or ShizukuPlus / Shevery), or turn these settings off."
            Problem.NOT_RUNNING -> "Tap to open Shizuku and start it."
            Problem.NO_PERMISSION -> "Tap to open SuperShade and allow it in Setup & permissions."
            Problem.HELPER_NOT_CONNECTED -> "Restart Shizuku, or turn SuperShade off and on again."
        }
        val text = "Not working now: ${features.joinToString()}. $fix"

        val openIntent = if (problem == Problem.NOT_RUNNING) {
            connector.getManagerPackage()?.let { connector.getManagerLaunchIntent() }
        } else null
        val contentIntent = PendingIntent.getActivity(
            context, 0,
            openIntent ?: Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val muteIntent = PendingIntent.getBroadcast(
            context, 1,
            Intent(ACTION_MUTE).setPackage(context.packageName),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_shade)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(contentIntent)
            .addAction(Notification.Action.Builder(null, "Don't warn again", muteIntent).build())
            .setOnlyAlertOnce(true)
            .setOngoing(false)
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
    }

    private fun clear() {
        // Always cancel: a restarted service may find a warning the old one left up.
        shownProblem = null
        runCatching { manager.cancel(NOTIFICATION_ID) }
    }

    private fun createChannel() = createAlertChannel(context)

    companion object {
        /** SuperShade's own warnings (Shizuku, notification access). High: they pop up with sound. */
        const val CHANNEL_ID = "supershade_alerts"
        private const val OLD_CHANNEL_ID = "supershade_shizuku_status"

        fun createAlertChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            // The first version used a quiet channel; a channel's importance can't be raised later.
            runCatching { manager.deleteNotificationChannel(OLD_CHANNEL_ID) }
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "SuperShade warnings", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "When something SuperShade needs stops working: Shizuku, notification access"
                    setShowBadge(false)
                }
            )
        }
        const val NOTIFICATION_ID = 1002
        private const val ACTION_MUTE = "com.supershade.action.MUTE_SHIZUKU_WARNING"
        private const val GRACE_MS = 10_000L
        private const val POLL_MS = 60_000L
        private val WATCHED_KEYS = setOf(
            PlusSettings.STRICT_BLOCK,
            PlusSettings.HOME_SWIPE_DIRECT,
            PlusSettings.HIDE_SYSTEM_POPUPS,
            PlusSettings.SHIZUKU_WARNING,
            PlusSettings.VOLUME_SKIP,
            PlusSettings.SHADE_PANEL_ACTION,
            PlusSettings.CONTROL_CENTER_ACTION,
        )
    }
}
