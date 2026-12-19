package com.supershade.plus

import android.app.NotificationManager
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService

/**
 * Whether the phone shows its own pop-up (heads-up) for a notification, so SuperShade can leave
 * that one to the phone instead of showing a second pop-up on top.
 *
 * SuperShade no longer turns the system's pop-ups off: with them off, Android also drops the
 * full-screen call screen while the phone is unlocked. Lowering other apps' channels needs a
 * fake companion-device link, and HyperOS's per-app "Floating notifications" switch is not
 * readable or writable from here. So the phone keeps its pop-ups and SuperShade shows only
 * the ones the phone won't (default importance or lower, or held back by Do Not Disturb).
 * [SystemPopupApps] lowers the high channels of apps that should get SuperShade's pop-up, so
 * only the chosen apps (calls, WhatsApp...) end up here as "the phone pops it".
 *
 * Not covered: an app whose HyperOS "Floating notifications" switch is off gets no pop-up from
 * either for its high-importance notifications (that switch can't be read).
 */
object SystemPopups {
    fun phoneWillPopUp(context: Context, key: String): Boolean {
        if (Settings.Global.getInt(context.contentResolver, "heads_up_notifications_enabled", 1) == 0) return false
        val ranking = NotificationListenerService.Ranking()
        val ranked = runCatching {
            com.supershade.service.NotificationCollector.instance?.currentRanking?.getRanking(key, ranking) == true
        }.getOrDefault(false)
        // Unknown: SuperShade shows it (a double pop-up beats none).
        if (!ranked) return false
        if (ranking.importance < NotificationManager.IMPORTANCE_HIGH) return false
        @Suppress("DEPRECATION")
        if (ranking.suppressedVisualEffects and NotificationManager.Policy.SUPPRESSED_EFFECT_PEEK != 0) return false
        return true
    }
}
