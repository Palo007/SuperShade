package com.supershade.plus

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * SuperShade 2's "Plus" settings. Most of them sit on the settings page they belong to, in a
 * "Plus" subsection at its end (Gestures, Notifications, Haptics & popups, Appearance, Quick
 * settings). The Plus page itself keeps only what has no better home: the shade header's extras
 * and the Shizuku warning.
 */
@Composable
fun PlusSettingsPage(@Suppress("UNUSED_PARAMETER") shizukuConnected: Boolean) {
    val context = LocalContext.current
    Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
        PlusCard("Shade header") {
            var privacy by remember { mutableStateOf(PlusSettings.privacyChips(context)) }
            SwitchRow(
                "Camera and microphone in use",
                "Shows a green chip under the header while any app is using the camera or the microphone.",
                privacy,
            ) {
                privacy = it
                PlusSettings.put(context, PlusSettings.PRIVACY_CHIPS, it)
            }
            Divider()
            var activeApps by remember { mutableStateOf(PlusSettings.activeApps(context)) }
            SwitchRow(
                "Active apps",
                "A button listing the apps running in the background, each with Stop. With Shizuku, Stop ends the app in one tap.",
                activeApps,
            ) {
                activeApps = it
                PlusSettings.put(context, PlusSettings.ACTIVE_APPS, it)
            }
            Divider()
            var netSpeed by remember { mutableStateOf(PlusSettings.networkSpeed(context)) }
            SwitchRow(
                "Network speed",
                "The download and upload speed under the clock in the shade's header.",
                netSpeed,
            ) {
                netSpeed = it
                PlusSettings.put(context, PlusSettings.NETWORK_SPEED, it)
            }
        }
        PlusCard("Shizuku") {
            var shizukuWarning by remember { mutableStateOf(PlusSettings.shizukuWarning(context)) }
            SwitchRow(
                "Warn when Shizuku isn't running",
                "A notification when a setting that needs Shizuku (blocking the system shade, the home screen swipe, hiding the system's pop-ups) is on but Shizuku, ShizukuPlus or Shevery isn't running or hasn't allowed SuperShade.",
                shizukuWarning,
            ) {
                shizukuWarning = it
                PlusSettings.put(context, PlusSettings.SHIZUKU_WARNING, it)
            }
        }
        Text(
            "The other Plus settings are on the pages they belong to, in a Plus section at the end: swipe zone, system shade, closing the shade and buttons under Gestures; swipe actions under Notifications; pop-ups under Haptics & popups; blur, spacing, glow and the media card under Appearance; tile animation and sliders under Quick settings.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
        )
    }
}

/** Plus settings on the Gestures page. */
@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
fun PlusGesturesSection(shizukuConnected: Boolean) {
    val context = LocalContext.current
    PlusSubsection {
        PlusCard("Swipe zone") {
            var start by remember { mutableIntStateOf(PlusSettings.zoneStart(context)) }
            var end by remember { mutableIntStateOf(PlusSettings.zoneEnd(context)) }
            SliderRow("Swipe zone starts", "$start% from the left", start, 0..95, { PlusSettings.put(context, PlusSettings.ZONE_START, start) }) {
                start = it.coerceAtMost(end - 5)
            }
            SliderRow("Swipe zone ends", "$end% from the left", end, 5..100, { PlusSettings.put(context, PlusSettings.ZONE_END, end) }) {
                end = it.coerceAtLeast(start + 5)
            }
            var gap by remember { mutableIntStateOf(PlusSettings.islandGap(context)) }
            SliderRow(
                "Gap for the dynamic island",
                if (gap == 0) "None: the whole zone opens the shade" else "$gap% of the width over the camera stays free to tap",
                gap, 0..70, { PlusSettings.put(context, PlusSettings.ISLAND_GAP, gap) },
            ) {
                gap = it
            }
            var depth by remember { mutableIntStateOf(PlusSettings.zoneExtraDp(context)) }
            SliderRow("Swipe zone depth", "Status bar plus $depth dp", depth, 0..80, { PlusSettings.put(context, PlusSettings.ZONE_EXTRA_DP, depth) }) {
                depth = it
            }
        }
        PlusCard("System shade") {
            var strict by remember { mutableStateOf(PlusSettings.strictBlock(context)) }
            SwitchRow(
                "Never let the system shade open",
                if (shizukuConnected) "Through Shizuku the system's shade is blocked and kept blocked, and closed at once if it slips open."
                else "Needs Shizuku running. The system's shade is blocked and kept blocked, and closed at once if it slips open.",
                strict,
            ) {
                strict = it
                PlusSettings.put(context, PlusSettings.STRICT_BLOCK, it)
            }
            Divider()
            var homeDirect by remember { mutableStateOf(PlusSettings.homeSwipeDirect(context)) }
            SwitchRow(
                "Home screen swipe skips the system shade",
                (if (shizukuConnected) "" else "Needs Shizuku running. ") +
                    "HyperOS only: on the home screen the system's shade is kept closed, and a swipe down opens SuperShade at once, following your finger. On the home screen, pulls from the status bar outside the swipe zone then open nothing.",
                homeDirect,
            ) {
                homeDirect = it
                PlusSettings.put(context, PlusSettings.HOME_SWIPE_DIRECT, it)
            }
            Divider()
            PanelActionRow(
                "When the system's notification shade opens",
                "A pull outside the swipe zone or a swipe down on the home screen. SuperShade replaces it a moment after it starts to open.",
                PlusSettings.SHADE_PANEL_ACTION,
                PlusSettings.shadePanelAction(context),
            )
            Divider()
            PanelActionRow(
                "When the system's Control Center opens",
                "HyperOS only: the quick settings panel it opens from the right side.",
                PlusSettings.CONTROL_CENTER_ACTION,
                PlusSettings.controlCenterAction(context),
            )
            Divider()
            var pageSwipeCc by remember { mutableStateOf(PlusSettings.pageSwipeOpensControlCenter(context)) }
            SwitchRow(
                "Swipe left from notifications opens Control Center",
                (if (shizukuConnected) "" else "Needs Shizuku running. ") +
                    "HyperOS only: swiping the notifications to the left closes SuperShade and opens the system's own Control Center instead of SuperShade's quick settings. SuperShade's own quick settings stay reachable from the panel switcher pill, if it's shown.",
                pageSwipeCc,
            ) {
                pageSwipeCc = it
                PlusSettings.put(context, PlusSettings.PAGE_SWIPE_CONTROL_CENTER, it)
            }
        }
        PlusCard("Closing the shade") {
            var scrollClose by remember { mutableIntStateOf(PlusSettings.shadeScrollClose(context)) }
            SliderRow(
                "Close the shade by scrolling past the end",
                when {
                    scrollClose == 0 -> "Off: scrolling the list never closes the shade (swipe up on the handle or an empty area)"
                    scrollClose < 35 -> "Low: a long, deliberate pull past the end"
                    scrollClose < 65 -> "Medium: as in the original"
                    else -> "High: a short flick past the end closes it"
                },
                scrollClose, 0..100,
            ) {
                scrollClose = it
                PlusSettings.put(context, PlusSettings.SHADE_SCROLL_CLOSE, it)
            }
            if (scrollClose > 0) {
                Divider()
                var atEndOnly by remember { mutableStateOf(PlusSettings.shadeScrollCloseAtEndOnly(context)) }
                SwitchRow(
                    "Only if the list was already at the end",
                    "A swipe that scrolls the notifications and then runs into the end never closes the shade; start a new swipe to close it.",
                    atEndOnly,
                ) {
                    atEndOnly = it
                    PlusSettings.put(context, PlusSettings.SHADE_SCROLL_CLOSE_AT_END_ONLY, it)
                }
            }
            Divider()
            var closeStyle by remember { mutableStateOf(PlusSettings.shadeCloseStyle(context)) }
            Text("Close animation", style = MaterialTheme.typography.titleSmall)
            Text(
                "Where the shade goes when it closes. It fades out on the way either way.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 8.dp),
            ) {
                listOf(
                    PlusSettings.CLOSE_STYLE_UP to "Straight up",
                    PlusSettings.CLOSE_STYLE_LEFT to "Top-left corner",
                    PlusSettings.CLOSE_STYLE_RIGHT to "Top-right corner",
                ).forEach { (value, label) ->
                    androidx.compose.material3.FilterChip(
                        selected = closeStyle == value,
                        onClick = {
                            closeStyle = value
                            PlusSettings.put(context, PlusSettings.SHADE_CLOSE_STYLE, value)
                        },
                        label = { Text(label) },
                    )
                }
            }
        }
        PlusCard("Back button") {
            var backTap by remember { mutableStateOf(PlusSettings.backDoubleTap(context)) }
            SwitchRow(
                "Double-tap Back opens the shade",
                "With 3-button navigation, tap Back twice quickly to open SuperShade. " +
                    "A single Back then waits a moment to see if a second tap follows. Not for gesture navigation.",
                backTap,
            ) {
                backTap = it
                PlusSettings.put(context, PlusSettings.BACK_DOUBLE_TAP, it)
            }
            if (backTap) {
                Divider()
                var tapMs by remember { mutableIntStateOf(PlusSettings.backDoubleTapMs(context)) }
                SliderRow(
                    "Wait for a second tap",
                    "$tapMs ms: a single Back is this much slower. Shorter needs a quicker double tap.",
                    tapMs, 100..600, { PlusSettings.put(context, PlusSettings.BACK_DOUBLE_TAP_MS, tapMs) },
                ) {
                    tapMs = (it / 10) * 10
                }
            }
        }
        PlusCard("Volume keys") {
            var volumeSkip by remember { mutableStateOf(PlusSettings.volumeSkip(context)) }
            SwitchRow(
                "Long press skips tracks",
                "While music plays, hold Volume Up for the next track and Volume Down for the previous one. " +
                    "A short press still changes the volume. " +
                    (if (shizukuConnected) "Works with the screen off too, through Shizuku."
                    else "With the screen off it needs Shizuku running."),
                volumeSkip,
            ) {
                volumeSkip = it
                PlusSettings.put(context, PlusSettings.VOLUME_SKIP, it)
            }
            if (volumeSkip) {
                Divider()
                var holdMs by remember { mutableIntStateOf(PlusSettings.volumeSkipMs(context)) }
                SliderRow("Hold for", "$holdMs ms", holdMs, 300..1500, { PlusSettings.put(context, PlusSettings.VOLUME_SKIP_MS, holdMs) }) {
                    holdMs = (it / 50) * 50
                }
                Divider()
                var toast by remember { mutableStateOf(PlusSettings.volumeSkipToast(context)) }
                SwitchRow("Show a message", "A short \"Next track\" or \"Previous track\" on screen.", toast) {
                    toast = it
                    PlusSettings.put(context, PlusSettings.VOLUME_SKIP_TOAST, it)
                }
            }
        }
    }
}

/** Plus settings on the Notifications page. */
@Composable
fun PlusNotificationsSection() {
    val context = LocalContext.current
    PlusSubsection {
        PlusCard("Swiping notifications") {
            SwipeActionsHeader()
            SwipeActionRow("Swipe right", PlusSettings.SWIPE_RIGHT_ACTION, SwipeActions.right(context))
            Spacer(Modifier.height(12.dp))
            SwipeActionRow("Swipe left", PlusSettings.SWIPE_LEFT_ACTION, SwipeActions.left(context))
            Divider()
            var swipe by remember { mutableIntStateOf(PlusSettings.swipeSensitivity(context)) }
            SliderRow(
                "Swipe-to-dismiss sensitivity",
                when {
                    swipe < 15 -> "Low: about half the card's width"
                    swipe < 60 -> "Medium: about a quarter to a third of the card's width"
                    else -> "High: as little as a seventh of the card's width"
                },
                swipe, 0..100,
            ) {
                swipe = it
                PlusSettings.put(context, PlusSettings.SWIPE_SENSITIVITY, it)
            }
        }
        PlusCard("Media notifications") {
            MediaSwipeSettings()
        }
    }
}

/** Plus settings on the Haptics & popups page. */
@Composable
fun PlusPopupsSection() {
    val context = LocalContext.current
    PlusSubsection {
        PlusCard("Pop-ups") {
            var leaveSystem by remember { mutableStateOf(PlusSettings.leaveSystemPopups(context)) }
            SwitchRow(
                "No double pop-ups",
                "When the phone shows its own pop-up for a notification (high-priority chats, calls, alarms), SuperShade doesn't add a second one. SuperShade pops up the rest. Keep “Floating notifications” on for your apps in the phone's settings, or their high-priority notifications won't pop up at all. Calls always use the phone's own call screen. Choose which apps use the phone's pop-up below.",
                leaveSystem,
            ) {
                leaveSystem = it
                PlusSettings.put(context, PlusSettings.LEAVE_SYSTEM_POPUPS, it)
            }
            Divider()
            var genie by remember { mutableStateOf(PlusSettings.popupAnimation(context)) }
            SwitchRow(
                "Pop-ups come out of the camera",
                "Experimental: pop-ups pour out from behind the camera. On some phones the animation stalls, leaving the pop-up see-through and cut off. Off (default): they slide down.",
                genie,
            ) {
                genie = it
                PlusSettings.put(context, PlusSettings.POPUP_ANIMATION, it)
            }
        }
        SystemPopupAppsCard()
        PlusCard("Vibration") {
            var buzz by remember { mutableStateOf(PlusSettings.notificationVibrate(context)) }
            SwitchRow(
                "Vibrate for notifications",
                "A short buzz when a notification arrives, only if its channel vibrates. Off by default, as the system already vibrates. Never in silent mode or Do Not Disturb.",
                buzz,
            ) {
                buzz = it
                PlusSettings.put(context, PlusSettings.NOTIFICATION_VIBRATE, it)
            }
        }
    }
}

/** Plus settings on the Appearance page. */
@Composable
fun PlusAppearanceSection() {
    val context = LocalContext.current
    PlusSubsection {
        PlusCard("Shade") {
            var shadeBlur by remember { mutableIntStateOf(PlusSettings.backdropBlur(context)) }
            SliderRow(
                "Background blur",
                when {
                    shadeBlur == 0 -> "Off: the screen behind the shade stays sharp"
                    shadeBlur == 100 -> "100%: as the backdrop style has it"
                    shadeBlur < 100 -> "$shadeBlur%: lighter than the backdrop style's own blur"
                    else -> "$shadeBlur%: deeper than the backdrop style's own blur"
                },
                shadeBlur, 0..200,
            ) {
                shadeBlur = it
                PlusSettings.put(context, PlusSettings.BACKDROP_BLUR, it)
            }
            Divider()
            var spacing by remember { mutableIntStateOf(PlusSettings.spacing(context)) }
            SliderRow(
                "Spacing",
                when {
                    spacing == 0 -> "None: the shade's parts sit right against each other"
                    spacing == 100 -> "100%: the original gaps"
                    spacing < 100 -> "$spacing%: tighter gaps between the shade's parts"
                    else -> "$spacing%: roomier gaps between the shade's parts"
                },
                spacing, 0..150,
            ) {
                spacing = it
                PlusSettings.put(context, PlusSettings.SPACING, it)
            }
            Divider()
            var glow by remember { mutableStateOf(PlusSettings.ambientGlow(context)) }
            SwitchRow(
                "Ambient glow",
                "A soft, slowly drifting colour behind the panel (the playing song's colour), so a dark background still has depth.",
                glow,
            ) {
                glow = it
                PlusSettings.put(context, PlusSettings.AMBIENT_GLOW, it)
            }
        }
        // Scrolled to when the shade's media card menu opened settings ("Media settings…").
        val mediaRequester = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
        val deepLink = com.supershade.ui.settings.SettingsDeepLink.pending.value
        androidx.compose.runtime.LaunchedEffect(deepLink) {
            if (deepLink == com.supershade.ui.settings.SettingsDeepLink.MEDIA) {
                kotlinx.coroutines.delay(250) // let the page lay out first
                mediaRequester.bringIntoView()
                com.supershade.ui.settings.SettingsDeepLink.pending.value = null
            }
        }
        androidx.compose.foundation.layout.Box(
            Modifier.bringIntoViewRequester(mediaRequester),
        ) {
        PlusCard("Media card") {
            var mediaMode by remember { mutableStateOf(PlusSettings.mediaCardMode(context)) }
            Text("Media card in the shade", style = MaterialTheme.typography.titleSmall)
            Text(
                when (mediaMode) {
                    PlusSettings.MEDIA_CARD_COMPACT -> "Compact: a slim row (the arrow on the card makes it full)"
                    PlusSettings.MEDIA_CARD_HIDDEN -> "Hidden: no media card in the shade (the pop-up and lock screen widget stay)"
                    else -> "Full: cover, progress and controls (the arrow on the card makes it compact)"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 8.dp),
            ) {
                listOf(
                    PlusSettings.MEDIA_CARD_FULL to "Full",
                    PlusSettings.MEDIA_CARD_COMPACT to "Compact",
                    PlusSettings.MEDIA_CARD_HIDDEN to "Hidden",
                ).forEach { (mode, label) ->
                    androidx.compose.material3.FilterChip(
                        selected = mediaMode == mode,
                        onClick = {
                            mediaMode = mode
                            PlusSettings.put(context, PlusSettings.MEDIA_CARD, mode)
                        },
                        label = { Text(label) },
                    )
                }
            }
            Divider()
            MediaHidingSettings()
        }
        }
    }
}

/** Plus settings on the Quick settings page. */
@Composable
fun PlusTilesSection() {
    val context = LocalContext.current
    PlusSubsection {
        PlusCard("Tiles and sliders") {
            var cascade by remember { mutableStateOf(PlusSettings.tileCascade(context)) }
            SwitchRow(
                "Tiles arrive one by one",
                "As the shade opens, the quick tiles and sliders fade in one after another instead of all at once.",
                cascade,
            ) {
                cascade = it
                PlusSettings.put(context, PlusSettings.TILE_CASCADE, it)
            }
            Divider()
            var minimal by remember { mutableStateOf(PlusSettings.minimalSliders(context)) }
            SwitchRow(
                "Minimal volume slider",
                "One UI style only: as in One UI 9, the volume slider stands alone, without the mixer button beside it. A long press on the speaker icon still opens the mixer.",
                minimal,
            ) {
                minimal = it
                PlusSettings.put(context, PlusSettings.MINIMAL_SLIDERS, it)
            }
            Divider()
            var vertical by remember { mutableStateOf(PlusSettings.oneUiVerticalSliders(context)) }
            SwitchRow(
                "Vertical sliders (One UI 8.5)",
                "One UI style only: brightness and volume as two tall sliders on the left of the quick panel, with the wide Wi-Fi, Bluetooth and other cards on the right. Needs Prominent Connectivity Pills on. Applies the next time the shade opens.",
                vertical,
            ) {
                vertical = it
                PlusSettings.put(context, PlusSettings.ONEUI_VERTICAL_SLIDERS, it)
            }
        }
    }
}

/** The "Plus" label that starts a page's Plus subsection, with its cards below. */
@Composable
private fun PlusSubsection(content: @Composable () -> Unit) {
    Column(
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(top = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 8.dp)) {
            androidx.compose.material3.Icon(
                androidx.compose.material.icons.Icons.Default.AutoAwesome,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(end = 6.dp),
            )
            Text(
                "Plus",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.primary,
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.primary.copy(alpha = 0.25f), modifier = Modifier.padding(horizontal = 8.dp))
        content()
    }
}

/** Just the pop-up blur slider, for the Haptics & popups page (shown with the Frosted glass pop-up style). */
@Composable
fun PopupBlurSetting() {
    val context = LocalContext.current
    var blur by remember { mutableIntStateOf(PlusSettings.popupBlur(context)) }
    SliderRow(
        "Frosted glass blur strength",
        if (blur == 0) "Off: the screen behind a pop-up stays sharp" else "$blur%: Android blurs the whole screen behind a pop-up, not just the card",
        blur, 0..100,
    ) {
        blur = it
        PlusSettings.put(context, PlusSettings.POPUP_BLUR, it)
    }
}

/** What swiping a playing app's ongoing notification does, and the ones waiting to play again. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun MediaSwipeSettings() {
    val context = LocalContext.current
    var mode by remember { mutableStateOf(PlusSettings.mediaSwipe(context)) }
    Text("When you swipe one away", style = MaterialTheme.typography.titleSmall)
    Text(
        when (mode) {
            PlusSettings.MEDIA_SWIPE_UNTIL_UNSNOOZE ->
                "Like other persistent notifications: hidden until you unsnooze it in History."
            PlusSettings.MEDIA_SWIPE_DONT_HIDE ->
                "Only swiped out of the list: it stays on the status bar and returns with the player's next update."
            else ->
                "Hidden until the player next plays. If it's playing when you swipe, the music goes on and " +
                    "the notification returns after a pause and play."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(top = 8.dp),
    ) {
        listOf(
            PlusSettings.MEDIA_SWIPE_UNTIL_PLAY to "Hide until it plays",
            PlusSettings.MEDIA_SWIPE_UNTIL_UNSNOOZE to "Hide until unsnoozed",
            PlusSettings.MEDIA_SWIPE_DONT_HIDE to "Don't hide",
        ).forEach { (value, label) ->
            androidx.compose.material3.FilterChip(
                selected = mode == value,
                onClick = {
                    mode = value
                    PlusSettings.put(context, PlusSettings.MEDIA_SWIPE, value)
                },
                label = { Text(label) },
            )
        }
    }

    val notifications = org.koin.compose.koinInject<com.supershade.domain.notification.NotificationRepository>()
    val snoozed by notifications.snoozedRecords.collectAsState()
    val waiting = snoozed.filter { it.untilPlay }
    if (waiting.isNotEmpty()) {
        Divider()
        Text("Hidden until they play", style = MaterialTheme.typography.titleSmall)
        waiting.forEach { record ->
            HiddenPlayerRow(record.packageName, record.title) { notifications.unsnooze(record.key) }
        }
    }
}

/**
 * Hiding players: swipe the media card (or long-press it -> Hide) and it stays away until that
 * app plays again. Here: the auto-hide time for paused players, and the hidden apps to show again.
 */
@Composable
private fun MediaHidingSettings() {
    val context = LocalContext.current
    var autoHide by remember { mutableIntStateOf(PlusSettings.mediaAutoHideMinutes(context)) }
    Text("Hide paused media after", style = MaterialTheme.typography.titleSmall)
    Text(
        if (autoHide == 0) "Never: a paused player keeps its card until you swipe it away"
        else "A player paused this long leaves the shade; it comes back when it plays again. Swipe the card (or long-press it) to hide it right away.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(top = 8.dp),
    ) {
        PlusSettings.MEDIA_AUTO_HIDE_CHOICES.forEach { minutes ->
            androidx.compose.material3.FilterChip(
                selected = autoHide == minutes,
                onClick = {
                    autoHide = minutes
                    PlusSettings.put(context, PlusSettings.MEDIA_AUTO_HIDE_MINUTES, minutes)
                },
                label = {
                    Text(
                        when {
                            minutes == 0 -> "Never"
                            minutes < 60 -> "$minutes min"
                            else -> "${minutes / 60} h"
                        },
                    )
                },
            )
        }
    }

    var always by remember { mutableStateOf(PlusSettings.mediaAlwaysHidden(context)) }
    var untilPlay by remember { mutableStateOf(PlusSettings.mediaHiddenUntilPlay(context)) }
    Divider()
    Text("Hidden media players", style = MaterialTheme.typography.titleSmall)
    if (always.isEmpty() && untilPlay.isEmpty()) {
        Text(
            "None. Long-press the media card and pick \"Always hide\" to keep an app's player out of the shade.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    always.sorted().forEach { pkg ->
        HiddenPlayerRow(pkg, "Always hidden") {
            PlusSettings.setMediaAlwaysHidden(context, pkg, false)
            always = PlusSettings.mediaAlwaysHidden(context)
        }
    }
    (untilPlay - always).sorted().forEach { pkg ->
        HiddenPlayerRow(pkg, "Hidden until it plays again") {
            PlusSettings.setMediaHiddenUntilPlay(context, pkg, false)
            untilPlay = PlusSettings.mediaHiddenUntilPlay(context)
        }
    }
}

@Composable
private fun HiddenPlayerRow(packageName: String, subtitle: String, onShow: () -> Unit) {
    val context = LocalContext.current
    val label = remember(packageName) {
        try {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
        } catch (_: Exception) {
            packageName
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        androidx.compose.material3.TextButton(onClick = onShow) { Text("Show") }
    }
}

/** A choice of what opens in place of one of the system's own panels. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun PanelActionRow(title: String, subtitle: String, key: String, initial: String) {
    val context = LocalContext.current
    var action by remember { mutableStateOf(initial) }
    Text(title, style = MaterialTheme.typography.titleSmall)
    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(top = 8.dp),
    ) {
        listOf(
            PlusSettings.PANEL_SUPERSHADE_NOTIFICATIONS to "SuperShade notifications",
            PlusSettings.PANEL_SUPERSHADE_QS to "SuperShade quick settings",
            PlusSettings.PANEL_SYSTEM to "Keep the system's",
        ).forEach { (value, label) ->
            androidx.compose.material3.FilterChip(
                selected = action == value,
                onClick = {
                    action = value
                    PlusSettings.put(context, key, value)
                },
                label = { Text(label) },
            )
        }
    }
}

/** "Swipe actions" title with an info button that explains how the mail actions work. */
@Composable
private fun SwipeActionsHeader() {
    var showInfo by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f)) {
            Text("Swipe actions", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold))
            Text(
                "What swiping a notification right or left does, in the shade and on pop-ups.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        androidx.compose.material3.IconButton(onClick = { showInfo = true }) {
            androidx.compose.material3.Icon(
                androidx.compose.material.icons.Icons.Outlined.Info,
                contentDescription = "How swipe actions work",
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
    Spacer(Modifier.height(8.dp))
    if (showInfo) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showInfo = false },
            icon = { androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Outlined.Info, contentDescription = null) },
            title = { Text("How swipe actions work") },
            text = {
                Column(
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                ) {
                    InfoPoint("Mail actions", "Archive, Delete and Mark as read press the mail app's own button on the notification (Gmail, Outlook, K-9, FairEmail and others), so the app itself archives, deletes or marks the mail.")
                    InfoPoint("No matching button", "If a notification doesn't have that button, or isn't from a mail app, the swipe just dismisses it. The hint shown while you swipe says which, for example \"Dismiss · no Delete button\".")
                    InfoPoint("Gmail", "Gmail shows Archive or Delete, never both, plus Mark as read and Reply. To get Delete, open Gmail → Settings → General settings → Default notification action and pick Delete.")
                    InfoPoint("Stacks", "On a stack of notifications, the mail actions, Snooze and Dismiss apply to every notification in it. Pin and Open do nothing there.")
                    InfoPoint("No undo", "After Archive or Delete there's no Undo: the app has already done it. Undo it in the mail app.")
                }
            },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { showInfo = false }) { Text("Got it") } },
        )
    }
}

@Composable
private fun InfoPoint(title: String, body: String) {
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A choice of what a sideways swipe on a notification card does. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun SwipeActionRow(title: String, key: String, initial: SwipeAction) {
    val context = LocalContext.current
    var action by remember { mutableStateOf(initial) }
    Text(title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(top = 4.dp),
    ) {
        SwipeAction.entries.forEach { value ->
            androidx.compose.material3.FilterChip(
                selected = action == value,
                onClick = {
                    action = value
                    PlusSettings.put(context, key, value.key)
                },
                label = { Text(value.label) },
            )
        }
    }
}

@Composable
internal fun Divider() {
    HorizontalDivider(Modifier.padding(vertical = 10.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
}

@Composable
internal fun PlusCard(title: String, content: @Composable () -> Unit) {
    Column {
        Text(
            title,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 8.dp, top = 12.dp, bottom = 6.dp),
        )
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp)) { content() }
        }
    }
}

@Composable
internal fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.padding(start = 12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun SliderRow(title: String, subtitle: String, value: Int, range: IntRange, onFinished: (() -> Unit)? = null, onChange: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(2.dp))
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToInt()) },
            onValueChangeFinished = onFinished,
            valueRange = range.first.toFloat()..range.last.toFloat(),
        )
    }
}
