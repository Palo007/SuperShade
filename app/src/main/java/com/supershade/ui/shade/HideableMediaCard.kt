package com.supershade.ui.shade

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.supershade.domain.media.MediaState
import com.supershade.haptics.LocalSuperHaptics
import com.supershade.haptics.SuperHaptics
import com.supershade.ui.theme.LocalShadeTheme
import com.supershade.ui.theme.ShadeTheme

/**
 * The shade's media card, made hideable: swipe it sideways, or long-press it for
 * Hide / Always hide [app] / Media settings. A hidden player comes back when it plays again.
 * The voice recorder card can't be hidden (it's a recording in progress, not a player).
 *
 * [content] gets the long-press handler to hand to the card, so the card's own tap
 * (open the player) and the long-press share one gesture detector.
 */
@Composable
fun HideableMediaCard(
    media: MediaState,
    onHide: () -> Unit,
    onAlwaysHide: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (onLongPress: (() -> Unit)?) -> Unit,
) {
    if (media.isRecording) {
        Box(modifier) { content(null) }
        return
    }
    val context = LocalContext.current
    val haptics: SuperHaptics = LocalSuperHaptics.current ?: remember(context) { SuperHaptics(context) }
    val theme = LocalShadeTheme.current
    // Keyed by player: a fresh card (after Undo or another app) starts at rest.
    val swipeState = rememberFluidSwipeState(media.packageName)
    // Also keyed by player: if another player takes the card, an open menu closes instead of
    // "Always hide" turning into the other app under the finger.
    var menuOpen by remember(media.packageName) { mutableStateOf(false) }
    // Force stop asks for a second tap (as on notification cards).
    var confirmStop by remember(media.packageName) { mutableStateOf(false) }
    val appStopper = com.supershade.plus.LocalNotificationAppStopper.current
    val appName = remember(media.packageName) {
        try {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(media.packageName, 0)).toString()
        } catch (_: Exception) {
            media.packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() }
        }
    }

    FluidSwipeToDismiss(
        state = swipeState,
        onDismissed = { onHide() },
        modifier = modifier.fillMaxWidth(),
        backgroundContent = {
            SwipeDismissHint(
                swipeState,
                when (theme) {
                    is ShadeTheme.Cyberpunk -> "[HIDE_PLAYER]"
                    is ShadeTheme.Nothing -> "HIDE"
                    else -> if (media.isPlaying) "Pause & hide" else "Hide"
                },
            )
        },
    ) {
        Box {
            content {
                haptics.lightTap()
                menuOpen = true
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false; confirmStop = false }) {
                DropdownMenuItem(
                    text = {
                        Text(
                            if (media.isPlaying) "Pause & hide" else "Hide",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    },
                    leadingIcon = { Icon(Icons.Default.VisibilityOff, contentDescription = null, modifier = Modifier.size(20.dp)) },
                    onClick = { menuOpen = false; onHide() },
                )
                DropdownMenuItem(
                    text = { Text("Always hide $appName", style = MaterialTheme.typography.bodyMedium) },
                    leadingIcon = { Icon(Icons.Default.Block, contentDescription = null, modifier = Modifier.size(20.dp)) },
                    onClick = { menuOpen = false; onAlwaysHide() },
                )
                DropdownMenuItem(
                    text = { Text("Media settings…", style = MaterialTheme.typography.bodyMedium) },
                    leadingIcon = { Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(20.dp)) },
                    onClick = { menuOpen = false; onOpenSettings() },
                )
                if (appStopper != null) {
                    DropdownMenuItem(
                        text = { Text("App info", style = MaterialTheme.typography.bodyMedium) },
                        leadingIcon = { Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(20.dp)) },
                        onClick = { menuOpen = false; appStopper.openAppInfo(media.packageName) },
                    )
                    if (appStopper.canStop(media.packageName)) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (confirmStop) "Tap again to stop $appName" else "Force stop app",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.StopCircle,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            },
                            onClick = {
                                if (!confirmStop) {
                                    haptics.lightTap()
                                    confirmStop = true
                                } else {
                                    haptics.sheetDetent()
                                    confirmStop = false
                                    menuOpen = false
                                    appStopper.stop(media.packageName)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}
