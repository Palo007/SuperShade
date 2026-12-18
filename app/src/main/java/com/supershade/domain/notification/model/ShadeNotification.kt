package com.supershade.domain.notification.model

import android.app.Notification
import android.app.RemoteInput
import android.graphics.drawable.Icon
import android.service.notification.StatusBarNotification

data class ShadeNotification(
    val key: String,
    val packageName: String,
    val title: String,
    val text: String,
    val subText: String?,
    val category: ShadeCategory,
    val smallIcon: Icon?,
    val largeIcon: Icon? = null,
    val isGroupSummary: Boolean,
    val groupKey: String?,
    val postTime: Long,
    val actions: List<NotificationAction>,
    val isClearable: Boolean,
    val contentIntent: android.app.PendingIntent? = null,
    val isConversation: Boolean = false,
    val conversationTitle: String? = null,
    val progress: Int = 0,
    val progressMax: Int = 0,
    val isProgressIndeterminate: Boolean = false,
    val picture: android.graphics.Bitmap? = null,
    val channelId: String? = null,
    val isOngoing: Boolean = false,
    val otpCode: String? = null,
    val isVipAlert: Boolean = false,
    /** A saved copy from the Vault: the system notification is gone (restart, or withdrawn while pinned). */
    val isRestored: Boolean = false,
    /** A mail app's notification (category email, or a known mail app). Only these get the Plus swipe mail actions. */
    val isEmail: Boolean = false,
    /**
     * The app's own layout (setCustomContentView / DecoratedCustomViewStyle). Some apps (fitness
     * "live activities", players, VPNs) put everything there and leave title and text empty.
     */
    val customView: android.widget.RemoteViews? = null,
    /** The expanded custom layout (setCustomBigContentView), when the app set one. */
    val customBigView: android.widget.RemoteViews? = null,
    /**
     * An incoming or ongoing call (category call, CallStyle, or a full-screen intent). The system
     * shows these itself (full-screen call screen or its own pop-up); SuperShade never pops them up.
     */
    val isCall: Boolean = false,
) {
    val hasCustomView: Boolean get() = customView != null || customBigView != null
}

data class NotificationAction(
    val label: String,
    val pendingIntent: android.app.PendingIntent?,
    val replyInput: android.app.RemoteInput? = null,
    /** Notification.Action.SEMANTIC_ACTION_*: archive, delete, mark as read... (Plus swipe actions). */
    val semanticAction: Int = android.app.Notification.Action.SEMANTIC_ACTION_NONE,
)

private const val MAX_TEXT_CHARS = 2000

/** Notification.EXTRA_CONTAINS_CUSTOM_VIEW (hidden in the SDK): set by the builder for an app's own layout. */
private const val EXTRA_CONTAINS_CUSTOM_VIEW = "android.contains.customView"

fun StatusBarNotification.toShadeNotification(category: ShadeCategory): ShadeNotification {
    val extras = notification.extras
    val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        ?: extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString()
        ?: notification.tickerText?.toString()
        ?: ""

    // Mail and other big-text / inbox styles carry the full body in BIG_TEXT or TEXT_LINES;
    // EXTRA_TEXT is only the one-line preview. Use the longest of them.
    val shortText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
    val longText = listOfNotNull(
        extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
        extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.joinToString("\n"),
        shortText,
    ).filter { it.isNotBlank() }.maxByOrNull { it.length }
    // Keep the one-line subject when the long body doesn't already include it.
    val shortTrimmed = shortText?.trim().orEmpty()
    val combinedText = when {
        longText == null -> null
        shortTrimmed.isNotEmpty() && !longText.contains(shortTrimmed, ignoreCase = true) ->
            shortTrimmed + "\n" + longText
        else -> longText
    }
    val rawText = (combinedText
        ?: extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString()
        ?: extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
        ?: "").trim().let { if (it.length > MAX_TEXT_CHARS) it.take(MAX_TEXT_CHARS) + "\u2026" else it }
    // OTP / VIP detection only looks at the short preview, never the long body.
    val detectText = shortText?.takeIf { it.isNotBlank() }
        ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.takeIf { it.isNotBlank() }
        ?: rawText

    val rawSubText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
        ?: extras.getCharSequence(Notification.EXTRA_INFO_TEXT)?.toString()

    val conversationTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
    val progress = extras.getInt(Notification.EXTRA_PROGRESS, 0)
    val progressMax = extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0)
    val isProgressIndeterminate = extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)

    // BigPictureStyle image — scale down to cap memory at ~512px wide
    val rawPicture = extras.bitmapOrNull(Notification.EXTRA_PICTURE)
        ?: extras.bitmapOrNull(Notification.EXTRA_PICTURE_ICON)
    val picture = rawPicture?.let { bmp ->
        val maxW = 512
        if (bmp.width > maxW) {
            val scale = maxW.toFloat() / bmp.width
            android.graphics.Bitmap.createScaledBitmap(
                bmp, maxW, (bmp.height * scale).toInt(), true
            )
        } else bmp
    }

    // Only the app's own layouts: apps targeting API < 24 also get Android's standard template in
    // contentView, which would just repeat the title and text. A notification with no title and no
    // text but a contentView is shown by that view either way.
    val hasOwnLayout = extras.getBoolean(EXTRA_CONTAINS_CUSTOM_VIEW, false) ||
        (rawTitle.isBlank() && rawText.isBlank())
    @Suppress("DEPRECATION")
    val customView = if (hasOwnLayout) notification.contentView else null
    @Suppress("DEPRECATION")
    val customBigView = if (hasOwnLayout) notification.bigContentView else null

    val isMessaging = notification.category == Notification.CATEGORY_MESSAGE ||
        extras.containsKey(Notification.EXTRA_MESSAGING_PERSON) ||
        extras.containsKey(Notification.EXTRA_MESSAGES) ||
        !conversationTitle.isNullOrBlank()

    return ShadeNotification(
        key = key,
        packageName = packageName,
        title = rawTitle.trim(),
        text = rawText,
        subText = rawSubText?.trim(),
        category = category,
        smallIcon = notification.smallIcon,
        largeIcon = notification.getLargeIcon(),
        isGroupSummary = notification.flags and Notification.FLAG_GROUP_SUMMARY != 0,
        groupKey = notification.group,
        postTime = postTime,
        actions = notification.actions?.mapNotNull { action ->
            val title = action.title?.toString()?.trim()
            if (!title.isNullOrBlank()) NotificationAction(
                label = title,
                pendingIntent = action.actionIntent,
                replyInput = action.remoteInputs?.firstOrNull(),
                semanticAction = action.semanticAction,
            ) else null
        } ?: emptyList(),
        isClearable = isClearable,
        contentIntent = notification.contentIntent,
        isConversation = isMessaging,
        conversationTitle = conversationTitle?.trim(),
        progress = progress,
        progressMax = progressMax,
        isProgressIndeterminate = isProgressIndeterminate,
        picture = picture,
        channelId = notification.channelId,
        isOngoing = (notification.flags and Notification.FLAG_ONGOING_EVENT != 0) || !isClearable,
        otpCode = com.supershade.domain.notification.OtpDetector.extractOtp(rawTitle, detectText, rawSubText),
        isVipAlert = com.supershade.domain.notification.OtpDetector.isVipAlert(rawTitle, detectText, rawSubText),
        isEmail = notification.category == Notification.CATEGORY_EMAIL ||
            packageName in com.supershade.plus.SwipeActions.MAIL_PACKAGES,
        customView = customView,
        customBigView = customBigView,
        isCall = notification.category == Notification.CATEGORY_CALL ||
            notification.fullScreenIntent != null ||
            extras.getString(Notification.EXTRA_TEMPLATE) == "android.app.Notification\$CallStyle",
    )
}

/** Typed bitmap read; the untyped Bundle.get is deprecated. EXTRA_PICTURE_ICON may hold an Icon, which is skipped. */
private fun android.os.Bundle.bitmapOrNull(key: String): android.graphics.Bitmap? =
    try {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            getParcelable(key, android.graphics.Bitmap::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelable(key) as? android.graphics.Bitmap
        }
    } catch (_: Exception) { null }
