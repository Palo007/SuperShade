package com.supershade.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.supershade.R
import com.supershade.overlay.GestureOverlay
import com.supershade.overlay.ShadeWindowManager
import com.supershade.settings.ShadeSettings
import com.supershade.shizuku.ShizukuPlusConnector
import com.supershade.shizuku.StatusBarGovernor
import com.supershade.viewmodel.ShadeViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

/**
 * Foreground service that is the backbone of SuperShade.
 *
 * Lifecycle:
 *   onCreate  → attaches the gesture overlay (1 px strip below status bar),
 *               calls [StatusBarGovernor.disableExpansion] so the system shade
 *               cannot be pulled down, then calls [ShadeWindowManager.show] in
 *               response to swipe-down gestures detected by [GestureOverlay].
 *   onDestroy → detaches the gesture overlay, hides any open shade window,
 *               re-enables system expansion.
 */
class ShadeService : Service() {

    private val governor: StatusBarGovernor by inject()
    private val connector: ShizukuPlusConnector by inject()
    private val settings: ShadeSettings by inject()
    private val notificationRepo: com.supershade.domain.notification.NotificationRepository by inject()
    private val brightnessRepo: com.supershade.domain.brightness.BrightnessRepository by inject()
    private val volumeSkip: com.supershade.plus.VolumeSkip by inject()

    // ShadeViewModel is a Koin singleton — resolved here so the service and the
    // ComposeView overlay share the exact same instance.
    private val shadeViewModel: ShadeViewModel by inject()

    /** Supervisor scope kept alive for the lifetime of the service. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val windowManager: ShadeWindowManager by inject()
    private val headsUpOverlay: HeadsUpOverlay by inject()
    private var gestureOverlay: GestureOverlay? = null
    private var shizukuWatch: com.supershade.plus.ShizukuWatch? = null
    private var listenerGuard: com.supershade.plus.ListenerGuard? = null
    // Plus: whether SuperShade turned the system's pop-ups off. Saved, so a restarted service
    // still knows to turn them back on.
    private var systemPopupsHidden: Boolean
        get() = com.supershade.plus.PlusSettings.prefs(this).getBoolean("system_popups_hidden_by_us", false)
        set(value) { com.supershade.plus.PlusSettings.prefs(this).edit().putBoolean("system_popups_hidden_by_us", value).commit() }

    companion object {
        const val CHANNEL_ID = "supershade_service"
        const val NOTIFICATION_ID = 1001
        const val ACTION_OPEN_SHADE = "com.supershade.action.OPEN_SHADE"
        const val EXTRA_EXPAND_QS = "expand_qs"
        /** Set when a finger pull is already driving the shade: don't reset the pull. */
        const val EXTRA_FROM_PULL = "from_pull"
    }

    // ---------------------------------------------------------------------------
    // Lifecycle
    // ---------------------------------------------------------------------------

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())

        var currentSplitMode = com.supershade.settings.SplitGestureMode.SEPARATE_70_30
        settings.splitGestureMode
            .onEach { currentSplitMode = it }
            .launchIn(scope)

        // Attach the gesture capture overlay. When a downward swipe is detected
        // the overlay tells the ShadeWindowManager to show the full shade UI.
        gestureOverlay = GestureOverlay(
            context = this,
            isShadeOpen = { shadeViewModel.state.value.isOpen },
            splitGestureMode = { currentSplitMode },
            onSwipeDown = { expandQs -> shadeViewModel.open(expandQs) },
            onPull = { d -> shadeViewModel.pullDrag(d) },
            onRelease = { d, v -> shadeViewModel.pullRelease(d, v) },
            onBrightnessSwipe = { brightness ->
                scope.launch(Dispatchers.IO) {
                    brightnessRepo.set(brightness)
                }
            },
        )
        gestureOverlay?.attach()

        // Plus: the swipe zone's start, end, depth and island gap lay it out again.
        // Debounced: a slider being dragged writes on every tick.
        com.supershade.plus.PlusSettings.changes(this)
            .filter { key -> key in com.supershade.plus.PlusZoneKeys }
            .debounce(300L)
            .onEach { relayoutGestureZone() }
            .launchIn(scope)

        // Plus: with the strict block on, the system shade's block is re-asserted now and then
        // and as the screen comes on, in case something lifted it.
        // Turning it off hands the shade back to SuperShade's own "block system shade" setting.
        com.supershade.plus.StrictBlock.start(
            this,
            scope,
            block = { if (governor.canRunPrivileged) governor.disableExpansion() },
            restore = {
                val keepBlocked = settings.isActive.first() && settings.blockSystemShade.first()
                if (keepBlocked) governor.disableExpansion() else governor.enableExpansion()
            },
            // The 20 s re-apply is the strict block itself (it must win over "block system shade"
            // being off); the governor skips a write that changes nothing, so it's cheap.
        )

        // Plus: a pull down on a pop-up opens the shade.
        headsUpOverlay.onPullDown = {
            shadeViewModel.pullConsumed()
            shadeViewModel.open(false)
        }
        headsUpOverlay.shadeOpen = { shadeViewModel.state.value.isOpen }
        // The shade opened over a pop-up: the pop-up goes.
        shadeViewModel.state.map { it.isOpen }.distinctUntilChanged()
            .onEach { open -> if (open) headsUpOverlay.dismissAll() }
            .launchIn(scope)
        // Screen off: leave no half-open shade or pull behind for the next unlock.
        val screenOffReceiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context, intent: Intent) {
                // HyperOS can deliver this broadcast very late: only act if the screen is off now.
                if (getSystemService(android.os.PowerManager::class.java)?.isInteractive != false) return
                shadeViewModel.pullConsumed()
                if (shadeViewModel.state.value.isOpen) shadeViewModel.close()
                headsUpOverlay.dismissAll()
            }
        }
        androidx.core.content.ContextCompat.registerReceiver(
            this, screenOffReceiver, android.content.IntentFilter(Intent.ACTION_SCREEN_OFF),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        this.screenOffReceiver = screenOffReceiver

        // Show peek cards for new notifications when the shade panel is closed.
        notificationRepo.newNotifications
            .onEach { notification ->
                // Plus: buzz as the phone would (vibrate mode or sound on, never silent).
                com.supershade.plus.NotificationBuzz.onNew(this, notification)
                if (!shadeViewModel.state.value.isOpen) {
                    headsUpOverlay.show(notification)
                }
            }
            .launchIn(scope)

        // Show the ambient media card when a NEW track starts and the shade is closed.
        // Plus: not on every play/pause (resuming the same song is not news), and a track whose
        // artist arrives a moment after its title is one pop-up, not two.
        var lastMediaKey: Pair<String, String>? = null
        var mediaPopupJob: kotlinx.coroutines.Job? = null
        // Plus: the media pop-up follows the player live (a pinned one stays up for a while).
        val liveMedia = shadeViewModel.state.map { it.media }
            .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, shadeViewModel.state.value.media)
        combine(shadeViewModel.state.map { it.media }, settings.ambientMediaWidgetEnabled) { media, ambientEnabled ->
            media to ambientEnabled
        }
        .onEach { (media, ambientEnabled) ->
            if (media == null) {
                // The player is gone: the next song it plays is new again.
                lastMediaKey = null
                mediaPopupJob?.cancel()
                headsUpOverlay.onMediaGone()
            } else if (ambientEnabled && media.isPlaying && media.title.isNotBlank()) {
                val key = media.title to media.artist
                if (key != lastMediaKey) {
                    lastMediaKey = key
                    mediaPopupJob?.cancel()
                    mediaPopupJob = scope.launch {
                        kotlinx.coroutines.delay(1_200L)
                        val now = shadeViewModel.state.value.media
                        // Not while the player itself is on screen: you just started it there.
                        val playerOnScreen = now != null &&
                            governor.foregroundPackage() == now.packageName
                        if (now != null && now.isPlaying && now.title == media.title &&
                            !shadeViewModel.state.value.isOpen && !playerOnScreen
                        ) {
                            headsUpOverlay.showMedia(
                                media = now,
                                mediaFlow = liveMedia,
                                onPlayPause = { shadeViewModel.mediaPlayPause() },
                                onSkipNext = { shadeViewModel.mediaSkipNext() },
                                onSkipPrevious = { shadeViewModel.mediaSkipPrevious() },
                            )
                        }
                    }
                }
            }
        }
        .launchIn(scope)

        // Observe isOpen state from ViewModel so opening shade from any component
        // presents the overlay window.
        shadeViewModel.state
            .map { it.isOpen }
            .distinctUntilChanged()
            .onEach { isOpen ->
                if (isOpen) windowManager.show() else windowManager.hide()
            }
            .launchIn(scope)

        // The strip stays touchable until any in-flight pull has finished, then steps aside
        // so the open shade's top edge gets its touches.
        combine(
            shadeViewModel.state.map { it.isOpen },
            shadeViewModel.pull.map { it is com.supershade.viewmodel.ShadePull.Idle }.distinctUntilChanged(),
        ) { isOpen, pullIdle ->
            !(isOpen && pullIdle)
        }
            .distinctUntilChanged()
            .onEach { touchable -> gestureOverlay?.setTouchable(touchable) }
            .launchIn(scope)

        // Plus: the system's own pop-ups are off while SuperShade runs (setting on), so each
        // notification pops up once, from SuperShade. Re-applied when Shizuku (re)connects.
        // While SuperShade can't read notifications it can't pop them up either, so the
        // system's come back until its listener is bound again (debounced: it rebinds on start).
        combine(
            com.supershade.service.NotificationCollector.connected.debounce(5_000L),
            settings.isActive,
            com.supershade.plus.PlusSettings.changes(this)
                .filter { it == com.supershade.plus.PlusSettings.HIDE_SYSTEM_POPUPS }
                .map { Unit }
                .onStart { emit(Unit) },
            governor.isCommanderConnected,
        ) { listening, active, _, _ -> listening && active && com.supershade.plus.PlusSettings.hideSystemPopups(this) }
            .onEach { hide ->
                if (!governor.canRunPrivileged) return@onEach
                if (hide) {
                    if (governor.setSystemHeadsUp(enabled = false)) systemPopupsHidden = true
                } else if (systemPopupsHidden) {
                    // Only give back what SuperShade took: a phone set this way by hand stays so.
                    if (governor.setSystemHeadsUp(enabled = true)) systemPopupsHidden = false
                }
            }
            .launchIn(scope)

        // Start the Shizuku UserService so tile-click and status-bar commands work.
        governor.bindService()

        // Plus: warn when a setting needs Shizuku but it isn't running or allowed.
        shizukuWatch = com.supershade.plus.ShizukuWatch(this, connector, governor, settings).also { it.start(scope) }
        // Plus: keep the notification listener bound (HyperOS drops it when Autostart is off).
        listenerGuard = com.supershade.plus.ListenerGuard(this, governor).also { it.start(scope) }
        // Plus: long-press volume keys skip tracks; the helper covers the screen-off case.
        volumeSkip.start(scope)

        // Stop foreground service whenever SuperShade is disabled.
        settings.isActive
            .distinctUntilChanged()
            .onEach { active ->
                if (!active) {
                    stopSelf()
                }
            }
            .launchIn(scope)

        // Apply or lift the system-shade block whenever the setting changes.
        combine(settings.isActive, settings.blockSystemShade) { active, block ->
            active && block
        }
            .distinctUntilChanged()
            .onEach { shouldBlock ->
                if (shouldBlock) governor.disableExpansion() else governor.enableExpansion()
            }
            .launchIn(scope)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_OPEN_SHADE) {
            val expandQs = intent.getBooleanExtra(EXTRA_EXPAND_QS, false)
            // Not a finger pull: clear any leftover pull so the shade slides in visibly.
            // A finger pull already opened the shade itself; this late intent only keeps the
            // service in the foreground. Opening again would undo a quick flick that closed it.
            if (!intent.getBooleanExtra(EXTRA_FROM_PULL, false)) {
                shadeViewModel.pullConsumed()
                shadeViewModel.open(expandQs)
            }
        }
        return START_STICKY
    }

    /** Plus: the swipe zone is laid out in pixels, so a rotation or unfold lays it out again. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        relayoutGestureZone()
    }

    private fun relayoutGestureZone() {
        gestureOverlay?.detach()
        gestureOverlay?.attach()
    }

    private var screenOffReceiver: android.content.BroadcastReceiver? = null

    override fun onDestroy() {
        super.onDestroy()
        screenOffReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenOffReceiver = null
        com.supershade.plus.StrictBlock.stop(this)
        shizukuWatch?.stop()
        shizukuWatch = null
        listenerGuard?.stop()
        listenerGuard = null
        volumeSkip.stop()
        gestureOverlay?.detach()
        gestureOverlay = null
        // Only this service's part: the pop-up overlay is shared with the accessibility service,
        // which keeps feeding it, so don't clear its queue.
        headsUpOverlay.dismissAll()
        windowManager.hide()

        // One bounded restore (status bar flags + pop-ups) instead of several blocking calls.
        governor.restoreOnShutdownBlocking()
        // Plus: and the system's own pop-ups, if SuperShade hid them.
        if (systemPopupsHidden) governor.setSystemHeadsUpBlocking(enabled = true)

        // Tear down the Shizuku UserService and clean up binder listeners.
        governor.unbindService()
        // connector.cleanup() deliberately not called: it is a Koin single whose listeners are
        // added once in init; removing them would miss a Shizuku restart after off/on.
        scope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---------------------------------------------------------------------------
    // Notification channel + foreground notification
    // ---------------------------------------------------------------------------

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "SuperShade",
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            description = "SuperShade notification shade service"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification =
        Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("SuperShade active")
            .setContentText("Swipe down to open the shade")
            .setSmallIcon(R.drawable.ic_notification_shade)
            .setOngoing(true)
            .build()
}
