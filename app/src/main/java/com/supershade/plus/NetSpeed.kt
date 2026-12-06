package com.supershade.plus

import android.net.TrafficStats
import android.os.SystemClock
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import com.supershade.ui.theme.ShadeTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

/**
 * Network speed for the shade's header, measured from the phone's traffic counters.
 *
 * Kept for the whole app process, not per shade: the last reading is on screen from the shade's
 * first frame, and a fresh one follows a moment later. The line always takes the same room, so a
 * reading arriving never moves the rest of the shade (it used to pop in after a second and push
 * everything below it down, mid-pull).
 */
object NetSpeedMeter {
    /** Download and upload, in bytes per second. */
    val speed = MutableStateFlow(0L to 0L)

    private var lastRx = -1L
    private var lastTx = -1L
    private var lastAt = 0L

    /** Measures while the shade shows it: first after [FIRST_MS], then every second. */
    suspend fun run() {
        sample(maxAgeMs = 5_000L)
        delay(FIRST_MS)
        while (true) {
            sample(maxAgeMs = Long.MAX_VALUE)
            delay(1_000L)
        }
    }

    private suspend fun sample(maxAgeMs: Long) = withContext(Dispatchers.Default) {
        val now = SystemClock.elapsedRealtime()
        val rx = TrafficStats.getTotalRxBytes()
        val tx = TrafficStats.getTotalTxBytes()
        val elapsed = now - lastAt
        if (lastAt > 0L && elapsed in 100L..maxAgeMs && rx >= lastRx && tx >= lastTx && rx > 0 && tx > 0) {
            speed.value = (rx - lastRx) * 1_000L / elapsed to (tx - lastTx) * 1_000L / elapsed
        }
        lastRx = rx
        lastTx = tx
        lastAt = now
    }

    private const val FIRST_MS = 300L
}

private fun formatNetSpeed(bytesPerSec: Long): String = when {
    bytesPerSec < 1_024L -> "$bytesPerSec B/s"
    bytesPerSec < 1_048_576L -> "${bytesPerSec / 1_024} KB/s"
    else -> "%.1f MB/s".format(bytesPerSec / 1_048_576.0)
}

/**
 * The header's network speed line. Its own small composable, so a new reading redraws only this
 * line and not the whole header.
 */
@Composable
fun NetSpeedText(shadeTheme: ShadeTheme, color: Color, modifier: Modifier = Modifier) {
    LaunchedEffect(Unit) { NetSpeedMeter.run() }
    val speed by NetSpeedMeter.speed.collectAsState()
    val down = formatNetSpeed(speed.first)
    val up = formatNetSpeed(speed.second)
    val text = when (shadeTheme) {
        is ShadeTheme.Cyberpunk -> "[NET // RX:$down TX:$up]"
        is ShadeTheme.Nothing -> "NET • D:$down • U:$up"
        else -> "↓ $down  ↑ $up"
    }
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.copy(
            fontFamily = if (shadeTheme is ShadeTheme.Cyberpunk) FontFamily.Monospace else null,
            letterSpacing = if (shadeTheme is ShadeTheme.Nothing) 0.8.sp else 0.sp,
            fontSize = if (shadeTheme is ShadeTheme.Cyberpunk) 10.sp else 11.sp,
        ),
        color = color,
        maxLines = 1,
        modifier = modifier,
    )
}
