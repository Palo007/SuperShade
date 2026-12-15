package com.supershade.ui.shade

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.supershade.domain.media.MediaState
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * The playing position, ticking once a second inside the card that shows it. The view model used
 * to tick it in the shared shade state, which redrew the whole shade every second while music
 * played. Re-seeded whenever the player reports a new position or play state.
 *
 * Read it in the composable that draws the bar and the time (not at the top of a card), so the
 * tick redraws only those.
 */
@Composable
fun rememberLivePosition(media: MediaState): Long {
    val speed = media.speed.takeIf { it > 0f } ?: 1f
    // The player's report time, or "now" when it gave none: from there the track moves at [speed].
    val start = remember(media.position, media.positionAt) {
        media.positionAt.takeIf { it > 0L && it <= SystemClock.elapsedRealtime() } ?: SystemClock.elapsedRealtime()
    }
    val base = media.position
    fun trackNow(): Long {
        if (!media.isPlaying) return base
        val now = base + ((SystemClock.elapsedRealtime() - start) * speed).toLong()
        return if (media.duration > 0L) now.coerceIn(0L, media.duration) else now
    }
    var position by remember(media.position, media.positionAt, media.isPlaying, media.duration, media.speed) { mutableLongStateOf(trackNow()) }
    LaunchedEffect(media.position, media.positionAt, media.isPlaying, media.duration, media.speed) {
        if (!media.isPlaying || media.duration <= 0L) return@LaunchedEffect
        position = trackNow()
        while (isActive) {
            // On the next whole second of the track, so the time text turns over when it should.
            delay(((1_000L - trackNow().mod(1_000L)) / speed).toLong().coerceAtLeast(16L))
            position = trackNow().coerceAtMost(media.duration)
        }
    }
    return position
}

/**
 * A seek bar's drag. While dragging the bar follows the finger; after release it stays on the
 * chosen spot until the player reports its new position (or 2 s pass), instead of jumping back to
 * the old position for a moment.
 */
@Stable
class SeekDrag {
    var dragging by mutableStateOf(false)
    /** 0..1 along the bar. */
    var fraction by mutableFloatStateOf(0f)
    internal var held by mutableStateOf(false)

    /** Show [fraction] instead of the live position. */
    val active: Boolean get() = dragging || held

    /** The finger lifted and the seek was sent. */
    fun release() {
        dragging = false
        held = true
    }
}

@Composable
fun rememberSeekDrag(media: MediaState): SeekDrag {
    val drag = remember { SeekDrag() }
    // The player's next report ends the hold.
    LaunchedEffect(media.position, media.positionAt, media.isPlaying, media.duration) { drag.held = false }
    LaunchedEffect(drag.held) {
        if (drag.held) {
            delay(2_000L)
            drag.held = false
        }
    }
    return drag
}
