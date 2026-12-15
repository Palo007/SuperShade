package com.supershade.domain.media

import android.graphics.Bitmap

data class MediaState(
    val title: String,
    val artist: String,
    val album: String = "",
    val albumArt: Bitmap?,
    val isPlaying: Boolean,
    val packageName: String,
    val duration: Long = 0L,
    val position: Long = 0L,
    /** SystemClock.elapsedRealtime() when [position] was true (0 = unknown); a playing card counts on from it. */
    val positionAt: Long = 0L,
    /** Playback speed (1 = normal), so the card's own tick keeps pace at 1.5x or 2x. */
    val speed: Float = 1f,
    val isRecording: Boolean = false,
    val customPlayPauseAction: (() -> Unit)? = null,
    val customStopAction: (() -> Unit)? = null,
    /** The player's own "open me" intent (MediaSession sessionActivity), as the system shade uses. */
    val sessionActivity: android.app.PendingIntent? = null,
)
