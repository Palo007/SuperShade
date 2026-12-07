package com.supershade.plus

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo

/**
 * Double-tap Back opens SuperShade (3-button navigation).
 *
 * Key events don't reach accessibility services on HyperOS, so this doesn't wait for the
 * Back key. Instead an invisible accessibility overlay sits exactly on the nav bar's Back
 * button (found through the nav bar's window). A tap is held for [PlusSettings.backDoubleTapMs]:
 * if no second tap comes, a normal Back is sent; a second tap in time opens the shade.
 * The overlay is removed while the shade is open, so Back closes the shade as before.
 * All calls on the main thread.
 */
class BackDoubleTap(
    private val service: AccessibilityService,
    /** True when a double tap could open the shade now (SuperShade on, shade closed, unlocked). */
    private val canStart: () -> Boolean,
    private val onDoubleTap: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val wm = service.getSystemService(WindowManager::class.java)
    private var view: View? = null
    private var bounds: Rect? = null
    private var waiting = false
    private var downAt = 0L

    private val sendBack = Runnable {
        waiting = false
        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
    }

    /** Put the overlay on the Back button, move it, or remove it. Cheap; call on window changes. */
    fun refresh() {
        val target = if (PlusSettings.backDoubleTap(service) && canStart()) findBackButton() else null
        if (target == null) {
            detach()
            return
        }
        if (target == bounds && view != null) return
        detach()
        attach(target)
    }

    fun detach() {
        main.removeCallbacks(sendBack)
        // A tap held back when the overlay goes still becomes a normal Back.
        if (waiting) sendBack.run()
        view?.let { try { wm?.removeView(it) } catch (_: Exception) {} }
        view = null
        bounds = null
    }

    fun dump(writer: java.io.PrintWriter) {
        writer.println("backDoubleTap on=${PlusSettings.backDoubleTap(service)} canStart=${canStart()} overlay=$bounds waiting=$waiting")
    }

    /** The nav bar's Back button on screen, or null (gesture navigation, hidden nav bar). */
    private fun findBackButton(): Rect? {
        val windows = try { service.windows } catch (_: Exception) { return null }
        for (w in windows) {
            if (w.type != AccessibilityWindowInfo.TYPE_SYSTEM) continue
            val root = w.root ?: continue
            val node = root.findAccessibilityNodeInfosByViewId("com.android.systemui:id/back")
                .firstOrNull { it.isVisibleToUser } ?: continue
            val r = Rect().also(node::getBoundsInScreen)
            if (!r.isEmpty) return r
        }
        return null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attach(r: Rect) {
        val wm = wm ?: return
        val v = View(service).apply {
            contentDescription = "Back"
            setOnTouchListener { v, e -> onTouch(v, e) }
        }
        val params = WindowManager.LayoutParams(
            r.width(), r.height(),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = r.left
            y = r.top
            title = "SuperShadeBackButton"
        }
        try {
            wm.addView(v, params)
            view = v
            bounds = r
        } catch (_: Exception) {
            view = null
            bounds = null
        }
    }

    private fun onTouch(v: View, e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downAt = SystemClock.uptimeMillis()
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            }
            MotionEvent.ACTION_UP -> {
                val inside = e.x >= 0 && e.y >= 0 && e.x <= v.width && e.y <= v.height
                if (!inside) return true
                when {
                    waiting -> {
                        main.removeCallbacks(sendBack)
                        waiting = false
                        if (canStart()) onDoubleTap() else sendBack.run()
                    }
                    // Shade opened meanwhile, or a long hold: a plain Back now.
                    !canStart() || SystemClock.uptimeMillis() - downAt > LONG_HOLD_MS -> sendBack.run()
                    else -> {
                        waiting = true
                        main.postDelayed(sendBack, PlusSettings.backDoubleTapMs(service).toLong())
                    }
                }
            }
        }
        return true
    }

    private companion object {
        const val LONG_HOLD_MS = 500L
    }
}
