package com.supershade.plus

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/**
 * SuperShade Plus's own settings, kept apart from the original app's so its updates merge
 * cleanly. Plain preferences: the gesture windows read them synchronously when they're laid out.
 */
object PlusSettings {
    private const val FILE = "supershade_plus"

    const val SPICY_LIVE_ACTIVITY = "spicy_live_activity"
    const val ZONE_START = "gesture_zone_start"
    const val ZONE_END = "gesture_zone_end"
    const val ISLAND_GAP = "gesture_island_gap"
    const val ZONE_EXTRA_DP = "gesture_zone_extra_dp"
    const val STRICT_BLOCK = "strict_block_system_shade"
    const val HOME_SWIPE_DIRECT = "home_swipe_direct"
    const val SHADE_PANEL_ACTION = "system_shade_action"
    const val CONTROL_CENTER_ACTION = "control_center_action"
    const val PANEL_SUPERSHADE_NOTIFICATIONS = "supershade_notifications"
    const val PANEL_SUPERSHADE_QS = "supershade_quick_settings"
    const val PANEL_SYSTEM = "system"
    const val PAGE_SWIPE_CONTROL_CENTER = "page_swipe_system_control_center"
    const val POPUP_BLUR = "popup_blur_percent"
    const val SWIPE_SENSITIVITY = "swipe_dismiss_sensitivity"
    const val SWIPE_RIGHT_ACTION = "swipe_right_action"
    const val SWIPE_LEFT_ACTION = "swipe_left_action"
    const val NOTIFICATION_VIBRATE = "notification_vibrate"
    const val POPUP_ANIMATION = "popup_genie_animation"
    const val LEAVE_SYSTEM_POPUPS = "leave_system_popups"
    const val BACKDROP_BLUR = "backdrop_blur_percent"
    const val AMBIENT_GLOW = "ambient_glow"
    const val PRIVACY_CHIPS = "privacy_chips"
    const val ACTIVE_APPS = "active_apps_button"
    const val NETWORK_SPEED = "network_speed"
    const val SPACING = "shade_spacing_percent"
    const val MINIMAL_SLIDERS = "minimal_sliders"
    const val ONEUI_VERTICAL_SLIDERS = "oneui_vertical_sliders"
    const val ONEUI_CATEGORY_TABS = "oneui_category_tabs"
    const val TILE_CASCADE = "tile_cascade"
    const val SHIZUKU_WARNING = "shizuku_warning"
    const val VOLUME_SKIP = "volume_long_press_skip"
    const val VOLUME_SKIP_MS = "volume_long_press_ms"
    const val VOLUME_SKIP_TOAST = "volume_long_press_toast"
    val VOLUME_SKIP_KEYS = setOf(VOLUME_SKIP, VOLUME_SKIP_MS, VOLUME_SKIP_TOAST)
    const val BACK_DOUBLE_TAP = "back_double_tap_shade"
    const val BACK_DOUBLE_TAP_MS = "back_double_tap_ms"
    const val SHADE_SCROLL_CLOSE = "shade_scroll_close_sensitivity"
    const val SHADE_SCROLL_CLOSE_AT_END_ONLY = "shade_scroll_close_at_end_only"
    const val SHADE_CLOSE_STYLE = "shade_close_style"
    const val CLOSE_STYLE_UP = "up"
    const val CLOSE_STYLE_LEFT = "left"
    const val CLOSE_STYLE_RIGHT = "right"

    const val MEDIA_CARD = "media_card_mode"
    const val MEDIA_CARD_FULL = "full"
    const val MEDIA_CARD_COMPACT = "compact"
    const val MEDIA_CARD_HIDDEN = "hidden"

    /** The media card in the shade: full, compact (the arrow switches these two) or hidden. */
    fun mediaCardMode(context: Context): String =
        prefs(context).getString(MEDIA_CARD, MEDIA_CARD_FULL)
            ?.takeIf { it == MEDIA_CARD_FULL || it == MEDIA_CARD_COMPACT || it == MEDIA_CARD_HIDDEN }
            ?: MEDIA_CARD_FULL

    /** What swiping an ongoing media notification does. */
    const val MEDIA_SWIPE = "media_notification_swipe"
    const val MEDIA_SWIPE_UNTIL_PLAY = "until_play"
    const val MEDIA_SWIPE_UNTIL_UNSNOOZE = "until_unsnooze"
    const val MEDIA_SWIPE_DONT_HIDE = "dont_hide"

    fun mediaSwipe(context: Context): String =
        prefs(context).getString(MEDIA_SWIPE, null)
            ?.takeIf { it == MEDIA_SWIPE_UNTIL_UNSNOOZE || it == MEDIA_SWIPE_DONT_HIDE }
            ?: MEDIA_SWIPE_UNTIL_PLAY

    const val MEDIA_HIDDEN_UNTIL_PLAY = "media_hidden_until_play"
    const val MEDIA_ALWAYS_HIDDEN = "media_always_hidden"
    const val MEDIA_AUTO_HIDE_MINUTES = "media_auto_hide_minutes"
    /** Choices for [mediaAutoHideMinutes]; 0 is never. */
    val MEDIA_AUTO_HIDE_CHOICES = listOf(0, 15, 60, 240)

    /** Players swiped away (or auto-hidden): no card until they play again or open a new session. */
    fun mediaHiddenUntilPlay(context: Context): Set<String> =
        prefs(context).getStringSet(MEDIA_HIDDEN_UNTIL_PLAY, null)?.toSet().orEmpty()

    fun setMediaHiddenUntilPlay(context: Context, packageName: String, hidden: Boolean) =
        editSet(context, MEDIA_HIDDEN_UNTIL_PLAY, packageName, hidden)

    /** Apps that never get a media card. */
    fun mediaAlwaysHidden(context: Context): Set<String> =
        prefs(context).getStringSet(MEDIA_ALWAYS_HIDDEN, null)?.toSet().orEmpty()

    fun setMediaAlwaysHidden(context: Context, packageName: String, hidden: Boolean) =
        editSet(context, MEDIA_ALWAYS_HIDDEN, packageName, hidden)

    /** A player paused this long is hidden until it plays again; 0 never hides it. */
    fun mediaAutoHideMinutes(context: Context): Int =
        prefs(context).getInt(MEDIA_AUTO_HIDE_MINUTES, 60).takeIf { it in MEDIA_AUTO_HIDE_CHOICES } ?: 60

    private fun editSet(context: Context, key: String, value: String, add: Boolean) {
        val current = prefs(context).getStringSet(key, null)?.toMutableSet() ?: mutableSetOf()
        if (add) current += value else current -= value
        prefs(context).edit().putStringSet(key, current).apply()
    }

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** The soft colour glow behind the panel's content, taking the playing song's colour. */
    fun ambientGlow(context: Context) = prefs(context).getBoolean(AMBIENT_GLOW, true)

    /** The camera and microphone "in use" chips under the panel's header. */
    fun privacyChips(context: Context) = prefs(context).getBoolean(PRIVACY_CHIPS, true)

    /** One UI 9's volume slider stands alone: the sound-mode pad beside it goes (the Sound tile has that). */
    fun minimalSliders(context: Context) = prefs(context).getBoolean(MINIMAL_SLIDERS, true)

    /** The quick panel's tiles and sliders arrive one after another as the shade opens. */
    fun tileCascade(context: Context) = prefs(context).getBoolean(TILE_CASCADE, true)

    /** One UI 8.5 quick panel with tall vertical sliders on the left and wide pills on the right. */
    fun oneUiVerticalSliders(context: Context) = prefs(context).getBoolean(ONEUI_VERTICAL_SLIDERS, false)

    /** The category tabs above the One UI 8.5 notification panel (the stock panel has none). */
    fun oneUiCategoryTabs(context: Context) = prefs(context).getBoolean(ONEUI_CATEGORY_TABS, false)

    /** The "active apps" button, and the list of background apps with Stop. */
    fun activeApps(context: Context) = prefs(context).getBoolean(ACTIVE_APPS, true)

    /** The gaps between the shade's parts, in percent of the original spacing (0 to 150). */
    fun spacing(context: Context) = prefs(context).getInt(SPACING, 50).coerceIn(0, 150)

    /** The download and upload speed under the clock in the shade's header. */
    fun networkSpeed(context: Context) = prefs(context).getBoolean(NETWORK_SPEED, true)

    /** Spicy Lyrics' live activity in the shade (with Spicy Lyrics Plus installed). */
    fun spicyLiveActivity(context: Context) = prefs(context).getBoolean(SPICY_LIVE_ACTIVITY, true)

    /** Where across the top the swipe-down zone starts and ends, in percent of the width. */
    fun zoneStart(context: Context) = prefs(context).getInt(ZONE_START, 0).coerceIn(0, 95)
    fun zoneEnd(context: Context) = prefs(context).getInt(ZONE_END, 100).coerceIn(5, 100)

    /**
     * A gap in the zone, in percent of the width, centred on the camera cutout (or the middle):
     * taps there reach what's under it, such as a dynamic island. 0 leaves no gap.
     */
    fun islandGap(context: Context) = prefs(context).getInt(ISLAND_GAP, 0).coerceIn(0, 70)

    /** How far below the status bar the zone reaches, in dp. */
    fun zoneExtraDp(context: Context) = prefs(context).getInt(ZONE_EXTRA_DP, 20).coerceIn(0, 80)

    /** Shizuku keeps the system's own shade from opening at all, re-asserting it and closing it if it slips open. */
    fun strictBlock(context: Context) = prefs(context).getBoolean(STRICT_BLOCK, false)

    /**
     * HyperOS, with Shizuku: on the home screen the system's shade is blocked, and the launcher's
     * swipe down opens SuperShade at once, following the finger.
     */
    fun homeSwipeDirect(context: Context) = prefs(context).getBoolean(HOME_SWIPE_DIRECT, isHyperOs)

    /** HyperOS (the only system whose launcher handoff SuperShade can see). */
    val isHyperOs: Boolean by lazy {
        try {
            val v = Class.forName("android.os.SystemProperties")
                .getMethod("get", String::class.java).invoke(null, "ro.mi.os.version.name") as? String
            v.isNullOrEmpty().not()
        } catch (_: Throwable) { false }
    }

    /**
     * What happens when the system's own notification shade opens anyway (a pull outside the zone,
     * a swipe down on the home screen, a key): SuperShade opens on its notifications or its quick
     * settings and the system's shade closes at once, or the system's shade stays.
     */
    fun shadePanelAction(context: Context) = panelAction(context, SHADE_PANEL_ACTION, PANEL_SUPERSHADE_NOTIFICATIONS)

    /** The same for HyperOS's Control Center; it stays by default. */
    fun controlCenterAction(context: Context) = panelAction(context, CONTROL_CENTER_ACTION, PANEL_SYSTEM)

    /**
     * HyperOS: a swipe left from SuperShade's notifications closes SuperShade and opens the
     * system's own Control Center instead of SuperShade's quick settings page.
     */
    fun pageSwipeOpensControlCenter(context: Context) = prefs(context).getBoolean(PAGE_SWIPE_CONTROL_CENTER, false)

    private fun panelAction(context: Context, key: String, default: String): String =
        prefs(context).getString(key, default)
            ?.takeIf { it == PANEL_SUPERSHADE_NOTIFICATIONS || it == PANEL_SUPERSHADE_QS || it == PANEL_SYSTEM }
            ?: default

    /**
     * How much a notification or media pop-up blurs the screen behind it, in percent of the
     * original strength. Android blurs the whole screen behind such a window, so it's off by default.
     */
    fun popupBlur(context: Context) = prefs(context).getInt(POPUP_BLUR, 0).coerceIn(0, 100)

    /**
     * How strongly the shade blurs the screen behind it, in percent of the chosen backdrop's own
     * strength: 100 is as the backdrop style has it, less is clearer, more is deeper (up to 200).
     */
    fun backdropBlur(context: Context) = prefs(context).getInt(BACKDROP_BLUR, 100).coerceIn(0, 200)

    /** Sets a pop-up window's blur from [popupBlur]; [maxRadiusPx] is the original's full strength. */
    fun applyPopupBlur(context: Context, params: android.view.WindowManager.LayoutParams, maxRadiusPx: Int) {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) return
        val radius = maxRadiusPx * popupBlur(context) / 100
        @Suppress("DEPRECATION")
        val flag = android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        params.flags = if (radius > 0) params.flags or flag else params.flags and flag.inv()
        params.blurBehindRadius = radius
    }

    /**
     * How readily a notification swipes away, 0 (a long, deliberate swipe) to 100 (the original's
     * light touch). It sets how far a release must go, how fast a fling must be, and how far the
     * finger must move sideways before it's a swipe and not a scroll.
     */
    fun swipeSensitivity(context: Context) = prefs(context).getInt(SWIPE_SENSITIVITY, 35).coerceIn(0, 100)

    /** A buzz for each new notification, in vibrate mode or with the sound on (never in silent). Off by default: the system already vibrates per channel. */
    fun notificationVibrate(context: Context) = prefs(context).getBoolean(NOTIFICATION_VIBRATE, false)

    /**
     * SuperShade skips its pop-up for a notification the phone pops up itself (high importance),
     * so nothing pops up twice. Off: SuperShade pops up everything, and those come twice.
     */
    fun leaveSystemPopups(context: Context) = prefs(context).getBoolean(LEAVE_SYSTEM_POPUPS, true)

    /** Pop-ups come out from behind the camera (else they slide down as in the original). */
    fun popupAnimation(context: Context) = prefs(context).getBoolean(POPUP_ANIMATION, false)

    /** Warn with a notification when a setting needs Shizuku but it isn't running. */
    fun shizukuWarning(context: Context) = prefs(context).getBoolean(SHIZUKU_WARNING, true)

    /** Long-press Volume Up/Down skips to the next/previous track while media plays. */
    fun volumeSkip(context: Context) = prefs(context).getBoolean(VOLUME_SKIP, false)

    /** How long a volume key must be held to skip, in ms. */
    fun volumeSkipMs(context: Context) = prefs(context).getInt(VOLUME_SKIP_MS, 500).coerceIn(300, 1500)

    /** Show a short "Next track" / "Previous track" message on a skip. */
    fun volumeSkipToast(context: Context) = prefs(context).getBoolean(VOLUME_SKIP_TOAST, true)

    /** Double-tap Back opens SuperShade. Every Back waits [backDoubleTapMs] for a second tap. */
    fun backDoubleTap(context: Context) = prefs(context).getBoolean(BACK_DOUBLE_TAP, false)

    /** How long a Back waits for a second tap, in ms. */
    fun backDoubleTapMs(context: Context) = prefs(context).getInt(BACK_DOUBLE_TAP_MS, 250).coerceIn(100, 600)

    /**
     * How readily scrolling the shade's list past its end closes the shade: 0 never, 50 the
     * original, 100 the lightest touch.
     */
    fun shadeScrollClose(context: Context) = prefs(context).getInt(SHADE_SCROLL_CLOSE, 50).coerceIn(0, 100)

    /** Scrolling past the end closes the shade only if the list was already at its end when the swipe began. */
    fun shadeScrollCloseAtEndOnly(context: Context) = prefs(context).getBoolean(SHADE_SCROLL_CLOSE_AT_END_ONLY, false)

    /** How the shade leaves when it closes: straight up, or shrinking into the top-left / top-right corner. */
    fun shadeCloseStyle(context: Context): String =
        prefs(context).getString(SHADE_CLOSE_STYLE, CLOSE_STYLE_UP)
            ?.takeIf { it == CLOSE_STYLE_LEFT || it == CLOSE_STYLE_RIGHT } ?: CLOSE_STYLE_UP

    fun put(context: Context, key: String, value: Any) {
        prefs(context).edit().apply {
            when (value) {
                is Boolean -> putBoolean(key, value)
                is Int -> putInt(key, value)
                else -> putString(key, value.toString())
            }
        }.apply()
    }

    /** Emits the key of each change. */
    fun changes(context: Context): Flow<String?> = callbackFlow {
        val prefs = prefs(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> trySend(key) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
}

/** The settings that change the swipe zone's layout. */
val PlusZoneKeys = setOf(PlusSettings.ZONE_START, PlusSettings.ZONE_END, PlusSettings.ISLAND_GAP, PlusSettings.ZONE_EXTRA_DP)
