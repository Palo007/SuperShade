package com.supershade.plus

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.WindowManager
import com.supershade.shizuku.IHomeSwipeListener
import com.supershade.shizuku.StatusBarGovernor

/**
 * HyperOS's launcher hands a swipe down on the home screen straight to SystemUI's shade, so no app
 * sees it and the system shade used to show for most of a second before SuperShade replaced it.
 *
 * With Shizuku, while the home screen is in front:
 * - the system shade is blocked through the helper's own disable flags (lifted when the home screen
 *   goes, when this is turned off, or by the system when the helper dies);
 * - the helper reports the launcher's handoff (SystemUI logs it, about 35 ms into the swipe) and the
 *   raw touchscreen, so SuperShade opens right away and follows the finger like a status bar pull.
 *
 * Without the helper nothing is blocked, and the accessibility redirect works as before.
 * Everything here runs on the main thread.
 */
class HomeSwipe(
    private val context: Context,
    private val governor: StatusBarGovernor,
    private val shadeIsOpen: () -> Boolean,
    /** Whether a home launcher is in front right now, or null if that can't be told. */
    private val homeNow: () -> Boolean?,
    /** Open SuperShade; [following] is true when a finger is down and pull updates will follow. */
    private val onOpen: (expandQs: Boolean, following: Boolean) -> Unit,
    private val onPull: (distancePx: Float) -> Unit,
    private val onRelease: (distancePx: Float, velocityPxPerSec: Float) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())

    /**
     * Every call to the helper goes through this one thread, in order, so a "lift" can't overtake an
     * earlier "block". It isn't tied to the service's scope, so the last lift still runs at shutdown.
     */
    private val helper = java.util.concurrent.Executors.newSingleThreadExecutor()
    /** Bumped by each start and stop; a start's late reply for an older one is ignored. */
    private var generation = 0
    /** Screen on and unlocked (the lock screen keeps the system's shade). */
    private var unlocked = true
    private var receiver: android.content.BroadcastReceiver? = null

    private var wanted = false
    private var watching = false
    private var homeInFront = false
    /** The disable flags currently set through the helper, as what1 to what2. */
    private var appliedFlags = 0 to 0
    /**
     * The finger landed on the side of a system panel the user keeps (HyperOS: right half is
     * Control Center). The block is lifted so that panel can open, and stays lifted until the
     * system panel has closed again ([systemPanelGone]) or the finger lifts without one opening.
     */
    private var passThrough = false
    /** The current gesture went to a system panel the user keeps. */
    private var handedToSystem = false
    /** Where the current finger landed: true for the right half; null if unknown. */
    private var downOnRight: Boolean? = null
    /**
     * The finger landed in the status bar on the side of Control Center, which the user keeps.
     * SystemUI decides at touch-down whether a status bar pull may open a panel, before the lift
     * of the block can reach it, so HyperOS drops that pull; once the finger moves down, Control
     * Center is opened directly instead. Holds the landing y, or -1.
     */
    private var topEdgeDownY = -1f

    /** Touchscreen range from the helper; 0 when it couldn't be read (then the shade just opens). */
    private var maxX = 0
    private var maxY = 0

    // Finger state, in screen pixels.
    private var fingerDown = false
    private var lastY = 0f
    private var lastPointers = 0
    private var pulling = false
    private var originY = 0f
    private var lastDistance = 0f
    private val sampleTimes = LongArray(SAMPLES)
    private val sampleYs = FloatArray(SAMPLES)
    private var sampleCount = 0

    private val listener = object : IHomeSwipeListener.Stub() {
        override fun onTouch(action: Int, x: Int, y: Int, pointers: Int, timeUs: Long) {
            main.post { handleTouch(action, x, y, pointers, timeUs) }
        }

        override fun onLauncherHandoff(controlCenter: Boolean) {
            main.post { handleHandoff(controlCenter) }
        }

        override fun onWatchEnded() {
            main.post {
                if (!watching) return@post
                android.util.Log.w(TAG, "Home swipe watch ended by itself; restarting")
                if (pulling) onRelease(lastDistance, 0f)
                resetFinger()
                watching = false
                appliedFlags = 0 to 0 // the helper lifted its block
                scheduleRestart()
            }
        }
    }

    /**
     * Re-reads whether this should run: SuperShade [active], the Plus switch on, the home screen's
     * swipe set to open SuperShade, and the Shizuku helper connected.
     */
    private var lastActive = false

    /** Consecutive watch runs that ended on their own within [STABLE_RUN_MS]; drives the back-off. */
    private var failures = 0
    /** The back-off ran out: no more automatic restarts until the next [refresh] or unlock. */
    private var gaveUp = false
    private var startedAt = 0L
    private val restartTask = Runnable { update(lastActive) }

    /** An explicit refresh: clears the back-off, so a watch that gave up tries again. */
    fun refresh(active: Boolean) {
        failures = 0
        gaveUp = false
        main.removeCallbacks(restartTask)
        update(active)
    }

    private fun scheduleRestart() {
        if (android.os.SystemClock.elapsedRealtime() - startedAt > STABLE_RUN_MS) failures = 0
        if (failures >= RESTART_DELAYS_MS.size) {
            gaveUp = true
            android.util.Log.w(TAG, "Home swipe watch keeps ending; giving up until the next refresh or unlock")
            return
        }
        main.removeCallbacks(restartTask)
        main.postDelayed(restartTask, RESTART_DELAYS_MS[failures++])
    }

    private fun update(active: Boolean) {
        lastActive = active
        registerScreenReceiver()
        wanted = active &&
            PlusSettings.homeSwipeDirect(context) &&
            (takesShade() || takesControlCenter()) &&
            governor.isCommanderConnected.value
        unlocked = !isLocked() && isInteractive()
        if (!wanted && watching) stop()
        syncWatch()
        // Events aren't followed while SuperShade is off, so look again at what's in front.
        if (wanted) homeNow()?.let { homeInFront = it }
        applyBlock()
    }

    /** The watch runs only while wanted and the screen is on and unlocked (no idle getevent/logcat). */
    private fun syncWatch() {
        if (watching && !unlocked) stop()
        if (wanted && unlocked && !watching && !gaveUp && !main.hasCallbacks(restartTask)) start()
    }

    private fun unlockedChanged(now: Boolean) {
        if (now == unlocked) return
        unlocked = now
        if (now) {
            failures = 0
            gaveUp = false
        }
        syncWatch()
        applyBlock()
    }

    private fun isInteractive(): Boolean =
        context.getSystemService(android.os.PowerManager::class.java)?.isInteractive != false

    /**
     * The window list changed (the accessibility service saw it). Re-reads the lock state here
     * instead of trusting the screen broadcasts alone: HyperOS can hold back SuperShade's
     * broadcasts for hours, and a missed USER_PRESENT left the block off after every unlock.
     */
    fun windowsChanged() = recheckLock()

    private fun recheckLock() {
        unlockedChanged(!isLocked() && isInteractive())
    }

    /** The accessibility service saw no system panel on screen. */
    fun systemPanelGone() {
        if (!passThrough || fingerDown) return
        passThrough = false
        handedToSystem = false
        applyBlock()
    }

    fun setHomeInFront(home: Boolean) {
        if (homeInFront == home) return
        homeInFront = home
        if (!home) {
            passThrough = false
            handedToSystem = false
        }
        applyBlock()
    }

    fun dump(w: java.io.PrintWriter) {
        w.println("homeSwipe wanted=$wanted watching=$watching home=$homeInFront unlocked=$unlocked " +
            "passThrough=$passThrough handed=$handedToSystem applied=${appliedFlags.first.toString(16)}/${appliedFlags.second.toString(16)} " +
            "lastActive=$lastActive takesShade=${takesShade()} takesCc=${takesControlCenter()} locked=${isLocked()}")
    }

    /** SuperShade is going away: stop watching and lift the block. */
    fun shutdown() {
        wanted = false
        main.removeCallbacks(restartTask)
        if (watching) stop()
        applyBlock()
        receiver?.let { r -> try { context.unregisterReceiver(r) } catch (_: Exception) {} }
        receiver = null
        helper.shutdown() // queued calls (the final lift included) still run
    }

    /** Screen off: the lock screen comes, which keeps the system's shade. Unlocked: block again. */
    private fun registerScreenReceiver() {
        if (receiver != null) return
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, intent: android.content.Intent) {
                val now = when (intent.action) {
                    // HyperOS can deliver SCREEN_OFF late: only trust it if the screen is really off.
                    android.content.Intent.ACTION_SCREEN_OFF -> if (isInteractive()) !isLocked() else false
                    android.content.Intent.ACTION_USER_PRESENT -> true
                    else -> !isLocked() && isInteractive()
                }
                unlockedChanged(now)
            }
        }
        val filter = android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_SCREEN_OFF)
            addAction(android.content.Intent.ACTION_SCREEN_ON)
            addAction(android.content.Intent.ACTION_USER_PRESENT)
        }
        try {
            androidx.core.content.ContextCompat.registerReceiver(
                context, r, filter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            receiver = r
        } catch (_: Exception) {}
    }

    private fun isLocked(): Boolean =
        context.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true

    private fun onHelper(block: () -> Unit) {
        try { helper.execute(block) } catch (_: java.util.concurrent.RejectedExecutionException) {}
    }

    private fun start() {
        watching = true
        startedAt = android.os.SystemClock.elapsedRealtime()
        val gen = ++generation
        onHelper {
            val range = governor.startHomeSwipe(listener)
            main.post {
                if (gen != generation) return@post
                if (range == null) {
                    // No helper after all: try again on the next refresh.
                    watching = false
                    applyBlock()
                    return@post
                }
                val parts = range.split(' ')
                maxX = parts.getOrNull(0)?.toIntOrNull() ?: 0
                maxY = parts.getOrNull(1)?.toIntOrNull() ?: 0
                startedAt = android.os.SystemClock.elapsedRealtime()
                android.util.Log.i(TAG, "Home swipe watch running (touchscreen ${maxX}x$maxY)")
            }
        }
    }

    private fun stop() {
        main.removeCallbacks(restartTask)
        // The finger-up won't arrive any more: settle a pull in progress where the finger was.
        if (pulling) onRelease(lastDistance, 0f)
        watching = false
        generation++
        onHelper { governor.stopHomeSwipe() }
        resetFinger()
    }

    private fun applyBlock() {
        val flags = if (wanted && watching && homeInFront && unlocked && !passThrough) {
            // Block only the panels SuperShade replaces; a system panel the user keeps stays.
            when {
                takesShade() && takesControlCenter() -> DISABLE_EXPAND to 0
                takesShade() -> 0 to DISABLE2_NOTIFICATION_SHADE
                takesControlCenter() -> 0 to DISABLE2_QUICK_SETTINGS
                else -> 0 to 0
            }
        } else {
            0 to 0
        }
        if (flags == appliedFlags) return
        appliedFlags = flags
        onHelper {
            val ok = governor.setHelperDisableFlags(flags.first, flags.second)
            android.util.Log.d(TAG, "Status bar block ${flags.first.toString(16)}/${flags.second.toString(16)} -> $ok")
        }
    }

    private fun handleTouch(action: Int, rawX: Int, rawY: Int, pointers: Int, timeUs: Long) {
        if (maxY <= 0) return
        val y = rawY * screenHeight().toFloat() / (maxY + 1)
        when (action) {
            ACTION_DOWN -> {
                resetFinger()
                recheckLock() // last chance to block before the launcher hands this swipe over
                downOnRight = if (maxX > 0 && rotation() == Surface.ROTATION_0) rawX > maxX / 2 else null
                // A swipe toward a system panel the user keeps: lift the block now, before the
                // launcher hands the swipe over (HyperOS opens no panel at all while it's blocked).
                if (homeInFront && wanted && !shadeIsOpen()) {
                    val keep = when (downOnRight) {
                        true -> !takesControlCenter()
                        false -> !takesShade()
                        null -> false
                    }
                    if (keep && !passThrough) {
                        passThrough = true
                        applyBlock()
                    }
                    if (keep && downOnRight == true && y <= statusBarHeight() + dp(8f)) topEdgeDownY = y
                }
                fingerDown = true
                lastY = y
                lastPointers = pointers
                addSample(timeUs, y)
            }
            ACTION_MOVE -> {
                if (!fingerDown) return
                // A finger added or lifted moves the fingers' centre: shift the origin so the shade doesn't jump.
                if (pointers != lastPointers) originY += y - lastY
                lastY = y
                lastPointers = pointers
                addSample(timeUs, y)
                if (topEdgeDownY >= 0f && y - topEdgeDownY > dp(TOP_EDGE_PULL_DP)) {
                    topEdgeDownY = -1f
                    if (passThrough && !handedToSystem && !shadeIsOpen()) {
                        android.util.Log.d(TAG, "Status bar pull toward the kept Control Center -> opening it")
                        handedToSystem = true
                        // Queued after the lift, so the block is gone when this runs.
                        onHelper { kotlinx.coroutines.runBlocking { governor.expandSettings() } }
                    }
                }
                if (pulling) {
                    lastDistance = (y - originY).coerceAtLeast(0f)
                    onPull(lastDistance)
                }
            }
            ACTION_UP -> {
                if (pulling) onRelease(lastDistance, velocity())
                resetFinger()
                // No system panel came of it (a tap, a page swipe): block again.
                if (passThrough && !handedToSystem) {
                    passThrough = false
                    applyBlock()
                }
            }
        }
    }

    private fun takesShade() = PlusSettings.shadePanelAction(context) != PlusSettings.PANEL_SYSTEM
    private fun takesControlCenter() = PlusSettings.controlCenterAction(context) != PlusSettings.PANEL_SYSTEM

    private fun handleHandoff(controlCenter: Boolean) {
        if (!wanted || shadeIsOpen()) return
        val keyguard = context.getSystemService(android.app.KeyguardManager::class.java)
        if (keyguard?.isKeyguardLocked == true) return
        // While blocked, SystemUI routes every swipe to the (blocked) shade, so where the finger
        // landed decides: right half Control Center, left half notifications, as HyperOS does.
        val cc = downOnRight ?: controlCenter
        val action = if (cc) PlusSettings.controlCenterAction(context) else PlusSettings.shadePanelAction(context)
        if (action == PlusSettings.PANEL_SYSTEM) {
            android.util.Log.d(TAG, "Launcher handed a swipe to the system's ${if (cc) "Control Center" else "shade"} (kept, routedToCc=$controlCenter)")
            handedToSystem = true
            if (cc && !controlCenter) {
                // The block was lifted too late for this swipe: open Control Center directly.
                onHelper { kotlinx.coroutines.runBlocking { governor.expandSettings() } }
            }
            return
        }
        val expandQs = action == PlusSettings.PANEL_SUPERSHADE_QS
        val canFollow = fingerDown && maxY > 0 && rotation() == Surface.ROTATION_0
        android.util.Log.d(TAG, "Launcher handed a swipe (controlCenter=$controlCenter) -> SuperShade qs=$expandQs following=$canFollow")
        if (canFollow) {
            pulling = true
            originY = lastY
            lastDistance = 0f
            onPull(0f)
        }
        onOpen(expandQs, canFollow)
    }

    private fun resetFinger() {
        fingerDown = false
        downOnRight = null
        topEdgeDownY = -1f
        pulling = false
        lastDistance = 0f
        sampleCount = 0
    }

    private fun addSample(timeUs: Long, y: Float) {
        if (sampleCount == SAMPLES) {
            System.arraycopy(sampleTimes, 1, sampleTimes, 0, SAMPLES - 1)
            System.arraycopy(sampleYs, 1, sampleYs, 0, SAMPLES - 1)
            sampleCount--
        }
        sampleTimes[sampleCount] = timeUs
        sampleYs[sampleCount] = y
        sampleCount++
    }

    /** Downward speed over the last ~80 ms, in px/s. */
    private fun velocity(): Float {
        if (sampleCount < 2) return 0f
        val last = sampleCount - 1
        var first = last
        while (first > 0 && sampleTimes[last] - sampleTimes[first - 1] <= 80_000L) first--
        if (first == last) first = last - 1
        val dt = (sampleTimes[last] - sampleTimes[first]) / 1_000_000f
        if (dt <= 0f) return 0f
        return (sampleYs[last] - sampleYs[first]) / dt
    }

    private fun screenHeight(): Int {
        val wm = context.getSystemService(WindowManager::class.java)
        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R && wm != null) {
            wm.maximumWindowMetrics.bounds.height()
        } else {
            context.resources.displayMetrics.heightPixels
        }
    }

    private fun statusBarHeight(): Int {
        val id = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) context.resources.getDimensionPixelSize(id) else dp(24f).toInt()
    }

    private fun dp(value: Float) = value * context.resources.displayMetrics.density

    @Suppress("DEPRECATION")
    private fun rotation(): Int = try {
        context.getSystemService(WindowManager::class.java)?.defaultDisplay?.rotation ?: Surface.ROTATION_0
    } catch (_: Throwable) { Surface.ROTATION_0 }

    companion object {
        private const val TAG = "HomeSwipe"
        private const val ACTION_DOWN = 0
        private const val ACTION_UP = 1
        private const val ACTION_MOVE = 2
        private const val SAMPLES = 12
        /** Waits before restarting a watch that ended by itself; after the last one it gives up. */
        private val RESTART_DELAYS_MS = longArrayOf(2_000L, 10_000L, 60_000L)
        /** A watch that ran this long counts as healthy and resets the back-off. */
        private const val STABLE_RUN_MS = 30_000L
        /** How far a status bar pull toward a kept Control Center goes before it opens, in dp. */
        private const val TOP_EDGE_PULL_DP = 24f

        /** StatusBarManager.DISABLE_EXPAND: no system panel can be pulled down. */
        const val DISABLE_EXPAND = 0x00010000
        /** StatusBarManager.DISABLE2_NOTIFICATION_SHADE: the notification shade only. */
        const val DISABLE2_NOTIFICATION_SHADE = 1 shl 2
        /** StatusBarManager.DISABLE2_QUICK_SETTINGS: quick settings (Control Center) only. */
        const val DISABLE2_QUICK_SETTINGS = 1
    }
}
