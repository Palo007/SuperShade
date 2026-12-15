package com.supershade.plus

import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Speaker
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.supershade.domain.media.MediaState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * The media output panel, shown inside the shade instead of sending you to Settings: what's
 * playing with its controls, the media volume, and where the sound is going. The buttons that used
 * to open the system's output panel ([show]) open this; they fall back to the system's where there
 * is no shade to show it in (a pop-up).
 */
object MediaOutputPanel {
    internal val visible = kotlinx.coroutines.flow.MutableStateFlow(false)

    @Volatile internal var hosted = false

    /** The app whose output the panel shows and switches (the playing app, else none). */
    @Volatile internal var packageName: String? = null

    /**
     * Shows the panel for [pkg]'s media. False when no shade is there to show it in; the caller
     * opens the system's instead.
     */
    fun show(pkg: String? = null): Boolean {
        if (!hosted) return false
        packageName = pkg
        visible.value = true
        return true
    }

    fun hide() {
        visible.value = false
    }
}

internal data class OutputDevice(
    val name: String,
    val kind: Kind,
    val active: Boolean,
    /** The media router's id: set when the output can be switched to from here (Shizuku). */
    val routeId: String? = null,
) {
    enum class Kind { SPEAKER, WIRED, BLUETOOTH, USB, HDMI }
}

internal object MediaOutputs {
    fun volume(context: Context): Float {
        val am = context.getSystemService(AudioManager::class.java) ?: return 0f
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (max <= 0) return 0f
        return (am.getStreamVolume(AudioManager.STREAM_MUSIC) / max.toFloat()).coerceIn(0f, 1f)
    }

    fun setVolume(context: Context, fraction: Float) {
        val am = context.getSystemService(AudioManager::class.java) ?: return
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (max <= 0) return
        val target = (fraction.coerceIn(0f, 1f) * max).roundToInt()
        am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
    }

    fun read(context: Context): List<OutputDevice> {
        val am = context.getSystemService(AudioManager::class.java) ?: return emptyList()
        val raw = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val seen = LinkedHashMap<Pair<String, OutputDevice.Kind>, OutputDevice.Kind>()
        for (info in raw) {
            val (kind, fallbackName) = when (info.type) {
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> OutputDevice.Kind.SPEAKER to "Phone speaker"
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_LINE_ANALOG,
                AudioDeviceInfo.TYPE_LINE_DIGITAL,
                AudioDeviceInfo.TYPE_AUX_LINE -> OutputDevice.Kind.WIRED to "Wired headphones"
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_HEARING_AID,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_BLE_BROADCAST -> OutputDevice.Kind.BLUETOOTH to "Bluetooth"
                AudioDeviceInfo.TYPE_USB_DEVICE,
                AudioDeviceInfo.TYPE_USB_ACCESSORY,
                AudioDeviceInfo.TYPE_USB_HEADSET -> OutputDevice.Kind.USB to "USB audio"
                AudioDeviceInfo.TYPE_HDMI,
                AudioDeviceInfo.TYPE_HDMI_ARC,
                AudioDeviceInfo.TYPE_HDMI_EARC,
                AudioDeviceInfo.TYPE_DOCK,
                AudioDeviceInfo.TYPE_DOCK_ANALOG -> OutputDevice.Kind.HDMI to "HDMI"
                else -> continue
            }
            val name = if (kind == OutputDevice.Kind.SPEAKER) {
                fallbackName
            } else {
                info.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackName
            }
            seen.putIfAbsent(name to kind, kind)
        }
        if (seen.isEmpty()) return emptyList()
        val entries = seen.entries.toList()
        val activeIndex = entries.indexOfFirst { it.value != OutputDevice.Kind.SPEAKER }.let {
            if (it >= 0) it else 0
        }
        return entries.mapIndexed { index, (key, kind) ->
            OutputDevice(name = key.first, kind = kind, active = index == activeIndex)
        }
    }
}

/** The outputs from the media router (through Shizuku), which can be switched to; null without it. */
private fun fromRouter(list: List<com.supershade.shizuku.StatusBarGovernor.AudioOutput>?): List<OutputDevice>? =
    list?.takeIf { it.isNotEmpty() }?.map { out ->
        val kind = when {
            out.isSpeaker -> OutputDevice.Kind.SPEAKER
            out.isBluetooth -> OutputDevice.Kind.BLUETOOTH
            out.type == com.supershade.shizuku.StatusBarGovernor.AudioOutput.TYPE_WIRED_HEADSET ||
                out.type == com.supershade.shizuku.StatusBarGovernor.AudioOutput.TYPE_WIRED_HEADPHONES -> OutputDevice.Kind.WIRED
            else -> OutputDevice.Kind.HDMI
        }
        OutputDevice(
            name = if (out.isSpeaker) "Phone speaker" else out.name,
            kind = kind,
            active = out.selected,
            routeId = out.id,
        )
    }

/** The system's own output picker, for switching the output (Android keeps that to its own panel). */
private fun openSystemOutputPicker(context: Context, pkg: String?) {
    val intents = listOf(
        Intent("com.android.settings.panel.action.MEDIA_OUTPUT").apply {
            putExtra("com.android.settings.panel.extra.PACKAGE_NAME", pkg ?: context.packageName)
        },
        Intent("com.samsung.android.app.soundalive.action.MEDIA_OUTPUT"),
        Intent(Settings.ACTION_SOUND_SETTINGS),
    )
    for (intent in intents) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
            return
        } catch (_: Exception) {}
    }
}

/**
 * Hosts the panel over the shade. [onLeftShade] is called when the system's picker is opened, so
 * the shade can close.
 */
@Composable
fun MediaOutputHost(
    media: MediaState?,
    onPlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onLeftShade: () -> Unit,
) {
    val shown by MediaOutputPanel.visible.collectAsState()
    DisposableEffect(Unit) {
        MediaOutputPanel.hosted = true
        onDispose {
            MediaOutputPanel.hosted = false
            MediaOutputPanel.visible.value = false
        }
    }
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = shown,
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(160)),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { MediaOutputPanel.hide() }
            )
        }
        AnimatedVisibility(
            visible = shown,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(spring(Spring.DampingRatioNoBouncy, 380f)) { it } + fadeIn(tween(180)),
            exit = slideOutVertically(tween(220)) { it } + fadeOut(tween(150)),
        ) {
            MediaOutputCard(
                media = media,
                onPlayPause = onPlayPause,
                onSkipNext = onSkipNext,
                onSkipPrevious = onSkipPrevious,
                onSystemPicker = {
                    MediaOutputPanel.hide()
                    onLeftShade()
                },
            )
        }
    }
}

@Composable
private fun MediaOutputCard(
    media: MediaState?,
    onPlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSystemPicker: () -> Unit,
) {
    val context = LocalContext.current
    val governor: com.supershade.shizuku.StatusBarGovernor = org.koin.compose.koinInject()
    val haptics = com.supershade.haptics.LocalSuperHaptics.current ?: remember(context) { com.supershade.haptics.SuperHaptics(context) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val pkg = media?.packageName ?: MediaOutputPanel.packageName
    var outputs by remember { mutableStateOf<List<OutputDevice>>(emptyList()) }
    var volume by remember { mutableStateOf(MediaOutputs.volume(context)) }
    var dragging by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }
    // The outputs and the volume are read again while the panel is up (the volume keys change it too).
    // With Shizuku the media router says where this app really plays, and lets it switch.
    LaunchedEffect(pkg, refresh) {
        var tick = 0
        while (true) {
            if (tick % 4 == 0) {
                outputs = (pkg?.let { fromRouter(governor.listAudioOutputs(it)) }) ?: MediaOutputs.read(context)
            }
            if (!dragging) volume = MediaOutputs.volume(context)
            tick++
            delay(600L)
        }
    }
    fun pick(device: OutputDevice) {
        val id = device.routeId
        if (device.active || id == null || pkg == null) return
        haptics.tileToggleOn()
        scope.launch {
            if (governor.selectAudioOutput(pkg, id)) {
                delay(700L)
                refresh++
            } else {
                openSystemOutputPicker(context, pkg)
                onSystemPicker()
            }
        }
    }

    Column(
        modifier = Modifier
            .navigationBarsPadding()
            .padding(12.dp)
            .widthIn(max = 520.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(32.dp))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f))
            // Taps on the card itself don't close it.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {})
            .padding(horizontal = 20.dp, vertical = 14.dp)
            .animateContentSize(spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow)),
    ) {
        Box(
            Modifier
                .align(Alignment.CenterHorizontally)
                .size(width = 36.dp, height = 4.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f))
        )
        Spacer(Modifier.height(16.dp))

        // Now playing
        if (media != null) {
            Row(
                modifier = Modifier.staggerIn(0, 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                val art = media.albumArt
                // Kept per bitmap: the card recomposes on every volume change.
                val artImage = remember(art) { art?.takeIf { !it.isRecycled }?.asImageBitmap() }
                if (artImage != null) {
                    Image(
                        bitmap = artImage,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(60.dp).clip(RoundedCornerShape(18.dp)),
                    )
                } else {
                    Box(
                        Modifier.size(60.dp).clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Default.MusicNote, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(26.dp))
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        media.title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        media.artist,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth().staggerIn(1, 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TransportButton(Icons.Rounded.SkipPrevious, "Previous", 52.dp, onSkipPrevious)
                Spacer(Modifier.width(18.dp))
                TransportButton(
                    if (media.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    if (media.isPlaying) "Pause" else "Play",
                    64.dp,
                    onPlayPause,
                    filled = true,
                )
                Spacer(Modifier.width(18.dp))
                TransportButton(Icons.Rounded.SkipNext, "Next", 52.dp, onSkipNext)
            }
            Spacer(Modifier.height(10.dp))
        } else {
            Text(
                "Nothing is playing",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }

        // Volume
        Row(
            modifier = Modifier.fillMaxWidth().staggerIn(2, 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val volumeIcon = when {
                volume <= 0.001f -> Icons.AutoMirrored.Filled.VolumeOff
                volume < 0.5f -> Icons.AutoMirrored.Filled.VolumeDown
                else -> Icons.AutoMirrored.Filled.VolumeUp
            }
            Icon(volumeIcon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(24.dp))
            VolumeBar(
                fraction = volume,
                onChange = {
                    volume = it
                    MediaOutputs.setVolume(context, it)
                },
                onDragging = { dragging = it },
                modifier = Modifier.weight(1f),
            )
            Text(
                "${(volume * 100).roundToInt()}%",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.width(44.dp),
            )
        }

        // Outputs
        if (outputs.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Text(
                "Playing on",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, bottom = 8.dp).staggerIn(3, 10.dp),
            )
            Column(
                modifier = Modifier.staggerIn(4, 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (device in outputs) {
                    OutputRow(device, playing = media?.isPlaying == true, onClick = { pick(device) })
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Box(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.8f))
                .squeezeClick {
                    openSystemOutputPicker(context, pkg)
                    onSystemPicker()
                }
                .padding(horizontal = 18.dp, vertical = 9.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "Switch output",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun TransportButton(icon: ImageVector, label: String, size: androidx.compose.ui.unit.Dp, onClick: () -> Unit, filled: Boolean = false) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(if (filled) MaterialTheme.colorScheme.primary else Color.Transparent)
            .squeezeClick(onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = if (filled) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(size * 0.55f),
        )
    }
}

/** A volume bar to drag or tap, filling in smoothly. */
@Composable
private fun VolumeBar(
    fraction: Float,
    onChange: (Float) -> Unit,
    onDragging: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestChange by rememberUpdatedState(onChange)
    val latestDragging by rememberUpdatedState(onDragging)
    val shown by animateFloatAsState(
        targetValue = fraction.coerceIn(0f, 1f),
        animationSpec = spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMedium),
        label = "volumeFill",
    )
    Box(
        modifier
            .height(44.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f))
            .pointerInput(Unit) {
                detectTapGestures { offset -> latestChange((offset.x / size.width).coerceIn(0f, 1f)) }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { latestDragging(true) },
                    onDragEnd = { latestDragging(false) },
                    onDragCancel = { latestDragging(false) },
                ) { change, _ ->
                    change.consume()
                    latestChange((change.position.x / size.width).coerceIn(0f, 1f))
                }
            }
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(shown)
                .background(MaterialTheme.colorScheme.primary)
        )
    }
}

@Composable
private fun OutputRow(device: OutputDevice, playing: Boolean, onClick: () -> Unit) {
    val bg by animateColorAsState(
        if (device.active) MaterialTheme.colorScheme.primary.copy(alpha = 0.20f)
        else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f),
        tween(260),
        label = "outputBg",
    )
    val icon = when (device.kind) {
        OutputDevice.Kind.SPEAKER -> Icons.Outlined.Speaker
        OutputDevice.Kind.WIRED -> Icons.Default.Headphones
        OutputDevice.Kind.BLUETOOTH -> Icons.Default.Bluetooth
        OutputDevice.Kind.USB -> Icons.Outlined.Devices
        OutputDevice.Kind.HDMI -> Icons.Default.Cast
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(bg)
            .then(if (device.routeId != null && !device.active) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(if (device.active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (device.active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(20.dp),
            )
        }
        Column(Modifier.weight(1f)) {
            Text(
                device.name,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                when {
                    device.active -> "Playing here"
                    device.routeId != null -> "Tap to play here"
                    else -> "Connected"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (device.active) EqualizerBars(animate = playing, color = MaterialTheme.colorScheme.primary)
    }
}

/** Three little bars that dance while the music plays. */
@Composable
private fun EqualizerBars(animate: Boolean, color: Color) {
    val transition = rememberInfiniteTransition(label = "equalizer")
    val periods = intArrayOf(520, 680, 600)
    Row(
        modifier = Modifier.height(18.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        for (i in 0 until 3) {
            val level by transition.animateFloat(
                initialValue = 0.3f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(tween(periods[i], easing = FastOutSlowInEasing), RepeatMode.Reverse),
                label = "bar$i",
            )
            Box(
                Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .graphicsLayer {
                        scaleY = if (animate) level else 0.35f
                        transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f)
                    }
                    .clip(CircleShape)
                    .background(color)
            )
        }
    }
}
