package com.supershade.domain.media

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import com.supershade.plus.PlusSettings
import com.supershade.service.NotificationCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

    // Bug 1: track whether the listener was successfully registered
    private var listenerRegistered = false

    private val controllerCallback = object : MediaController.Callback() {
        // Playback changes arrive through the per-session callbacks (syncTracked), which also
        // run the hide rules; this one only follows the shown player's metadata.
        override fun onMetadataChanged(metadata: MediaMetadata?) = updateFromActive()
        override fun onSessionDestroyed() {
            activeController?.unregisterCallback(this)
            activeController = null
            _media.value = null
            refresh()
        }
    }

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        trackBestController(controllers)
    }

    fun refresh() {
        try {
            val component = ComponentName(context, NotificationCollector::class.java)
            trackBestController(sessionManager.getActiveSessions(component))
        } catch (_: SecurityException) {
            _media.value = null
        }
    }

    private companion object {
        /** After "pause and hide", the player may still report playing for a moment. */
        const val HIDE_GRACE_MS = 3_000L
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
        val visible = visibleControllers(all)
        val best = visible.firstOrNull {
            it.playbackState?.state == PlaybackState.STATE_PLAYING
        } ?: visible.firstOrNull()

        // Bug 2: skip emission entirely when both sides are already null
        if (best == null && _media.value == null) return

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

    private fun updateFromController(controller: MediaController?) {
        _extrasTick.value++
        val meta = controller?.metadata
        val newArt = meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
        val artUriStr = meta?.getString(MediaMetadata.METADATA_KEY_ART_URI)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
        val uriArt = if (newArt == null && !artUriStr.isNullOrBlank()) {
            try {
                val uri = android.net.Uri.parse(artUriStr)
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    android.graphics.BitmapFactory.decodeStream(stream)
                }
            } catch (_: Exception) { null }
        } else null
        val finalArt = newArt ?: uriArt

        _media.value = if (meta == null) null else MediaState(
            title = meta.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "",
            artist = meta.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: "",
            album = meta.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: "",
            albumArt = finalArt,
            isPlaying = controller.playbackState?.state == PlaybackState.STATE_PLAYING,
            packageName = controller.packageName ?: "",
            duration = meta.getLong(MediaMetadata.METADATA_KEY_DURATION),
            position = controller.playbackState?.position ?: 0L,
            sessionActivity = controller.sessionActivity,
        )
    }
}
