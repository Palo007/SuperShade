package com.supershade.plus

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Process
import android.os.UserHandle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.supershade.shizuku.StatusBarGovernor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Only chosen apps use the phone's own pop-up (heads-up); every other app gets SuperShade's.
 *
 * The phone pops up every notification on a high-importance channel, and SuperShade can't turn
 * that off per app (HyperOS's "Floating notifications" switch is locked, and the global switch
 * also kills call screens). So SuperShade lowers the other apps' high channels one step, to
 * default importance: same sound and vibration, no system pop-up. Then the ranking says
 * "the phone won't pop this" and SuperShade pops it ([SystemPopups]).
 *
 * Changing another app's channel needs a privileged notification listener, which Android grants
 * to a listener whose app has a companion-device link. SuperShade creates that link itself
 * through Shizuku (`cmd companiondevice associate`) and removes it when this is turned off.
 *
 * Calls and alarms need high importance for their full-screen screen, so apps that can show
 * full-screen screens (dialers, clocks, WhatsApp, Signal...) keep the phone's pop-up unless the
 * user picks otherwise. If a lowered channel still posts a call or alarm, the app is put back
 * and kept from then on.
 *
 * Every lowered channel's old importance is saved, and put back when the app is switched to the
 * phone's pop-up or the feature is turned off (unless the user changed that channel since).
 */
object SystemPopupApps {
    private const val TAG = "SystemPopupApps"

    const val ENABLED = "only_chosen_system_popups"
    const val KEEP_APPS = "system_popup_keep_apps"
    const val TAME_APPS = "system_popup_tame_apps"
    private const val LEARNED_APPS = "system_popup_learned_apps"
    private const val WE_ASSOCIATED = "system_popup_we_associated"
    private const val LOWERED_FILE = "supershade_lowered_channels"
    private const val SEP = '\u001F'
    /** Channels the user raised back by hand after SuperShade lowered them: left alone. */
    private const val RAISED_FILE = "supershade_user_raised_channels"
    private const val FAKE_MAC = "02:53:53:00:00:01"

    /** Keep the phone's pop-up by default: calls (incl. Telecom's own UI) and WhatsApp. */
    val BUILT_IN_KEEP = setOf(
        "com.android.dialer", "com.google.android.dialer", "com.samsung.android.dialer",
        "com.android.incallui", "com.xiaomi.incallui", "com.samsung.android.incallui",
        "com.android.phone", "com.android.server.telecom", "com.android.deskclock",
        "com.google.android.deskclock", "com.whatsapp", "com.whatsapp.w4b",
    )
    /** Never touched. */
    private val NEVER = setOf("android", "com.android.systemui")

    enum class Status { OFF, WORKING, ACTIVE, NO_SHIZUKU, REFUSED, NO_LISTENER }

    private val _status = MutableStateFlow(Status.OFF)
    /** For the settings screen. */
    val status: StateFlow<Status> = _status

    private val _version = MutableStateFlow(0)
    /** Bumps whenever an app's choice changes, so lists can refresh. */
    val version: StateFlow<Int> = _version

    @OptIn(ExperimentalCoroutinesApi::class)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    @Volatile private var listener: NotificationListenerService? = null
    @Volatile private var privileged = false
    /** SuperShade's pop-ups only show while SuperShade is on; when it's off, apps get their pop-ups back. */
    @Volatile private var shadeActive = true
    private val fsiCache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    // ---- choices -------------------------------------------------------------------------

    private fun prefs(context: Context) = PlusSettings.prefs(context)
    private fun set(context: Context, key: String): Set<String> =
        prefs(context).getStringSet(key, null)?.toSet().orEmpty()

    fun enabled(context: Context) = prefs(context).getBoolean(ENABLED, true)

    /** The switch is on and SuperShade itself is on (so its pop-ups can actually show). */
    private fun working(context: Context) = enabled(context) && shadeActive

    /** Whether the long-press menu should offer the per-app choice. */
    fun offersChoice(context: Context) = enabled(context) && _status.value == Status.ACTIVE

    /** From the listener: SuperShade was switched on or off. */
    fun setShadeActive(context: Context, active: Boolean) {
        if (shadeActive == active) return
        shadeActive = active
        resync(context)
    }

    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(ENABLED, on).apply()
        _version.value++
        resync(context)
    }

    /** True when this app keeps the phone's own pop-up (and SuperShade leaves it alone). */
    fun keepsSystemPopup(context: Context, pkg: String): Boolean {
        if (pkg in NEVER || pkg == context.packageName) return true
        if (pkg in set(context, KEEP_APPS)) return true
        if (pkg in set(context, TAME_APPS)) return false
        return isAutoKept(context, pkg)
    }

    /** Kept without the user choosing it: it shows calls or alarms (or is on the built-in list). */
    fun isAutoKept(context: Context, pkg: String): Boolean =
        pkg in BUILT_IN_KEEP || pkg in set(context, LEARNED_APPS) || declaresFullScreen(context, pkg)

    /** The user picked this app's pop-up style by hand (vs. the default). */
    fun isExplicit(context: Context, pkg: String): Boolean =
        pkg in set(context, KEEP_APPS) || pkg in set(context, TAME_APPS)

    fun setKeepsSystemPopup(context: Context, pkg: String, keep: Boolean) {
        val keepSet = set(context, KEEP_APPS).toMutableSet()
        val tameSet = set(context, TAME_APPS).toMutableSet()
        if (keep) { keepSet += pkg; tameSet -= pkg } else { tameSet += pkg; keepSet -= pkg }
        prefs(context).edit().putStringSet(KEEP_APPS, keepSet).putStringSet(TAME_APPS, tameSet).apply()
        if (!keep) {
            // An explicit pick beats channels raised by hand earlier.
            val raised = raisedPrefs(context)
            val edit = raised.edit()
            raised.all.keys.filter { it.substringBefore(SEP) == pkg }.forEach { edit.remove(it) }
            edit.apply()
        }
        _version.value++
        val l = listener ?: return
        scope.launch { if (ready(l)) applyTo(l, pkg) }
    }

    /** Back to the default choice for every app. */
    fun resetChoices(context: Context) {
        prefs(context).edit().remove(KEEP_APPS).remove(TAME_APPS).remove(LEARNED_APPS).apply()
        _version.value++
        resync(context)
    }

    data class AppEntry(
        val packageName: String,
        val label: String,
        val keepsSystemPopup: Boolean,
        val autoKept: Boolean,
        val explicit: Boolean,
    )

    /** Launchable apps with their choice, sorted by name. Slow-ish: call off the main thread. */
    fun apps(context: Context): List<AppEntry> {
        val pm = context.packageManager
        return launcherPackages(context).mapNotNull { pkg ->
            if (pkg in NEVER || pkg == context.packageName) return@mapNotNull null
            val label = try {
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            } catch (_: Exception) { pkg }
            AppEntry(pkg, label, keepsSystemPopup(context, pkg), isAutoKept(context, pkg), isExplicit(context, pkg))
        }.sortedBy { it.label.lowercase() }
    }

    private fun launcherPackages(context: Context): Set<String> = try {
        context.packageManager
            .queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName }.toSet()
    } catch (_: Exception) { emptySet() }

    private fun declaresFullScreen(context: Context, pkg: String): Boolean = fsiCache.getOrPut(pkg) {
        try {
            @Suppress("DEPRECATION")
            val info = context.packageManager.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS)
            info.requestedPermissions?.contains("android.permission.USE_FULL_SCREEN_INTENT") == true
        } catch (_: PackageManager.NameNotFoundException) {
            // Not visible to SuperShade: leave it alone.
            true
        } catch (_: Exception) { true }
    }

    // ---- listener hooks --------------------------------------------------------------------

    fun onListenerConnected(service: NotificationListenerService) {
        listener = service
        privileged = false
        scope.launch { syncAll(service) }
    }

    fun onListenerDisconnected() {
        listener = null
        privileged = false
    }

    /** Re-checks everything (feature switched, choices reset). */
    fun resync(context: Context) {
        val l = listener
        if (l == null) {
            _status.value = if (enabled(context)) Status.NO_LISTENER else Status.OFF
            return
        }
        scope.launch { syncAll(l) }
    }

    /** A new channel: lower it before its first notification pops up. */
    fun onChannelModified(service: NotificationListenerService, pkg: String, user: UserHandle, channel: NotificationChannel, type: Int) {
        if (type != NotificationListenerService.NOTIFICATION_CHANNEL_OR_GROUP_ADDED) return
        if (user != Process.myUserHandle() || !working(service)) return
        if (channel.importance < NotificationManager.IMPORTANCE_HIGH) return
        scope.launch {
            if (!privileged || !working(service) || keepsSystemPopup(service, pkg)) return@launch
            lower(service, pkg, channel)
        }
    }

    /**
     * Catches channels created before SuperShade could see them, and the safety net: a lowered
     * channel posting a call or alarm puts the app back and keeps it from then on.
     */
    fun onPosted(service: NotificationListenerService, sbn: StatusBarNotification) {
        if (!working(service) || sbn.user != Process.myUserHandle()) return
        val n = sbn.notification ?: return
        val pkg = sbn.packageName
        // The ranking has the channel the notification really landed on (a conversation's own
        // channel rather than its parent).
        val ranking = NotificationListenerService.Ranking()
        val ranked = try { service.currentRanking?.getRanking(sbn.key, ranking) == true } catch (_: Exception) { false }
        val realChannel = if (ranked) ranking.channel else null
        val channelId = realChannel?.id ?: n.channelId ?: return
        val urgent = n.fullScreenIntent != null ||
            n.category == Notification.CATEGORY_CALL || n.category == Notification.CATEGORY_ALARM ||
            n.extras?.getString(Notification.EXTRA_TEMPLATE) == "android.app.Notification\$CallStyle"
        val lowered = loweredPrefs(service).contains(key(pkg, channelId)) ||
            (n.channelId != null && loweredPrefs(service).contains(key(pkg, n.channelId)))
        if (urgent && lowered && pkg !in set(service, TAME_APPS)) {
            Log.i(TAG, "$pkg posted a call/alarm on a lowered channel: putting it back")
            val learned = set(service, LEARNED_APPS) + pkg
            prefs(service).edit().putStringSet(LEARNED_APPS, learned).apply()
            _version.value++
            scope.launch { if (privileged) restore(service, pkg) }
            return
        }
        if (lowered || urgent || realChannel == null) return
        if (realChannel.importance < NotificationManager.IMPORTANCE_HIGH) return
        scope.launch {
            if (!privileged || !working(service) || keepsSystemPopup(service, pkg)) return@launch
            lower(service, pkg, realChannel)
        }
    }

    // ---- work (on [scope]) ---------------------------------------------------------------------

    private fun syncAll(service: NotificationListenerService) {
        if (!working(service)) {
            _status.value = Status.WORKING
            val pkgs = loweredPrefs(service).all.keys.map { it.substringBefore(SEP) }.toSet()
            if (pkgs.isNotEmpty() && ensurePrivileged(service, create = true)) pkgs.forEach { restore(service, it) }
            if (loweredPrefs(service).all.isNotEmpty()) {
                // Some couldn't be put back yet: keep the link so a later try can.
                Log.w(TAG, "channels still lowered after restore; keeping the companion link")
                if (_status.value == Status.WORKING) _status.value = Status.REFUSED
                return
            }
            if (prefs(service).getBoolean(WE_ASSOCIATED, false)) {
                governor()?.runShellBlocking("cmd", "companiondevice", "disassociate", userId().toString(), service.packageName)
                prefs(service).edit().remove(WE_ASSOCIATED).apply()
            }
            privileged = false
            _status.value = Status.OFF
            return
        }
        _status.value = Status.WORKING
        if (!ensurePrivileged(service, create = true)) return
        val pkgs = launcherPackages(service) +
            loweredPrefs(service).all.keys.map { it.substringBefore(SEP) } +
            (try { service.activeNotifications?.map { it.packageName } } catch (_: Exception) { null }).orEmpty()
        for (pkg in pkgs) applyTo(service, pkg)
        _status.value = Status.ACTIVE
    }

    private fun ready(service: NotificationListenerService): Boolean =
        working(service) && (privileged || ensurePrivileged(service, create = true))

    private fun applyTo(service: NotificationListenerService, pkg: String) {
        if (keepsSystemPopup(service, pkg)) { restore(service, pkg); return }
        val list = channels(service, pkg) ?: return
        for (c in list) if (c.importance >= NotificationManager.IMPORTANCE_HIGH) lower(service, pkg, c)
    }

    /** Makes sure the listener may change other apps' channels; creates the companion link if asked. */
    private fun ensurePrivileged(service: NotificationListenerService, create: Boolean): Boolean {
        if (privileged) return true
        if (probe(service)) { privileged = true; return true }
        if (!create) return false
        val gov = governor()
        if (gov == null || !gov.runShellBlocking("cmd", "companiondevice", "associate", userId().toString(), service.packageName, FAKE_MAC)) {
            _status.value = Status.NO_SHIZUKU
            return false
        }
        prefs(service).edit().putBoolean(WE_ASSOCIATED, true).apply()
        if (probe(service)) { privileged = true; return true }
        _status.value = Status.REFUSED
        return false
    }

    /** One harmless privileged call: does Android let this listener read other apps' channels? */
    private fun probe(service: NotificationListenerService): Boolean = try {
        service.getNotificationChannels("android", Process.myUserHandle())
        true
    } catch (e: SecurityException) { false } catch (e: Exception) { false }

    private fun channels(service: NotificationListenerService, pkg: String): List<NotificationChannel>? = try {
        service.getNotificationChannels(pkg, Process.myUserHandle())
    } catch (e: Exception) {
        if (e is SecurityException) privileged = false
        null
    }

    private fun lower(service: NotificationListenerService, pkg: String, channel: NotificationChannel) {
        val k = key(pkg, channel.id)
        try {
            val prefs = loweredPrefs(service)
            val raised = raisedPrefs(service)
            if (raised.getBoolean(k, false)) return
            if (prefs.contains(k)) {
                // SuperShade lowered this before and it's high again: the user put it back. Leave it.
                raised.edit().putBoolean(k, true).commit()
                prefs.edit().remove(k).commit()
                Log.i(TAG, "$pkg/${channel.id} raised by the user since: left alone")
                return
            }
            prefs.edit().putInt(k, channel.importance).commit()
            channel.importance = NotificationManager.IMPORTANCE_DEFAULT
            service.updateNotificationChannel(pkg, Process.myUserHandle(), channel)
            Log.i(TAG, "lowered $pkg/${channel.id}")
        } catch (e: Exception) {
            Log.w(TAG, "lowering $pkg/${channel.id} failed", e)
            if (e is SecurityException) privileged = false
        }
    }

    private fun restore(service: NotificationListenerService, pkg: String) {
        val prefs = loweredPrefs(service)
        val mine = prefs.all.filterKeys { it.substringBefore(SEP) == pkg }
        if (mine.isEmpty()) return
        val list = channels(service, pkg) ?: return
        val edit = prefs.edit()
        for ((k, old) in mine) {
            val id = k.substringAfter(SEP)
            val channel = list.firstOrNull { it.id == id }
            // Only put it back if it's still where SuperShade left it.
            if (channel != null && channel.importance == NotificationManager.IMPORTANCE_DEFAULT && old is Int) {
                try {
                    channel.importance = old
                    service.updateNotificationChannel(pkg, Process.myUserHandle(), channel)
                    Log.i(TAG, "restored $pkg/$id")
                } catch (e: Exception) {
                    Log.w(TAG, "restoring $pkg/$id failed", e)
                    continue
                }
            }
            edit.remove(k)
        }
        edit.commit()
    }

    private fun loweredPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(LOWERED_FILE, Context.MODE_PRIVATE)

    private fun raisedPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(RAISED_FILE, Context.MODE_PRIVATE)

    private fun key(pkg: String, channelId: String) = "$pkg$SEP$channelId"

    private fun userId() = Process.myUid() / 100000

    private fun governor(): StatusBarGovernor? = try {
        org.koin.core.context.GlobalContext.get().get<StatusBarGovernor>()
    } catch (_: Exception) { null }
}
