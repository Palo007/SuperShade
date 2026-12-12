package com.supershade.plus

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.provider.Settings
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.supershade.R
import com.supershade.service.NotificationCollector
import com.supershade.shizuku.ShizukuGrants
import com.supershade.shizuku.StatusBarGovernor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keeps SuperShade's notification listener bound. Without it the shade is empty even though
 * notification access is on. HyperOS/MIUI refuses to bind it when SuperShade's "Autostart" is
 * off (after an update or a kill), so with Shizuku this turns Autostart on and asks for a rebind.
 * If the listener still doesn't come back, a notification says how to fix it.
 * Runs for the lifetime of [com.supershade.service.ShadeService].
 */
class ListenerGuard(
    private val context: Context,
    private val governor: StatusBarGovernor,
) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val component = ComponentName(context, NotificationCollector::class.java)
    private val tick = MutableStateFlow(0)
    private var receiver: BroadcastReceiver? = null
    private var pollJob: Job? = null

    fun start(scope: CoroutineScope) {
        ShizukuWatch.createAlertChannel(context)
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) { tick.value++ }
        }
        receiver = r
        ContextCompat.registerReceiver(
            context, r,
            IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_USER_PRESENT) },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        pollJob = scope.launch {
            while (isActive) {
                delay(POLL_MS)
                val power = context.getSystemService(android.os.PowerManager::class.java)
                if (power?.isInteractive != false) tick.value++
            }
        }

        // HyperOS: without Autostart, a killed SuperShade isn't restarted and its listener isn't
        // rebound, so the shade stays dead until the app is opened. Turn it on as soon as
        // Shizuku can, not only once things have broken.
        if (PlusSettings.isHyperOs) {
            governor.isCommanderConnected
                .onEach { if (it || governor.canRunPrivileged) allowAutostart() }
                .launchIn(scope)
        }

        var repair: Job? = null
        // Per disconnect: one alert, and repair attempts that back off (1 min, 5 min, 30 min).
        var alertedAccessOff = false
        var alertedRepair = false
        var attempts = 0
        var nextAttemptAt = 0L
        combine(NotificationCollector.connected, tick, governor.isCommanderConnected) { connected, _, _ -> connected }
            .onEach { connected ->
                if (connected) {
                    repair?.cancel()
                    clear()
                    alertedAccessOff = false
                    alertedRepair = false
                    attempts = 0
                    nextAttemptAt = 0L
                    return@onEach
                }
                // A repair (or its grace wait) already under way finishes; a tick doesn't restart
                // it (that cancelled it before its alert, which then waited for the next slot).
                if (repair?.isActive == true) return@onEach
                repair = scope.launch {
                    // A listener reconnects by itself shortly after the service starts.
                    delay(GRACE_MS)
                    if (NotificationCollector.connected.value) return@launch
                    if (!accessGranted()) {
                        if (!alertedAccessOff) { alertedAccessOff = true; show(accessOff = true) }
                        return@launch
                    }
                    // Screen-on, unlock and the poll all land here; the backoff decides.
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now < nextAttemptAt) return@launch
                    nextAttemptAt = now + BACKOFF_MS[minOf(attempts, BACKOFF_MS.size - 1)]
                    attempts++
                    tryRepair()
                    delay(REPAIR_WAIT_MS)
                    if (!NotificationCollector.connected.value && !alertedRepair) {
                        alertedRepair = true
                        show(accessOff = false)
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

    private fun accessGranted() =
        context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)

    private suspend fun allowAutostart() {
        if (!governor.canRunPrivileged) return
        runCatching {
            governor.runShell("appops", "set", context.packageName, ShizukuGrants.MIUI_OP_AUTOSTART, "allow")
        }.onFailure { android.util.Log.w(TAG, "Autostart appop failed", it) }
    }

    private suspend fun tryRepair() {
        if (PlusSettings.isHyperOs) allowAutostart()
        runCatching { NotificationListenerService.requestRebind(component) }
            .onFailure { android.util.Log.w(TAG, "requestRebind failed", it) }
    }

    private fun show(accessOff: Boolean) {
        val title = if (accessOff) "SuperShade has no notification access"
            else "SuperShade can't see your notifications"
        val text = when {
            accessOff -> "Its shade stays empty. Tap to turn notification access on for SuperShade."
            PlusSettings.isHyperOs -> "HyperOS is blocking it from starting, so its shade stays empty. " +
                "Tap and turn on Autostart for SuperShade" +
                (if (governor.canRunPrivileged) "." else ", or start Shizuku so SuperShade can fix it itself.")
            else -> "Its shade stays empty. Tap and turn SuperShade's notification access off and on again."
        }
        val target = if (!accessOff && PlusSettings.isHyperOs) autostartIntent() else
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        val contentIntent = PendingIntent.getActivity(
            context, 2, target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, ShizukuWatch.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_shade)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
    }

    /** HyperOS's Autostart list, or SuperShade's app info when that screen isn't there. */
    private fun autostartIntent(): Intent {
        val autostart = Intent().setComponent(
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
        )
        return if (context.packageManager.resolveActivity(autostart, 0) != null) autostart
        else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(android.net.Uri.fromParts("package", context.packageName, null))
    }

    private fun clear() {
        // Always cancel: a restarted service may find a warning the old one left up.
        runCatching { manager.cancel(NOTIFICATION_ID) }
    }

    companion object {
        private const val TAG = "SuperShade/ListenerGuard"
        const val NOTIFICATION_ID = 1003
        private const val GRACE_MS = 8_000L
        private const val REPAIR_WAIT_MS = 6_000L
        private const val POLL_MS = 60_000L
        /** Wait after repair attempt 1, 2, 3 and later; reset when the listener connects. */
        private val BACKOFF_MS = longArrayOf(60_000L, 5 * 60_000L, 30 * 60_000L)
    }
}
