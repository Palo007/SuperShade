package com.supershade.plus

import android.app.Notification
import android.content.Context
import com.supershade.domain.notification.model.NotificationAction
import com.supershade.domain.notification.model.ShadeNotification

/**
 * What a sideways swipe on a notification card does (Settings -> SuperShade Plus -> Notifications).
 *
 * The mail actions (archive, delete, mark as read) press the notification's own button, as tapping
 * it in the expanded card would, so Gmail and other mail apps do the work themselves. The button is
 * found by Android's semantic action, or else by its label. A notification without that button is
 * dismissed instead, and the swipe hint says so.
 */
enum class SwipeAction(val key: String, val label: String) {
    DISMISS("dismiss", "Dismiss"),
    ARCHIVE("archive", "Archive"),
    DELETE("delete", "Delete"),
    MARK_READ("mark_read", "Mark as read"),
    SNOOZE("snooze", "Snooze 1 hour"),
    PIN("pin", "Pin"),
    OPEN("open", "Open"),
    NOTHING("nothing", "Nothing"),
    ;

    val isAppAction: Boolean get() = this == ARCHIVE || this == DELETE || this == MARK_READ

    companion object {
        fun fromKey(key: String?): SwipeAction = entries.firstOrNull { it.key == key } ?: DISMISS
    }
}

object SwipeActions {
    const val SNOOZE_MS = 60 * 60 * 1_000L

    /** Mail apps whose notifications may not carry CATEGORY_EMAIL. */
    val MAIL_PACKAGES = setOf(
        "com.google.android.gm", "com.google.android.gm.lite",
        "com.microsoft.office.outlook", "com.samsung.android.email.provider", "com.android.email",
        "com.fsck.k9", "net.thunderbird.android", "net.thunderbird.android.beta", "eu.faircode.email",
        "ch.protonmail.android", "com.yahoo.mobile.client.android.mail", "com.readdle.spark",
        "me.bluemail.mail", "com.easilydo.mail", "com.zoho.mail", "de.tutao.tutanota",
        "ru.mail.mailapp", "com.my.mail", "com.aol.mobile.aolapp", "com.netease.mail",
    )

    fun right(context: Context): SwipeAction =
        SwipeAction.fromKey(PlusSettings.prefs(context).getString(PlusSettings.SWIPE_RIGHT_ACTION, null))

    fun left(context: Context): SwipeAction =
        SwipeAction.fromKey(PlusSettings.prefs(context).getString(PlusSettings.SWIPE_LEFT_ACTION, null))

    // Lower-case label fragments, matched with contains(). English first, then the common
    // European languages Gmail, Outlook, Samsung Email, K-9 / Thunderbird and FairEmail ship.
    private val ARCHIVE_WORDS = listOf(
        "archive", "archiv", "archív", "archiw", "archiver", "archivar", "archiviare", "arquivar", "archiveren",
    )
    private val DELETE_WORDS = listOf(
        "delete", "trash", "bin",
        "odstrán", "odstran", "zmaza", "smaza", "vymaz", "kôš", "koš",
        "löschen", "papierkorb", "supprimer", "eliminar", "borrar", "elimina", "excluir", "apagar",
        "verwijder", "usuń", "usun", "törlés", "удалить",
    )
    private val MARK_READ_WORDS = listOf(
        "mark as read", "mark read", "read",
        "prečítan", "precitan", "přečten", "precten",
        "gelesen", "marquer comme lu", "comme lu", "marcar como leído", "leído", "leido",
        "segna come letto", "letto", "marcar como lida", "gelezen", "przeczytan", "olvasott", "прочитан",
    )
    // "Unread" contains "read"; never let it match mark-as-read.
    private val UNREAD_WORDS = listOf("unread", "neprečítan", "nepřečten", "ungelesen", "non lu", "no leído", "non letto")

    /** The notification's button for [action], or null when it has none (or [action] isn't a mail action). */
    fun findAppAction(notification: ShadeNotification, action: SwipeAction): NotificationAction? {
        // Mail apps only: elsewhere "Delete" can be a recording or a file, and "Read" an article.
        if (!action.isAppAction || !notification.isEmail) return null
        val candidates = notification.actions.filter { it.pendingIntent != null && it.replyInput == null }
        val semantic = when (action) {
            SwipeAction.ARCHIVE -> Notification.Action.SEMANTIC_ACTION_ARCHIVE
            SwipeAction.DELETE -> Notification.Action.SEMANTIC_ACTION_DELETE
            else -> Notification.Action.SEMANTIC_ACTION_MARK_AS_READ
        }
        candidates.firstOrNull { it.semanticAction == semantic }?.let { return it }
        val words = when (action) {
            SwipeAction.ARCHIVE -> ARCHIVE_WORDS
            SwipeAction.DELETE -> DELETE_WORDS
            else -> MARK_READ_WORDS
        }
        return candidates.firstOrNull { a ->
            val label = a.label.lowercase()
            if (action == SwipeAction.MARK_READ && UNREAD_WORDS.any { label.contains(it) }) return@firstOrNull false
            // The short, ambiguous ones ("read", "bin", "letto") only as the whole label.
            words.any { w -> if (w.length <= 5) label.trim() == w else label.contains(w) }
        }
    }

    /**
     * What a swipe with [action] really does to [notification]: a mail action the notification has
     * no button for becomes a dismissal, and so does pinning a notification that can't be pinned.
     */
    fun effective(notification: ShadeNotification, action: SwipeAction, canPin: Boolean): SwipeAction = when {
        action.isAppAction && findAppAction(notification, action) == null -> SwipeAction.DISMISS
        action == SwipeAction.PIN && !canPin -> SwipeAction.DISMISS
        else -> action
    }

    /** The swipe hint's text (the card applies its theme's casing). */
    fun hintLabel(action: SwipeAction, unpin: Boolean = false): String =
        if (action == SwipeAction.PIN && unpin) "Unpin" else action.label

    private fun repo(): com.supershade.domain.notification.NotificationRepository? = runCatching {
        org.koin.java.KoinJavaComponent.get<com.supershade.domain.notification.NotificationRepository>(
            com.supershade.domain.notification.NotificationRepository::class.java,
        )
    }.getOrNull()

    /**
     * Runs a mail [action] from a swipe: presses the notification's own button and takes the card
     * out of the shade WITHOUT cancelling the notification in Android (see
     * NotificationRepository.removeAfterAppAction: a cancel makes Gmail drop the archive). If the
     * button can't be sent, the notification is dismissed as usual. No Undo either way: the mail
     * is already archived or deleted in the app.
     */
    fun runAppAction(notification: ShadeNotification, action: SwipeAction) {
        val repo = repo() ?: return
        if (sendAppAction(notification, action)) {
            repo.removeAfterAppAction(notification.key)
            repo.clearLastDismissed()
        } else {
            repo.cancelAndRemove(notification.key)
        }
    }

    /** Presses the notification's own button for [action]. False if it has none or it couldn't be sent. */
    fun sendAppAction(notification: ShadeNotification, action: SwipeAction): Boolean {
        val button = findAppAction(notification, action) ?: return false
        return com.supershade.util.PendingIntents.send(button.pendingIntent, what = "swipe ${action.key}")
    }
}
