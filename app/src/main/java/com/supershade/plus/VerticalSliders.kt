package com.supershade.plus

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.MusicOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.supershade.domain.audio.AudioRepository
import com.supershade.haptics.LocalSuperHaptics
import com.supershade.haptics.SuperHaptics
import kotlin.math.roundToInt

// ====================================================================================
// One UI 8.5 "vertical sliders" (Settings → Plus → Vertical sliders): brightness and media
// volume as two tall sliders, side by side, left of the wide Wi-Fi / Bluetooth cards.
// ====================================================================================

/** The two tall sliders, brightness then volume, filling [modifier]'s height. */
@Composable
fun VerticalSliderPair(
    brightness: Int,
    onBrightnessChange: (Int) -> Unit,
    onOpenVolumeMixer: () -> Unit,
    onLeftShade: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier.fillMaxHeight(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        VerticalBrightness(brightness, onBrightnessChange, onLeftShade, Modifier.fillMaxHeight())
        VerticalVolume(onOpenVolumeMixer, Modifier.fillMaxHeight())
    }
}

@Composable
private fun VerticalBrightness(
    brightness: Int,
    onChange: (Int) -> Unit,
    onLeftShade: () -> Unit,
    modifier: Modifier,
) {
    val ctx = LocalContext.current
    var auto by remember { mutableStateOf(isAutoBrightness(ctx)) }
    val position = com.supershade.ui.shade.rememberBrightnessPosition(brightness)
    TallSlider(
        fraction = position.fraction,
        onFraction = { f -> onChange(position.moveTo(f)) },
        onDraggingChange = { position.dragging = it },
        icon = if (auto) Icons.Default.BrightnessAuto else Icons.Default.LightMode,
        description = "Brightness",
        steps = 20,
        modifier = modifier,
        onIconClick = {
            // The icon switches auto-brightness, as on the stock panel.
            if (Settings.System.canWrite(ctx)) {
                try {
                    Settings.System.putInt(
                        ctx.contentResolver,
                        Settings.System.SCREEN_BRIGHTNESS_MODE,
                        if (auto) Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                        else Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC,
                    )
                    auto = !auto
                } catch (_: Throwable) {}
            } else {
                try {
                    ctx.startActivity(
                        Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${ctx.packageName}"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    onLeftShade()
                } catch (_: Throwable) {}
            }
        },
    )
}

@Composable
private fun VerticalVolume(onOpenMixer: () -> Unit, modifier: Modifier) {
    val ctx = LocalContext.current
    val audio = remember(ctx) { ctx.getSystemService(AudioManager::class.java) }
    val maxVol = remember(audio) {
        try { audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15 } catch (_: Throwable) { 15 }
    }.coerceAtLeast(1)
    var volume by remember {
        mutableIntStateOf(try { audio?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0 } catch (_: Throwable) { 0 })
    }
    var lastNonZero by remember { mutableIntStateOf((maxVol / 2).coerceAtLeast(1)) }
    var dragging by remember { mutableStateOf(false) }
    val repo = remember(ctx) { AudioRepository(ctx) }
    LaunchedEffect(repo) {
        repo.musicVolume.collect { vs ->
            if (!dragging) {
                volume = vs.current
                if (vs.current > 0) lastNonZero = vs.current
            }
        }
    }

    fun setVolume(v: Int) {
        val clamped = v.coerceIn(0, maxVol)
        volume = clamped
        if (clamped > 0) lastNonZero = clamped
        try { audio?.setStreamVolume(AudioManager.STREAM_MUSIC, clamped, 0) } catch (_: Throwable) {}
    }

    TallSlider(
        fraction = volume / maxVol.toFloat(),
        onFraction = { f ->
            val v = (f * maxVol).roundToInt()
            if (v != volume) setVolume(v)
        },
        onDraggingChange = { dragging = it },
        icon = if (volume == 0) Icons.Default.MusicOff else Icons.Default.MusicNote,
        description = "Media volume",
        steps = maxVol,
        modifier = modifier,
        // Tap the icon to mute or unmute; hold it for the volume mixer.
        onIconClick = { setVolume(if (volume == 0) lastNonZero else 0) },
        onIconLongClick = onOpenMixer,
    )
}

/**
 * A tall pill slider: the fill rises from a round cap at the bottom (holding the icon) to the
 * top. Tap or drag anywhere on it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TallSlider(
    fraction: Float,
    onFraction: (Float) -> Unit,
    onDraggingChange: (Boolean) -> Unit,
    icon: ImageVector,
    description: String,
    steps: Int,
    modifier: Modifier = Modifier,
    thickness: Dp = 72.dp,
    onIconClick: () -> Unit = {},
    onIconLongClick: (() -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val haptics = LocalSuperHaptics.current ?: remember(ctx) { SuperHaptics(ctx) }
    val onFractionState by rememberUpdatedState(onFraction)
    val onDraggingState by rememberUpdatedState(onDraggingChange)
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    val fill = MaterialTheme.colorScheme.primary
    val iconTint = MaterialTheme.colorScheme.onPrimary

    var value by remember { mutableFloatStateOf(fraction.coerceIn(0f, 1f)) }
    var dragging by remember { mutableStateOf(false) }
    var sizePx by remember { mutableStateOf(IntSize.Zero) }
    var lastStep by remember { mutableIntStateOf(-1) }
    LaunchedEffect(fraction) { if (!dragging) value = fraction.coerceIn(0f, 1f) }

    val shown = animateFloatAsState(
        targetValue = value,
        animationSpec = if (dragging) snap() else spring(0.85f, 500f),
        label = "tallSliderFill",
    )

    fun fractionAt(p: Offset): Float {
        val w = sizePx.width.toFloat()
        val h = sizePx.height.toFloat()
        return ((h - p.y - w / 2f) / (h - w).coerceAtLeast(1f)).coerceIn(0f, 1f)
    }

    fun update(f: Float) {
        if (f == value) return
        val atEdge = (f <= 0f && value > 0f) || (f >= 1f && value < 1f)
        value = f
        val step = (f * steps).roundToInt()
        if (atEdge) haptics.sliderBoundary()
        else if (step != lastStep) {
            lastStep = step
            haptics.sliderTick()
        }
        onFractionState(f)
    }

    Box(
        modifier = modifier
            .width(thickness)
            .clip(RoundedCornerShape(50))
            .background(track)
            .drawBehind {
                val f = shown.value.coerceIn(0f, 1f)
                val w = size.width
                val h = size.height
                val fh = w + (h - w) * f
                drawRoundRect(fill, topLeft = Offset(0f, h - fh), size = Size(w, fh), cornerRadius = CornerRadius(w / 2f))
            }
            .onSizeChanged { sizePx = it }
            .pointerInput(Unit) { detectTapGestures(onTap = { p -> update(fractionAt(p)) }) }
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { p ->
                        dragging = true
                        onDraggingState(true)
                        update(fractionAt(p))
                    },
                    onDragEnd = {
                        dragging = false
                        onDraggingState(false)
                    },
                    onDragCancel = {
                        dragging = false
                        onDraggingState(false)
                    },
                    onVerticalDrag = { change, _ ->
                        change.consume()
                        update(fractionAt(change.position))
                    },
                )
            }
            .semantics {
                contentDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(value, 0f..1f, steps)
                setProgress { target ->
                    update(target.coerceIn(0f, 1f))
                    true
                }
            },
    ) {
        Box(
            modifier = Modifier
                .size(thickness)
                .align(Alignment.BottomCenter)
                .clip(CircleShape)
                .combinedClickable(
                    role = Role.Button,
                    onClick = {
                        haptics.lightTap()
                        onIconClick()
                    },
                    onLongClick = onIconLongClick?.let { lc ->
                        {
                            haptics.sheetDetent()
                            lc()
                        }
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(26.dp))
        }
    }
}

private fun isAutoBrightness(ctx: Context): Boolean = try {
    Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE) ==
        Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
} catch (_: Throwable) {
    false
}
