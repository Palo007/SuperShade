package com.supershade.plus

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.KeyEvent
import android.widget.Toast
import com.supershade.shizuku.IKeyWatchListener
import com.supershade.shizuku.StatusBarGovernor
import com.supershade.viewmodel.ShadeViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/**
 * Long-press Volume Up = next track, Volume Down = previous track, only while media plays.
 *
 * Screen on: the accessibility service hands us the key ([onAccessibilityKey]) and we consume it.
 * Screen off: a Shizuku helper reports raw key events ([onRawKey]); those can't be blocked, so
 * after a long press the music volume is put back.
 * All state is touched on the main thread only.
 */
class VolumeSkip(
    private val context: Context,
    private val governor: StatusBarGovernor,
    private val shadeViewModel: ShadeViewModel,
) {
    /** Set by the accessibility service (connected / unbound / destroyed). */
    @Volatile var accessibilityConnected: Boolean = false

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val power = app.getSystemService(Context.POWER_SERVICE) as PowerManager

    // ---- accessibility path (screen on) ----
    private var a11yKey = 0 // key code being intercepted, 0 = none
    private var a11yFired = false
    private val a11yTimer = Runnable {
        if (a11yKey != 0) {
            a11yFired = true
            skip(next = a11yKey == KeyEvent.KEYCODE_VOLUME_UP)
        }
    }

    /** Returns true when the event was consumed. Call on the main thread. */
    fun onAccessibilityKey(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) {
                    main.removeCallbacks(a11yTimer)
                    a11yKey = 0
                    if (!shouldAct()) return false
                    a11yKey = code
                    a11yFired = false
                    main.postDelayed(a11yTimer, PlusSettings.volumeSkipMs(app).toLong())
                    return true
                }
                return code == a11yKey
            }
            KeyEvent.ACTION_UP -> {
                if (code != a11yKey) return false
                main.removeCallbacks(a11yTimer)
                if (!a11yFired) {
                    audio.adjustSuggestedStreamVolume(
                        if (code == KeyEvent.KEYCODE_VOLUME_UP) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
                        AudioManager.USE_DEFAULT_STREAM_TYPE,
                        AudioManager.FLAG_SHOW_UI,
                    )
                }
                a11yKey = 0
                a11yFired = false
                return true
            }
        }
        return false
    }

    // ---- raw path (screen off / no accessibility service) ----
    private var rawKey = 0
    private var rawFired = false
    private var rawDownAt = 0L
    private var rawDownVolume = 0
    private var wakeLock: PowerManager.WakeLock? = null
    private val rawTimer = Runnable {
        if (rawKey != 0) {
            rawFired = true
            skip(next = rawKey == KEY_VOLUME_UP)
            restoreVolume()
            releaseWakeLock()
        }
    }

    /** Recent music-volume changes seen: uptime ms to previous value. */
    private val recentChanges = ArrayDeque<Pair<Long, Int>>()

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            if (intent?.action != VOLUME_CHANGED) return
            if (intent.getIntExtra(EXTRA_STREAM_TYPE, -1) != AudioManager.STREAM_MUSIC) return
            val prev = intent.getIntExtra(EXTRA_PREV_VALUE, -1)
            if (prev < 0) return
            val now = SystemClock.uptimeMillis()
            recentChanges.addLast(now to prev)
            while (recentChanges.isNotEmpty() && now - recentChanges.first().first > 1500) recentChanges.removeFirst()
        }
    }
    private var receiverRegistered = false

    /** Call on the main thread. */
    fun onRawKey(code: Int, down: Boolean) {
        if (code != KEY_VOLUME_UP && code != KEY_VOLUME_DOWN) return
        if (down) {
            if (rawKey == code) return // key repeat
            main.removeCallbacks(rawTimer)
            releaseWakeLock()
            rawKey = 0
            if (!power.isInteractive || !accessibilityConnected) {
                if (!shouldAct()) return
            } else return
            // The system may already have changed the volume for this press, and its broadcast
            // comes later: the volume to put back is worked out when restoring.
            rawDownAt = SystemClock.uptimeMillis()
            rawDownVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            rawKey = code
            rawFired = false
            acquireWakeLock()
            main.postDelayed(rawTimer, PlusSettings.volumeSkipMs(app).toLong())
        } else {
            if (code != rawKey) return
            main.removeCallbacks(rawTimer)
            if (rawFired) restoreVolume()
            releaseWakeLock()
            rawKey = 0
            rawFired = false
        }
    }

    private fun restoreVolume() {
        try {
            // The oldest change since just before the press tells what it was before; with no
            // change seen, what was read at the press.
            val baseline = recentChanges.firstOrNull { it.first >= rawDownAt - EARLY_WINDOW_MS }?.second
                ?: rawDownVolume
            if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) != baseline) {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, baseline, 0)
            }
        } catch (_: Throwable) {}
    }

    private fun acquireWakeLock() {
        try {
            wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SuperShade:VolumeSkip")
                .apply { setReferenceCounted(false); acquire(3000) }
        } catch (_: Throwable) { wakeLock = null } // needs WAKE_LOCK permission
    }

    private fun releaseWakeLock() {
        try { wakeLock?.takeIf { it.isHeld }?.release() } catch (_: Throwable) {}
        wakeLock = null
    }

    // ---- shared ----
    private fun shouldAct(): Boolean =
        job != null && // ShadeService runs only while SuperShade is on
        PlusSettings.volumeSkip(app) &&
            shadeViewModel.state.value.media?.let { it.isPlaying && !it.isRecording } == true &&
            audio.mode == AudioManager.MODE_NORMAL

    private fun skip(next: Boolean) {
        if (next) shadeViewModel.mediaSkipNext() else shadeViewModel.mediaSkipPrevious()
        vibrate()
        if (PlusSettings.volumeSkipToast(app)) {
            Toast.makeText(app, if (next) "Next track" else "Previous track", Toast.LENGTH_SHORT).show()
        }
    }

    private fun vibrate() {
        try {
            val v = if (Build.VERSION.SDK_INT >= 31) {
                (app.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION") app.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
        } catch (_: Throwable) {}
    }

    // ---- helper management ----
    private var job: Job? = null
    private var scope: CoroutineScope? = null
    private var watching = false
    private var retries = 0

    private val listener = object : IKeyWatchListener.Stub() {
        override fun onKey(code: Int, down: Boolean, timeUs: Long) {
            main.post { onRawKey(code, down) }
        }

        override fun onWatchEnded() {
            main.post {
                watching = false
                // Try again a few times if it's still wanted (reconnecting Shizuku resets this).
                if (retries < MAX_RETRIES) {
                    retries++
                    main.postDelayed({ apply(governor.isCommanderConnected.value) }, 3000)
                }
            }
        }
    }

    fun start(scope: CoroutineScope) {
        job?.cancel()
        this.scope = scope
        job = scope.launch {
            PlusSettings.changes(app)
                .filter { it == null || it == PlusSettings.VOLUME_SKIP || it == PlusSettings.VOLUME_SKIP_MS || it == PlusSettings.VOLUME_SKIP_TOAST }
                .onStart { emit(null) }
                .combine(governor.isCommanderConnected) { key, connected -> key to connected }
                .collect { (key, connected) ->
                    main.post {
                        if (key == null) retries = 0 // first run
                        apply(connected)
                    }
                }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        scope = null
        main.post {
            stopWatching()
            unregisterReceiver()
            main.removeCallbacks(a11yTimer)
            main.removeCallbacks(rawTimer)
            releaseWakeLock()
            a11yKey = 0
            rawKey = 0
        }
    }

    private fun apply(connected: Boolean) {
        val scope = scope ?: return
        val on = PlusSettings.volumeSkip(app)
        if (on) registerReceiver() else unregisterReceiver()
        if (on && connected) {
            if (!watching) {
                watching = true
                // A blocking call into the helper (it runs getevent): not on the main thread.
                scope.launch(Dispatchers.IO) {
                    val ok = try { governor.startKeyWatch(listener) } catch (_: Throwable) { false }
                    main.post {
                        // Turned off (or the service stopped) while it was starting: undo it.
                        val wanted = this@VolumeSkip.scope != null && PlusSettings.volumeSkip(app) &&
                            governor.isCommanderConnected.value
                        if (ok && !wanted) {
                            scope.launch(Dispatchers.IO) { try { governor.stopKeyWatch() } catch (_: Throwable) {} }
                            watching = false
                        } else {
                            watching = ok
                        }
                        if (ok) retries = 0
                    }
                }
            }
        } else {
            stopWatching()
            // Off mid-press: drop the press, or the skip would still fire.
            main.removeCallbacks(rawTimer)
            rawKey = 0
            rawFired = false
            releaseWakeLock()
        }
    }

    private fun stopWatching() {
        if (watching) {
            try { governor.stopKeyWatch() } catch (_: Throwable) {}
            watching = false
        }
    }

    private fun registerReceiver() {
        if (receiverRegistered) return
        val f = IntentFilter(VOLUME_CHANGED)
        try {
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(volumeReceiver, f, null, main, Context.RECEIVER_NOT_EXPORTED)
            else app.registerReceiver(volumeReceiver, f, null, main)
            receiverRegistered = true
        } catch (_: Throwable) {}
    }

    private fun unregisterReceiver() {
        if (!receiverRegistered) return
        try { app.unregisterReceiver(volumeReceiver) } catch (_: Throwable) {}
        receiverRegistered = false
        recentChanges.clear()
    }

    private companion object {
        const val KEY_VOLUME_UP = 115
        const val KEY_VOLUME_DOWN = 114
        const val EARLY_WINDOW_MS = 300L
        const val MAX_RETRIES = 3
        const val VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
        const val EXTRA_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE"
        const val EXTRA_PREV_VALUE = "android.media.EXTRA_PREV_VOLUME_STREAM_VALUE"
    }
}
