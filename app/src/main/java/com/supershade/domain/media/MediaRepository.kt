package com.supershade.domain.media

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import com.supershade.plus.PlusSettings
import com.supershade.service.NotificationCollector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MediaRepository(private val context: Context) {

    private val _media = MutableStateFlow<MediaState?>(null)
    val media: StateFlow<MediaState?> = _media.asStateFlow()

    /** Plus: bumps on every playback/metadata callback so the player's extra buttons (heart state, icons) re-read, even when [media] compares equal. */
    private val _extrasTick = MutableStateFlow(0)
    val extrasTick: StateFlow<Int> = _extrasTick.asStateFlow()

    private val sessionManager: MediaSessionManager =
        context.getSystemService(MediaSessionManager::class.java)

    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeController: MediaController? = null

    // Art: the metadata's bitmap comes over binder as a new object on every read, so an unchanged
    // picture is matched by content and the previous object kept; the card's palette, tint and
    // image then aren't rebuilt on every play/pause. Art given only as a URI is decoded off the
    // main thread, scaled down, once per URI (failures too).
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var lastArt: Bitmap? = null
    private var uriArtKey: String? = null
    private var uriArtBitmap: Bitmap? = null
    private var uriArtPending: String? = null
    private var uriArtJob: Job? = null

    // Bug 1: track whether the listener was successfully registered
    private var listenerRegistered = false

    private val controllerCallback = object : MediaController.Callback() {
        // Playback changes arrive through the per-session callbacks (syncTracked), which also
        // run the hide rules; this one only follows the shown player's metadata.
        override fun onMetadataChanged(metadata: MediaMetadata?) = updateFromActive()
        override fun onSessionDestroyed() {
            activeController?.unregisterCallback(this)
            activeController = null
            // No null in between: refresh() shows the next player, or null when there's none,
            // so a card handed over to another player doesn't blink out first.
            refresh()
        }
    }

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        trackBestController(controllers)
    }

    fun refresh() {
        try {
            val component = ComponentName(context, NotificationCollector::class.java)
            // Notification access granted after start: the session listener couldn't register
            // then, so new players would only be seen when the shade opens.
            if (!listenerRegistered) {
                sessionManager.addOnActiveSessionsChangedListener(sessionsListener, component, mainHandler)
                listenerRegistered = true
            }
            trackBestController(sessionManager.getActiveSessions(component))
        } catch (_: SecurityException) {
            _media.value = null
        }
    }

    private companion object {
        /** After "pause and hide", the player may still report playing for a moment. */
        const val HIDE_GRACE_MS = 3_000L

        val BUSY_STATES = setOf(
            PlaybackState.STATE_PLAYING,
            PlaybackState.STATE_BUFFERING,
            PlaybackState.STATE_CONNECTING,
            PlaybackState.STATE_FAST_FORWARDING,
            PlaybackState.STATE_REWINDING,
            PlaybackState.STATE_SKIPPING_TO_NEXT,
            PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
            PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM,
        )
    }

    fun play() { activeController?.transportControls?.play() }
    fun pause() { activeController?.transportControls?.pause() }
    fun skipNext() { activeController?.transportControls?.skipToNext() }
    fun skipPrevious() { activeController?.transportControls?.skipToPrevious() }
    fun seekTo(positionMs: Long) { activeController?.transportControls?.seekTo(positionMs) }
    /** Plus: the player's package, and its extra buttons (like, shuffle, repeat) and heart rating. */
    fun playerPackage(): String? = activeController?.packageName
    fun customActions(): List<PlaybackState.CustomAction> = activeController?.playbackState?.customActions.orEmpty()
    fun sendCustomAction(action: PlaybackState.CustomAction) { activeController?.transportControls?.sendCustomAction(action, null) }
    fun ratingType(): Int = activeController?.ratingType ?: android.media.Rating.RATING_NONE
    fun liked(): Boolean? = activeController?.metadata?.getRating(MediaMetadata.METADATA_KEY_USER_RATING)?.takeIf { it.isRated }?.hasHeart()
    fun setHeart(on: Boolean) { activeController?.transportControls?.setRating(android.media.Rating.newHeartRating(on)) }

    fun dispose() {
        activeController?.unregisterCallback(controllerCallback)
        activeController = null
        mainHandler.removeCallbacks(autoHideCheck)
        uriArtJob?.cancel()
        uriArtJob = null
        tracked.values.forEach { (c, cb) -> c.unregisterCallback(cb) }
        tracked.clear()
        // Bug 1: guard remove call so it only runs when the listener was registered
        if (listenerRegistered) {
            try { sessionManager.removeOnActiveSessionsChangedListener(sessionsListener) } catch (_: Exception) {}
            listenerRegistered = false
        }
    }

    // ---------------------------------------------------------------------------
    // Hiding players (swipe or long-press on the card, Settings -> Plus -> Media)
    //
    // A hidden player stays out of the shade until it starts playing again or opens a new
    // session. "Always hide" apps never get a card. A player paused longer than the auto-hide
    // time is hidden the same way. Hidden players are kept by package, so they survive restarts.
    // ---------------------------------------------------------------------------

    /** Every live session with its own callback, so a hidden player starting to play is noticed. */
    private val tracked = mutableMapOf<MediaSession.Token, Pair<MediaController, MediaController.Callback>>()
    private var lastControllers: List<MediaController> = emptyList()

    /** Session tokens a player had when it was hidden (this process only): a new token brings it back. */
    private val hiddenTokens = mutableMapOf<String, MutableSet<MediaSession.Token>>()
    /** When each player was hidden, to ignore the "still playing" report right after "pause and hide". */
    private val hiddenAt = mutableMapOf<String, Long>()
    /** Since when each package's player has been paused (for auto-hide). */
    private val pausedSince = mutableMapOf<String, Long>()
    private val autoHideCheck = Runnable { refresh() }

    private val _hiddenPackages = MutableStateFlow(PlusSettings.mediaHiddenUntilPlay(context))
    /** Players hidden until they play again. */
    val hiddenPackages: StateFlow<Set<String>> = _hiddenPackages.asStateFlow()

    /** Told which packages are playing, and which are playing or between states. */
    var playbackListener: ((playing: Set<String>, busy: Set<String>) -> Unit)? = null
        set(value) {
            field = value
            reportPlayback()
        }

    private fun reportPlayback() {
        val listener = playbackListener ?: return
        fun packagesIn(states: Set<Int>) = lastControllers
            .filter { it.playbackState?.state in states }
            .mapNotNullTo(mutableSetOf()) { it.packageName }
        listener(packagesIn(setOf(PlaybackState.STATE_PLAYING)), packagesIn(BUSY_STATES))
    }

    // Kept after every property the first refresh() touches, so they're set up before it runs.
    init {
        try {
            val component = ComponentName(context, NotificationCollector::class.java)
            sessionManager.addOnActiveSessionsChangedListener(sessionsListener, component, mainHandler)
            // Bug 1: only set to true after the call succeeds
            listenerRegistered = true
            refresh()
        } catch (_: SecurityException) {}
    }

    /** Hides this player until it plays again. If it's playing, it's paused first. */
    fun hide(packageName: String) {
        if (packageName.isBlank()) return
        val controllers = lastControllers.filter { it.packageName == packageName }
        controllers.forEach { c ->
            if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls?.pause()
        }
        hiddenTokens[packageName] = controllers.map { it.sessionToken }.toMutableSet()
        hiddenAt[packageName] = System.currentTimeMillis()
        setHidden(packageName, true)
        trackBestController(lastControllers)
    }

    /** Undo for [hide], and "show again" in Settings. */
    fun unhide(packageName: String) {
        hiddenTokens.remove(packageName)
        hiddenAt.remove(packageName)
        pausedSince.remove(packageName)
        setHidden(packageName, false)
        trackBestController(lastControllers)
    }

    /** Never show a card for this app (Settings -> Plus -> Media lists them). */
    fun alwaysHide(packageName: String) {
        if (packageName.isBlank()) return
        lastControllers.filter { it.packageName == packageName }.forEach { c ->
            if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls?.pause()
        }
        PlusSettings.setMediaAlwaysHidden(context, packageName, true)
        trackBestController(lastControllers)
    }

    private fun setHidden(packageName: String, hidden: Boolean) {
        PlusSettings.setMediaHiddenUntilPlay(context, packageName, hidden)
        _hiddenPackages.value = PlusSettings.mediaHiddenUntilPlay(context)
    }

    /** Keeps a callback on every session, so playback changes of players we don't show are seen too. */
    private fun syncTracked(controllers: List<MediaController>) {
        val live = controllers.associateBy { it.sessionToken }
        tracked.keys.filter { it !in live }.forEach { token ->
            tracked.remove(token)?.let { (c, cb) -> c.unregisterCallback(cb) }
        }
        live.forEach { (token, controller) ->
            if (token in tracked) return@forEach
            val cb = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) =
                    trackBestController(lastControllers, changed = controller.sessionToken)
            }
            controller.registerCallback(cb, mainHandler)
            tracked[token] = controller to cb
        }
    }

    /** Applies the "comes back" rules and auto-hide; returns the players that may get a card. */
    private fun visibleControllers(controllers: List<MediaController>): List<MediaController> {
        val now = System.currentTimeMillis()
        val always = PlusSettings.mediaAlwaysHidden(context)
        val autoHideMs = PlusSettings.mediaAutoHideMinutes(context) * 60_000L
        // Read fresh: Settings can show a player again by editing the preference directly.
        var hidden = PlusSettings.mediaHiddenUntilPlay(context).also { _hiddenPackages.value = it }
        var nextCheck = Long.MAX_VALUE

        controllers.groupBy { it.packageName ?: "" }.forEach { (pkg, list) ->
            if (pkg.isBlank()) return@forEach
            val playing = list.any { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            if (pkg in hidden) {
                // A hidden player's pause time doesn't count: once it's back, auto-hide starts over.
                pausedSince.remove(pkg)
                val justHidden = now - (hiddenAt[pkg] ?: 0L) < HIDE_GRACE_MS
                val knownTokens = hiddenTokens[pkg]
                val newSession = knownTokens != null && list.any { it.sessionToken !in knownTokens }
                if ((playing && !justHidden) || newSession) {
                    hiddenTokens.remove(pkg); hiddenAt.remove(pkg)
                    setHidden(pkg, false)
                    hidden = _hiddenPackages.value
                }
            }
            if (playing) {
                pausedSince.remove(pkg)
            } else if (pkg !in hidden && pkg !in always) {
                val since = pausedSince.getOrPut(pkg) { now }
                if (autoHideMs > 0) {
                    val due = since + autoHideMs
                    if (now >= due) {
                        hiddenTokens[pkg] = list.map { it.sessionToken }.toMutableSet()
                        setHidden(pkg, true)
                        hidden = _hiddenPackages.value
                    } else {
                        nextCheck = minOf(nextCheck, due)
                    }
                }
            }
        }
        pausedSince.keys.retainAll(controllers.mapNotNull { it.packageName }.toSet())

        mainHandler.removeCallbacks(autoHideCheck)
        if (nextCheck != Long.MAX_VALUE) mainHandler.postDelayed(autoHideCheck, nextCheck - now + 500L)

        return controllers.filter { val p = it.packageName ?: ""; p !in hidden && p !in always }
    }

    /**
     * [changed] is the session whose playback just changed, if that's why we're here: when it
     * isn't the shown one and the shown one stays, the card needn't be rebuilt (art decode etc.).
     */
    private fun trackBestController(controllers: List<MediaController>?, changed: MediaSession.Token? = null) {
        val all = controllers.orEmpty()
        lastControllers = all
        syncTracked(all)
        reportPlayback()
        val visible = visibleControllers(all)
        val best = visible.firstOrNull {
            it.playbackState?.state == PlaybackState.STATE_PLAYING
        } ?: visible.firstOrNull()

        // Bug 2: skip emission entirely when both sides are already null. Only with no shown
        // controller left: one with no metadata yet must still be let go (hidden or gone), or
        // its next metadata would bring its card back.
        if (best == null && activeController == null && _media.value == null) return

        val sameShown = best?.sessionToken == activeController?.sessionToken
        if (!sameShown) {
            activeController?.unregisterCallback(controllerCallback)
            activeController = best
            activeController?.registerCallback(controllerCallback, mainHandler)
        }
        if (sameShown && changed != null && best != null && changed != best.sessionToken) return
        updateFromController(best)
    }

    private fun updateFromActive() = updateFromController(activeController)

    private fun stableArt(art: Bitmap?): Bitmap? {
        val old = lastArt
        if (art != null && old != null && old !== art && !old.isRecycled &&
            runCatching { art.sameAs(old) }.getOrDefault(false)
        ) return old
        lastArt = art
        return art
    }

    /** The decoded art for [uri] if ready; else starts the decode and shows the card again once done. */
    private fun artFromUri(uri: String): Bitmap? {
        if (uri == uriArtKey) return uriArtBitmap
        if (uri == uriArtPending && uriArtJob?.isActive == true) return null
        uriArtJob?.cancel()
        uriArtPending = uri
        uriArtJob = scope.launch {
            val bitmap = withContext(Dispatchers.IO) { decodeScaled(uri) }
            uriArtKey = uri
            uriArtBitmap = bitmap
            uriArtPending = null
            updateFromActive()
        }
        return null
    }

    /** Decodes [uri] to about the size the system gives session art (320 dp), not full size. */
    private fun decodeScaled(uri: String): Bitmap? = try {
        val parsed = android.net.Uri.parse(uri)
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(parsed)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val target = (320 * context.resources.displayMetrics.density).toInt().coerceAtLeast(256)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= target && bounds.outHeight / (sample * 2) >= target) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        resolver.openInputStream(parsed)?.use { BitmapFactory.decodeStream(it, null, opts) }
    } catch (_: Exception) {
        null
    }

    /**
     * A session reports its position as of its last state change (often the start of the song),
     * with the time of that report. Both go to the card, which counts on from that time, as the
     * system's own player does. Not carried forward here: then every re-read (shade open,
     * metadata-only callbacks) would make a new, unequal state and redraw the card.
     */
    private fun positionOf(state: PlaybackState?, duration: Long): Long {
        state ?: return 0L
        val pos = state.position
        return if (duration > 0L) pos.coerceIn(0L, duration) else pos.coerceAtLeast(0L)
    }

    private fun updateFromController(controller: MediaController?) {
        _extrasTick.value++
        val meta = controller?.metadata
        if (meta == null) {
            _media.value = null
            return
        }
        val bitmapArt = meta.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
        val artUriStr = meta.getString(MediaMetadata.METADATA_KEY_ART_URI)
            ?: meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
        val finalArt = stableArt(bitmapArt)
            ?: if (!artUriStr.isNullOrBlank()) artFromUri(artUriStr) else null
        val playback = controller.playbackState
        val duration = meta.getLong(MediaMetadata.METADATA_KEY_DURATION)

        _media.value = MediaState(
            title = meta.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "",
            artist = meta.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: "",
            album = meta.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: "",
            albumArt = finalArt,
            isPlaying = playback?.state == PlaybackState.STATE_PLAYING,
            packageName = controller.packageName ?: "",
            duration = duration,
            position = positionOf(playback, duration),
            positionAt = playback?.lastPositionUpdateTime?.takeIf { it > 0L } ?: 0L,
            speed = playback?.playbackSpeed?.takeIf { it > 0f } ?: 1f,
            sessionActivity = controller.sessionActivity,
        )
    }
}
