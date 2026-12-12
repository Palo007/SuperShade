package com.supershade.service

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.supershade.settings.ShadeSettings
import com.supershade.shizuku.StatusBarGovernor
import com.supershade.viewmodel.ShadeViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

/**
 * Privileged accessibility service that intercepts the system status bar / notification
 * panel and seamlessly presents SuperShade.
 *
 * It combines:
 * 1. A top [WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY] touch capture strip.
 *    Because TYPE_ACCESSIBILITY_OVERLAY sits at window layer ~33 (above TYPE_STATUS_BAR
 *    layer ~28), swipes down on the status bar are captured before SystemUI sees them.
 * 2. Window state monitoring to immediately dismiss any system shade expansions that
 *    originate from launcher swipe-down gestures, home-screen widgets, or hardware keys.
 */
class SuperShadeAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: SuperShadeAccessibilityService? = null
            private set

        fun isRunning(): Boolean = instance != null
        private const val SYSTEM_PANEL_REQUEST_MS = 3000L
    }

    private val governor: StatusBarGovernor by inject()
    private val shadeViewModel: ShadeViewModel by inject()
    private val settings: ShadeSettings by inject()
    private val shadeWindowManager: com.supershade.overlay.ShadeWindowManager by inject()
    private val headsUpOverlay: HeadsUpOverlay by inject()
    private val notificationRepo: com.supershade.domain.notification.NotificationRepository by inject()
    private val brightnessRepo: com.supershade.domain.brightness.BrightnessRepository by inject()
    private val volumeSkip: com.supershade.plus.VolumeSkip by inject()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var windowManager: WindowManager? = null
    private var touchCaptureView: View? = null
    /** Every window of the zone (Plus: split around a gap, sized by its settings). */
    private var zoneViews: List<View> = emptyList()
    @Volatile private var isSuperShadeActive = false
    @Volatile private var currentSplitGestureMode = com.supershade.settings.SplitGestureMode.SEPARATE_70_30
    /** Epoch-ms of the last time SuperShade was opened via TYPE_WINDOWS_CHANGED; used to debounce false triggers. */
    @Volatile private var lastShadeOpenTimeMs = 0L
    /** Epoch-ms of the last openSuperShade(); stops a launcher event during opening from closing the shade. */
    @Volatile private var lastOpenCallMs = 0L
    /** A system panel the user chose to keep (PANEL_SYSTEM) is up; cleared once no panel is found. */
    @Volatile private var userSystemPanel = false
    /** Until when a system panel that comes up is the Control Center the user swiped to ([openSystemControlCenter]). */
    @Volatile private var systemPanelRequestedUntilMs = 0L
    private var systemPanelJob: kotlinx.coroutines.Job? = null

    /** Plus: the home screen's swipe down opens SuperShade directly (HyperOS, Shizuku). */
    private val homeSwipe by lazy {
        com.supershade.plus.HomeSwipe(
            context = this,
            governor = governor,
            shadeIsOpen = { shadeViewModel.state.value.isOpen },
            homeNow = { appInFront()?.let { it in homePackages() } },
            onOpen = { expandQs, following -> openSuperShade(expandQs, fromPull = following) },
            onPull = { d -> shadeViewModel.pullDrag(d) },
            onRelease = { d, v -> shadeViewModel.pullRelease(d, v) },
        )
    }

    /** Plus: double-tap Back opens SuperShade. */
    private val backDoubleTap by lazy {
        com.supershade.plus.BackDoubleTap(
            service = this,
            canStart = {
                isSuperShadeActive && !shadeViewModel.state.value.isOpen && !shadeWindowManager.isShowing() &&
                    getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked != true
            },
            onDoubleTap = { openSuperShadeFromReceiver(expandQs = false) },
        )
    }
    private val backHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val backRefresh = Runnable { backDoubleTap.refresh() }
    // Telling the home screen from the window list costs one binder call per app window. The first
    // window event is checked at once (a swipe right after Home must find the block in place); the
    // rest of a burst (our own pop-up coming and going, a launcher animation) once, 150 ms later.
    private var homeRefreshPending = false
    private var lastHomeCheckAt = 0L
    private val homeRefresh = Runnable {
        homeRefreshPending = false
        lastHomeCheckAt = android.os.SystemClock.uptimeMillis()
        if (isSuperShadeActive) appInFront()?.let { homeSwipe.setHomeInFront(it in homePackages()) }
    }
    private fun scheduleHomeRefresh() {
        if (homeRefreshPending) return
        val since = android.os.SystemClock.uptimeMillis() - lastHomeCheckAt
        if (since >= 150L) {
            homeRefresh.run()
        } else {
            homeRefreshPending = true
            backHandler.postDelayed(homeRefresh, 150L - since)
        }
    }
    /** Plus: re-place the Back overlay once the windows settle (nav bar shown, hidden, rotated). */
    private fun scheduleBackRefresh() {
        backHandler.removeCallbacks(backRefresh)
        backHandler.postDelayed(backRefresh, 150L)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        volumeSkip.accessibilityConnected = true
        android.util.Log.i("SuperShadeA11y", "onServiceConnected: initializing settings observer")
        registerHomeKeyReceiver()

        // Observe isOpen state from ViewModel so opening shade from gesture or system intercept
        // immediately presents the overlay window.
        shadeViewModel.state
            .map { it.isOpen }
            .distinctUntilChanged()
            .onEach { isOpen ->
                scheduleBackRefresh()
                if (isOpen) shadeWindowManager.show() else {
                    shadeWindowManager.hide()
                    ensureSystemPanelGone()
                }
            }
            .launchIn(scope)

        // This strip sits above every app window, including the shade. Once a pull has
        // finished and the shade is open, step aside so the shade's top edge is usable.
        combine(
            shadeViewModel.state.map { it.isOpen },
            shadeViewModel.pull.map { it is com.supershade.viewmodel.ShadePull.Idle }.distinctUntilChanged(),
        ) { isOpen, pullIdle ->
            !(isOpen && pullIdle)
        }
            .distinctUntilChanged()
            .onEach { touchable -> setCaptureTouchable(touchable) }
            .launchIn(scope)

        headsUpOverlay.shadeOpen = { shadeViewModel.state.value.isOpen }
        // Show peek cards for incoming notifications when shade is closed.
        notificationRepo.newNotifications
            .onEach { notification ->
                if (!shadeViewModel.state.value.isOpen) {
                    headsUpOverlay.show(notification)
                }
            }
            .launchIn(scope)

        combine(settings.isActive, settings.blockSystemShade) { active, block ->
            active to block
        }
            .distinctUntilChanged()
            .onEach { (active, block) ->
                isSuperShadeActive = active
                if (active) {
                    attachAccessibilityTouchCapture()
                    if (block) {
                        governor.disableExpansion()
                    } else {
                        governor.enableExpansion()
                    }
                } else {
                    detachAccessibilityTouchCapture()
                    governor.restoreSystemStatusBar()
                }
                homeSwipe.refresh(active)
                scheduleBackRefresh()
            }
            .launchIn(scope)
        com.supershade.plus.PlusSettings.changes(this)
            .filter { it == com.supershade.plus.PlusSettings.BACK_DOUBLE_TAP }
            .onEach { scheduleBackRefresh() }
            .launchIn(scope)

        // Plus: the home screen swipe needs the Shizuku helper; (re)start it when the helper connects.
        governor.isCommanderConnected
            .onEach { homeSwipe.refresh(isSuperShadeActive) }
            .launchIn(scope)
        com.supershade.plus.PlusSettings.changes(this)
            .filter {
                it == com.supershade.plus.PlusSettings.HOME_SWIPE_DIRECT ||
                    it == com.supershade.plus.PlusSettings.SHADE_PANEL_ACTION ||
                    it == com.supershade.plus.PlusSettings.CONTROL_CENTER_ACTION
            }
            .onEach { homeSwipe.refresh(isSuperShadeActive) }
            .launchIn(scope)
        try {
            homeSwipe.setHomeInFront(rootInActiveWindow?.packageName?.toString() in homePackages())
        } catch (_: Throwable) {}

        settings.splitGestureMode
            .distinctUntilChanged()
            .onEach { mode ->
                currentSplitGestureMode = mode
            }
            .launchIn(scope)

        @OptIn(kotlinx.coroutines.FlowPreview::class)
        // Plus: the swipe zone's start, end, depth and island gap.
        com.supershade.plus.PlusSettings.changes(this)
            .filter { it in com.supershade.plus.PlusZoneKeys }
            .debounce(300) // Plus: slider ticks settle before the relayout
            .onEach { relayoutTouchCapture() }
            .launchIn(scope)
    }


    private fun attachAccessibilityTouchCapture() {
        if (touchCaptureView != null) return

        val wm = getSystemService(WindowManager::class.java) ?: return
        windowManager = wm

        val statusBarHeightPx = run {
            val extra = (20 * resources.displayMetrics.density).toInt()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    val insets = wm.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
                        android.view.WindowInsets.Type.statusBars()
                    )
                    val top = insets.top
                    if (top > 0) return@run top + extra
                } catch (_: Throwable) {}
            }
            val resId = resources.getIdentifier("status_bar_height", "dimen", "android")
            val h = if (resId > 0) resources.getDimensionPixelSize(resId) else 0
            h.coerceAtLeast((28 * resources.displayMetrics.density).toInt()) + extra
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            statusBarHeightPx,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    val display = display
                    val maxRate = display?.supportedModes?.maxOfOrNull { it.refreshRate } ?: 120f
                    preferredRefreshRate = maxRate.coerceAtLeast(60f)
                } catch (_: Throwable) {
                    preferredRefreshRate = 120f
                }
            }
        }

        val detector = com.supershade.overlay.PullGestureDetector(
            context = this,
            splitGestureMode = { currentSplitGestureMode },
            onOpen = { expandQs -> openSuperShade(expandQs, fromPull = true) },
            onPull = { d -> shadeViewModel.pullDrag(d) },
            onRelease = { d, v -> shadeViewModel.pullRelease(d, v) },
            onBrightness = { level -> scope.launch(Dispatchers.IO) { brightnessRepo.set(level) } },
            trace = { shadeViewModel.trace(it) },
        )

        val view = View(this).apply {
            setOnTouchListener { v, event ->
                // Let a pull that started before the shade opened finish; ignore new touches.
                if (event.actionMasked == MotionEvent.ACTION_DOWN && shadeViewModel.state.value.isOpen) {
                    return@setOnTouchListener false
                }
                // Locked: the shade can't show over the lock screen, so don't start a pull that
                // would leave its drag behind for the next open.
                if (event.actionMasked == MotionEvent.ACTION_DOWN &&
                    getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true
                ) {
                    return@setOnTouchListener false
                }
                detector.onTouch(v, event)
            }
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) = detector.abandon()
            })
        }

        touchCaptureView = view
        captureParams = params
        val statusBarPx = statusBarHeightPx - (20 * resources.displayMetrics.density).toInt()
        zoneViews = com.supershade.plus.GestureZones.addWindows(this, wm, view, params, statusBarPx)
        android.util.Log.i("SuperShadeA11y", "Touch zone added as ${zoneViews.size} window(s)")
        // A fresh attach (rotation, dark mode, relayout) builds touchable params, and the
        // distinct combine in onServiceConnected will not re-apply: sync with the current state.
        setCaptureTouchable(
            !(shadeViewModel.state.value.isOpen && shadeViewModel.pull.value is com.supershade.viewmodel.ShadePull.Idle)
        )
    }

    /** The zone's settings changed: lay it out again. */
    private fun relayoutTouchCapture() {
        if (touchCaptureView == null) return
        detachAccessibilityTouchCapture()
        attachAccessibilityTouchCapture()
    }

    private var captureParams: WindowManager.LayoutParams? = null

    private fun setCaptureTouchable(touchable: Boolean) {
        if (touchCaptureView == null) return
        val flag = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        captureParams?.let { it.flags = if (touchable) it.flags and flag.inv() else it.flags or flag }
        // Plus: each piece of the zone has its own window params.
        for (view in zoneViews) {
            val p = view.layoutParams as? WindowManager.LayoutParams ?: continue
            val flags = if (touchable) p.flags and flag.inv() else p.flags or flag
            if (flags == p.flags) continue
            p.flags = flags
            try { windowManager?.updateViewLayout(view, p) } catch (_: Exception) {}
        }
    }

    private fun detachAccessibilityTouchCapture() {
        com.supershade.plus.GestureZones.removeWindows(windowManager, zoneViews)
        zoneViews = emptyList()
        touchCaptureView = null
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!isSuperShadeActive || event == null) return

        when (event.eventType) {
            // Real system shade expansion updates the window list.
            // Guard: require isActive + layer >= 3 to avoid false positives from transient UI.
            // Debounce: skip re-triggers within 2 s of a previous open.
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                scheduleBackRefresh()
                // Plus: HyperOS's launcher sends no window-state event, so tell the home screen from the window list.
                scheduleHomeRefresh()
                homeSwipe.windowsChanged()
                if (shadeViewModel.state.value.isOpen) return
                // Debounce: don't re-trigger if we just opened within 2 s
                val now = System.currentTimeMillis()
                if (now - lastShadeOpenTimeMs < 2000L) return
                try {
                    val windowList = try { windows } catch (t: Throwable) { null } ?: emptyList()
                    val panel = findSystemPanel(windowList)
                    val requested = now < systemPanelRequestedUntilMs
                    if (panel == null) {
                        // Control Center the user swiped to may not be up yet.
                        if (requested) return
                        userSystemPanel = false
                        if (governor.isHoldingSystemPanel) scope.launch { governor.releaseSystemPanel() }
                        homeSwipe.systemPanelGone()
                        return
                    }
                    if (requested) {
                        panelWatchJob?.cancel()
                        userSystemPanel = true
                        return
                    }
                    // The user is in a system panel they chose (Control Center, or its swipe over
                    // to the system notifications, or that panel closing on Home): leave it alone.
                    if (userSystemPanel) return
                    if (com.supershade.plus.PlusSettings.strictBlock(this)) {
                        // Plus: the system's shade isn't allowed open at all.
                        scope.launch { governor.collapse() }
                    }
                    val controlCenter = isControlCenter(panel)
                    val action = if (controlCenter) com.supershade.plus.PlusSettings.controlCenterAction(this)
                        else com.supershade.plus.PlusSettings.shadePanelAction(this)
                    android.util.Log.d("SuperShadeA11y", "System panel opened (controlCenter=$controlCenter) -> $action")
                    if (action == com.supershade.plus.PlusSettings.PANEL_SYSTEM) {
                        // The user wants this panel: stop the post-close watch from dismissing it.
                        panelWatchJob?.cancel()
                        userSystemPanel = true
                        return
                    }
                    lastShadeOpenTimeMs = now
                    redirectSystemShade(expandQs = action == com.supershade.plus.PlusSettings.PANEL_SUPERSHADE_QS)
                } catch (t: Throwable) {
                    android.util.Log.w("SuperShadeA11y", "System panel check failed", t)
                }
            }

            // Strictly filter TYPE_WINDOW_STATE_CHANGED to genuine shade controllers
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val pkg = event.packageName?.toString().orEmpty()
                val cls = event.className?.toString().orEmpty()

                // Home (button or gesture) brings the launcher to the front: close the shade too.
                // Gesture navigation sends no HOME key event, so onKeyEvent alone isn't enough.
                if (shadeViewModel.state.value.isOpen && pkg.isNotEmpty() &&
                    System.currentTimeMillis() - maxOf(lastShadeOpenTimeMs, lastOpenCallMs) > 700L &&
                    pkg in homePackages()
                ) {
                    android.util.Log.d("SuperShadeA11y", "Launcher $pkg came to front while shade open -> closing SuperShade")
                    shadeViewModel.close()
                    return
                }

                if (pkg != "com.android.systemui") return

                // Explicitly ignore volume panels, heads up, edge panels, keyguard, clipboard, toasts
                if (cls.contains("Volume", ignoreCase = true) ||
                    cls.contains("HeadsUp", ignoreCase = true) ||
                    cls.contains("Keyguard", ignoreCase = true) ||
                    cls.contains("Edge", ignoreCase = true) ||
                    cls.contains("Clipboard", ignoreCase = true) ||
                    cls.contains("NavigationBar", ignoreCase = true) ||
                    cls.contains("Biometric", ignoreCase = true) ||
                    cls.contains("Toast", ignoreCase = true)
                ) {
                    return
                }

                val isExactShadeController = cls == "com.android.systemui.shade.NotificationShadeWindowView" ||
                    cls == "com.android.systemui.shade.SecNotificationShadeWindowView" ||
                    cls == "com.android.systemui.shade.NotificationPanelViewController" ||
                    cls == "com.android.systemui.shade.SecNotificationPanelViewController"

                if (isExactShadeController && !shadeViewModel.state.value.isOpen) {
                    val now = System.currentTimeMillis()
                    if (now - lastShadeOpenTimeMs < 2000L) return
                    // The Control Center the user swiped to from SuperShade stays.
                    if (userSystemPanel || governor.isHoldingSystemPanel || now < systemPanelRequestedUntilMs) return
                    lastShadeOpenTimeMs = now
                    android.util.Log.d("SuperShadeA11y", "Intercepted exact shade controller: $cls")
                    redirectSystemShade()
                }
            }

            // Fallback for Good Lock One Hand Operation+ (com.samsung.android.sidegesturepad).
            // OHO+ may dispatch a view-click or gesture-detection event in the sidegesturepad
            // process before the window list changes, giving us an earlier intercept point.
            AccessibilityEvent.TYPE_VIEW_CLICKED, AccessibilityEvent.TYPE_GESTURE_DETECTION_START -> {
                val pkg = event.packageName?.toString().orEmpty()
                if (pkg == "com.samsung.android.sidegesturepad" && !shadeViewModel.state.value.isOpen) {
                    android.util.Log.d("SuperShadeA11y", "OHO+ gesture/click event intercepted from $pkg")
                    openSuperShade(expandQs = false)
                }
            }
        }
    }

    private var homeKeyReceiver: android.content.BroadcastReceiver? = null

    /**
     * HyperOS doesn't pass the Home key to accessibility key filtering, but the system
     * always sends CLOSE_SYSTEM_DIALOGS with reason "homekey" (or "recentapps") when Home
     * or Recents is used, by button or gesture. Close the shade on it, like Back does.
     * Our own Shizuku collapse sends the same broadcast without a reason, so that's ignored.
     */
    private fun registerHomeKeyReceiver() {
        if (homeKeyReceiver != null) return
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val reason = intent.getStringExtra("reason") ?: return
                if (reason != "homekey" && reason != "recentapps") return
                if (!isSuperShadeActive || !shadeViewModel.state.value.isOpen) return
                if (System.currentTimeMillis() - maxOf(lastShadeOpenTimeMs, lastOpenCallMs) < 700L) return
                android.util.Log.d("SuperShadeA11y", "System dialogs closed (reason=$reason) while shade open -> closing SuperShade")
                shadeViewModel.close()
            }
        }
        try {
            androidx.core.content.ContextCompat.registerReceiver(
                this,
                receiver,
                android.content.IntentFilter(Intent.ACTION_CLOSE_SYSTEM_DIALOGS),
                androidx.core.content.ContextCompat.RECEIVER_EXPORTED,
            )
            homeKeyReceiver = receiver
        } catch (t: Throwable) {
            android.util.Log.w("SuperShadeA11y", "Home key receiver registration failed", t)
        }
    }

    /**
     * The package of the topmost app window, skipping SuperShade's own; null if there's none.
     * The window list is ordered top first.
     */
    private fun appInFront(): String? = try {
        val list = windows ?: emptyList()
        list.asSequence()
            .filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
            .mapNotNull { it.root?.packageName?.toString() }
            .firstOrNull { it != packageName }
    } catch (_: Throwable) { null }

    private var homePackagesCache: Set<String>? = null

    /** Packages of every installed home launcher (default one included), looked up once. */
    private fun homePackages(): Set<String> = homePackagesCache ?: try {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        // Settings' FallbackHome (priority -1000) only covers boot; it isn't a home screen.
        packageManager.queryIntentActivities(intent, 0)
            .filter { it.priority >= 0 }
            .map { it.activityInfo.packageName }.toSet()
            .also { if (it.isNotEmpty()) homePackagesCache = it }
    } catch (_: Throwable) { emptySet() }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        // Plus: a long press on a volume key skips tracks while music plays.
        if (event != null && volumeSkip.onAccessibilityKey(event)) return true
        if (!isSuperShadeActive || event == null) return super.onKeyEvent(event)
        val keyCode = event.keyCode

        // Close SuperShade when Home or App Switch is pressed while shade is open
        if (shadeViewModel.state.value.isOpen) {
            if (keyCode == KeyEvent.KEYCODE_HOME || keyCode == KeyEvent.KEYCODE_APP_SWITCH) {
                if (event.action == KeyEvent.ACTION_UP) {
                    android.util.Log.d("SuperShadeA11y", "Home/Recents button tapped while shade open -> closing SuperShade")
                    shadeViewModel.close()
                }
                return true
            }
        }

        // Samsung Good Lock One Hand Operation+ and Knox inject keycodes:
        // - 1003: Samsung One UI SEM_KEYCODE_EXPAND_NOTI_PANEL
        // - 1004: Samsung One UI SEM_KEYCODE_EXPAND_QUICK_PANEL
        // - 83:   KeyEvent.KEYCODE_NOTIFICATION (Stock AOSP notification panel key)
        // - 217:  KEYCODE_MEDIA_CLOSE — used by some OHO+ variants on One UI 8
        // - 0 w/ scanCode 766: Samsung custom scan code for notification panel (some OHO+ builds)
        if (keyCode == 1003 || keyCode == 83 || keyCode == 217 ||
            (keyCode == 0 && event.scanCode == 766)) {
            if (event.action == KeyEvent.ACTION_UP) {
                android.util.Log.d("SuperShadeA11y", "Intercepted notification panel keyevent (keyCode=$keyCode scanCode=${event.scanCode}) from Good Lock / System")
                openSuperShade(expandQs = false)
            }
            return true
        } else if (keyCode == 1004) {
            if (event.action == KeyEvent.ACTION_UP) {
                android.util.Log.d("SuperShadeA11y", "Intercepted quick panel keyevent ($keyCode) from Good Lock / System")
                openSuperShade(expandQs = true)
            }
            return true
        }

        return super.onKeyEvent(event)
    }

    @Deprecated("Superseded by onGesture(AccessibilityGestureEvent) on API 30+; kept for API 29.")
    @Suppress("DEPRECATION")
    override fun onGesture(gestureId: Int): Boolean {
        if (shadeViewModel.state.value.isOpen) {
            when (gestureId) {
                GESTURE_SWIPE_UP,
                GESTURE_SWIPE_UP_AND_LEFT,
                GESTURE_SWIPE_UP_AND_RIGHT -> {
                    android.util.Log.d("SuperShadeA11y", "Accessibility swipe-up detected while shade open -> closing SuperShade")
                    shadeViewModel.close()
                    return true
                }
            }
        }
        return super.onGesture(gestureId)
    }

    /**
     * The system panel was opened by something other than our strip (One Hand Operation+,
     * Bixby, another app calling StatusBarManager). Close it immediately and open SuperShade.
     * The accessibility dismiss action runs in-process, so it lands much sooner than
     * spawning `cmd statusbar collapse` through Shizuku; the shell collapse stays as backup.
     */
    private fun redirectSystemShade(expandQs: Boolean = false) {
        // Locked: SuperShade can't open here, so leave the system shade alone rather than
        // closing it and showing nothing.
        if (getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try { performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE) } catch (_: Exception) {}
        }
        openSuperShade(expandQs = expandQs)
        ensureSystemPanelGone()
    }

    private var panelWatchJob: kotlinx.coroutines.Job? = null

    /**
     * A dismiss that lands while the finger is still dragging the system panel can leave
     * SystemUI's window full-screen but invisible (only the island shows): it swallows swipes
     * on the home screen and taps in Recents until it is tapped or relayouts. So for a few
     * seconds after a redirect or a shade close, dismiss the panel again whenever it is still
     * there and no finger is on it.
     */
    private fun ensureSystemPanelGone() {
        panelWatchJob?.cancel()
        panelWatchJob = scope.launch {
            var tries = 0
            while (tries < 12) {
                kotlinx.coroutines.delay(if (tries == 0) 150L else 300L)
                tries++
                val stuck = try { findSystemPanel(windows ?: emptyList()) != null } catch (_: Throwable) { false }
                if (!stuck) continue
                // Control Center the user swiped to from SuperShade: leave it open.
                if (userSystemPanel || governor.isHoldingSystemPanel ||
                    System.currentTimeMillis() < systemPanelRequestedUntilMs) continue
                android.util.Log.d("SuperShadeA11y", "System panel still up after redirect -> dismissing again (try $tries)")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    try { performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE) } catch (_: Exception) {}
                }
                governor.collapse()
            }
        }
    }

    /**
     * The system's notification panel, if it's open. AOSP and One UI name its window
     * "NotificationShade"; HyperOS leaves it unnamed, so there it's the SystemUI window that
     * fills the screen (closed, it shrinks to the dynamic island). Never on the lock screen,
     * where that same window is the keyguard.
     */
    private fun findSystemPanel(windowList: List<android.view.accessibility.AccessibilityWindowInfo>): android.view.accessibility.AccessibilityWindowInfo? {
        val keyguard = getSystemService(android.app.KeyguardManager::class.java)
        if (keyguard?.isKeyguardLocked == true) return null
        val metrics = resources.displayMetrics
        val bounds = android.graphics.Rect()
        return windowList.firstOrNull { w ->
            try {
                if (w.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM) return@firstOrNull false
                if (w.title?.toString() == "NotificationShade") return@firstOrNull w.layer >= 2
                if (!w.title.isNullOrEmpty()) return@firstOrNull false
                w.getBoundsInScreen(bounds)
                val fills = bounds.top <= 0 && bounds.width() >= metrics.widthPixels * 9 / 10 &&
                    bounds.height() >= metrics.heightPixels * 85 / 100
                fills && w.root?.packageName == "com.android.systemui"
            } catch (_: Throwable) { false }
        }
    }

    /**
     * Whether the open HyperOS panel is Control Center rather than the notification shade,
     * judged by the view ids inside it. Logs what it saw so the rule can be checked on a device.
     */
    private fun isControlCenter(panel: android.view.accessibility.AccessibilityWindowInfo): Boolean {
        val root = try { panel.root } catch (_: Throwable) { null } ?: return false
        val ids = LinkedHashSet<String>()
        val queue = ArrayDeque<Pair<android.view.accessibility.AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0
        while (queue.isNotEmpty() && visited < 400) {
            val (node, depth) = queue.removeFirst()
            visited++
            val id = node.viewIdResourceName
            if (id != null) ids += id.substringAfter(":id/") + (if (node.isVisibleToUser) "" else "(hidden)")
            if (depth < 12) for (i in 0 until node.childCount) node.getChild(i)?.let { queue.add(it to depth + 1) }
        }
        android.util.Log.v("SuperShadeA11yDiag", "panel nodes=$visited ids=${ids.joinToString(",")}")
        val visible = ids.filterNot { it.endsWith("(hidden)") }
        // HyperOS 4: Control Center holds main_panel_container and big_tile; the notification shade
        // holds notification_stack_scroller (both carry normal_control_center_carrier_view).
        val cc = visible.any { it == "main_panel_container" || it == "big_tile" || it.startsWith("control_center") }
        val notif = visible.any { it.contains("notification_stack", true) || it.contains("notification_panel", true) }
        return cc && !notif
    }

    /**
     * @param fromPull true when a finger on the status bar is driving the shade. Every other
     * open (shortcut, OHO+, key, system-shade redirect) clears any leftover pull first: a
     * pull stuck in Dragging would park the shade just above the screen, open but invisible.
     */
    private fun openSuperShade(expandQs: Boolean = false, fromPull: Boolean = false) {
        // App overlays draw under the lock screen: an open here would leave an invisible shade
        // that still counts as open (and keeps pop-ups away) after the next unlock.
        if (getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true) {
            shadeViewModel.pullConsumed()
            return
        }
        if (!fromPull) shadeViewModel.pullConsumed()
        // No collapse here: ShadeWindowManager.show() collapses on a fresh add / re-open.
        val intent = Intent(this, ShadeService::class.java).apply {
            action = ShadeService.ACTION_OPEN_SHADE
            putExtra(ShadeService.EXTRA_EXPAND_QS, expandQs)
            putExtra(ShadeService.EXTRA_FROM_PULL, fromPull)
        }
        try {
            startForegroundService(intent)
        } catch (_: Exception) {
            try { startService(intent) } catch (_: Exception) {}
        }
        lastOpenCallMs = System.currentTimeMillis()
        userSystemPanel = false
        shadeViewModel.open(expandQs)
        shadeWindowManager.show(expandQs)
    }

    /**
     * SuperShade's swipe left from its notifications (Plus setting): close SuperShade and open
     * HyperOS's own Control Center, with SuperShade's blocks lifted until it closes again.
     * Returns false (and does nothing) without Shizuku, so the caller can show its own page.
     */
    fun openSystemControlCenter(): Boolean {
        if (!governor.canOpenControlCenter) return false
        // A second swipe within the window: only the latest request may end it or block again.
        systemPanelJob?.cancel()
        systemPanelRequestedUntilMs = System.currentTimeMillis() + SYSTEM_PANEL_REQUEST_MS
        panelWatchJob?.cancel()
        shadeViewModel.close()
        systemPanelJob = scope.launch {
            val opened = governor.openSystemControlCenter()
            android.util.Log.d("SuperShadeA11y", "Swipe to the system's Control Center -> opened=$opened")
            if (opened) {
                // The shell calls took a while: the window counts from when it was asked to open.
                systemPanelRequestedUntilMs = System.currentTimeMillis() + SYSTEM_PANEL_REQUEST_MS
                kotlinx.coroutines.delay(SYSTEM_PANEL_REQUEST_MS)
            }
            systemPanelRequestedUntilMs = 0L
            // Seen up meanwhile (or now): it stays until it closes. Otherwise block again.
            val up = opened && (userSystemPanel ||
                try { findSystemPanel(windows ?: emptyList()) != null } catch (_: Throwable) { false })
            if (up) userSystemPanel = true else governor.releaseSystemPanel()
        }
        return true
    }

    fun dismissSystemShade(): Boolean {
        // Never trigger system dismiss actions if SuperShade is already open or showing,
        // as Android global actions can route KEYCODE_BACK directly into our overlay window.
        if (shadeViewModel.state.value.isOpen || shadeWindowManager.isShowing()) {
            scope.launch { governor.collapse() }
            return true
        }
        val result = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
        scope.launch { governor.collapse() }
        return result
    }

    /**
     * Called by [ShadeOpenReceiver] when an external broadcast (Good Lock,
     * Tasker, Bixby, ADB, etc.) requests SuperShade to open.
     */
    fun openSuperShadeFromReceiver(expandQs: Boolean = false) {
        if (!isSuperShadeActive) return
        // App overlays draw under the lock screen, so opening here would leave an invisible
        // shade that swallows the next open.
        val keyguard = getSystemService(android.app.KeyguardManager::class.java)
        if (keyguard?.isKeyguardLocked == true) {
            android.util.Log.d("SuperShadeA11y", "Shortcut open skipped: device is locked")
            return
        }
        val s = shadeViewModel.state.value
        if (s.isOpen && shadeWindowManager.isShowing()) {
            // Already up: a gesture for the other panel switches to it.
            if (s.isQsExpanded != expandQs) shadeViewModel.setQsExpanded(expandQs)
            return
        }
        android.util.Log.d("SuperShadeA11y", "Shortcut open (expandQs=$expandQs, wasOpen=${s.isOpen})")
        openSuperShade(expandQs)
    }

    override fun onInterrupt() {}

    /** `adb shell dumpsys activity service com.supershade.debug/com.supershade.service.SuperShadeAccessibilityService` */
    override fun dump(fd: java.io.FileDescriptor?, writer: java.io.PrintWriter, args: Array<out String>?) {
        writer.println("active=$isSuperShadeActive open=${shadeViewModel.state.value.isOpen}")
        backDoubleTap.dump(writer)
        homeSwipe.dump(writer)
        writer.println("appInFront=${appInFront()} homes=${homePackages()}")
        writer.println("pull=${shadeViewModel.pull.value}")
        shadeViewModel.traceDump().forEach { writer.println("  $it") }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (isSuperShadeActive || touchCaptureView != null) {
            detachAccessibilityTouchCapture()
            attachAccessibilityTouchCapture()
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        volumeSkip.accessibilityConnected = false
        backHandler.removeCallbacks(backRefresh)
        backHandler.removeCallbacks(homeRefresh)
        homeRefreshPending = false
        backDoubleTap.detach()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        volumeSkip.accessibilityConnected = false
        backHandler.removeCallbacks(backRefresh)
        backHandler.removeCallbacks(homeRefresh)
        homeRefreshPending = false
        backDoubleTap.detach()
        homeKeyReceiver?.let { try { unregisterReceiver(it) } catch (_: Exception) {} }
        homeKeyReceiver = null
        detachAccessibilityTouchCapture()
        shadeWindowManager.hide()
        // Plus: lift the home screen block (queued after any earlier helper call, so it lands last).
        homeSwipe.shutdown()
        // If SuperShade is still active (service turned off by the user/OS), keep the system
        // shade blocked: restoring would leave it open with nothing to re-block it.
        if (!isSuperShadeActive) {
            // Also ends any Control Center hold; no separate release here (it could block the
            // main thread well past any timeout: its write can't be cut short).
            governor.restoreOnShutdownBlocking()
        }
        scope.cancel()
        instance = null
    }
}

