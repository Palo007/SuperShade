package com.supershade.service

import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.BorderStroke
import com.supershade.ui.theme.getCardBorder
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.CompositionLocalProvider
import com.supershade.haptics.LocalSuperHaptics
import com.supershade.haptics.SuperHaptics
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Snooze
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.MusicNote
import com.supershade.domain.media.MediaState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.ui.layout.ContentScale
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import com.supershade.ui.shade.AudioOutputChip
import com.supershade.ui.theme.ChamferedCornerShape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.supershade.domain.notification.NotificationRepository
import com.supershade.domain.notification.model.NotificationAction
import com.supershade.domain.notification.model.ShadeNotification
import com.supershade.settings.ShadeSettings
import com.supershade.ui.shade.withTextScale
import com.supershade.settings.PopupStyle
import com.supershade.plus.genieReveal
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import com.supershade.ui.theme.CyberpunkShadeTheme
import com.supershade.ui.theme.DarkThemeMode
import com.supershade.ui.theme.LocalShadeTheme
import com.supershade.ui.theme.NothingShadeTheme
import com.supershade.ui.theme.OneUiShadeTheme
import com.supershade.ui.theme.PixelShadeTheme
import com.supershade.ui.theme.PureMaterialShadeTheme
import com.supershade.ui.theme.ShadeTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Manages heads-up (peek) notification overlays that float above running apps.
 *
 * Supports:
 * 1. Swipe UP to hide (preserves notification in shade).
 * 2. Swipe LEFT or RIGHT to dismiss (cancels notification from system).
 * 3. Hold down (long-press) to edit notification settings like native operating systems.
 * 4. Inline action buttons (quick reply, mark as read, etc.).
 * 5. Dynamic theming matching One UI, Pixel, or Pure Material.
 */
class HeadsUpOverlay(
    private val context: Context,
    private val notificationRepo: NotificationRepository? = null,
    private val settings: ShadeSettings? = null,
) {

    private val wm: WindowManager = context.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    // One haptics helper for every pop-up this overlay shows, not one per pop-up.
    private val haptics by lazy { SuperHaptics(context) }
    private var currentView: ComposeView? = null
    private var currentLifecycleOwner: HeadsUpLifecycleOwner? = null
    private var currentDismissToken: Any? = null

    /**
     * Every pop-up window still on screen. Normally just the current one; any older one left
     * behind (it would sit there frozen and untouchable) is swept away with it.
     */
    private val liveViews = mutableListOf<Pair<ComposeView, HeadsUpLifecycleOwner>>()

    /** Whether a pop-up is on screen: the swipe-down strip steps aside so the pop-up gets its touches. */
    private val _showing = kotlinx.coroutines.flow.MutableStateFlow(false)
    val showing: kotlinx.coroutines.flow.StateFlow<Boolean> = _showing

    /** A pull down on a pop-up opens the shade. Set by the shade service. */
    @Volatile var onPullDown: (() -> Unit)? = null

    /** True while the shade is open: a pop-up must not be added above it. Set by the owners. */
    @Volatile var shadeOpen: () -> Boolean = { false }

    // Both the shade service and the accessibility service post each notification: one pop-up, not two.
    private var lastShownKey: String? = null
    private var lastShownAtMs = 0L
    /** key -> postTime of the last pop-up shown, so the same event delivered twice shows once. */
    private val shownPostTimes = LinkedHashMap<String, Long>()
    private var lastAddedAtMs = 0L
    /** Shortest time a burst card stays before the next one replaces it. */
    private val BURST_GAP_MS = 700L
    private var burstPending: Pair<ShadeNotification, Long>? = null
    private var burstFlushScheduled = false

    /** The pop-up whose reply is being typed: only its window may take the keyboard, and it has no timer. */
    private var typingView by mutableStateOf<ComposeView?>(null)
    /** The pop-up with a reply field open (typing or not): no other pop-up may replace it. */
    private var replyView: ComposeView? = null

    /**
     * A pop-up's window never takes focus, so it doesn't steal the keyboard from the app
     * underneath; it also means a text field in it can't be typed into. While a reply is being
     * typed the window takes focus, and gives it back after (also on a tap outside the pop-up).
     */
    private fun setTyping(view: ComposeView, typing: Boolean) {
        if (currentView !== view || (typingView === view) == typing) return
        // A copy: the shared params stay unfocusable for the next pop-up.
        val lp = WindowManager.LayoutParams().apply { copyFrom(view.layoutParams as? WindowManager.LayoutParams ?: params) }
        val outside = WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        val noFocus = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        lp.flags = if (typing) (lp.flags or outside) and noFocus.inv() else (lp.flags or noFocus) and outside.inv()
        // The card is at the top of the screen, clear of the keyboard: nothing needs to move.
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        try { wm.updateViewLayout(view, lp) } catch (_: Exception) { return }
        if (typing) {
            replyView = view
            typingView = view
            currentDismissToken = null
        } else {
            typingView = null
            scheduleDismiss(15_000L)
        }
    }

    /** The reply field closed, or its pop-up went: show what arrived in the meantime. */
    private fun endReply() {
        typingView = null
        if (replyView == null) return
        replyView = null
        handler.postDelayed({
            burstPending?.let { (n, ms) -> burstPending = null; show(n, ms) }
        }, 300L)
    }

    /** (Re)arms the auto-dismiss: a touch on the pop-up extends it instead of cancelling it for good. */
    private fun scheduleDismiss(ms: Long) {
        val token = Any()
        currentDismissToken = token
        handler.postDelayed({
            if (currentDismissToken === token) {
                fadeOutCurrent()
                reshowPinnedMediaSoon()
            }
        }, ms)
    }

    // Cached so the first frame of a popup already has the right look (no flash of the default).
    @Volatile private var popupStyle = PopupStyle.MATCH_THEME
    @Volatile private var popupOpacity = 0.9f
    // Theme and dark mode too: read through produceState they arrive a frame late, so the card
    // first drew in the default theme and then rebuilt itself (the slide-in played twice).
    @Volatile private var popupTheme: ShadeTheme = ShadeTheme.OneUI
    @Volatile private var popupDarkMode = DarkThemeMode.SYSTEM
    // Text size and preview length from Settings → Notifications (cached for the same reason).
    @Volatile private var popupFontScale = 1f
    @Volatile private var popupBodyLines = 3

    /**
     * Whether SuperShade is switched on. The accessibility service outlives the on/off switch, so
     * without this a pop-up still came up for every notification while SuperShade was off.
     */
    @Volatile private var active = true
    // Set once the saved theme and dark mode have been read: a pop-up in the first moments after
    // a start waits for them (briefly) instead of showing in the default theme.
    @Volatile private var themeLoaded = false
    @Volatile private var darkLoaded = false
    private val prefsScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main)

    init {
        settings?.let { s ->
            s.popupStyle.onEach { popupStyle = it }.launchIn(prefsScope)
            s.popupOpacity.onEach { popupOpacity = it }.launchIn(prefsScope)
            s.theme.onEach { popupTheme = it; themeLoaded = true }.launchIn(prefsScope)
            s.darkThemeMode.onEach { popupDarkMode = it; darkLoaded = true }.launchIn(prefsScope)
            s.fontScale.onEach { popupFontScale = it }.launchIn(prefsScope)
            s.bodyLines.onEach { popupBodyLines = it }.launchIn(prefsScope)
            s.isActive.onEach { on ->
                active = on
                if (!on) handler.post { dismissCurrent() }
            }.launchIn(prefsScope)
        }
    }

    /** Plus: the media pop-up was pinned: it stays up (through song changes) until let go or swiped away. */
    private var mediaPinned: Boolean
        get() = com.supershade.plus.PopupPin.value
        set(v) { com.supershade.plus.PopupPin.value = v }

    /** Plus: re-shows the media pop-up last shown, so a pinned one comes back after a notification's. */
    private var lastMedia: (() -> Unit)? = null
    private var mediaPopupShowing = false

    /**
     * Android's blur-behind blurs the WHOLE screen behind a pop-up, not just the card, which made
     * the screen look covered. So pop-ups don't blur, unless the Frosted glass style's blur
     * strength is turned up (off by default).
     */
    private fun applyPopupWindowStyle(style: PopupStyle, blurStrength: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val baseRadius = (22 * context.resources.displayMetrics.density).toInt().coerceIn(50, 90)
        val radius = if (style == PopupStyle.GLASS) {
            baseRadius * blurStrength / 100
        } else 0
        val on = radius > 0
        params.flags = if (on) params.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        else params.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
        params.blurBehindRadius = radius
    }

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            @Suppress("DEPRECATION")
            flags = flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
            val density = context.resources.displayMetrics.density
            blurBehindRadius = (22 * density).toInt().coerceIn(50, 90)
        }
    }

    /**
     * Displays a peek card for [notification].
     */
    fun show(notification: ShadeNotification, autoDismissMs: Long = 4_500L) = show(notification, autoDismissMs, 0)

    private fun show(notification: ShadeNotification, autoDismissMs: Long, settingsWaits: Int) {
        handler.post {
            if (!active) return@post
            // Calls belong to the system's call screen: a card here would cover or delay it.
            if (notification.isCall) return@post
            // The phone pops this one up itself: don't show it twice.
            if (com.supershade.plus.PlusSettings.leaveSystemPopups(context) &&
                com.supershade.plus.SystemPopups.phoneWillPopUp(context, notification.key)
            ) return@post
            // Just started: the settings arrive within a few frames. Wait up to ~300 ms for them.
            if (settings != null && !(themeLoaded && darkLoaded) && settingsWaits < 6) {
                handler.postDelayed({ show(notification, autoDismissMs, settingsWaits + 1) }, 50L)
                return@post
            }
            // Checked again here: the shade may have opened while this show was queued.
            if (shadeOpen()) return@post
            val nowMs = android.os.SystemClock.uptimeMillis()
            if (notification.key == lastShownKey && nowMs - lastShownAtMs < 1_200L) return@post
            // The same notification event can arrive from two collectors; show it once.
            if (shownPostTimes[notification.key] == notification.postTime) return@post
            // A reply is open: don't take the card away from under it. The latest one waits.
            if (replyView != null && replyView === currentView) {
                burstPending = notification to autoDismissMs
                return@post
            }
            // A burst: a card went up moments ago. Swapping windows for every arrival makes the
            // top of the screen jump, so hold the latest one and show it when the gap is over.
            val sinceAdd = nowMs - lastAddedAtMs
            if (currentView != null && sinceAdd < BURST_GAP_MS) {
                burstPending = notification to autoDismissMs
                if (!burstFlushScheduled) {
                    burstFlushScheduled = true
                    handler.postDelayed({
                        burstFlushScheduled = false
                        burstPending?.let { (n, ms) -> burstPending = null; show(n, ms) }
                    }, BURST_GAP_MS - sinceAdd)
                }
                return@post
            }
            burstPending = null
            lastAddedAtMs = nowMs
            shownPostTimes[notification.key] = notification.postTime
            if (shownPostTimes.size > 64) shownPostTimes.remove(shownPostTimes.keys.first())
            lastShownKey = notification.key
            lastShownAtMs = nowMs
            fadeOutCurrent(underNew = true)
            val style = popupStyle
            // With no blur behind it a see-through card is hard to read over the app, so it stays
            // nearly opaque; the opacity setting applies in full only with the glass blur on.
            // Read once here and handed down, instead of again inside the composition.
            val blurStrength = com.supershade.plus.PlusSettings.popupBlur(context)
            val blurOn = style == PopupStyle.GLASS && blurStrength > 0
            val opacity = if (blurOn) popupOpacity else maxOf(popupOpacity, 0.92f)
            applyPopupWindowStyle(style, blurStrength)
            val owner = HeadsUpLifecycleOwner()
            currentLifecycleOwner = owner
            val initialTheme = popupTheme
            val initialDark = popupDarkMode

            lateinit var view: ComposeView
            view = ComposeView(context).apply {
                setViewTreeLifecycleOwner(owner)
                setViewTreeViewModelStoreOwner(owner)
                setViewTreeSavedStateRegistryOwner(owner)
                setContent {
                    val activeTheme by produceState<ShadeTheme>(initialTheme) {
                        settings?.theme?.collect { value = it }
                    }
                    val activeDarkMode by produceState(initialDark) {
                        settings?.darkThemeMode?.collect { value = it }
                    }

                    val isAmoled = activeDarkMode == DarkThemeMode.AMOLED
                    val themeWrapper: @Composable (@Composable () -> Unit) -> Unit = when (activeTheme) {
                        ShadeTheme.Pixel -> { content -> PixelShadeTheme(isAmoled = isAmoled, content = content) }
                        ShadeTheme.PureMaterial -> { content ->
                            PureMaterialShadeTheme(
                                isAmoled = isAmoled,
                                darkThemeMode = activeDarkMode,
                                content = content,
                            )
                        }
                        ShadeTheme.Nothing -> { content ->
                            NothingShadeTheme(
                                isAmoled = isAmoled,
                                darkThemeMode = activeDarkMode,
                                content = content,
                            )
                        }
                        ShadeTheme.Cyberpunk -> { content ->
                            CyberpunkShadeTheme(
                                isAmoled = isAmoled,
                                darkThemeMode = activeDarkMode,
                                content = content,
                            )
                        }
                        else -> { content -> OneUiShadeTheme(isAmoled = isAmoled, content = content) }
                    }

                    val superHaptics = haptics
                    // Text size and preview length from Settings → Notifications.
                    val baseDensity = androidx.compose.ui.platform.LocalDensity.current
                    val textScale = popupFontScale
                    val scaledDensity = remember(baseDensity, textScale) { baseDensity.withTextScale(textScale) }
                    CompositionLocalProvider(
                        LocalShadeTheme provides activeTheme,
                        LocalSuperHaptics provides superHaptics,
                        androidx.compose.ui.platform.LocalDensity provides scaledDensity,
                        com.supershade.ui.shade.LocalNotificationBodyLines provides popupBodyLines.coerceAtMost(6),
                    ) {
                        themeWrapper {
                          PopupColorScope(style) {
                            HeadsUpCard(
                                notification = notification,
                                isAmoled = isAmoled,
                                style = style,
                                opacity = opacity,
                                blurStrength = blurStrength,
                                onTap = {
                                    com.supershade.util.PendingIntents.openNotification(context, notification.contentIntent, notification.packageName)
                                    handler.post { dismissCurrent(); reshowPinnedMediaSoon() }
                                },
                                onHide = {
                                    handler.post { dismissCurrent(); reshowPinnedMediaSoon() }
                                },
                                onDismiss = { towardsRight ->
                                    // Plus: the shade's swipe right / left setting applies here too.
                                    val set = if (towardsRight) com.supershade.plus.SwipeActions.right(context) else com.supershade.plus.SwipeActions.left(context)
                                    when (val action = com.supershade.plus.SwipeActions.effective(notification, set, canPin = notificationRepo != null)) {
                                        com.supershade.plus.SwipeAction.ARCHIVE,
                                        com.supershade.plus.SwipeAction.DELETE,
                                        com.supershade.plus.SwipeAction.MARK_READ -> {
                                            com.supershade.plus.SwipeActions.runAppAction(notification, action)
                                        }
                                        com.supershade.plus.SwipeAction.SNOOZE ->
                                            notificationRepo?.snooze(notification.key, com.supershade.plus.SwipeActions.SNOOZE_MS)
                                        com.supershade.plus.SwipeAction.PIN -> notificationRepo?.togglePin(notification.key)
                                        com.supershade.plus.SwipeAction.OPEN ->
                                            com.supershade.util.PendingIntents.openNotification(context, notification.contentIntent, notification.packageName)
                                        // Nothing: the pop-up just goes away; the notification stays in the shade.
                                        com.supershade.plus.SwipeAction.NOTHING -> Unit
                                        com.supershade.plus.SwipeAction.DISMISS -> notificationRepo?.cancelAndRemove(notification.key)
                                    }
                                    handler.post { dismissCurrent(); reshowPinnedMediaSoon() }
                                },
                                onSnooze = { durationMs ->
                                    notificationRepo?.snooze(notification.key, durationMs)
                                    handler.post { dismissCurrent(); reshowPinnedMediaSoon() }
                                },
                                onPauseAutoDismiss = {
                                    // Touched: stays a while longer, but never for good (a cancelled
                                    // touch used to leave it up until the next pop-up).
                                    // No timer at all while a reply is being typed.
                                    handler.post { if (currentView === view && typingView !== view) scheduleDismiss(15_000L) }
                                },
                                typing = typingView === view,
                                onTyping = { setTyping(view, it) },
                                onReplyClosed = {
                                    // Posted: it can come while the pop-up is being torn down.
                                    handler.post {
                                        if (replyView === view) {
                                            setTyping(view, false)
                                            endReply()
                                        }
                                    }
                                },
                                onPullDown = {
                                    handler.post {
                                        dismissCurrent()
                                        onPullDown?.invoke()
                                    }
                                },
                            )
                          }
                        }
                    }
                }
            }
            // Only sent while typing: a tap elsewhere hands the keyboard back (the draft stays).
            view.setOnTouchListener { _, e ->
                if (e.actionMasked == android.view.MotionEvent.ACTION_OUTSIDE) setTyping(view, false)
                false
            }
            currentView = view
            try {
                wm.addView(view, params)
                liveViews += view to owner
                _showing.value = true
            } catch (_: Exception) {
                owner.destroy()
                currentView = null
                currentLifecycleOwner = null
                return@post
            }

            val token = Any()
            currentDismissToken = token
            handler.postDelayed({
                if (currentDismissToken === token) {
                    fadeOutCurrent()
                    reshowPinnedMediaSoon()
                }
            }, autoDismissMs)
        }
    }

    /**
     * Plus: a pinned media pop-up comes back once a notification's pop-up has gone, however it
     * went (timeout, tap, swipe, snooze). The short wait lets the fade finish first, and nothing
     * comes back if another pop-up took the place or the shade is open.
     */
    private fun reshowPinnedMediaSoon() {
        if (!mediaPinned) return
        val reshow = lastMedia ?: return
        handler.postDelayed({
            if (mediaPinned && currentView == null && !shadeOpen()) reshow()
        }, 250L)
    }

    /** The newest showMedia call waiting out the burst gap; an older one is dropped. */
    private var mediaPendingToken: Any? = null

    /**
     * Displays an ambient lockscreen/peek card for active [media].
     */
    fun showMedia(
        media: MediaState,
        onPlayPause: () -> Unit,
        onSkipNext: () -> Unit,
        onSkipPrevious: () -> Unit,
        autoDismissMs: Long = 6_000L,
        mediaFlow: kotlinx.coroutines.flow.StateFlow<MediaState?>? = null,
    ) {
        handler.post {
            if (!active) return@post
            // Same guards as show(): nothing goes up above an open shade.
            if (shadeOpen()) return@post
            // Nor over a reply being written.
            if (replyView != null && replyView === currentView) return@post
            // A card went up moments ago: swapping windows now makes the top of the screen jump,
            // so wait out the gap. A newer call replaces a waiting one.
            val sinceAdd = android.os.SystemClock.uptimeMillis() - lastAddedAtMs
            if (currentView != null && sinceAdd < BURST_GAP_MS) {
                val token = Any()
                mediaPendingToken = token
                handler.postDelayed({
                    if (mediaPendingToken === token) {
                        showMedia(media, onPlayPause, onSkipNext, onSkipPrevious, autoDismissMs, mediaFlow)
                    }
                }, BURST_GAP_MS - sinceAdd)
                return@post
            }
            mediaPendingToken = null
            lastAddedAtMs = android.os.SystemClock.uptimeMillis()
            fadeOutCurrent(underNew = true)
            applyPopupWindowStyle(popupStyle, com.supershade.plus.PlusSettings.popupBlur(context))
            mediaPopupShowing = true
            lastMedia = { showMedia(mediaFlow?.value ?: media, onPlayPause, onSkipNext, onSkipPrevious, autoDismissMs, mediaFlow) }
            val owner = HeadsUpLifecycleOwner()
            currentLifecycleOwner = owner
            val initialTheme = popupTheme
            val initialDark = popupDarkMode

            lateinit var view: ComposeView
            view = ComposeView(context).apply {
                setViewTreeLifecycleOwner(owner)
                setViewTreeViewModelStoreOwner(owner)
                setViewTreeSavedStateRegistryOwner(owner)
                setContent {
                    val activeTheme by produceState<ShadeTheme>(initialTheme) {
                        settings?.theme?.collect { value = it }
                    }
                    val activeDarkMode by produceState(initialDark) {
                        settings?.darkThemeMode?.collect { value = it }
                    }

                    val isAmoled = activeDarkMode == DarkThemeMode.AMOLED
                    val themeWrapper: @Composable (@Composable () -> Unit) -> Unit = when (activeTheme) {
                        ShadeTheme.Pixel -> { content -> PixelShadeTheme(isAmoled = isAmoled, content = content) }
                        ShadeTheme.PureMaterial -> { content ->
                            PureMaterialShadeTheme(
                                isAmoled = isAmoled,
                                darkThemeMode = activeDarkMode,
                                content = content,
                            )
                        }
                        ShadeTheme.Nothing -> { content ->
                            NothingShadeTheme(
                                isAmoled = isAmoled,
                                darkThemeMode = activeDarkMode,
                                content = content,
                            )
                        }
                        ShadeTheme.Cyberpunk -> { content ->
                            CyberpunkShadeTheme(
                                isAmoled = isAmoled,
                                darkThemeMode = activeDarkMode,
                                content = content,
                            )
                        }
                        else -> { content -> OneUiShadeTheme(isAmoled = isAmoled, content = content) }
                    }

                    val superHaptics = haptics
                    val baseDensity = androidx.compose.ui.platform.LocalDensity.current
                    val textScale = popupFontScale
                    val scaledDensity = remember(baseDensity, textScale) { baseDensity.withTextScale(textScale) }
                    CompositionLocalProvider(
                        LocalShadeTheme provides activeTheme,
                        LocalSuperHaptics provides superHaptics,
                        androidx.compose.ui.platform.LocalDensity provides scaledDensity,
                    ) {
                        themeWrapper {
                            // Plus: follow live media state so icon, progress and title stay current.
                            val liveMedia by produceState(media) { mediaFlow?.collect { m -> if (m != null) value = m } }
                            AmbientMediaCard(
                                media = liveMedia,
                                isAmoled = isAmoled,
                                onPlayPause = onPlayPause,
                                onSkipNext = onSkipNext,
                                onSkipPrevious = onSkipPrevious,
                                pinned = mediaPinned,
                                onPin = { pin ->
                                    mediaPinned = pin
                                    if (pin) {
                                        currentDismissToken = null
                                    } else {
                                        // Let go: it leaves a few seconds later, as an unpinned one does.
                                        val t = Any()
                                        currentDismissToken = t
                                        handler.postDelayed({ if (currentDismissToken === t) fadeOutCurrent() }, 3_000L)
                                    }
                                },
                                onHide = {
                                    mediaPinned = false
                                    handler.post { dismissCurrent() }
                                },
                                onPauseAutoDismiss = {
                                    // A pinned one has no timer; else touched means a while longer, never for good.
                                    handler.post { if (currentView === view && !mediaPinned) scheduleDismiss(15_000L) }
                                },
                            )
                        }
                    }
                }
            }
            currentView = view
            try {
                wm.addView(view, params)
                liveViews += view to owner
                _showing.value = true
            } catch (_: Exception) {
                owner.destroy()
                currentView = null
                currentLifecycleOwner = null
                return@post
            }

            // Plus: a pinned pop-up stays up.
            if (!mediaPinned) {
                val token = Any()
                currentDismissToken = token
                handler.postDelayed({
                    if (currentDismissToken === token) fadeOutCurrent()
                }, autoDismissMs)
            }
        }
    }

    /** Plus: the media session ended; drop a showing media pop-up (and its pin). */
    fun onMediaGone() {
        handler.post {
            mediaPendingToken = null
            if (mediaPopupShowing) {
                mediaPinned = false
                lastMedia = null
                dismissCurrent()
            }
        }
    }

    fun destroy() {
        handler.removeCallbacksAndMessages(null)
        mediaPendingToken = null
        burstFlushScheduled = false
        burstPending = null
        mediaPinned = false
        lastMedia = null
        dismissCurrent()
    }

    /** The swipe-down strip reaches the status bar plus this much; the card starts just below it. */
    @Composable
    private fun popupTopGap(): androidx.compose.ui.unit.Dp {
        val ctx = LocalContext.current
        return remember(ctx) { (com.supershade.plus.PlusSettings.zoneExtraDp(ctx) + 4).dp }
    }

    /**
     * Removes any pop-up now (shade opened, screen off), and a burst card still waiting.
     * A pinned media pop-up stays: the user asked for it to stay. Safe from any thread.
     */
    fun dismissAll() {
        handler.post {
            burstPending = null
            mediaPendingToken = null
            if (mediaPopupShowing && mediaPinned) return@post
            dismissCurrent()
        }
    }

    /**
     * Takes the pop-up on screen away with a short fade instead of removing its window in one frame.
     * With [underNew] a new card is about to be added: the old one stays visible under the new
     * card's slide-in and fades as it lands (a cross-fade). Removing it first left the top of the screen empty for
     * the ~140 ms the new window needs for its first frame, which read as a flicker.
     * Its window stays in [liveViews] until the fade ends, so [dismissCurrent] still sweeps it.
     */
    private fun fadeOutCurrent(underNew: Boolean = false) {
        val old = currentView ?: return dismissCurrent()
        val owner = currentLifecycleOwner
        currentDismissToken = null
        currentView = null
        currentLifecycleOwner = null
        mediaPopupShowing = false
        endReply()
        if (!underNew) _showing.value = false
        old.animate().cancel()
        old.animate()
            .alpha(0f)
            .setStartDelay(if (underNew) 40L else 0L)
            .setDuration(if (underNew) 160L else 180L)
            .withEndAction {
                if (old.isAttachedToWindow) {
                    try { wm.removeViewImmediate(old) } catch (_: Exception) {}
                }
                liveViews.removeAll { it.first === old }
                owner?.destroy()
                if (currentView == null && liveViews.isEmpty()) _showing.value = false
            }
            .start()
    }

    private fun dismissCurrent() {
        currentDismissToken = null
        currentView?.let { view ->
            try {
                wm.removeViewImmediate(view)
            } catch (_: Exception) {}
            currentView = null
        }
        // Any pop-up left behind goes too: its window is removed before its lifecycle ends, so
        // nothing is ever left on screen frozen.
        liveViews.toList().forEach { (view, owner) ->
            if (view.isAttachedToWindow) {
                try { wm.removeViewImmediate(view) } catch (_: Exception) {}
            }
            owner.destroy()
        }
        liveViews.clear()
        mediaPopupShowing = false
        currentLifecycleOwner?.destroy()
        currentLifecycleOwner = null
        endReply()
        _showing.value = false
    }

    /** Back closes the reply field: the pop-up has focus then, so Back comes here, not to the app. */
    @Composable
    private fun ReplyBackHandler(onBack: () -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val host = androidx.compose.ui.platform.LocalView.current
        val latest by androidx.compose.runtime.rememberUpdatedState(onBack)
        androidx.compose.runtime.DisposableEffect(host) {
            val dispatcher = host.findOnBackInvokedDispatcher()
            val callback = android.window.OnBackInvokedCallback { latest() }
            dispatcher?.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
            onDispose { dispatcher?.unregisterOnBackInvokedCallback(callback) }
        }
    }

    // ---------------------------------------------------------------------------
    // HeadsUpCard Composable
    // ---------------------------------------------------------------------------

    @Composable
    private fun HeadsUpCard(
        notification: ShadeNotification,
        isAmoled: Boolean = false,
        style: PopupStyle = PopupStyle.MATCH_THEME,
        opacity: Float = 0.9f,
        blurStrength: Int = 0,
        onTap: () -> Unit,
        onHide: () -> Unit,
        onDismiss: (towardsRight: Boolean) -> Unit,
        onSnooze: (Long) -> Unit,
        onPauseAutoDismiss: () -> Unit,
        onPullDown: () -> Unit = {},
        typing: Boolean = false,
        onTyping: (Boolean) -> Unit = {},
        onReplyClosed: () -> Unit = {},
    ) {
        val ctx = LocalContext.current
        val haptic = LocalHapticFeedback.current
        val haptics = LocalSuperHaptics.current ?: remember(ctx) { SuperHaptics(ctx) }
        val viewConfig = LocalViewConfiguration.current
        val scope = rememberCoroutineScope()
        val theme = LocalShadeTheme.current

        // Both come from a shared cache (and load off the main thread on a miss).
        val appIcon = com.supershade.ui.shade.rememberAppIcon(notification.packageName, 48)
        val largeIcon = com.supershade.ui.shade.rememberLargeIcon(notification, 96)

        val headerIcon = largeIcon ?: appIcon
        val headerIconSize = if (largeIcon != null) 28.dp else 16.dp
        val headerIconCorner = if (largeIcon != null) 50 else 4

        // The label lookup hits the package manager, so it loads off the main thread; the guessed
        // name shows until then (one line either way, so the header keeps its height).
        val appName by produceState(
            notification.packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() },
            notification.packageName,
        ) {
            value = withContext(Dispatchers.IO) {
                try {
                    val info = ctx.packageManager.getApplicationInfo(notification.packageName, 0)
                    ctx.packageManager.getApplicationLabel(info).toString()
                } catch (_: Exception) { value }
            }
        }

        // Starts at "shown" so the first layout already has the card's real height.
        val visibleState = remember { androidx.compose.animation.core.MutableTransitionState(false).apply { targetState = true } }
        var isSettingsMode by remember { mutableStateOf(false) }
        var replyingAction by remember { mutableStateOf<NotificationAction?>(null) }
        var replyText by remember { mutableStateOf("") }


        val offsetX = remember { Animatable(0f) }
        val offsetY = remember { Animatable(0f) }

        val hideThresholdPx = ctx.resources.displayMetrics.density * 36f
        val dismissThresholdPx = ctx.resources.displayMetrics.density * 110f

        // Plus: out from behind the camera (Genie), else SS2's own slide-in.
        val genie = remember(ctx) { com.supershade.plus.PlusSettings.popupAnimation(ctx) }
        AnimatedVisibility(
            visibleState = visibleState,
            // The window wraps its content but Compose doesn't re-lay it out when the card grows
            // after its first frame (it was cut off at the bottom): tell it to.
            modifier = (if (genie) Modifier.genieReveal() else Modifier)
                .onSizeChanged { currentView?.requestLayout() },
            enter = if (genie) androidx.compose.animation.EnterTransition.None
            else slideInVertically(tween(260)) { -it } + fadeIn(tween(200)),
        ) {
            val cardShape = when (theme) {
                is ShadeTheme.Cyberpunk -> ChamferedCornerShape(12.dp)
                is ShadeTheme.Nothing -> RoundedCornerShape(14.dp)
                is ShadeTheme.OneUI -> RoundedCornerShape(26.dp)
                else -> RoundedCornerShape(28.dp)
            }
            val themeBorder = when (theme) {
                is ShadeTheme.Cyberpunk -> BorderStroke(1.dp, Color(0xFF00F0FF).copy(alpha = 0.50f))
                is ShadeTheme.Nothing -> BorderStroke(1.dp, Color.White.copy(alpha = 0.22f))
                is ShadeTheme.OneUI -> BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
                else -> getCardBorder(alpha = 0.35f)
            }
            val cardBorder = when (style) {
                PopupStyle.PURE_BLACK -> BorderStroke(1.dp, Color.White.copy(alpha = 0.10f))
                PopupStyle.GLASS -> BorderStroke(1.dp, Color.White.copy(alpha = 0.18f))
                PopupStyle.SOLID -> null
                PopupStyle.OUTLINE -> BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.85f))
                PopupStyle.MATCH_THEME -> themeBorder
            }
            val cardBg = when (style) {
                PopupStyle.PURE_BLACK -> Color.Black.copy(alpha = opacity)
                // Without the blur behind it the glass card is denser, so it stays readable.
                PopupStyle.GLASS -> MaterialTheme.colorScheme.surfaceContainerHigh.copy(
                    alpha = if (blurStrength > 0) opacity * 0.55f else opacity * 0.9f,
                )
                PopupStyle.SOLID -> MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = opacity)
                PopupStyle.OUTLINE -> Color(0xFF0B0D10).copy(alpha = opacity * 0.85f)
                PopupStyle.MATCH_THEME -> when {
                    isAmoled -> Color(0xFF05070A)
                    theme is ShadeTheme.Cyberpunk -> Color(0xFF060A14)
                    theme is ShadeTheme.Nothing -> Color(0xFF0A0B0E)
                    else -> MaterialTheme.colorScheme.surfaceContainerHigh
                }.copy(alpha = opacity)
            }
            Card(
                shape = cardShape,
                colors = CardDefaults.cardColors(
                    containerColor = cardBg,
                ),
                border = cardBorder,
                elevation = CardDefaults.cardElevation(defaultElevation = 10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .displayCutoutPadding()
                    .statusBarsPadding()
                    // Plus: starts below the swipe-down strip, so a swipe on the card reaches the card.
                    .padding(start = 12.dp, end = 12.dp, top = popupTopGap(), bottom = 6.dp)
                    .offset { IntOffset(offsetX.value.roundToInt(), offsetY.value.roundToInt()) }
                    .graphicsLayer {
                        val maxDelta = max(abs(offsetX.value) / (dismissThresholdPx * 1.5f), abs(offsetY.value) / (hideThresholdPx * 2f))
                        alpha = (1f - maxDelta).coerceIn(0f, 1f)
                    }
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            var isLongPressed = false
                            var isDragging = false

                            val longPressJob = scope.launch {
                                delay(viewConfig.longPressTimeoutMillis)
                                if (!isDragging && !isSettingsMode && replyingAction == null) {
                                    isLongPressed = true
                                    haptics.sheetDetent()
                                    onPauseAutoDismiss()
                                    isSettingsMode = true
                                }
                            }

                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break

                                if (!change.pressed) {
                                    longPressJob.cancel()
                                    if (!isDragging && !isLongPressed) {
                                        // A button inside the card (an action such as "Mark as read", close,
                                        // expand) consumed this release: it already ran, so don't also open the
                                        // app. Children see the event before this card-level handler.
                                        if (!change.isConsumed && !isSettingsMode && replyingAction == null) {
                                            haptics.lightTap()
                                            onTap()
                                        }
                                    } else if (isDragging) {
                                        val dy = offsetY.value
                                        val dx = offsetX.value
                                        if (dy > hideThresholdPx && abs(dx) < dismissThresholdPx) {
                                            // Plus: pull DOWN opens the shade (the strip steps aside while a pop-up shows).
                                            haptics.sheetDetent()
                                            onPullDown()
                                        } else if (dy < -hideThresholdPx) {
                                            // Swipe UP to hide
                                            haptics.sheetDetent()
                                            scope.launch {
                                                offsetY.animateTo(-600f, tween(180))
                                                onHide()
                                            }
                                        } else if (abs(dx) >= dismissThresholdPx) {
                                            // Swipe LEFT/RIGHT to dismiss
                                            haptics.tileToggleOff()
                                            scope.launch {
                                                val targetX = if (dx > 0) 1400f else -1400f
                                                offsetX.animateTo(targetX, tween(180))
                                                onDismiss(dx > 0)
                                            }
                                        } else {
                                            // Snap back with fluid spring physics
                                            scope.launch {
                                                launch { offsetX.animateTo(0f, spring(dampingRatio = 0.72f, stiffness = 400f)) }
                                                launch { offsetY.animateTo(0f, spring(dampingRatio = 0.72f, stiffness = 400f)) }
                                            }
                                        }
                                    }
                                    break
                                }

                                val curX = change.position.x - down.position.x
                                val curY = change.position.y - down.position.y

                                if (!isDragging && !isSettingsMode && replyingAction == null) {
                                    if (abs(curX) > viewConfig.touchSlop || abs(curY) > viewConfig.touchSlop) {
                                        isDragging = true
                                        longPressJob.cancel()
                                        onPauseAutoDismiss()
                                    }
                                }

                                if (isDragging && !isSettingsMode && replyingAction == null) {
                                    change.consume()
                                    scope.launch {
                                        // Upward and sideways follow the finger; downward with resistance (pull to open the shade).
                                        offsetY.snapTo(if (curY > 0f) curY * 0.35f else curY)
                                        offsetX.snapTo(curX)
                                    }
                                }
                            }
                        }
                    },
            ) {
                if (isSettingsMode) {
                    // ---- OS-STYLE NOTIFICATION SETTINGS VIEW ----
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (headerIcon != null) {
                                    Image(
                                        bitmap = headerIcon,
                                        contentDescription = null,
                                        modifier = Modifier
                                            .size(20.dp)
                                            .clip(RoundedCornerShape(4.dp)),
                                    )
                                }
                                Text(
                                    text = "$appName Settings",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            IconButton(
                                onClick = { onHide() },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Done",
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }

                        if (!notification.channelId.isNullOrBlank()) {
                            Text(
                                text = "Channel: ${notification.channelId}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                        // Quick actions
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    try {
                                        val intent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
                                            putExtra(Settings.EXTRA_APP_PACKAGE, notification.packageName)
                                            putExtra(Settings.EXTRA_CHANNEL_ID, notification.channelId.orEmpty())
                                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                        }
                                        ctx.startActivity(intent)
                                    } catch (_: Exception) {
                                        try {
                                            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                                putExtra(Settings.EXTRA_APP_PACKAGE, notification.packageName)
                                                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                            }
                                            ctx.startActivity(intent)
                                        } catch (_: Exception) {}
                                    }
                                    onHide()
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Icon(Icons.Default.NotificationsOff, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Turn off", style = MaterialTheme.typography.labelSmall)
                            }

                            OutlinedButton(
                                onClick = {
                                    try {
                                        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                            putExtra(Settings.EXTRA_APP_PACKAGE, notification.packageName)
                                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                        }
                                        ctx.startActivity(intent)
                                    } catch (_: Exception) {}
                                    onHide()
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Settings", style = MaterialTheme.typography.labelSmall)
                            }
                        }

                        // Snooze shortcuts
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Snooze,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                            Text("Snooze:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            listOf(
                                "15m" to 15 * 60 * 1000L,
                                "1h" to 60 * 60 * 1000L,
                                "4h" to 4 * 60 * 60 * 1000L,
                            ).forEach { (label, duration) ->
                                OutlinedButton(
                                    onClick = {
                                        haptics.lightTap()
                                        onSnooze(duration)
                                    },
                                    modifier = Modifier.heightIn(min = 28.dp),
                                    shape = RoundedCornerShape(14.dp),
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                ) {
                                    Text(label, style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp))
                                }
                            }
                        }
                    }
                } else {
                    // ---- STANDARD PEEK NOTIFICATION CARD ----
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        // Header row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.weight(1f).heightIn(min = 28.dp),
                            ) {
                                val headerIconShape = when (theme) {
                                    is ShadeTheme.Cyberpunk -> ChamferedCornerShape(4.dp)
                                    is ShadeTheme.Nothing -> RoundedCornerShape(6.dp)
                                    else -> RoundedCornerShape(headerIconCorner)
                                }
                                if (headerIcon != null) {
                                    Image(
                                        bitmap = headerIcon,
                                        contentDescription = null,
                                        modifier = Modifier
                                            .size(headerIconSize)
                                            .clip(headerIconShape),
                                    )
                                }
                                Text(
                                    text = if (theme is ShadeTheme.Nothing) appName.uppercase() else appName,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = if (theme is ShadeTheme.Cyberpunk) FontFamily.Monospace else FontFamily.Default,
                                        letterSpacing = if (theme is ShadeTheme.Nothing) 0.5.sp else 0.sp,
                                    ),
                                    color = if (theme is ShadeTheme.Cyberpunk) Color(0xFF00F0FF) else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                            Text(
                                text = if (theme is ShadeTheme.Cyberpunk) "[NOW]" else "now",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = if (theme is ShadeTheme.Cyberpunk) FontFamily.Monospace else FontFamily.Default,
                                ),
                                color = if (theme is ShadeTheme.Cyberpunk) Color(0xFFFF007F).copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            )
                        }

                        // Title
                        if (notification.title.isNotBlank()) {
                            Text(
                                text = notification.title,
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = if (theme is ShadeTheme.Cyberpunk) FontFamily.Monospace else FontFamily.Default,
                                    lineHeight = 18.sp,
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        // Body text
                        if (notification.text.isNotBlank()) {
                            Text(
                                text = notification.text,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    lineHeight = 16.sp,
                                    fontFamily = if (theme is ShadeTheme.Cyberpunk) FontFamily.Monospace else FontFamily.Default,
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = com.supershade.ui.shade.LocalNotificationBodyLines.current,
                                overflow = TextOverflow.Ellipsis,
                                softWrap = true,
                            )
                        }

                        // No title and no text: the app drew everything in its own layout.
                        val customLayout = notification.customView ?: notification.customBigView
                        if (customLayout != null && notification.title.isBlank() && notification.text.isBlank()) {
                            com.supershade.ui.shade.NotificationCustomView(views = customLayout, maxHeight = 120.dp)
                        }

                        // Action buttons (Reply / Mark read / etc.)
                        if (notification.actions.isNotEmpty() && replyingAction == null) {
                            Spacer(Modifier.height(6.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                val actionShape = when (theme) {
                                    is ShadeTheme.Cyberpunk -> ChamferedCornerShape(6.dp)
                                    is ShadeTheme.Nothing -> RoundedCornerShape(8.dp)
                                    is ShadeTheme.OneUI -> RoundedCornerShape(14.dp)
                                    else -> RoundedCornerShape(12.dp)
                                }
                                val actionBorder = when (theme) {
                                    is ShadeTheme.Cyberpunk -> BorderStroke(1.dp, Color(0xFF00F0FF).copy(alpha = 0.40f))
                                    is ShadeTheme.Nothing -> BorderStroke(1.dp, Color.White.copy(alpha = 0.20f))
                                    else -> null
                                }
                                notification.actions.take(3).forEach { action ->
                                    val actionFontSize = if (action.label.length > 11) 10.sp else 11.sp
                                    OutlinedButton(
                                        onClick = {
                                            haptics.tileToggleOn()
                                            onPauseAutoDismiss()
                                            if (action.replyInput != null) {
                                                replyingAction = action
                                                onTyping(true)
                                            } else {
                                                com.supershade.util.PendingIntents.send(action.pendingIntent, what = "heads-up action")
                                                onHide()
                                            }
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 36.dp),
                                        shape = actionShape,
                                        border = actionBorder,
                                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    ) {
                                        Text(
                                            text = if (theme is ShadeTheme.Nothing) action.label.uppercase() else action.label,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontSize = actionFontSize,
                                                fontWeight = FontWeight.SemiBold,
                                                fontFamily = if (theme is ShadeTheme.Cyberpunk) FontFamily.Monospace else FontFamily.Default,
                                                letterSpacing = if (theme is ShadeTheme.Nothing) 0.5.sp else 0.sp,
                                            ),
                                            color = if (theme is ShadeTheme.Cyberpunk) Color(0xFF00F0FF) else MaterialTheme.colorScheme.primary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            softWrap = false,
                                        )
                                    }
                                }
                            }
                        }

                        // Inline quick reply field
                        if (replyingAction != null) {
                            val action = replyingAction!!
                            val focusRequester = remember { androidx.compose.ui.focus.FocusRequester() }
                            val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
                            val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
                            val windowInfo = androidx.compose.ui.platform.LocalWindowInfo.current
                            val fieldTouches = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                            LaunchedEffect(typing) {
                                if (typing) {
                                    // The keyboard only comes up once the window really has focus.
                                    kotlinx.coroutines.withTimeoutOrNull(1_000L) {
                                        androidx.compose.runtime.snapshotFlow { windowInfo.isWindowFocused }.first { it }
                                    }
                                    try { focusRequester.requestFocus() } catch (_: IllegalStateException) {}
                                    keyboard?.show()
                                } else {
                                    focusManager.clearFocus()
                                }
                            }
                            // Tapping the field again after a tap outside takes the keyboard back.
                            LaunchedEffect(fieldTouches) {
                                fieldTouches.interactions.collect {
                                    if (it is androidx.compose.foundation.interaction.PressInteraction.Press) onTyping(true)
                                }
                            }
                            // The field can also go because the card's settings page took its place: the
                            // keyboard focus and the timer must not stay as they were while typing.
                            androidx.compose.runtime.DisposableEffect(Unit) { onDispose { onReplyClosed() } }
                            val closeReply = { replyingAction = null; onReplyClosed() }
                            if (typing) ReplyBackHandler(closeReply)
                            val sendReply: () -> Unit = {
                                val ri = action.replyInput
                                if (ri != null && replyText.isNotBlank()) {
                                    haptics.tileToggleOn()
                                    val intent = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                                    RemoteInput.addResultsToIntent(
                                        arrayOf(ri), intent,
                                        Bundle().apply { putCharSequence(ri.resultKey, replyText) }
                                    )
                                    com.supershade.util.PendingIntents.send(action.pendingIntent, ctx, intent, what = "heads-up reply")
                                    onHide()
                                }
                            }
                            val replyShape = when (theme) {
                                is ShadeTheme.Cyberpunk -> ChamferedCornerShape(6.dp)
                                is ShadeTheme.Nothing -> RoundedCornerShape(8.dp)
                                is ShadeTheme.OneUI -> RoundedCornerShape(20.dp)
                                else -> RoundedCornerShape(20.dp)
                            }
                            val replyPlaceholder = when (theme) {
                                is ShadeTheme.Cyberpunk -> "[INPUT_TRANSMISSION...]"
                                is ShadeTheme.Nothing -> "REPLY..."
                                else -> "Reply…"
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedTextField(
                                    value = replyText,
                                    onValueChange = { replyText = it },
                                    placeholder = {
                                        Text(
                                            replyPlaceholder,
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontFamily = if (theme is ShadeTheme.Cyberpunk) FontFamily.Monospace else FontFamily.Default,
                                                letterSpacing = if (theme is ShadeTheme.Nothing) 0.6.sp else 0.sp,
                                            ),
                                        )
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .focusRequester(focusRequester)
                                        .onPreviewKeyEvent { e ->
                                            // Back as a key (before Android 13).
                                            val back = e.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_BACK
                                            if (back && e.nativeKeyEvent.action == android.view.KeyEvent.ACTION_UP) closeReply()
                                            back
                                        },
                                    singleLine = true,
                                    shape = replyShape,
                                    interactionSource = fieldTouches,
                                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                        capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences,
                                        imeAction = androidx.compose.ui.text.input.ImeAction.Send,
                                    ),
                                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = { sendReply() }),
                                )
                                IconButton(
                                    onClick = sendReply,
                                    enabled = replyText.isNotBlank(),
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.Send,
                                        contentDescription = "Send reply",
                                        tint = when {
                                            !replyText.isNotBlank() -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                            theme is ShadeTheme.Cyberpunk -> Color(0xFF00F0FF)
                                            theme is ShadeTheme.Nothing -> Color(0xFFD71920)
                                            else -> MaterialTheme.colorScheme.primary
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun AmbientMediaCard(
        media: MediaState,
        isAmoled: Boolean = false,
        onPlayPause: () -> Unit,
        onSkipNext: () -> Unit,
        onSkipPrevious: () -> Unit,
        pinned: Boolean = false,
        onPin: (Boolean) -> Unit = {},
        onHide: () -> Unit,
        onPauseAutoDismiss: () -> Unit,
    ) {
        val ctx = LocalContext.current
        val haptics = LocalSuperHaptics.current ?: remember(ctx) { SuperHaptics(ctx) }
        val scope = rememberCoroutineScope()
        val theme = LocalShadeTheme.current

        val visibleState = remember { androidx.compose.animation.core.MutableTransitionState(false).apply { targetState = true } }

        val offsetY = remember { Animatable(0f) }
        val offsetX = remember { Animatable(0f) }
        val hideThresholdPx = ctx.resources.displayMetrics.density * 36f
        val sideThresholdPx = ctx.resources.displayMetrics.density * 110f

        // Plus: out from behind the camera (Genie), else SS2's own slide-in.
        val genie = remember(ctx) { com.supershade.plus.PlusSettings.popupAnimation(ctx) }
        AnimatedVisibility(
            visibleState = visibleState,
            // The window wraps its content but Compose doesn't re-lay it out when the card grows
            // after its first frame (it was cut off at the bottom): tell it to.
            modifier = (if (genie) Modifier.genieReveal() else Modifier)
                .onSizeChanged { currentView?.requestLayout() },
            enter = if (genie) androidx.compose.animation.EnterTransition.None
            else slideInVertically(tween(260)) { -it } + fadeIn(tween(200)),
        ) {
            val cardShape = when (theme) {
                is ShadeTheme.Cyberpunk -> ChamferedCornerShape(12.dp)
                is ShadeTheme.Nothing -> RoundedCornerShape(16.dp)
                is ShadeTheme.Pixel -> RoundedCornerShape(28.dp)
                else -> RoundedCornerShape(26.dp)
            }
            val cardBorder = when (theme) {
                is ShadeTheme.Cyberpunk -> BorderStroke(1.5.dp, Color(0xFF00F0FF))
                is ShadeTheme.Nothing -> BorderStroke(1.dp, Color.White.copy(alpha = 0.25f))
                else -> getCardBorder(alpha = 0.35f)
            }
            val cardBg = if (isAmoled) {
                Color(0xF005070A)
            } else when (theme) {
                is ShadeTheme.Cyberpunk -> Color(0xF0080C14)
                is ShadeTheme.Nothing -> Color(0xF00A0C0E)
                else -> MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f)
            }

            Card(
                shape = cardShape,
                colors = CardDefaults.cardColors(containerColor = cardBg),
                border = cardBorder,
                elevation = CardDefaults.cardElevation(defaultElevation = 10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .displayCutoutPadding()
                    .statusBarsPadding()
                    .padding(start = 14.dp, end = 14.dp, top = popupTopGap(), bottom = 6.dp)
                    .offset { IntOffset(offsetX.value.roundToInt(), offsetY.value.roundToInt()) }
                    .graphicsLayer {
                        val delta = max(abs(offsetY.value) / (hideThresholdPx * 2f), abs(offsetX.value) / (sideThresholdPx * 1.5f)).coerceIn(0f, 1f)
                        alpha = 1f - delta
                    }
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            onPauseAutoDismiss()
                            var isDragging = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    if (isDragging) {
                                        val dy = offsetY.value
                                        val dx = offsetX.value
                                        if (dy < -hideThresholdPx) {
                                            haptics.sheetDetent()
                                            scope.launch {
                                                offsetY.animateTo(-hideThresholdPx * 3.5f, tween(160))
                                                onHide()
                                            }
                                        } else if (abs(dx) >= sideThresholdPx) {
                                            // Plus: sideways sends it away too.
                                            haptics.tileToggleOff()
                                            scope.launch {
                                                offsetX.animateTo(if (dx > 0) 1400f else -1400f, tween(180))
                                                onHide()
                                            }
                                        } else {
                                            scope.launch {
                                                launch { offsetY.animateTo(0f, spring(dampingRatio = 0.65f, stiffness = 800f)) }
                                                launch { offsetX.animateTo(0f, spring(dampingRatio = 0.65f, stiffness = 800f)) }
                                            }
                                        }
                                    }
                                    break
                                }
                                val dy = change.position.y - down.position.y
                                val dx = change.position.x - down.position.x
                                if (abs(dy) > 12f || abs(dx) > 12f) isDragging = true
                                if (isDragging) {
                                    change.consume()
                                    scope.launch {
                                        offsetY.snapTo(dy.coerceAtMost(20f))
                                        offsetX.snapTo(dx)
                                    }
                                }
                            }
                        }
                    },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    // Top header badge for One UI, Nothing, Cyberpunk
                    if (theme is ShadeTheme.OneUI || theme is ShadeTheme.Nothing || theme is ShadeTheme.Cyberpunk) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            when (theme) {
                                is ShadeTheme.Cyberpunk -> {
                                    Text(
                                        text = "[SYS.AUDIO // PEEK]",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 10.sp,
                                        ),
                                        color = Color(0xFF00F0FF),
                                    )
                                }
                                is ShadeTheme.Nothing -> {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .clip(CircleShape)
                                                .background(Color(0xFFD71920)),
                                        )
                                        Text(
                                            text = "NOW PLAYING",
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontWeight = FontWeight.Bold,
                                                letterSpacing = 1.0.sp,
                                                fontSize = 10.sp,
                                            ),
                                            color = Color.White.copy(alpha = 0.85f),
                                        )
                                    }
                                }
                                is ShadeTheme.OneUI -> {
                                    Text(
                                        text = "Media output",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 11.sp,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            AudioOutputChip(
                                packageName = media.packageName,
                                theme = theme,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        // Album Art
                        val albumArt = media.albumArt
                        val artShape = when (theme) {
                            is ShadeTheme.Cyberpunk -> ChamferedCornerShape(6.dp)
                            is ShadeTheme.Nothing -> RoundedCornerShape(8.dp)
                            is ShadeTheme.OneUI -> RoundedCornerShape(16.dp)
                            else -> RoundedCornerShape(12.dp)
                        }
                        if (albumArt != null) {
                            Image(
                                bitmap = albumArt.asImageBitmap(),
                                contentDescription = null,
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(artShape),
                                contentScale = ContentScale.Crop,
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(artShape)
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MusicNote,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                        }

                        // Track Info
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            val titleText = when (theme) {
                                is ShadeTheme.Cyberpunk -> "[TRK // ${media.title.ifBlank { "ONLINE" }}]"
                                is ShadeTheme.Nothing -> media.title.ifBlank { "UNKNOWN" }.uppercase()
                                else -> media.title.ifBlank { "Unknown Title" }
                            }
                            Text(
                                text = titleText,
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = if (theme is ShadeTheme.Cyberpunk) FontFamily.Monospace else null,
                                    letterSpacing = if (theme is ShadeTheme.Nothing) 0.8.sp else 0.sp,
                                ),
                                color = if (theme is ShadeTheme.Cyberpunk) Color(0xFF00F0FF) else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (media.artist.isNotBlank()) {
                                val artistText = when (theme) {
                                    is ShadeTheme.Cyberpunk -> "[ART // ${media.artist}]"
                                    is ShadeTheme.Nothing -> "// ${media.artist.uppercase()}"
                                    else -> media.artist
                                }
                                Text(
                                    text = artistText,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = if (theme is ShadeTheme.Cyberpunk) FontFamily.Monospace else null,
                                        letterSpacing = if (theme is ShadeTheme.Nothing) 0.6.sp else 0.sp,
                                    ),
                                    color = if (theme is ShadeTheme.Cyberpunk) Color(0xFFFF007F) else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        // Controls
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // Plus: pin keeps the pop-up up until let go or swiped away.
                            // Follows the shared pin, which the shade's live activity can change too.
                            val isPinned by com.supershade.plus.PopupPin.pinned.collectAsState()
                            IconButton(
                                onClick = {
                                    haptics.lightTap()
                                    onPin(!isPinned)
                                },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.PushPin,
                                    contentDescription = if (isPinned) "Unpin" else "Pin",
                                    tint = if (isPinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            IconButton(
                                onClick = {
                                    onPauseAutoDismiss()
                                    haptics.lightTap()
                                    onSkipPrevious()
                                },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.SkipPrevious,
                                    contentDescription = "Previous",
                                    tint = if (theme is ShadeTheme.Cyberpunk) Color(0xFF00F0FF) else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(20.dp),
                                )
                            }

                            val playBtnShape = when (theme) {
                                is ShadeTheme.Cyberpunk -> ChamferedCornerShape(6.dp)
                                is ShadeTheme.Nothing -> CircleShape
                                else -> CircleShape
                            }
                            val playBtnColor = when (theme) {
                                is ShadeTheme.Cyberpunk -> Color(0xFF00F0FF)
                                is ShadeTheme.Nothing -> Color.White
                                else -> MaterialTheme.colorScheme.primary
                            }
                            val playIconColor = when (theme) {
                                is ShadeTheme.Cyberpunk -> Color.Black
                                is ShadeTheme.Nothing -> Color.Black
                                else -> MaterialTheme.colorScheme.onPrimary
                            }

                            Surface(
                                onClick = {
                                    onPauseAutoDismiss()
                                    if (media.isPlaying) haptics.tileToggleOff() else haptics.tileToggleOn()
                                    onPlayPause()
                                },
                                shape = playBtnShape,
                                color = playBtnColor,
                                modifier = Modifier.size(38.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = if (media.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                        contentDescription = if (media.isPlaying) "Pause" else "Play",
                                        tint = playIconColor,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                            }

                            IconButton(
                                onClick = {
                                    onPauseAutoDismiss()
                                    haptics.lightTap()
                                    onSkipNext()
                                },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.SkipNext,
                                    contentDescription = "Next",
                                    tint = if (theme is ShadeTheme.Cyberpunk) Color(0xFF00F0FF) else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }

                    // Progress bar
                    if (media.duration > 0) {
                        Spacer(modifier = Modifier.height(8.dp))
                        val position = com.supershade.ui.shade.rememberLivePosition(media)
                        val progress = (position.toFloat() / media.duration.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
                        when (theme) {
                            is ShadeTheme.Nothing -> {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp),
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(2.dp)
                                            .background(Color.White.copy(alpha = 0.20f))
                                    )
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(fraction = progress)
                                            .height(2.dp)
                                            .background(Color.White.copy(alpha = 0.90f))
                                    )
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(fraction = progress)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.CenterEnd)
                                                .size(5.dp)
                                                .clip(CircleShape)
                                                .background(Color(0xFFD71920))
                                        )
                                    }
                                }
                            }
                            is ShadeTheme.Cyberpunk -> {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                        .clip(ChamferedCornerShape(2.dp))
                                        .background(Color(0xFF141F30)),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(fraction = progress)
                                            .fillMaxHeight()
                                            .clip(ChamferedCornerShape(2.dp))
                                            .background(
                                                Brush.horizontalGradient(
                                                    listOf(Color(0xFF00F0FF), Color(0xFFFF007F))
                                                )
                                            )
                                    )
                                }
                            }
                            is ShadeTheme.OneUI -> {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(fraction = progress)
                                            .fillMaxHeight()
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(MaterialTheme.colorScheme.primary),
                                    )
                                }
                            }
                            else -> {
                                LinearProgressIndicator(
                                    progress = { progress },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(3.dp)
                                        .clip(RoundedCornerShape(2.dp)),
                                    color = MaterialTheme.colorScheme.primary,
                                    trackColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------------------
    // Lifecycle owner for non-Activity ComposeViews
    // ---------------------------------------------------------------------------

    private class HeadsUpLifecycleOwner :
        LifecycleOwner,
        ViewModelStoreOwner,
        SavedStateRegistryOwner {

        private val lifecycleRegistry = LifecycleRegistry(this)
        private val savedStateController = SavedStateRegistryController.create(this)
        private val vmStore = ViewModelStore()

        override val lifecycle: Lifecycle = lifecycleRegistry
        override val savedStateRegistry: SavedStateRegistry =
            savedStateController.savedStateRegistry
        override val viewModelStore: ViewModelStore = vmStore

        init {
            savedStateController.performRestore(null)
            lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        }

        fun destroy() {
            lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
            vmStore.clear()
        }
    }
}

/**
 * Pure black and Outline cards are always dark, so their text and chips need light colours
 * even when the phone is in light mode.
 */
@Composable
private fun PopupColorScope(style: PopupStyle, content: @Composable () -> Unit) {
    if (style != PopupStyle.PURE_BLACK && style != PopupStyle.OUTLINE) {
        content()
        return
    }
    val base = MaterialTheme.colorScheme
    MaterialTheme(
        colorScheme = base.copy(
            onSurface = Color.White,
            onSurfaceVariant = Color(0xFFB9BDC6),
            surfaceContainerHigh = Color(0xFF15171B),
            surfaceContainerHighest = Color(0xFF1D2025),
            outlineVariant = Color(0xFF2B2E35),
        ),
        typography = MaterialTheme.typography,
        shapes = MaterialTheme.shapes,
        content = content,
    )
}
