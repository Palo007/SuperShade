package com.supershade.plus

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ====================================================================================
// One UI 9 layer: a blurred, colourful backdrop inside the panel, entrance animations,
// the "in use" indicators (camera, microphone), and the active apps list with Stop.
// ====================================================================================

// ------------------------------------------------------------------ ambient backdrop

/**
 * The colour [bitmap] (the album art) leans toward, lifted so it reads as a glow rather than mud;
 * null where there's no art or it can't be read.
 */
fun albumTint(bitmap: Bitmap?): Color? {
    if (bitmap == null || bitmap.isRecycled) return null
    return try {
        val one = Bitmap.createScaledBitmap(bitmap, 1, 1, true)
        val pixel = one.getPixel(0, 0)
        if (one !== bitmap) one.recycle()
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(pixel, hsv)
        hsv[1] = hsv[1].coerceAtLeast(0.55f)
        hsv[2] = hsv[2].coerceIn(0.65f, 0.95f)
        Color(android.graphics.Color.HSVToColor(hsv))
    } catch (_: Exception) {
        null
    }
}

/**
 * Soft colour washes drifting slowly behind the panel's content, so a dark wallpaper or app behind
 * the shade still gives it a blurred, layered depth, as One UI 9's quick panel has over its
 * wallpaper. [tint] (the playing song's colour) leads when there is one, else the theme's accent.
 * The drift is read where it is drawn, so it never recomposes anything.
 */
@Composable
fun AmbientGlow(tint: Color?, modifier: Modifier = Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    val second = MaterialTheme.colorScheme.tertiary
    val lead by animateColorAsState(tint ?: accent, tween(900), label = "ambientLead")
    val drift = rememberInfiniteTransition(label = "ambientDrift")
    val t by drift.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(40000, easing = LinearEasing), RepeatMode.Reverse),
        label = "ambientT",
    )
    val stepState = remember(drift) { androidx.compose.runtime.derivedStateOf { (t * 480f).toInt() / 480f } }
    val appear = remember { Animatable(0f) }
    LaunchedEffect(Unit) { appear.animateTo(1f, tween(700, easing = FastOutSlowInEasing)) }
    Box(
        modifier
            .fillMaxSize()
            // Its own layer: the drift redraws only this, not the whole panel above it.
            .graphicsLayer()
            .drawBehind {
                val w = size.width
                val h = size.height
                val k = appear.value
                // Quantised, so the draw only changes about 12 times a second.
                val p = stepState.value
                drawRect(
                    Brush.radialGradient(
                        colors = listOf(lead.copy(alpha = 0.30f * k), Color.Transparent),
                        center = Offset(w * (0.15f + 0.30f * p), h * (0.10f + 0.06f * p)),
                        radius = w * 0.95f,
                    )
                )
                drawRect(
                    Brush.radialGradient(
                        colors = listOf(second.copy(alpha = 0.20f * k), Color.Transparent),
                        center = Offset(w * (0.95f - 0.30f * p), h * (0.45f + 0.10f * p)),
                        radius = w * 0.85f,
                    )
                )
                drawRect(
                    Brush.radialGradient(
                        colors = listOf(accent.copy(alpha = 0.16f * k), Color.Transparent),
                        center = Offset(w * (0.30f + 0.25f * p), h * (0.95f - 0.08f * p)),
                        radius = w * 0.90f,
                    )
                )
            }
    )
}

// ------------------------------------------------------------------ animation helpers

/**
 * Fades and floats this in, [index] steps after the first, when it first appears: the panel's
 * parts arrive one after another rather than all at once. Read in the layer phase.
 */
@Composable
fun Modifier.staggerIn(index: Int, distance: Dp = 18.dp): Modifier {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(40L + index.coerceAtMost(12) * 40L)
        progress.animateTo(1f, spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 260f))
    }
    val travel = with(LocalDensity.current) { distance.toPx() }
    return this.graphicsLayer {
        val p = progress.value
        alpha = p
        translationY = (1f - p) * travel
    }
}

/** A click that squeezes the thing a little while it is held, and springs back. */
@Composable
internal fun Modifier.squeezeClick(onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium),
        label = "squeeze",
    )
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clickable(interactionSource = source, indication = null, onClick = onClick)
}

// ------------------------------------------------------------------ privacy: camera and microphone in use

/** What is in use right now. */
class PrivacyState(val microphone: Boolean, val camera: Boolean) {
    val any: Boolean get() = microphone || camera
}

/**
 * Whether the microphone or a camera is in use by any app, kept up to date while this is in the
 * composition. The microphone comes from the system's recording callback, a camera from its
 * availability callback (a camera another app has open is no longer available). Neither needs a
 * permission. They say that something is in use, not which app.
 */
@Composable
fun rememberPrivacy(): PrivacyState {
    val context = LocalContext.current
    var mic by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf(false) }
    DisposableEffect(context) {
        val main = Handler(Looper.getMainLooper())
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val cameras = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        val unavailable = HashSet<String>()

        val recording = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
                mic = configs.orEmpty().any { !it.isClientSilenced }
            }
        }
        val availability = object : CameraManager.AvailabilityCallback() {
            override fun onCameraUnavailable(cameraId: String) {
                unavailable.add(cameraId)
                camera = unavailable.isNotEmpty()
            }

            override fun onCameraAvailable(cameraId: String) {
                unavailable.remove(cameraId)
                camera = unavailable.isNotEmpty()
            }
        }
        try {
            mic = audio?.activeRecordingConfigurations.orEmpty().any { !it.isClientSilenced }
            audio?.registerAudioRecordingCallback(recording, main)
        } catch (_: Exception) {}
        try {
            cameras?.registerAvailabilityCallback(availability, main)
        } catch (_: Exception) {}
        onDispose {
            try { audio?.unregisterAudioRecordingCallback(recording) } catch (_: Exception) {}
            try { cameras?.unregisterAvailabilityCallback(availability) } catch (_: Exception) {}
        }
    }
    return remember(mic, camera) { PrivacyState(mic, camera) }
}

private val PrivacyGreen = Color(0xFF34C759)

@Composable
private fun PrivacyChip(icon: ImageVector, label: String, modifier: Modifier = Modifier) {
    val pulse = rememberInfiniteTransition(label = "privacyPulse")
    val dot by pulse.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "privacyDot",
    )
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(PrivacyGreen.copy(alpha = 0.20f))
            .padding(start = 10.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier
                .size(8.dp)
                .graphicsLayer {
                    scaleX = dot
                    scaleY = dot
                    alpha = dot
                }
                .background(PrivacyGreen, CircleShape)
        )
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(16.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

// ------------------------------------------------------------------ active apps

/** An app running a foreground service. */
class ActiveApp(val packageName: String, val label: String, val icon: ImageBitmap?)

/** The apps running in the background, kept up to date, and what stopping one does. */
@Stable
class ActiveAppsState internal constructor(
    private val scope: CoroutineScope,
    private val context: Context,
    private val canRunPrivileged: () -> Boolean,
    private val shell: suspend (Array<String>) -> Boolean,
) {
    var apps by mutableStateOf<List<ActiveApp>>(emptyList())
        internal set

    /** Apps being stopped right now. */
    var stopping by mutableStateOf<Set<String>>(emptySet())
        private set

    internal val described = HashMap<String, ActiveApp?>()

    /** Whether Stop ends an app in one tap (with Shizuku); otherwise it opens the app's settings. */
    val canStop: Boolean get() = canRunPrivileged()

    /** Whether [packageName] may be offered for stopping (not the shade, the system, Shizuku, the keyboard or home). */
    fun canStopApp(packageName: String): Boolean = !ActiveApps.hidden(context, packageName)

    /**
     * Stops [packageName]: force-stops it where Shizuku can, else opens its app info (which has
     * Force stop) and calls [onLeftShade].
     */
    fun stop(packageName: String, onLeftShade: () -> Unit) {
        if (canRunPrivileged()) {
            stopping = stopping + packageName
            scope.launch {
                val ok = shell(arrayOf("am", "force-stop", packageName))
                if (ok) apps = apps.filter { it.packageName != packageName }
                stopping = stopping - packageName
            }
        } else {
            try {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                onLeftShade()
            } catch (_: Exception) {}
        }
    }
}

/** Lets a notification's long-press menu force-stop the app that posted it. */
class NotificationAppStopper(
    private val context: Context,
    private val apps: ActiveAppsState,
    private val onLeftShade: () -> Unit,
) {
    /** True when [packageName] can be force-stopped in one go (Shizuku is there and the app isn't protected). */
    fun canStop(packageName: String): Boolean = apps.canStop && apps.canStopApp(packageName)
    fun stop(packageName: String) = apps.stop(packageName, onLeftShade)

    /** Opens [packageName]'s app info (which has Force stop and Uninstall) and closes the shade. */
    fun openAppInfo(packageName: String) {
        try {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            onLeftShade()
        } catch (_: Exception) {}
    }
}

val LocalNotificationAppStopper = androidx.compose.runtime.compositionLocalOf<NotificationAppStopper?> { null }

private object ShellParsers {
    private val servicePkgRegex = Regex("""ServiceRecord\{[^}]*\s+u\d+\s+([a-zA-Z0-9._]+)/""")

    fun foregroundPackages(output: String): List<String> {
        val packages = LinkedHashSet<String>()
        var currentPkg: String? = null
        for (line in output.lineSequence()) {
            val match = servicePkgRegex.find(line)
            if (match != null) {
                currentPkg = match.groupValues[1]
            } else if ("isForeground=true" in line) {
                currentPkg?.let { packages.add(it) }
                currentPkg = null
            }
        }
        return packages.toList()
    }
}

private object ActiveApps {
    /** Apps that must not be offered for stopping: the shade, the system, and Shizuku (which would end this control). */
    fun hidden(context: Context, pkg: String): Boolean =
        protectedPackages(context).contains(pkg) || systemOrPersistent(context, pkg) ||
        pkg == context.packageName ||
            pkg == "android" ||
            pkg == "com.android.systemui" ||
            pkg == "moe.shizuku.privileged.api" ||
            pkg == "af.shizuku.plus.api"

    private fun systemOrPersistent(context: Context, pkg: String): Boolean = try {
        val flags = context.packageManager.getApplicationInfo(pkg, 0).flags
        flags and (android.content.pm.ApplicationInfo.FLAG_SYSTEM or android.content.pm.ApplicationInfo.FLAG_PERSISTENT) != 0
    } catch (_: Exception) {
        false
    }

    /** The current keyboard and home app: stopping those would break the phone. */
    private fun protectedPackages(context: Context): Set<String> {
        val result = HashSet<String>()
        runCatching {
            android.provider.Settings.Secure.getString(context.contentResolver, android.provider.Settings.Secure.DEFAULT_INPUT_METHOD)
                ?.substringBefore('/')?.let { result += it }
        }
        runCatching {
            val home = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME)
            context.packageManager.resolveActivity(home, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName?.let { result += it }
        }
        return result
    }

    /** The packages with a foreground service running, as the system lists them (needs Shizuku). */
    suspend fun fromShell(run: suspend (Array<String>) -> String): List<String> =
        ShellParsers.foregroundPackages(
            run(arrayOf("sh", "-c", "dumpsys activity services | grep -E 'ServiceRecord\\{|isForeground=true'"))
        )

    /** The named, iconed apps for [packages]; those the shade can't name (not visible to it) are left out. */
    fun describe(state: ActiveAppsState, context: Context, packages: Collection<String>): List<ActiveApp> {
        val pm = context.packageManager
        val result = ArrayList<ActiveApp>()
        for (pkg in packages) {
            if (hidden(context, pkg)) continue
            val known = state.described.getOrPut(pkg) {
                try {
                    val label = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                    val icon = try {
                        pm.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap()
                    } catch (_: Exception) {
                        null
                    }
                    ActiveApp(pkg, label, icon)
                } catch (_: Exception) {
                    null
                }
            }
            if (known != null) result += known
        }
        return result.sortedBy { it.label.lowercase() }
    }
}

/**
 * The active apps, refreshed every few seconds while this is in the composition. [foregroundPackages]
 * is what the notifications say is running; with Shizuku ([canRunPrivileged]) the system's own list
 * ([shellOutput]) is added. [shell] runs the stop.
 */
/** The last active apps list, kept for the next time the shade opens. */
private var lastActiveApps: List<ActiveApp> = emptyList()

@Composable
fun rememberActiveApps(
    foregroundPackages: () -> List<String>,
    canRunPrivileged: () -> Boolean,
    shellOutput: suspend (Array<String>) -> String,
    shell: suspend (Array<String>) -> Boolean,
    enabled: Boolean = true,
): ActiveAppsState {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Starts with the last list seen, so the button is there from the shade's first frame.
    val state = remember {
        ActiveAppsState(scope, context, canRunPrivileged, shell).also { if (enabled) it.apps = lastActiveApps }
    }
    LaunchedEffect(state, enabled) {
        if (!enabled) {
            state.apps = emptyList()
            return@LaunchedEffect
        }
        // First pass at once, without the system query: what the notifications say, plus the list
        // saved last time (kept across restarts). The strip under the header then appears while
        // the shade is still opening; after a restart it used to pop in ~1 s later and push the
        // whole list down.
        val prefs = context.getSharedPreferences("plus_active_apps", Context.MODE_PRIVATE)
        if (state.apps.isEmpty()) {
            val seed = LinkedHashSet<String>(foregroundPackages())
            seed.addAll(prefs.getString("last", null)?.split(',')?.filter { it.isNotBlank() }.orEmpty())
            if (seed.isNotEmpty()) {
                val first = withContext(Dispatchers.Default) { ActiveApps.describe(state, context, seed) }
                if (state.apps.isEmpty()) state.apps = first
            }
        }
        // The system query (through Shizuku) waits until the opening pull has settled.
        delay(500L)
        var round = 0
        var fromSystem: List<String> = emptyList()
        while (true) {
            if (canRunPrivileged() && round % 3 == 0) {
                fromSystem = try { ActiveApps.fromShell(shellOutput) } catch (_: Exception) { fromSystem }
            } else if (!canRunPrivileged()) {
                fromSystem = emptyList()
            }
            val packages = LinkedHashSet<String>(foregroundPackages())
            packages.addAll(fromSystem)
            val described = withContext(Dispatchers.Default) { ActiveApps.describe(state, context, packages) }
            // Replace the list only when it changed, so nothing animates for no reason.
            if (described.map { it.packageName } != state.apps.map { it.packageName }) {
                state.apps = described
                prefs.edit().putString("last", described.joinToString(",") { it.packageName }).apply()
            }
            lastActiveApps = state.apps
            round++
            delay(3000L)
        }
    }
    return state
}

@Composable
private fun ActiveAppsPill(count: Int, onClick: () -> Unit, compact: Boolean = false) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (compact) 0.55f else 0.78f))
            .then(if (compact) Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f), CircleShape) else Modifier)
            .squeezeClick(onClick)
            .padding(start = if (compact) 9.dp else 10.dp, end = if (compact) 11.dp else 14.dp, top = if (compact) 5.dp else 7.dp, bottom = if (compact) 5.dp else 7.dp)
            .animateContentSize(spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(Icons.Rounded.Apps, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(if (compact) 14.dp else 16.dp))
        AnimatedContent(
            targetState = count,
            transitionSpec = {
                (slideInVertically(spring(Spring.DampingRatioNoBouncy, 500f)) { it } + fadeIn(tween(160))) togetherWith
                    (slideOutVertically(spring(Spring.DampingRatioNoBouncy, 500f)) { -it } + fadeOut(tween(120)))
            },
            label = "activeCount",
        ) { n ->
            Text(
                if (compact) "$n active" else if (n == 1) "1 active app" else "$n active apps",
                style = if (compact) MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                else MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/**
 * The active apps button for the middle of the header (between the network speed and the
 * battery). It floats over the header, so appearing or going never moves anything else.
 */
@Composable
fun HeaderActiveAppsButton(apps: ActiveAppsState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val count = apps.apps.size
    AnimatedVisibility(
        visible = count > 0,
        enter = fadeIn(tween(180)) + scaleIn(spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium), initialScale = 0.8f),
        exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = 0.8f),
        modifier = modifier,
    ) { ActiveAppsPill(count, onClick, compact = true) }
}

/**
 * The strip under the panel's header: what is in use (camera, microphone) on the left, and the
 * active apps button on the right. It takes no room while neither applies.
 */
@Composable
fun PlusStatusStrip(
    apps: ActiveAppsState,
    onOpenActiveApps: () -> Unit,
    showPrivacy: Boolean = true,
    showActiveApps: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val privacy = if (showPrivacy) rememberPrivacy() else remember { PrivacyState(false, false) }
    val count = if (showActiveApps) apps.apps.size else 0
    val spec = spring<androidx.compose.ui.unit.IntSize>(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow)
    AnimatedVisibility(
        visible = privacy.any || count > 0,
        enter = expandVertically(spec) + fadeIn(tween(220)),
        exit = shrinkVertically(spec) + fadeOut(tween(160)),
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AnimatedVisibility(
                visible = privacy.camera,
                enter = fadeIn(tween(180)) + scaleIn(spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium), initialScale = 0.7f),
                exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = 0.7f),
            ) { PrivacyChip(Icons.Rounded.Videocam, "Camera", Modifier.padding(end = 8.dp)) }
            AnimatedVisibility(
                visible = privacy.microphone,
                enter = fadeIn(tween(180)) + scaleIn(spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium), initialScale = 0.7f),
                exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = 0.7f),
            ) { PrivacyChip(Icons.Rounded.Mic, "Microphone", Modifier.padding(end = 8.dp)) }
            Spacer(Modifier.weight(1f))
            AnimatedVisibility(
                visible = count > 0,
                enter = fadeIn(tween(180)) + scaleIn(spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium), initialScale = 0.8f),
                exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = 0.8f),
            ) { ActiveAppsPill(count, onOpenActiveApps) }
        }
    }
}

/** The active apps list, over the panel. Stop ends an app (or opens its settings without Shizuku). */
@Composable
fun ActiveAppsSheet(
    apps: ActiveAppsState,
    onDismiss: () -> Unit,
    onLeftShade: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = 20.dp)
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(32.dp))
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.95f))
                // Taps on the sheet itself don't dismiss it.
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {})
                .padding(horizontal = 20.dp, vertical = 18.dp)
                .animateContentSize(spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow)),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Active apps",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .squeezeClick(onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close", tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(20.dp))
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                if (apps.canStop) "Apps running in the background. Stop ends the app."
                else "Apps running in the background. Stop opens the app's settings, where Force stop is. Connect Shizuku to stop an app in one tap.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            if (apps.apps.isEmpty()) {
                Text(
                    "Nothing is running in the background.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 18.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(apps.apps, key = { it.packageName }) { app ->
                        ActiveAppRow(
                            app = app,
                            stopping = app.packageName in apps.stopping,
                            onStop = { apps.stop(app.packageName, onLeftShade) },
                            modifier = Modifier.animateItem(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ActiveAppRow(app: ActiveApp, stopping: Boolean, onStop: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.75f))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (app.icon != null) {
            Image(
                bitmap = app.icon,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)),
            )
        } else {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)))
        }
        Text(
            app.label,
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.errorContainer)
                .squeezeClick { if (!stopping) onStop() }
                .padding(horizontal = 16.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (stopping) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            } else {
                Text(
                    "Stop",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }
    }
}
