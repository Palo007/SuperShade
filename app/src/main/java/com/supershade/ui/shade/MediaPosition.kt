package com.supershade.ui.shade

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.supershade.domain.media.MediaState
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * The playing position, ticking once a second inside the card that shows it. The view model used
 * to tick it in the shared shade state, which redrew the whole shade every second while music
 * played. Re-seeded whenever the player reports a new position or play state.
 */
@Composable
fun rememberLivePosition(media: MediaState): Long {
    var position by remember(media.position, media.isPlaying, media.duration) { mutableLongStateOf(media.position) }
    LaunchedEffect(media.position, media.isPlaying, media.duration) {
        if (!media.isPlaying || media.duration <= 0L) return@LaunchedEffect
        val base = media.position
        val start = SystemClock.elapsedRealtime()
        while (isActive) {
            delay(1_000L)
            position = (base + SystemClock.elapsedRealtime() - start).coerceAtMost(media.duration)
        }
    }
    return position
}
