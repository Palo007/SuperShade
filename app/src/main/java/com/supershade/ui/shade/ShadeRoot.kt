package com.supershade.ui.shade

import android.content.Intent
import android.os.Build
import androidx.compose.ui.platform.LocalContext
import com.supershade.haptics.LocalSuperHaptics
import com.supershade.haptics.SuperHaptics
import com.supershade.ui.shade.pixel.PixelHeader
import com.supershade.ui.shade.pixel.PixelQuickSettingsGrid
import com.supershade.ui.shade.pixel.PixelBrightnessSlider
import com.supershade.ui.shade.pixel.PixelMediaCard
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.supershade.settings.SplitGestureMode
import com.supershade.ui.theme.BackdropTheme
import com.supershade.ui.theme.LocalBackdropTheme
import com.supershade.ui.theme.LocalCardBorderWidth
import com.supershade.ui.theme.LocalShadeShapeScheme
import com.supershade.ui.theme.LocalShadeTheme
import com.supershade.ui.theme.ShadeShapeScheme
import com.supershade.ui.theme.getCardBorder
import com.supershade.viewmodel.ShadePanel
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.supershade.viewmodel.ShadePull
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.supershade.domain.notification.model.ShadeCategory
import com.supershade.ui.theme.CyberpunkShadeTheme
import com.supershade.ui.theme.NothingShadeTheme
import com.supershade.ui.theme.OneUiShadeTheme
import com.supershade.ui.theme.PixelShadeTheme
import com.supershade.ui.theme.PureMaterialShadeTheme
import com.supershade.ui.theme.ShadeTheme
import com.supershade.viewmodel.ShadeViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun ShadeRoot(
    viewModel: ShadeViewModel,
    onDismiss: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var isEditingTiles by remember { mutableStateOf(false) }
    val isQsExpanded = state.isQsExpanded || isEditingTiles
    // Plus: the media card's size is kept (Settings → Plus → Media card in the shade); the arrow
    // switches it between full and compact, and "hidden" leaves it out of the shade.
    val mediaModeContext = LocalContext.current
    var mediaMode by remember { mutableStateOf(com.supershade.plus.PlusSettings.mediaCardMode(mediaModeContext)) }
    val mediaCollapsed = mediaMode == com.supershade.plus.PlusSettings.MEDIA_CARD_COMPACT
    fun toggleMediaCollapse() {
        mediaMode = if (mediaCollapsed) com.supershade.plus.PlusSettings.MEDIA_CARD_FULL
        else com.supershade.plus.PlusSettings.MEDIA_CARD_COMPACT
        com.supershade.plus.PlusSettings.put(mediaModeContext, com.supershade.plus.PlusSettings.MEDIA_CARD, mediaMode)
    }
    val shadeMedia = if (mediaMode == com.supershade.plus.PlusSettings.MEDIA_CARD_HIDDEN) null else state.media

    val context = LocalContext.current
    var showPowerMenu by remember { mutableStateOf(false) }
    // Media card long-press -> "Media settings…": the app's settings (hidden players live under Plus).
    fun openMediaSettings() {
        // Settings opens on the Appearance page's media card section, not its home page.
        com.supershade.ui.settings.SettingsDeepLink.pending.value = com.supershade.ui.settings.SettingsDeepLink.MEDIA
        try {
            context.startActivity(
                Intent(context, com.supershade.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            onDismiss()
        } catch (_: Exception) {}
    }

    // Plus: which parts are on, the active apps list (and its sheet), and the colour of the
    // playing song for the ambient glow.
    val plusAmbient = remember { com.supershade.plus.PlusSettings.ambientGlow(context) }
    // Plus: "Vertical sliders" (One UI): tall brightness + volume beside the wide cards.
    val plusVertical = remember { com.supershade.plus.PlusSettings.oneUiVerticalSliders(context) }
    val hasWifiAndBt = state.tiles.any { it.id == "wifi" || it.id == "internet" } &&
        state.tiles.any { it.id == "bt" || it.id == "bluetooth" }
    val plusSpacing = remember { com.supershade.plus.ShadeSpacing.init(context); com.supershade.plus.ShadeSpacing.factor.floatValue }
    val plusPrivacy = remember { com.supershade.plus.PlusSettings.privacyChips(context) }
    val plusActiveApps = remember { com.supershade.plus.PlusSettings.activeApps(context) }
    var showActiveApps by remember { mutableStateOf(false) }
    val activeApps = com.supershade.plus.rememberActiveApps(
        foregroundPackages = { viewModel.foregroundServicePackages() },
        canRunPrivileged = { viewModel.canRunPrivileged },
        shellOutput = { cmd -> viewModel.shellOutput(*cmd) },
        shell = { cmd -> viewModel.shell(*cmd) },
        enabled = plusActiveApps,
    )
    val ambientTint = remember(state.media?.albumArt) { com.supershade.plus.albumTint(state.media?.albumArt) }

    val categoryCounts by remember {
        derivedStateOf {
            val all = state.allNotifications
            val counts = mutableMapOf<ShadeCategory, Int>()
            all.forEach { n -> counts[n.category] = (counts[n.category] ?: 0) + 1 }
            counts[ShadeCategory.All] = all.size
            counts as Map<ShadeCategory, Int>
        }
    }

    val isAmoled = state.darkThemeMode == com.supershade.ui.theme.DarkThemeMode.AMOLED
    val themeWrapper: @Composable (@Composable () -> Unit) -> Unit = when (state.theme) {
        ShadeTheme.Pixel -> { content ->
            PixelShadeTheme(
                isAmoled = isAmoled,
                darkThemeMode = state.darkThemeMode,
                accentColor = state.accentColor,
                monetBlendStrength = state.monetAccentStrength,
                content = content,
            )
        }
        ShadeTheme.PureMaterial -> { content ->
            PureMaterialShadeTheme(
                isAmoled = isAmoled,
                darkThemeMode = state.darkThemeMode,
                accentColor = state.accentColor,
                monetBlendStrength = state.monetAccentStrength,
                content = content,
            )
        }
        ShadeTheme.Nothing -> { content ->
            NothingShadeTheme(
                isAmoled = isAmoled,
                darkThemeMode = state.darkThemeMode,
                accentColor = state.accentColor,
                monetBlendStrength = state.monetAccentStrength,
                content = content,
            )
        }
        ShadeTheme.Cyberpunk -> { content ->
            CyberpunkShadeTheme(
                isAmoled = isAmoled,
                darkThemeMode = state.darkThemeMode,
                accentColor = state.accentColor,
                monetBlendStrength = state.monetAccentStrength,
                content = content,
            )
        }
        else -> { content ->
            OneUiShadeTheme(
                isAmoled = isAmoled,
                darkThemeMode = state.darkThemeMode,
                accentColor = state.accentColor,
                monetBlendStrength = state.monetAccentStrength,
                content = content,
            )
        }
    }

    val coroutineScope = rememberCoroutineScope()
    val horizontalPanOffset = remember { Animatable(0f) }
    val density = LocalDensity.current
    val screenHeightDp = LocalConfiguration.current.screenHeightDp.dp
    val screenHeightPx = with(density) { screenHeightDp.toPx() }.coerceAtLeast(1f)
    // Starts hidden: a pull or the slide-in brings it down. Starting at 0 drew one frame of the
    // fully open shade before a pull took over, which looked like a jump.
    val dragOffset = remember { Animatable(-screenHeightPx) }
    // Plus: the blur behind the shade follows the panel up (the window manager reads this), so it is gone when the panel is.
    LaunchedEffect(dragOffset, screenHeightPx) {
        androidx.compose.runtime.snapshotFlow { (-dragOffset.value / screenHeightPx).coerceIn(0f, 1f) }
            .collect { com.supershade.plus.ShadeDragLink.fraction.value = it }
    }
    val dismissThresholdPx = with(density) { 96.dp.toPx() }
    // The panel shrinks a little only while it is being pushed up to close. While it comes down
    // (finger pull or slide-in) it stays full size, so its bottom edge stays under the finger.
    var scaleOnDrag by remember { mutableStateOf(false) }
    val velocityThresholdPxPerSec = with(density) { 850.dp.toPx() }
    val maxHorizontalPanPx = with(density) { 60.dp.toPx() }

    var openTimeMs by remember { mutableStateOf(System.currentTimeMillis()) }
    var isSettled by remember { mutableStateOf(false) }

    val pagerState = rememberPagerState(
        initialPage = if (state.activePanel == ShadePanel.QUICK_SETTINGS) 1 else 0,
        pageCount = { 2 }
    )

    val haptics = LocalSuperHaptics.current ?: remember(context) { SuperHaptics(context) }

    val handleTileClick: (com.supershade.domain.tile.TileDefinition) -> Unit = { tile ->
        when (tile.id.lowercase()) {
            "powermenu", "power_menu" -> {
                haptics.sheetDetent()
                showPowerMenu = true
            }
            "screenshot", "take_screenshot" -> {
                haptics.sheetDetent()
                viewModel.takeScreenshot()
            }
            else -> viewModel.toggleTile(tile)
        }
    }

    LaunchedEffect(state.activePanel) {
        val targetPage = if (state.activePanel == ShadePanel.QUICK_SETTINGS) 1 else 0
        if (pagerState.currentPage != targetPage) {
            pagerState.animateScrollToPage(
                targetPage,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioLowBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                )
            )
        }
    }

    // Plus (HyperOS): a finger swipe from the notifications to the quick settings page opens the
    // system's own Control Center instead. Buttons that switch pages still show SuperShade's page.
    val pageSwipeToSystemCc = remember {
        com.supershade.plus.PlusSettings.isHyperOs &&
            com.supershade.plus.PlusSettings.pageSwipeOpensControlCenter(context)
    }
    // The page a finger drag on the pager started from; -1 when no drag is under way.
    var pageDragFrom by remember { mutableStateOf(-1) }
    // Control Center was opened by this drag.
    var ccHandoff by remember { mutableStateOf(false) }
    // It couldn't be opened (no Shizuku permission): the drag shows SuperShade's page as usual.
    var ccUnavailable by remember { mutableStateOf(false) }
    if (pageSwipeToSystemCc) {
        LaunchedEffect(pagerState) {
            launch {
                pagerState.interactionSource.interactions.collect { interaction ->
                    if (interaction is androidx.compose.foundation.interaction.DragInteraction.Start) {
                        pageDragFrom = pagerState.currentPage
                    }
                }
            }
            // Hand over as soon as the finger has clearly started toward the quick settings page,
            // not once the page has slid in: SuperShade's quick settings never show.
            launch {
                androidx.compose.runtime.snapshotFlow {
                    pageDragFrom == 0 && (pagerState.currentPage == 1 ||
                        pagerState.currentPageOffsetFraction > CC_SWIPE_START_FRACTION)
                }.collect { started ->
                    if (!started || ccHandoff || ccUnavailable) return@collect
                    if (viewModel.openSystemControlCenter()) {
                        ccHandoff = true
                        haptics.sheetDetent()
                    } else {
                        ccUnavailable = true
                    }
                }
            }
            androidx.compose.runtime.snapshotFlow { pagerState.isScrollInProgress }.collect { scrolling ->
                // Between the drag and its fling the pager can briefly stop, off a page: wait for it to settle.
                if (scrolling || pagerState.currentPageOffsetFraction != 0f) return@collect
                val from = pageDragFrom
                pageDragFrom = -1
                if (ccHandoff) {
                    ccHandoff = false
                    if (pagerState.currentPage != 0) pagerState.scrollToPage(0)
                } else if (from == 0 && pagerState.currentPage == 1) {
                    if (viewModel.state.value.activePanel != ShadePanel.QUICK_SETTINGS) {
                        haptics.sheetDetent()
                        viewModel.setActivePanel(ShadePanel.QUICK_SETTINGS)
                    }
                }
            }
        }
    }

    LaunchedEffect(pagerState.currentPage) {
        val targetPanel = if (pagerState.currentPage == 1) ShadePanel.QUICK_SETTINGS else ShadePanel.NOTIFICATIONS
        // A drag toward Control Center: decided when the page settles (above).
        if (pageSwipeToSystemCc && (pageDragFrom == 0 || ccHandoff) && targetPanel == ShadePanel.QUICK_SETTINGS) return@LaunchedEffect
        if (state.activePanel != targetPanel) {
            haptics.sheetDetent()
            viewModel.setActivePanel(targetPanel)
        }
    }

    // Reset drag position and editing state whenever the shade re-opens or closes.
    LaunchedEffect(state.isOpen) {
        if (state.isOpen) {
            isSettled = false
            openTimeMs = System.currentTimeMillis()
            horizontalPanOffset.snapTo(0f)
            if (viewModel.pull.value is ShadePull.Idle) {
                // Opened by a button, shortcut or key: slide in from the top.
                scaleOnDrag = false
                dragOffset.snapTo(-screenHeightPx)
                launch {
                    settleOpen(dragOffset, spring(dampingRatio = 1f, stiffness = 650f), 0f)
                    scaleOnDrag = true
                }
            }
            // Otherwise the finger is driving it (see the pull collector below).
            delay(400L)
            isSettled = true
        } else {
            isSettled = false
            isEditingTiles = false
        }
    }

    // Status-bar pull: the shade's bottom edge stays under the finger (1:1, like the system
    // shade), then settles with the release velocity. Past ~20% of the screen, or flicked down,
    // it opens the rest of the way.
    val pullOpenFraction = 0.20f
    val flingPxPerSec = with(density) { 600.dp.toPx() }
    fun pullOffsetFor(distance: Float): Float = (distance - screenHeightPx).coerceAtMost(0f)
    // A tile opened another screen: slide away so it isn't hidden behind the shade.
    LaunchedEffect(Unit) {
        // The slide-away runs in its own job. If it ran in the collector itself, any other mover of
        // dragOffset (a drag, Back, a new pull) would cancel it and kill this collector for good.
        // The shade is always dismissed at the end, even when the slide is interrupted.
        var dismissJob: kotlinx.coroutines.Job? = null
        viewModel.dismissRequests.collect {
            dismissJob?.cancel()
            dismissJob = launch {
                try {
                    dragOffset.animateTo(-screenHeightPx, tween(180))
                } finally {
                    onDismiss()
                }
            }
        }
    }
    LaunchedEffect(Unit) {
        // When the window first appears the finger is already some way down. Instead of jumping
        // there in one frame, the panel chases it with a very stiff spring, then tracks it 1:1.
        val catchUpPx = with(density) { 6.dp.toPx() }
        var chasing = false
        var chaseJob: kotlinx.coroutines.Job? = null
        // The release settle (open or close) runs in its own job, never in this collector. Another
        // mover of dragOffset (overscroll, Back, a drag) cancels a running animation; if that ran
        // in the collector it would die with it and later pulls would be ignored, leaving the shade
        // open but parked off-screen. A cancelled settle does not call onDismiss: whoever
        // cancelled it (a new pull, Back, a drag release) now decides the final state.
        var settleJob: kotlinx.coroutines.Job? = null
        viewModel.pull.collect { p ->
            when (p) {
                is ShadePull.Idle -> Unit
                is ShadePull.Dragging -> {
                    scaleOnDrag = false
                    settleJob?.cancel()
                    val target = pullOffsetFor(p.distancePx)
                    val gap = kotlin.math.abs(target - dragOffset.value)
                    if (!chasing && gap > catchUpPx) chasing = true
                    if (chasing && gap <= 2f) chasing = false
                    if (chasing) {
                        chaseJob?.cancel()
                        chaseJob = launch {
                            try {
                                dragOffset.animateTo(target, spring(dampingRatio = 1f, stiffness = 2400f))
                            } catch (_: kotlinx.coroutines.CancellationException) {}
                        }
                    } else {
                        chaseJob?.cancel()
                        dragOffset.snapTo(target)
                    }
                }
                is ShadePull.Released -> {
                    chasing = false
                    chaseJob?.cancel()
                    settleJob?.cancel()
                    dragOffset.snapTo(pullOffsetFor(p.distancePx))
                    val v = p.velocityPxPerSec
                    val progress = p.distancePx / screenHeightPx
                    val open = v > flingPxPerSec || (v > -flingPxPerSec && progress > pullOpenFraction)
                    viewModel.trace("settle ${if (open) "open" else "close"} p=${"%.2f".format(progress)} v=${v.toInt()}")
                    viewModel.pullConsumed()
                    if (open) {
                        haptics.sheetSnap(expanded = true)
                        settleJob = launch {
                            settleOpen(
                                dragOffset,
                                spring(dampingRatio = 1f, stiffness = 700f),
                                v.coerceIn(0f, with(density) { 5000.dp.toPx() }),
                            )
                            scaleOnDrag = true
                        }
                    } else {
                        haptics.lightTap()
                        settleJob = launch {
                            dragOffset.animateTo(-screenHeightPx, spring(dampingRatio = 1f, stiffness = 600f), initialVelocity = v)
                            // Only reached when the close finished; a cancel skips this line.
                            onDismiss()
                        }
                    }
                }
            }
        }
    }

    val isTogether = state.splitGestureMode.isTogether
    val activePanel = state.activePanel

    // Overscroll pull: swiping up past the end of a list lifts the shade with the finger,
    // like the system shade. These track it synchronously (snapTo runs a frame later).
    var overscrollPulling by remember { mutableStateOf(false) }
    var overscrollTarget by remember { mutableStateOf(0f) }

    // Plus: how easily scrolling past the end of the list closes the shade (0 = never, 50 = as
    // before), and whether a swipe that already scrolled the list may carry on into closing.
    val scrollCloseLevel = remember(context) { com.supershade.plus.PlusSettings.shadeScrollClose(context) }
    val scrollCloseAtEndOnly = remember(context) { com.supershade.plus.PlusSettings.shadeScrollCloseAtEndOnly(context) }
    // 50 -> 1.0 (today's feel), 1 -> ~2.8 (harder), 100 -> ~0.35 (easier).
    val scrollCloseFactor = Math.pow(2.0, ((0.5f - scrollCloseLevel / 100f) * 3f).toDouble()).toFloat()
    // Plus: closing straight up, or shrinking into the top-left / top-right corner.
    val closeStyle = remember(context) { com.supershade.plus.PlusSettings.shadeCloseStyle(context) }
    // Where the scrollable parts of the shade are, so a swipe up anywhere else drags the whole
    // shade (like the system shade) instead of going nowhere. "shade" is the gesture layer itself.
    val touchRegions = remember { mutableMapOf<String, androidx.compose.ui.layout.LayoutCoordinates>() }
    // Set once the list itself scrolled during this touch; cleared when the finger lifts.
    var listScrolledThisGesture by remember { mutableStateOf(false) }

    val nestedScrollConnection = remember(isTogether, isQsExpanded, activePanel, isEditingTiles, scrollCloseLevel, scrollCloseAtEndOnly) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (isEditingTiles) return Offset.Zero
                val dy = available.y
                // Shade already lifted by an overscroll: moving back down lowers the shade
                // first, before the list scrolls.
                if (overscrollPulling && dy > 0f && source == NestedScrollSource.UserInput) {
                    val next = (overscrollTarget + dy).coerceAtMost(0f)
                    val used = next - overscrollTarget
                    overscrollTarget = next
                    coroutineScope.launch { dragOffset.snapTo(next) }
                    return Offset(0f, used)
                }
                // Swiping UP in Together mode while Quick Settings is expanded:
                if (dy < -12f && isTogether && isQsExpanded) {
                    haptics.sheetDetent()
                    viewModel.setQsExpanded(false)
                    return Offset(0f, dy)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (isEditingTiles) return Offset.Zero
                val dy = available.y
                if (source == NestedScrollSource.UserInput && consumed.y != 0f) listScrolledThisGesture = true
                // The list hit its end while the finger keeps going up: lift the shade. Not when
                // it is switched off, or (at-end-only) when this same swipe already scrolled the list.
                if (dy < 0f && source == NestedScrollSource.UserInput && isSettled && scrollCloseLevel > 0 &&
                    (overscrollPulling || !(scrollCloseAtEndOnly && listScrolledThisGesture))
                ) {
                    val distance = dismissThresholdPx * scrollCloseFactor
                    if (!overscrollPulling) {
                        overscrollPulling = true
                        overscrollTarget = dragOffset.value.coerceAtMost(0f)
                    }
                    val before = overscrollTarget
                    overscrollTarget = (overscrollTarget + dy).coerceAtLeast(-screenHeightPx)
                    if (before >= -distance && overscrollTarget < -distance) haptics.sheetDetent()
                    val next = overscrollTarget
                    coroutineScope.launch { dragOffset.snapTo(next) }
                    return Offset(0f, dy)
                }
                // Pulled down in Together mode: expand Quick Settings
                if (dy > 20f && isTogether && !isQsExpanded) {
                    haptics.sheetDetent()
                    viewModel.setQsExpanded(true)
                    return Offset(0f, dy)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                // The finger is up (Compose calls this on every drag end, cancelled ones too):
                // the next swipe starts fresh.
                listScrolledThisGesture = false
                if (!overscrollPulling) return Velocity.Zero
                overscrollPulling = false
                val v = available.y
                val lifted = overscrollTarget
                overscrollTarget = 0f
                val close = lifted < -dismissThresholdPx * scrollCloseFactor ||
                    (v < -velocityThresholdPxPerSec * scrollCloseFactor && lifted < -(16f * density.density * scrollCloseFactor))
                if (close) {
                    haptics.sheetDetent()
                    try {
                        dragOffset.animateTo(
                            -screenHeightPx,
                            spring(dampingRatio = 0.88f, stiffness = 480f),
                            initialVelocity = v.coerceIn(-5000f * density.density, -600f * density.density),
                        )
                    } finally {
                        onDismiss()
                    }
                } else {
                    dragOffset.animateTo(0f, spring(dampingRatio = 0.82f, stiffness = 460f), initialVelocity = v)
                }
                // The list doesn't fling on top of the shade's own motion.
                return available
            }

            // No onPostFling: it used to spring the panel back to 0 whenever it was above rest,
            // which is exactly where a drag-to-close leaves it. The list's fling ended a moment
            // after release and cancelled the close animation, so the shade dropped back in.
        }
    }

    val shapeScheme = remember(state.theme, state.tileShape) {
        ShadeShapeScheme.forTheme(state.theme, state.tileShape)
    }

    val backdropTheme = state.backdropTheme

    BackHandler(enabled = state.isOpen) {
        if (com.supershade.plus.MediaOutputPanel.visible.value) {
            haptics.sheetDetent()
            com.supershade.plus.MediaOutputPanel.hide()
        } else if (showActiveApps) {
            haptics.sheetDetent()
            showActiveApps = false
        } else if (showPowerMenu) {
            haptics.sheetDetent()
            showPowerMenu = false
        } else if (state.isHistorySheetOpen) {
            haptics.sheetDetent()
            viewModel.closeHistorySheet()
        } else if (state.activeTileDetail != null) {
            viewModel.closeTileDetail()
        } else if (isTogether && state.isQsExpanded) {
            haptics.sheetDetent()
            viewModel.setQsExpanded(false)
        } else {
            // Swallow back presses during the initial 350ms settle window to avoid
            // closing when system shade dismissal injects a back event.
            if (System.currentTimeMillis() - openTimeMs < 350L) return@BackHandler
            haptics.sheetDetent()
            coroutineScope.launch {
                dragOffset.animateTo(-screenHeightPx, tween(180))
                onDismiss()
            }
        }
    }

    CompositionLocalProvider(
        LocalShadeTheme provides state.theme,
        LocalCardBorderWidth provides state.cardBorderWidth,
        LocalShadeShapeScheme provides shapeScheme,
        LocalBackdropTheme provides backdropTheme,
        com.supershade.plus.LocalShadeSpacing provides plusSpacing,
        com.supershade.plus.LocalNotificationAppStopper provides remember(activeApps) {
            com.supershade.plus.NotificationAppStopper(context, activeApps) { onDismiss() }
        },
    ) {
        // Plus: Liquid Glass turns the cards to glass inside the theme.
        val baseDensity = LocalDensity.current
        val scaledDensity = remember(baseDensity, state.fontScale) { baseDensity.withTextScale(state.fontScale) }
        CompositionLocalProvider(
            LocalDensity provides scaledDensity,
            com.supershade.ui.shade.LocalNotificationBodyLines provides state.bodyLines,
        ) {
        themeWrapper { com.supershade.plus.LiquidGlass(backdropTheme == BackdropTheme.LIQUID_GLASS) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Dimmer scrim — tapping it dismisses the shade.
                // In AOSP/OneUI, scrim smoothly fades out in real time as the shade is pulled up.
                val opacity = state.backdropOpacity.coerceIn(0.20f, 1.00f)
                val baseScrimAlpha = when {
                    opacity >= 0.99f -> 0.70f
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> (opacity * 0.36f).coerceIn(0.12f, 0.45f)
                    else -> (opacity * 0.65f).coerceIn(0.25f, 0.75f)
                }
                // Read only in the draw phase (drawBehind / graphicsLayer), never in composition:
                // reading the moving offset here recomposed the whole shade on every frame of a pull.
                fun dragFraction(): Float = (kotlin.math.abs(dragOffset.value) / screenHeightPx).coerceIn(0f, 1f)

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawBehind {
                            // One UI 9 cosine scrim attenuation curve: preserves visual focus before wallpaper reveal
                            val cosineFactor = kotlin.math.cos((Math.PI / 2.0) * Math.pow(dragFraction().toDouble(), 1.35)).toFloat()
                            val alpha = (baseScrimAlpha * cosineFactor * cosineFactor).coerceIn(0f, 1f)
                            if (alpha > 0f) drawRect(Color.Black.copy(alpha = alpha))
                        }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            enabled = isSettled,
                            onClick = {
                                if (isSettled && dragOffset.value == 0f) {
                                    haptics.lightTap()
                                    onDismiss()
                                }
                            }
                        ),
                )

                // Shade panel: expands down from the top, rounded bottom corners, frosted glass backdrop
                AnimatedVisibility(
                    visible = state.isOpen,
                    // Entry motion is driven by dragOffset (finger or spring), not by this transition.
                    enter = EnterTransition.None,
                    exit  = if (closeStyle == com.supershade.plus.PlusSettings.CLOSE_STYLE_UP) {
                        slideOutVertically(spring(dampingRatio = 0.85f, stiffness = 460f)) { -it } + fadeOut(tween(160))
                    } else {
                        // Paths that close without moving dragOffset (scrim tap, opening a notification)
                        // still go into the chosen corner.
                        androidx.compose.animation.scaleOut(
                            tween(220),
                            targetScale = 0.3f,
                            transformOrigin = TransformOrigin(
                                if (closeStyle == com.supershade.plus.PlusSettings.CLOSE_STYLE_LEFT) 0f else 1f,
                                0f,
                            ),
                        ) + fadeOut(tween(200))
                    },
                ) {
                    val glassBackdrop = when {
                        opacity >= 0.99f -> {
                            if (isAmoled) Color(0xFF000000) else MaterialTheme.colorScheme.surface
                        }
                        isAmoled -> Color(0xFF05070A).copy(alpha = opacity)
                        else -> MaterialTheme.colorScheme.surface.copy(alpha = opacity)
                    }
                    // Plus: Liquid Glass keeps the panel itself thin (a touch denser at the top), so
                    // the blur shows through; it goes dense where the window blur isn't available.
                    val blurOn by com.supershade.plus.BlurSupport.enabled.collectAsStateWithLifecycle()
                    val panelBrush: Brush = if (backdropTheme == BackdropTheme.LIQUID_GLASS && opacity < 0.99f && !isAmoled) {
                        com.supershade.plus.glassPanelBrush(MaterialTheme.colorScheme.surface, opacity, blurOn)
                    } else {
                        androidx.compose.ui.graphics.SolidColor(glassBackdrop)
                    }
                    val isTogether = state.splitGestureMode.isTogether
                    val isCombined = isTogether ||
                                     state.splitGestureMode == SplitGestureMode.ALWAYS_NOTIFICATIONS ||
                                     state.splitGestureMode == SplitGestureMode.ALWAYS_QUICK_SETTINGS
                    // The gesture reads these through State so a notification arriving or the
                    // panel changing mid-drag doesn't restart pointerInput and drop the drag.
                    val gestureHasNotifications = rememberUpdatedState(state.visibleNotifications.isNotEmpty())
                    val gestureTogether = rememberUpdatedState(isTogether)
                    val gestureQsExpanded = rememberUpdatedState(isQsExpanded)
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            // Measured on the stationary layer, before offset and scale: if the
                            // panel's own movement were in the touch coordinates, every move would
                            // feed back into the next delta, making the panel lag, jitter and snap.
                            .onGloballyPositioned { touchRegions["shade"] = it }
                            .pointerInput(isEditingTiles) {
                                if (isEditingTiles) return@pointerInput
                                val px = this.density
                                val edgeZonePx = (28f * px).toInt()
                                val headerZonePx = (72f * px).toInt()
                                val bottomHomeZonePx = (80f * px).toInt()
                                val minSwipeUp = (110f * px).toInt()
                                val slopeMin = 0.55f

                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    // Ignore touches that began during the initial 400ms settle window to avoid catching the opening swipe
                                    if (System.currentTimeMillis() - openTimeMs < 400L) {
                                        return@awaitEachGesture
                                    }
                                    var consumed = false
                                    var lastY = down.position.y
                                    var totalDy = 0f
                                    var hasFiredDismissThresholdHaptic = false
                                    val tracker = VelocityTracker()
                                    tracker.addPosition(down.uptimeMillis, down.position)
                                    // Where this gesture wants the panel. Each move builds on this
                                    // instead of dragOffset.value, which lags while snapTo calls are
                                    // still queued; reading it made the panel jump back and forth.
                                    var target = dragOffset.value

                                    val isTouchInHomeBarZone = down.position.y >= (size.height - bottomHomeZonePx)
                                    val hasNotifications = gestureHasNotifications.value
                                    fun inRegion(key: String): Boolean {
                                        val shade = touchRegions["shade"] ?: return false
                                        val region = touchRegions[key] ?: return false
                                        if (!shade.isAttached || !region.isAttached) return false
                                        return shade.localBoundingBoxOf(region, clipBounds = true).contains(down.position)
                                    }
                                    // Collapsed quick settings tiles (Together mode): their own drag only
                                    // expands them, so a swipe UP there drags the shade closed.
                                    val upOnly = gestureTogether.value && !gestureQsExpanded.value && inRegion("qs_drag")
                                    // Only the parts that really scroll keep the touch (they close the
                                    // shade themselves by scrolling past their end). Everything else
                                    // (media card, category bar, empty space, header) drags the shade.
                                    val isOverScrollableRegion = inRegion("together") || inRegion("qs_page") ||
                                        (hasNotifications && inRegion("feed"))
                                    val isTouchOverScrollableFeed = !isTouchInHomeBarZone &&
                                                                    down.position.y >= headerZonePx &&
                                                                    down.position.y <= (size.height - bottomHomeZonePx) &&
                                                                    !upOnly && isOverScrollableRegion
                                    // Header, home bar and the no-scroll layouts follow the finger at once, as
                                    // before. The newly covered areas (media card, category bar, collapsed
                                    // tiles) wait for a real, mostly vertical slop, so a seek, a chip scroll or
                                    // a page swipe never nudges the shade. upOnly also needs it to go up.
                                    val immediateZone = isTouchInHomeBarZone || down.position.y < headerZonePx ||
                                        !(hasNotifications || (gestureTogether.value && !gestureQsExpanded.value))
                                    var engaged = immediateZone && !upOnly
                                    val engageSlop = viewConfiguration.touchSlop

                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        tracker.addPosition(change.uptimeMillis, change.position)

                                        val dx = change.position.x - down.position.x
                                        val dy = change.position.y - down.position.y
                                        val deltaY = change.position.y - lastY
                                        lastY = change.position.y

                                        // Side edge inward swipe (AOSP / One UI predictive back navigation)
                                        // Strictly requires dominant horizontal swipe to prevent accidental trigger while scrolling
                                        val isHorizontalDominant = kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.6f
                                        val isEdgeInwardDist = (down.position.x < edgeZonePx && dx > (42f * px)) ||
                                                               (down.position.x > (size.width - edgeZonePx) && dx < -(42f * px))
                                        val isInwardSwipe = isHorizontalDominant && isEdgeInwardDist && kotlin.math.abs(dy) < (40f * px)

                                        if (!consumed && isInwardSwipe) {
                                            change.consume()
                                            consumed = true
                                            haptics.sheetDetent()
                                            if (gestureTogether.value && gestureQsExpanded.value) {
                                                coroutineScope.launch { viewModel.setQsExpanded(false) }
                                            } else {
                                                coroutineScope.launch {
                                                    dragOffset.animateTo(-screenHeightPx, tween(180))
                                                    onDismiss()
                                                }
                                            }
                                            break
                                        }

                                        // Vertical dismiss drag tracking:
                                        // Active when touch started in bottom home zone, header zone, or empty state
                                        if (!isTouchOverScrollableFeed) {
                                            val isDominantVertical = isTouchInHomeBarZone || kotlin.math.abs(dy) > kotlin.math.abs(dx) * slopeMin
                                            if (!engaged && kotlin.math.abs(dy) > engageSlop && kotlin.math.abs(dy) > kotlin.math.abs(dx) &&
                                                (!upOnly || dy < 0f)
                                            ) engaged = true
                                            if (engaged && isDominantVertical && (dy < -4f || dy > 4f || dragOffset.value != 0f)) {
                                                totalDy = dy
                                                val currentVal = target
                                                val nextVal = if (deltaY > 0f && currentVal >= 0f) {
                                                    // Downward rubber-banding when pulled past resting position
                                                    (currentVal + deltaY * 0.32f).coerceIn(0f, 64f * px)
                                                } else {
                                                    // Live 1:1 tracking upward towards dismiss or returning down
                                                    (currentVal + deltaY).coerceAtMost(64f * px)
                                                }
                                                val threshold = if (isTouchInHomeBarZone) 36f * px else dismissThresholdPx
                                                if (nextVal < -threshold && !hasFiredDismissThresholdHaptic) {
                                                    haptics.sheetDetent()
                                                    hasFiredDismissThresholdHaptic = true
                                                } else if (nextVal >= -threshold * 0.8f) {
                                                    hasFiredDismissThresholdHaptic = false
                                                }
                                                target = nextVal
                                                coroutineScope.launch {
                                                    dragOffset.snapTo(nextVal)
                                                }
                                            }

                                            if (!change.pressed) {
                                                val velocity = tracker.calculateVelocity().y
                                                val isFlingUp = if (isTouchInHomeBarZone) {
                                                    velocity < -360f * px && (totalDy < -(10f * px) || target < -(10f * px))
                                                } else {
                                                    velocity < -velocityThresholdPxPerSec && (totalDy < -(18f * px) || target < -(18f * px))
                                                }
                                                val isPulledPastThreshold = if (isTouchInHomeBarZone) {
                                                    target < -(32f * px) || -totalDy >= (32f * px)
                                                } else {
                                                    target < -dismissThresholdPx || -totalDy >= minSwipeUp
                                                }

                                                if (isFlingUp || isPulledPastThreshold) {
                                                    consumed = true
                                                    change.consume()
                                                    if (!isTouchInHomeBarZone && gestureTogether.value && gestureQsExpanded.value && velocity > -1600f * px && target > -screenHeightPx * 0.35f) {
                                                        haptics.sheetDetent()
                                                        coroutineScope.launch {
                                                            viewModel.setQsExpanded(false)
                                                            dragOffset.animateTo(0f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow))
                                                        }
                                                    } else {
                                                        haptics.sheetDetent()
                                                        coroutineScope.launch {
                                                            // Close even if another animation interrupts this one.
                                                            try {
                                                                dragOffset.animateTo(
                                                                    targetValue = -screenHeightPx,
                                                                    animationSpec = spring(dampingRatio = 0.88f, stiffness = 480f),
                                                                    initialVelocity = velocity.coerceIn(-5000f * px, -600f * px),
                                                                )
                                                            } finally {
                                                                onDismiss()
                                                            }
                                                        }
                                                    }
                                                } else if (target > 0f) {
                                                    coroutineScope.launch {
                                                        dragOffset.animateTo(0f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow))
                                                    }
                                                } else if (target < 0f) {
                                                    coroutineScope.launch {
                                                        dragOffset.animateTo(0f, spring(Spring.DampingRatioLowBouncy, Spring.StiffnessMediumLow))
                                                    }
                                                }
                                                break
                                            }
                                        } else {
                                            // When touching inside scrollable feed, allow child views to handle scroll entirely
                                            if (!change.pressed) {
                                                break
                                            }
                                        }
                                    }
                                }
                            }
                            // Moved and scaled on the GPU layer only: no relayout per frame.
                            .graphicsLayer {
                                // Upward travel only: the rubber band past rest (positive offset) neither fades nor shrinks.
                                val f = (-dragOffset.value / screenHeightPx).coerceIn(0f, 1f)
                                val toCorner = scaleOnDrag && closeStyle != com.supershade.plus.PlusSettings.CLOSE_STYLE_UP
                                if (toCorner) {
                                    // Shrinks into the chosen top corner while rising and fading.
                                    val s = (1f - 0.7f * f).coerceIn(0.3f, 1f)
                                    translationY = dragOffset.value * 0.35f
                                    scaleX = s
                                    scaleY = s
                                    transformOrigin = TransformOrigin(
                                        if (closeStyle == com.supershade.plus.PlusSettings.CLOSE_STYLE_LEFT) 0f else 1f,
                                        0f,
                                    )
                                    alpha = (1f - f).coerceIn(0f, 1f)
                                } else {
                                    translationY = dragOffset.value
                                    val panelScale = if (scaleOnDrag) {
                                        (1f - 0.075f * Math.pow(f.toDouble(), 1.25).toFloat()).coerceIn(0.92f, 1f)
                                    } else 1f
                                    scaleX = panelScale
                                    scaleY = panelScale
                                    transformOrigin = TransformOrigin(0.5f, 0f)
                                    // Like the system shade: more see-through the higher it goes while closing.
                                    // Not while it is being pulled down open, so its edge stays under the finger.
                                    alpha = if (scaleOnDrag) (1f - 1.25f * f).coerceIn(0f, 1f) else 1f
                                }
                            }
                            .background(panelBrush),
                    )
 {
                        // Plus: soft drifting colour behind everything, so a dark background has depth.
                        if (plusAmbient && opacity < 0.99f && !isAmoled) {
                            com.supershade.plus.AmbientGlow(tint = ambientTint)
                        }
                        if (backdropTheme == BackdropTheme.LIQUID_GLASS) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.linearGradient(
                                            colors = listOf(
                                                Color.White.copy(alpha = 0.12f),
                                                Color.White.copy(alpha = 0.03f),
                                                Color.Transparent,
                                                MaterialTheme.colorScheme.primary.copy(alpha = 0.07f),
                                                Color.Transparent,
                                            ),
                                            start = Offset.Zero,
                                            end = Offset(1200f, 2200f),
                                        )
                                    ),
                            )
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .displayCutoutPadding()
                                .statusBarsPadding()
                                .navigationBarsPadding(),
                        ) {
                        // Top Status Bar (Clock, Battery, Lock, Settings, Power, Edit)
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            val onOpenEditAction: () -> Unit = {
                                isEditingTiles = !isEditingTiles
                                if (isEditingTiles) {
                                    viewModel.setQsExpanded(true)
                                    if (state.activePanel != ShadePanel.QUICK_SETTINGS) {
                                        viewModel.setActivePanel(ShadePanel.QUICK_SETTINGS)
                                    }
                                    coroutineScope.launch {
                                        pagerState.animateScrollToPage(1)
                                    }
                                }
                            }

                            if (state.theme == ShadeTheme.Pixel) {
                                PixelHeader(
                                    statusBar = state.statusBar,
                                    isEditing = isEditingTiles,
                                    onOpenPowerMenu = { showPowerMenu = true },
                                    onOpenEdit = onOpenEditAction,
                                    onOpenDeviceSettings = { onDismiss() },
                                    onOpenSettings = {
                                        try {
                                            val intent = Intent(context, com.supershade.MainActivity::class.java).apply {
                                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            }
                                            context.startActivity(intent)
                                            onDismiss()
                                        } catch (_: Exception) {}
                                    },
                                    onLockScreen = { viewModel.lockScreen() },
                                )
                            } else {
                                StatusBarRow(
                                    statusBar = state.statusBar,
                                    isEditing = isEditingTiles,
                                    onOpenPowerMenu = { showPowerMenu = true },
                                    onOpenEdit = onOpenEditAction,
                                    onOpenDeviceSettings = {
                                        onDismiss()
                                    },
                                    onOpenSettings = {
                                        try {
                                            val intent = Intent(context, com.supershade.MainActivity::class.java).apply {
                                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            }
                                            context.startActivity(intent)
                                            onDismiss()
                                        } catch (_: Exception) {}
                                    },
                                    onLockScreen = { viewModel.lockScreen() },
                                    // Plus: the active apps button sits in the header's middle.
                                    centerBottom = if (plusActiveApps) {
                                        {
                                            com.supershade.plus.HeaderActiveAppsButton(
                                                apps = activeApps,
                                                onClick = { showActiveApps = true },
                                            )
                                        }
                                    } else null,
                                )
                            }
                        }

                        // Plus: what is in use (camera, microphone) and the active apps button, under the header.
                        if (plusPrivacy || plusActiveApps) {
                            com.supershade.plus.PlusStatusStrip(
                                apps = activeApps,
                                onOpenActiveApps = { showActiveApps = true },
                                showPrivacy = plusPrivacy,
                                // The header has its own button, except in the Pixel header.
                                showActiveApps = state.theme == ShadeTheme.Pixel,
                            )
                        }

                        // Active View Content
                        // TOGETHER mode: single unified vertical feed (One UI 8/9 style)
                        // Separate modes: fluid horizontal panel slide
                        if (isTogether) {
                            // ── TOGETHER MODE: QS tiles on top, notifications below, one scrollable feed ──
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .onGloballyPositioned { touchRegions["together"] = it }
                                    .nestedScroll(nestedScrollConnection)
                                    .verticalScroll(rememberScrollState(), enabled = !isEditingTiles),
                                verticalArrangement = Arrangement.spacedBy(com.supershade.plus.gap(2.dp)),
                            ) {
                                if (state.theme == ShadeTheme.Pixel) {
                                    // ── Pixel Material Expressive Layout in Together Mode ──
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .onGloballyPositioned { touchRegions["qs_drag"] = it }
                                            .draggable(
                                                orientation = Orientation.Vertical,
                                                enabled = !isEditingTiles,
                                                state = rememberDraggableState { delta ->
                                                    // The shade itself is being dragged closed: don't expand the tiles under the finger.
                                                    if (dragOffset.value < 0f) return@rememberDraggableState
                                                    if (delta > 10f && !isQsExpanded) {
                                                        haptics.sheetDetent()
                                                        viewModel.setQsExpanded(true)
                                                    } else if (delta < -10f && isQsExpanded) {
                                                        haptics.sheetDetent()
                                                        viewModel.setQsExpanded(false)
                                                    }
                                                }
                                            )
                                    ) {
                                        PixelQuickSettingsGrid(
                                            tiles = state.tiles,
                                            isExpanded = isQsExpanded,
                                            isEditing = isEditingTiles,
                                            onToggleEdit = { isEditingTiles = !isEditingTiles },
                                            onMoveTile = { from, to -> viewModel.moveTile(from, to) },
                                            onRemoveTile = { viewModel.removeTile(it) },
                                            onAddTile = { viewModel.addTile(it) },
                                            onResetTiles = { viewModel.resetTiles() },
                                            onTileClick = handleTileClick,
                                            onTileLongClick = { viewModel.openTileDetail(it) },
                                        )
                                    }

                                    PixelBrightnessSlider(
                                        brightness = state.brightness,
                                        onBrightnessChange = { viewModel.setBrightness(it) },
                                    )

                                    shadeMedia?.let { media ->
                                        HideableMediaCard(
                                            media = media,
                                            onHide = { viewModel.hideMedia() },
                                            onAlwaysHide = { viewModel.alwaysHideMedia() },
                                            onOpenSettings = { openMediaSettings() },
                                        ) { onLongPress ->
                                        PixelMediaCard(
                                                media = media,
                                                onPlayPause = { viewModel.mediaPlayPause() },
                                                onSkipNext = { viewModel.mediaSkipNext() },
                                                onSkipPrevious = { viewModel.mediaSkipPrevious() },
                                                onSeek = { viewModel.mediaSeek(it) },
                                                mediaCollapsed = mediaCollapsed,
                                                onToggleCollapse = { toggleMediaCollapse() },
                                                modifier = Modifier.openMediaOnTap(onLongPress) { viewModel.openMediaApp() },
                                            )
                                        }
                                    }
                                } else {
                                    // ── One UI Layout in Together Mode ──
                                    val verticalTogether = plusVertical && state.theme == ShadeTheme.OneUI &&
                                        state.showWideCards && isQsExpanded && !isEditingTiles && hasWifiAndBt
                                    // Compact QS row (always visible at top, draggable to expand/collapse with spring physics)
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .onGloballyPositioned { touchRegions["qs_drag"] = it }
                                            .draggable(
                                                orientation = Orientation.Vertical,
                                                enabled = !isEditingTiles,
                                                state = rememberDraggableState { delta ->
                                                    // The shade itself is being dragged closed: don't expand the tiles under the finger.
                                                    if (dragOffset.value < 0f) return@rememberDraggableState
                                                    if (delta > 10f && !isQsExpanded) {
                                                        haptics.sheetDetent()
                                                        viewModel.setQsExpanded(true)
                                                    } else if (delta < -10f && isQsExpanded) {
                                                        haptics.sheetDetent()
                                                        viewModel.setQsExpanded(false)
                                                    }
                                                }
                                            )
                                    ) {
                                        QuickSettingsGrid(
                                            tiles = state.tiles,
                                            theme = state.theme,
                                            isShizukuConnected = state.isShizukuConnected,
                                            isExpanded = isQsExpanded,
                                            tileShape = state.tileShape,
                                            tileSize = state.tileSize,
                                            tileColumns = state.tileColumns,
                                            showWideCards = isQsExpanded && state.showWideCards,
                                            isEditing = isEditingTiles,
                                            verticalSliders = if (verticalTogether) { m ->
                                                com.supershade.plus.VerticalSliderPair(
                                                    brightness = state.brightness,
                                                    onBrightnessChange = { viewModel.setBrightness(it) },
                                                    onOpenVolumeMixer = { viewModel.openSoundModeDetail() },
                                                    onLeftShade = onDismiss,
                                                    modifier = m,
                                                )
                                            } else null,
                                            onToggleEdit = { isEditingTiles = !isEditingTiles },
                                            onMoveTile = { from, to -> viewModel.moveTile(from, to) },
                                            onRemoveTile = { viewModel.removeTile(it) },
                                            onAddTile = { viewModel.addTile(it) },
                                            onResetTiles = { viewModel.resetTiles() },
                                            onTileClick = handleTileClick,
                                            onTileLongClick = { viewModel.openTileDetail(it) },
                                            deviceControlMode = state.deviceControlMode,
                                            onRestoreDeviceControl = { viewModel.setDeviceControlMode(com.supershade.settings.DeviceControlMode.SHOW_WHEN_EXPANDED) },
                                        )
                                    }

                                    AnimatedVisibility(
                                        visible = (state.theme == ShadeTheme.OneUI) && (isEditingTiles || (state.deviceControlMode == com.supershade.settings.DeviceControlMode.SHOW_ALWAYS) || (state.deviceControlMode == com.supershade.settings.DeviceControlMode.SHOW_WHEN_EXPANDED && isQsExpanded)),
                                        enter = expandVertically(spring(0.8f, 380f)) + fadeIn(tween(140)),
                                        exit = shrinkVertically(tween(160)) + fadeOut(tween(120)),
                                    ) {
                                        OneUIDeviceControlRow(
                                            mode = state.deviceControlMode,
                                            isExpanded = isQsExpanded,
                                            isEditing = isEditingTiles,
                                            onRemove = { viewModel.setDeviceControlMode(com.supershade.settings.DeviceControlMode.DONT_SHOW) },
                                            onChangeMode = { viewModel.setDeviceControlMode(it) },
                                            onDismissShade = onDismiss,
                                        )
                                    }

                                    // Tactile Sliders Island in Together mode:
                                    // Brightness slider is always accessible at top (matching One UI compact quick panel);
                                    // Volume slider expands smoothly when QS is expanded.
                                    // Plus: with vertical sliders on, the tall ones beside the cards replace it.
                                    if (!verticalTogether) Surface(
                                        shape = shapeScheme.container,
                                        color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.55f),
                                        border = getCardBorder(),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 14.dp, vertical = 2.dp),
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 8.dp, vertical = 4.dp),
                                            verticalArrangement = Arrangement.spacedBy(com.supershade.plus.gap(4.dp)),
                                        ) {
                                            BrightnessSlider(
                                                brightness = state.brightness,
                                                onBrightnessChange = { viewModel.setBrightness(it) },
                                                compact = false,
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                            AnimatedVisibility(
                                                visible = isQsExpanded,
                                                enter = expandVertically(spring(0.8f, 380f)) + fadeIn(tween(140)),
                                                exit = shrinkVertically(tween(160)) + fadeOut(tween(120)),
                                            ) {
                                                VolumeSlider(
                                                    compact = false,
                                                    onOpenVolumeMixer = { viewModel.openSoundModeDetail() },
                                                    modifier = Modifier.fillMaxWidth(),
                                                )
                                            }
                                        }
                                    }

                                    // Media card
                                    shadeMedia?.let { media ->
                                        HideableMediaCard(
                                            media = media,
                                            onHide = { viewModel.hideMedia() },
                                            onAlwaysHide = { viewModel.alwaysHideMedia() },
                                            onOpenSettings = { openMediaSettings() },
                                        ) { onLongPress ->
                                        MediaCard(
                                                media = media,
                                                onPlayPause = { viewModel.mediaPlayPause() },
                                                onSkipNext = { viewModel.mediaSkipNext() },
                                                onSkipPrevious = { viewModel.mediaSkipPrevious() },
                                                onSeek = { viewModel.mediaSeek(it) },
                                                mediaCollapsed = mediaCollapsed,
                                                onToggleCollapse = { toggleMediaCollapse() },
                                                onOpenApp = { viewModel.openMediaApp() },
                                                onLongPress = onLongPress,
                                            )
                                        }
                                    }
                                }

                                // Category bar + notification feed (inline, not in a nested LazyColumn
                                // since we're inside verticalScroll — so we expand the list inline)
                                val showCategoriesTogether = state.showCategoryBar &&
                                    state.classificationMode != com.supershade.settings.ClassificationMode.UNIFIED &&
                                    state.allNotifications.isNotEmpty()
                                if (showCategoriesTogether) {
                                    val activeCategories = remember(state.classificationMode) {
                                        com.supershade.settings.categoriesForMode(state.classificationMode)
                                    }
                                    CategoryBar(
                                        categories = activeCategories,
                                        selected = state.selectedCategory,
                                        onSelect = { viewModel.selectCategory(it) },
                                        counts = categoryCounts,
                                        mode = state.classificationMode,
                                    )
                                }

                                // In TOGETHER mode we use a non-lazy feed to stay inside the outer scroll
                                AnimatedContent(
                                    targetState = state.selectedCategory,
                                    transitionSpec = {
                                        (fadeIn(animationSpec = tween(180)) + slideInHorizontally(
                                            animationSpec = spring(dampingRatio = 0.85f, stiffness = 450f),
                                            initialOffsetX = { fullWidth -> if (targetState.ordinal > initialState.ordinal) fullWidth / 4 else -fullWidth / 4 }
                                        )).togetherWith(
                                            fadeOut(animationSpec = tween(140)) + slideOutHorizontally(
                                                animationSpec = spring(dampingRatio = 0.85f, stiffness = 450f),
                                                targetOffsetX = { fullWidth -> if (targetState.ordinal > initialState.ordinal) -fullWidth / 4 else fullWidth / 4 }
                                            )
                                        )
                                    },
                                    label = "togetherCategoryTransition",
                                ) { _ ->
                                    TogetherNotificationFeed(
                                        notifications = state.visibleNotifications,
                                        onDismiss = { viewModel.dismissNotification(it) },
                                        onClearAll = { viewModel.clearAllNotifications() },
                                        onNotificationClick = { notification ->
                                            viewModel.launchNotification(notification)
                                            onDismiss()
                                        },
                                        onSnooze = { key, delayMs -> viewModel.snoozeNotification(key, delayMs) },
                                        onHideChannel = { pkg, ch -> viewModel.hideNotificationChannel(pkg, ch) },
                                        onOpenHistory = { viewModel.openHistorySheet() },
                                        pinnedKeys = state.pinnedKeys,
                                        onTogglePin = { viewModel.togglePinNotification(it) },
                                        compact = state.isNotificationCompact,
                                        onReply = { note, _ -> viewModel.recordReply(note) },
                                    )
                                }
                            }
                        } else {

                        // Separate/Combined panels: fluid continuous horizontal page tracking (One UI 9 style)
                        HorizontalPager(
                            state = pagerState,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            userScrollEnabled = !isEditingTiles,
                            beyondViewportPageCount = 1,
                        ) { page ->
                            val pageOffset = (pagerState.currentPage - page) + pagerState.currentPageOffsetFraction
                            val clampedOffset = pageOffset.coerceIn(-1f, 1f)
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        // Plus: a swipe that goes to Control Center leaves the notifications
                                        // in place and never shows the quick settings page.
                                        val toSystemCc = pageSwipeToSystemCc && !ccUnavailable &&
                                            (pageDragFrom == 0 || ccHandoff)
                                        if (toSystemCc) {
                                            if (page == 0) translationX = pageOffset * size.width
                                            alpha = if (page == 0) 1f else 0f
                                            return@graphicsLayer
                                        }
                                        alpha = 1f - kotlin.math.abs(clampedOffset) * 0.20f
                                        scaleX = 1f - kotlin.math.abs(clampedOffset) * 0.025f
                                        scaleY = 1f - kotlin.math.abs(clampedOffset) * 0.025f
                                    }
                            ) {
                                if (page == 0) {
                                    Column(modifier = Modifier.fillMaxSize()) {
                                        // Media playback card (if active)
                                    shadeMedia?.let { media ->
                                        HideableMediaCard(
                                            media = media,
                                            onHide = { viewModel.hideMedia() },
                                            onAlwaysHide = { viewModel.alwaysHideMedia() },
                                            onOpenSettings = { openMediaSettings() },
                                        ) { onLongPress ->
                                        if (state.theme == ShadeTheme.Pixel) {
                                            PixelMediaCard(
                                                media = media,
                                                onPlayPause = { viewModel.mediaPlayPause() },
                                                onSkipNext = { viewModel.mediaSkipNext() },
                                                onSkipPrevious = { viewModel.mediaSkipPrevious() },
                                                onSeek = { viewModel.mediaSeek(it) },
                                                mediaCollapsed = mediaCollapsed,
                                                onToggleCollapse = { toggleMediaCollapse() },
                                                modifier = Modifier.openMediaOnTap(onLongPress) { viewModel.openMediaApp() },
                                            )
                                        } else {
                                            MediaCard(
                                                media = media,
                                                onPlayPause = { viewModel.mediaPlayPause() },
                                                onSkipNext = { viewModel.mediaSkipNext() },
                                                onSkipPrevious = { viewModel.mediaSkipPrevious() },
                                                onSeek = { viewModel.mediaSeek(it) },
                                                mediaCollapsed = mediaCollapsed,
                                                onToggleCollapse = { toggleMediaCollapse() },
                                                onOpenApp = { viewModel.openMediaApp() },
                                                onLongPress = onLongPress,
                                            )
                                        }
                                        }
                                    }

                                    // Notification category bar
                                    val showCategoriesSplit = state.showCategoryBar &&
                                        state.classificationMode != com.supershade.settings.ClassificationMode.UNIFIED &&
                                        state.allNotifications.isNotEmpty()
                                    if (showCategoriesSplit) {
                                        val activeCategories = remember(state.classificationMode) {
                                            com.supershade.settings.categoriesForMode(state.classificationMode)
                                        }
                                        CategoryBar(
                                            categories = activeCategories,
                                            selected = state.selectedCategory,
                                            onSelect = { viewModel.selectCategory(it) },
                                            counts = categoryCounts,
                                            mode = state.classificationMode,
                                        )
                                    }

                                    // Notification feed with full remaining space and responsive nested-scroll coordination
                                    AnimatedContent(
                                        targetState = state.selectedCategory,
                                        transitionSpec = {
                                            (fadeIn(animationSpec = tween(180)) + slideInHorizontally(
                                                animationSpec = spring(dampingRatio = 0.85f, stiffness = 450f),
                                                initialOffsetX = { fullWidth -> if (targetState.ordinal > initialState.ordinal) fullWidth / 4 else -fullWidth / 4 }
                                            )).togetherWith(
                                                fadeOut(animationSpec = tween(140)) + slideOutHorizontally(
                                                    animationSpec = spring(dampingRatio = 0.85f, stiffness = 450f),
                                                    targetOffsetX = { fullWidth -> if (targetState.ordinal > initialState.ordinal) -fullWidth / 4 else fullWidth / 4 }
                                                )
                                            )
                                        },
                                        label = "separateCategoryTransition",
                                        modifier = Modifier
                                            .weight(1f)
                                            .onGloballyPositioned { touchRegions["feed"] = it }
                                            .nestedScroll(nestedScrollConnection),
                                    ) { _ ->
                                        NotificationFeed(
                                            notifications = state.visibleNotifications,
                                            onDismiss = { viewModel.dismissNotification(it) },
                                            onClearAll = { viewModel.clearAllNotifications() },
                                            onNotificationClick = { notification ->
                                                viewModel.launchNotification(notification)
                                                onDismiss()
                                            },
                                            onSnooze = { key, delayMs -> viewModel.snoozeNotification(key, delayMs) },
                                            onHideChannel = { pkg, ch -> viewModel.hideNotificationChannel(pkg, ch) },
                                            onOpenHistory = { viewModel.openHistorySheet() },
                                            pinnedKeys = state.pinnedKeys,
                                            onTogglePin = { viewModel.togglePinNotification(it) },
                                            compact = state.isNotificationCompact,
                                            onReply = { note, _ -> viewModel.recordReply(note) },
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    }
                                }
                            } else {
                                // QUICK SETTINGS PANEL (Full Control Center)
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .onGloballyPositioned { touchRegions["qs_page"] = it }
                                        .nestedScroll(nestedScrollConnection)
                                        .verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(com.supershade.plus.gap(4.dp)),
                                ) {
                                    if (state.theme == ShadeTheme.Pixel) {
                                        PixelQuickSettingsGrid(
                                            tiles = state.tiles,
                                            isExpanded = true,
                                            isEditing = isEditingTiles,
                                            onToggleEdit = { isEditingTiles = !isEditingTiles },
                                            onMoveTile = { from, to -> viewModel.moveTile(from, to) },
                                            onRemoveTile = { viewModel.removeTile(it) },
                                            onAddTile = { viewModel.addTile(it) },
                                            onResetTiles = { viewModel.resetTiles() },
                                            onTileClick = handleTileClick,
                                            onTileLongClick = { viewModel.openTileDetail(it) },
                                        )

                                        PixelBrightnessSlider(
                                            brightness = state.brightness,
                                            onBrightnessChange = { viewModel.setBrightness(it) },
                                        )

                                        shadeMedia?.let { media ->
                                        HideableMediaCard(
                                            media = media,
                                            onHide = { viewModel.hideMedia() },
                                            onAlwaysHide = { viewModel.alwaysHideMedia() },
                                            onOpenSettings = { openMediaSettings() },
                                        ) { onLongPress ->
                                            PixelMediaCard(
                                                media = media,
                                                onPlayPause = { viewModel.mediaPlayPause() },
                                                onSkipNext = { viewModel.mediaSkipNext() },
                                                onSkipPrevious = { viewModel.mediaSkipPrevious() },
                                                onSeek = { viewModel.mediaSeek(it) },
                                                mediaCollapsed = mediaCollapsed,
                                                onToggleCollapse = { toggleMediaCollapse() },
                                                modifier = Modifier.openMediaOnTap(onLongPress) { viewModel.openMediaApp() },
                                            )
                                        }
                                    }
                                    } else {
                                        val verticalSeparate = plusVertical && state.theme == ShadeTheme.OneUI &&
                                            state.showWideCards && !isEditingTiles && hasWifiAndBt
                                        QuickSettingsGrid(
                                            tiles = state.tiles,
                                            theme = state.theme,
                                            isShizukuConnected = state.isShizukuConnected,
                                            isExpanded = true,
                                            tileShape = state.tileShape,
                                            tileSize = state.tileSize,
                                            tileColumns = state.tileColumns,
                                            showWideCards = state.showWideCards,
                                            isEditing = isEditingTiles,
                                            verticalSliders = if (verticalSeparate) { m ->
                                                com.supershade.plus.VerticalSliderPair(
                                                    brightness = state.brightness,
                                                    onBrightnessChange = { viewModel.setBrightness(it) },
                                                    onOpenVolumeMixer = { viewModel.openSoundModeDetail() },
                                                    onLeftShade = onDismiss,
                                                    modifier = m,
                                                )
                                            } else null,
                                            onToggleEdit = { isEditingTiles = !isEditingTiles },
                                            onMoveTile = { from, to -> viewModel.moveTile(from, to) },
                                            onRemoveTile = { viewModel.removeTile(it) },
                                            onAddTile = { viewModel.addTile(it) },
                                            onResetTiles = { viewModel.resetTiles() },
                                            onTileClick = handleTileClick,
                                            onTileLongClick = { viewModel.openTileDetail(it) },
                                            deviceControlMode = state.deviceControlMode,
                                            onRestoreDeviceControl = { viewModel.setDeviceControlMode(com.supershade.settings.DeviceControlMode.SHOW_WHEN_EXPANDED) },
                                        )

                                        if (state.theme == ShadeTheme.OneUI) {
                                            OneUIDeviceControlRow(
                                                mode = state.deviceControlMode,
                                                isExpanded = true,
                                                isEditing = isEditingTiles,
                                                onRemove = { viewModel.setDeviceControlMode(com.supershade.settings.DeviceControlMode.DONT_SHOW) },
                                                onChangeMode = { viewModel.setDeviceControlMode(it) },
                                                onDismissShade = onDismiss,
                                            )
                                        }

                                        // Full tactile sliders island (Brightness & Volume)
                                        // Plus: with vertical sliders on, the tall ones beside the cards replace it.
                                        if (!verticalSeparate) Surface(
                                            shape = shapeScheme.container,
                                            color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.55f),
                                            border = getCardBorder(),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 14.dp, vertical = 3.dp),
                                        ) {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                                verticalArrangement = Arrangement.spacedBy(com.supershade.plus.gap(6.dp)),
                                            ) {
                                                BrightnessSlider(
                                                    brightness = state.brightness,
                                                    onBrightnessChange = { viewModel.setBrightness(it) },
                                                    compact = false,
                                                    modifier = Modifier.fillMaxWidth(),
                                                )
                                                VolumeSlider(
                                                    compact = false,
                                                    onOpenVolumeMixer = { viewModel.openSoundModeDetail() },
                                                    modifier = Modifier.fillMaxWidth(),
                                                )
                                            }
                                        }

                                        // Media playback card (if active)
                                        shadeMedia?.let { media ->
                                        HideableMediaCard(
                                            media = media,
                                            onHide = { viewModel.hideMedia() },
                                            onAlwaysHide = { viewModel.alwaysHideMedia() },
                                            onOpenSettings = { openMediaSettings() },
                                        ) { onLongPress ->
                                            MediaCard(
                                                media = media,
                                                onPlayPause = { viewModel.mediaPlayPause() },
                                                onSkipNext = { viewModel.mediaSkipNext() },
                                                onSkipPrevious = { viewModel.mediaSkipPrevious() },
                                                onSeek = { viewModel.mediaSeek(it) },
                                                mediaCollapsed = mediaCollapsed,
                                                onToggleCollapse = { toggleMediaCollapse() },
                                                onOpenApp = { viewModel.openMediaApp() },
                                                onLongPress = onLongPress,
                                            )
                                        }
                                    }
                                    }
                                }
                            }
                        }
                    }
                } // end else isTogether

                        // Bottom Panel Switcher Pill (accessibility and quick-switching dock)
                        if (state.showPanelSwitcherPill) {
                            if (!isCombined) {
                                // Separate (Split) mode: Horizontal segmented pill dock
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.50f),
                                        border = getCardBorder(),
                                    ) {
                                        Row(modifier = Modifier.padding(3.dp)) {
                                            Surface(
                                                shape = RoundedCornerShape(50),
                                                color = if (state.activePanel == ShadePanel.NOTIFICATIONS) MaterialTheme.colorScheme.primary else Color.Transparent,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(50))
                                                    .clickable {
                                                        haptics.lightTap()
                                                        viewModel.setActivePanel(ShadePanel.NOTIFICATIONS)
                                                    },
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                ) {
                                                    Text(
                                                        text = "Notifications",
                                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                                        color = if (state.activePanel == ShadePanel.NOTIFICATIONS) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                    if (state.allNotifications.isNotEmpty()) {
                                                        Surface(
                                                            shape = CircleShape,
                                                            color = if (state.activePanel == ShadePanel.NOTIFICATIONS) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.25f) else MaterialTheme.colorScheme.surfaceVariant,
                                                            modifier = Modifier.size(18.dp),
                                                        ) {
                                                            Box(contentAlignment = Alignment.Center) {
                                                                Text(
                                                                    text = "${state.allNotifications.size}",
                                                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                                                                    color = if (state.activePanel == ShadePanel.NOTIFICATIONS) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary,
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }

                                            Surface(
                                                shape = RoundedCornerShape(50),
                                                color = if (state.activePanel == ShadePanel.QUICK_SETTINGS) MaterialTheme.colorScheme.primary else Color.Transparent,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(50))
                                                    .clickable {
                                                        haptics.lightTap()
                                                        viewModel.setActivePanel(ShadePanel.QUICK_SETTINGS)
                                                    },
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                ) {
                                                    Text(
                                                        text = "Quick Settings",
                                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                                        color = if (state.activePanel == ShadePanel.QUICK_SETTINGS) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            } else {
                                // Combined (Together) mode: Vertical compact pill button
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.50f),
                                        border = getCardBorder(),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(50))
                                            .clickable {
                                                haptics.lightTap()
                                                if (state.activePanel == ShadePanel.NOTIFICATIONS) {
                                                    viewModel.setActivePanel(ShadePanel.QUICK_SETTINGS)
                                                } else {
                                                    viewModel.setActivePanel(ShadePanel.NOTIFICATIONS)
                                                }
                                            },
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            Icon(
                                                imageVector = if (state.activePanel == ShadePanel.NOTIFICATIONS)
                                                    Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Text(
                                                text = if (state.activePanel == ShadePanel.NOTIFICATIONS)
                                                    "Quick Settings" else "Notifications",
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 11.sp),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Bottom drag-handle — swipe up to dismiss with spring physics, or tap for fast quick-close
                        // Derived and stepped: only the steps recompose, not every frame of a drag.
                        val handlePullProgress by remember(dismissThresholdPx) {
                            derivedStateOf {
                                val raw = (-dragOffset.value / dismissThresholdPx).coerceIn(0f, 1.5f)
                                kotlin.math.round(raw * 10f) / 10f
                            }
                        }
                        val animatedHandleWidth by animateDpAsState(
                            targetValue = (44 + 24 * handlePullProgress).dp,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioMediumBouncy,
                                stiffness = Spring.StiffnessMediumLow,
                            ),
                            label = "handleWidth",
                        )
                        val animatedHandleAlpha by animateFloatAsState(
                            targetValue = (0.40f + 0.35f * handlePullProgress).coerceIn(0.40f, 0.85f),
                            animationSpec = tween(120),
                            label = "handleAlpha",
                        )

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 52.dp)
                                .clickable {
                                    haptics.sheetDetent()
                                    coroutineScope.launch {
                                        dragOffset.animateTo(-screenHeightPx, tween(180))
                                        onDismiss()
                                    }
                                }
                                // Dragging is handled by the panel-wide gesture above (this handle
                                // sits in its bottom zone). A second drag owner here made both move
                                // the panel and race on release: dismiss vs spring back.
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(animatedHandleWidth)
                                    .height(5.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = animatedHandleAlpha)),
                            )
                        }
                    }

                    // Floating Notification Undo Pill
                    NotificationUndoBar(
                        lastDismissed = state.lastDismissedNotification,
                        onUndo = { viewModel.undoDismissNotification() },
                        onClearUndo = { viewModel.clearUndoNotification() },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 36.dp),
                    )

                    // "YouTube hidden · Undo" after the media card is swiped or long-press hidden.
                    MediaHiddenUndoBar(
                        // One pill at a time: they sit in the same spot.
                        hiddenPackage = state.lastHiddenMediaPackage.takeIf { state.lastDismissedNotification == null },
                        onUndo = { viewModel.undoHideMedia() },
                        onClearUndo = { viewModel.clearUndoHideMedia() },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 36.dp),
                    )
                }
            }
            }

            // In-shade Tile Detail Sheet (Flashlight multi-level control, Wi-Fi details, Bluetooth devices)
            // Keep the last detail so the close animation still has a sheet to slide out.
            var lastTileDetail by remember { mutableStateOf(state.activeTileDetail) }
            val tileDetailNow = state.activeTileDetail
            if (tileDetailNow != null && tileDetailNow != lastTileDetail) {
                SideEffect { lastTileDetail = tileDetailNow }
            }
            AnimatedVisibility(
                visible = state.activeTileDetail != null,
                enter = slideInVertically(spring(dampingRatio = 0.82f, stiffness = 420f)) { it } + fadeIn(tween(160)),
                exit = slideOutVertically(tween(180)) { it } + fadeOut(tween(140)),
            ) {
                (state.activeTileDetail ?: lastTileDetail)?.let { detail ->
                    QuickTileDetailSheet(
                        detailState = detail,
                        onDismiss = { viewModel.closeTileDetail() },
                        onSetTorchStrength = { viewModel.setTorchStrength(it) },
                        onToggleTorch = { viewModel.toggleTorchInDetail() },
                        onSetRingerMode = { viewModel.setRingerModeInDetail(it) },
                        onSetStreamVolume = { stream, vol -> viewModel.setStreamVolumeInDetail(stream, vol) },
                        onToggleDnd = { viewModel.toggleDndInDetail() },
                        onSetDndDuration = { viewModel.setDndDuration(it) },
                        onToggleHotspot = { viewModel.toggleHotspotInDetail() },
                    )
                }
            }

            // Plus: the active apps list, over the panel
            AnimatedVisibility(
                visible = showActiveApps,
                enter = fadeIn(tween(160)) + scaleIn(spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 420f), initialScale = 0.94f),
                exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = 0.94f),
            ) {
                com.supershade.plus.ActiveAppsSheet(
                    apps = activeApps,
                    onDismiss = { showActiveApps = false },
                    onLeftShade = {
                        showActiveApps = false
                        onDismiss()
                    },
                )
            }

            // Plus: the media output panel, over the panel
            com.supershade.plus.MediaOutputHost(
                media = state.media,
                onPlayPause = { viewModel.mediaPlayPause() },
                onSkipNext = { viewModel.mediaSkipNext() },
                onSkipPrevious = { viewModel.mediaSkipPrevious() },
                onLeftShade = { onDismiss() },
            )

            // Quick Power Menu Dialog (Overlaid on top of shade panel)
            AnimatedVisibility(
                visible = showPowerMenu,
                enter = fadeIn(tween(160)) + scaleIn(spring(dampingRatio = 0.82f, stiffness = 420f), initialScale = 0.92f),
                exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = 0.92f),
            ) {
                PowerMenuDialog(
                    onDismiss = { showPowerMenu = false },
                    onLockScreen = {
                        showPowerMenu = false
                        viewModel.lockScreen()
                        onDismiss()
                    },
                    onRestart = {
                        showPowerMenu = false
                        viewModel.restartDevice()
                        onDismiss()
                    },
                    onPowerOff = {
                        showPowerMenu = false
                        viewModel.powerOffDevice()
                        onDismiss()
                    },
                    onSystemPowerDialog = {
                        showPowerMenu = false
                        viewModel.openSystemPowerDialog()
                        onDismiss()
                    },
                    onRestartSystemUI = {
                        showPowerMenu = false
                        viewModel.restartSystemUI()
                        onDismiss()
                    },
                    onRebootRecovery = {
                        showPowerMenu = false
                        viewModel.rebootRecovery()
                        onDismiss()
                    },
                    onRebootBootloader = {
                        showPowerMenu = false
                        viewModel.rebootBootloader()
                        onDismiss()
                    },
                    isShizukuActive = state.isShizukuConnected,
                )
            }

            // In-shade Notification History Sheet (Dismissed notifications log)
            NotificationHistorySheet(
                isOpen = state.isHistorySheetOpen,
                history = state.dismissedHistory,
                onDismiss = { viewModel.closeHistorySheet() },
                onClearHistory = { viewModel.clearDismissedHistory() },
                snoozedRecords = state.snoozedRecords,
                onUnsnooze = { viewModel.unsnoozeNotification(it) },
            )
        } }
        }
    }
}

/** Taps on the media card that no control handles open the playing app. */
private fun Modifier.openMediaOnTap(onLongPress: (() -> Unit)?, onOpen: () -> Unit): Modifier = combinedClickable(
    interactionSource = null,
    indication = null,
    onClickLabel = "Open app",
    onLongClickLabel = "Hide options",
    onLongClick = onLongPress,
    onClick = onOpen,
)

/**
 * Springs the shade to fully open (0) and stops right there: it can't overshoot past the top and
 * bounce back down. The upper bound is lifted again afterwards, for the overscroll rubber band.
 */
private suspend fun settleOpen(
    offset: Animatable<Float, androidx.compose.animation.core.AnimationVector1D>,
    spec: androidx.compose.animation.core.AnimationSpec<Float>,
    initialVelocity: Float,
) {
    try {
        if (offset.value <= 0f) offset.updateBounds(upperBound = 0f)
        offset.animateTo(0f, spec, initialVelocity)
    } finally {
        offset.updateBounds(upperBound = null)
    }
}

/** Plus: how far (fraction of the page) a swipe left must go before HyperOS's Control Center opens. */
private const val CC_SWIPE_START_FRACTION = 0.06f
