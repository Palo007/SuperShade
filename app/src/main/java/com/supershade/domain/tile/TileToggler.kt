package com.supershade.domain.tile

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.provider.Settings
import com.supershade.service.NotificationCollector
import com.supershade.settings.ShadeSettings
import com.supershade.shizuku.StatusBarGovernor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class TileToggler(
    private val context: Context,
    private val governor: StatusBarGovernor,
    private val tileRepo: TileRepository? = null,
    private val settings: ShadeSettings? = null,
    private val audioRepo: com.supershade.domain.audio.AudioRepository? = null,
) {
    // SupervisorJob: one failed launch (a DataStore write error, say) must not cancel the scope,
    // which would silently stop the torch level collector and every later launch.
    private val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var preferredTorchLevel: Int = 3
    private val a11yTiles = AccessibilityTileLauncher(context)

    init {
        settings?.let { s ->
            coroutineScope.launch {
                s.torchStrengthLevel.collect { preferredTorchLevel = it }
            }
        }
    }
    /**
     * Counts screens opened outside SuperShade. A toggle compares it before and after, so taps on
     * two tiles at once can't clear each other's "the shade should get out of the way".
     */
    private val screensOpened = java.util.concurrent.atomic.AtomicInteger()
    private fun markLeftShade() { screensOpened.incrementAndGet() }
    /** Tiles whose toggle (and its check) is still running: a second tap on them is ignored. */
    private val busyTiles = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Toggles [tile]. Returns true if it opened another screen, so the shade should close. */
    suspend fun toggle(tile: TileDefinition): Boolean {
        // A double tap would flip it back while the first tap's check still waits for the first
        // state, and then report a failure for a toggle that worked.
        if (!busyTiles.add(tile.id)) return false
        val before = screensOpened.get()
        return try {
            toggleTile(tile, before)
            screensOpened.get() != before
        } finally {
            busyTiles.remove(tile.id)
        }
    }

    private suspend fun toggleTile(tile: TileDefinition, before: Int) {
        val action = tileActionFor(tile.id, tile.componentName)
        val newState = !tile.isActive

        // Optimistically update visual state immediately so touch feels instant
        tileRepo?.setTileActiveOptimistic(tile.id, newState)

        // The rest makes binder calls (settings, audio, camera, package manager) and polls the
        // state in verifyAfterAct: off the main thread, where the tap arrives.
        withContext(Dispatchers.IO) { actOnTile(tile, action, newState, before) }
    }

    private suspend fun actOnTile(tile: TileDefinition, action: TileAction, newState: Boolean, before: Int) {
        try {
            // Only another app's tile can belong to an accessibility service.
            val a11yService = if (action == TileAction.APP_TILE) a11yTiles.serviceForTile(tile.componentName) else null
            if (a11yService != null) {
                // Accessibility service tiles (Select to Speak...): SystemUI drops click-tile for them
                // while its panel is closed, so start the service's shortcut directly.
                if (a11yTiles.launch(a11yService)) {
                    markLeftShade()
                } else {
                    pressAppTile(tile)
                }
            } else {
                performAction(tile, action, newState)
                verifyAfterAct(tile, action, newState, before)
            }
        } finally {
            // Confirm actual hardware state after driver applies change
            delay(250L)
            tileRepo?.refreshActiveStates()
        }
    }

    private suspend fun performAction(tile: TileDefinition, action: TileAction, newState: Boolean) {
        when (action) {
            // Other apps' tiles. On HyperOS, `click-tile` reaches Control Center but is dropped
            // because the tile's service is only bound while Control Center itself is open
            // (logcat: "CustomTileExt: handleClick ... TileServiceManager: isBound: false"),
            // and nothing outside SystemUI may bind it. Press it through Control Center via
            // Shizuku, else open the tile's app instead of doing nothing.
            TileAction.APP_TILE -> pressAppTile(tile)

            // Settings tile and tiles that only open a screen: just opens Settings.
            TileAction.OPEN_SETTINGS -> openSettings(tile)

            // Wallet: the payment app, not the Settings home page.
            TileAction.WALLET -> openWallet(tile)

            // HyperOS reading mode: a plain system setting the display service watches.
            TileAction.PAPER_MODE -> {
                if (governor.canRunPrivileged) {
                    governor.putSetting("system", "screen_paper_mode_enabled", if (newState) "1" else "0")
                } else {
                    openSettings(tile)
                }
            }

            // Plus: SystemUI's own recorder can't be clicked from outside; record through Shizuku instead.
            TileAction.SCREEN_RECORD -> {
                val recording = com.supershade.plus.ScreenRecorder.toggle(context, governor)
                tileRepo?.setTileActiveOptimistic(tile.id, recording)
            }

            // Flashlight: direct CameraManager
            TileAction.FLASHLIGHT -> toggleFlashlight(newState)

            // Auto-Rotate: direct Settings.System if WRITE_SETTINGS granted, else Shizuku or Settings
            TileAction.ROTATION -> {
                if (governor.canRunPrivileged) {
                    governor.runShell("settings", "put", "system", "accelerometer_rotation", if (newState) "1" else "0")
                } else if (Settings.System.canWrite(context)) {
                    try {
                        Settings.System.putInt(
                            context.contentResolver,
                            Settings.System.ACCELEROMETER_ROTATION,
                            if (newState) 1 else 0
                        )
                    } catch (_: Exception) {}
                } else {
                    launchWriteSettingsOrSettings(tile)
                }
                tileRepo?.refreshActiveStates()
            }

            // Do Not Disturb: direct NotificationManager or NotificationCollector listener
            TileAction.DND -> {
                if (governor.canRunPrivileged) {
                    governor.runShell("cmd", "notification", "set_dnd", if (newState) "priority" else "off")
                } else {
                    val filter = if (newState) android.app.NotificationManager.INTERRUPTION_FILTER_PRIORITY
                                 else android.app.NotificationManager.INTERRUPTION_FILTER_ALL
                    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
                    if (nm?.isNotificationPolicyAccessGranted == true) {
                        try { nm.setInterruptionFilter(filter) } catch (_: Exception) {}
                    } else {
                        try {
                            NotificationCollector.instance?.requestInterruptionFilter(filter)
                        } catch (_: Exception) {
                            openSettings(tile)
                        }
                    }
                }
            }

            // Sound Mode / Mute: direct AudioRepository ringer cycling (Normal -> Vibrate -> Silent)
            TileAction.RINGER -> {
                if (audioRepo != null) {
                    audioRepo.cycleRingerMode()
                } else {
                    val am = context.getSystemService(android.media.AudioManager::class.java)
                    val nm = context.getSystemService(android.app.NotificationManager::class.java)
                    val hasDnd = nm?.isNotificationPolicyAccessGranted == true
                    try {
                        when (am.ringerMode) {
                            android.media.AudioManager.RINGER_MODE_NORMAL -> am.ringerMode = android.media.AudioManager.RINGER_MODE_VIBRATE
                            android.media.AudioManager.RINGER_MODE_VIBRATE -> {
                                if (hasDnd) {
                                    am.ringerMode = android.media.AudioManager.RINGER_MODE_SILENT
                                } else {
                                    am.ringerMode = android.media.AudioManager.RINGER_MODE_NORMAL
                                }
                            }
                            else -> am.ringerMode = android.media.AudioManager.RINGER_MODE_NORMAL
                        }
                    } catch (_: Exception) {
                        openSettings(tile)
                    }
                }
                tileRepo?.refreshActiveStates()
            }

            // Battery / Power Saver mode. Verified (and, on Samsung, redirected to the power mode
            // screen) by verifyAfterAct: Device Care owns Power saving there, and Android's battery
            // saver state machine can refuse manual changes (stuck in PENDING_STICKY_ON after charging).
            TileAction.BATTERY_SAVER -> {
                if (governor.canRunPrivileged) {
                    governor.setBatterySaver(newState)
                } else {
                    openBatterySaverScreens(tile)
                }
            }

            // Master Sync: direct ContentResolver
            TileAction.SYNC -> {
                try {
                    android.content.ContentResolver.setMasterSyncAutomatically(newState)
                } catch (_: Exception) {
                    openSettings(tile)
                }
            }

            // Wi-Fi / Internet: Shizuku privileged or native Floating Internet Panel
            TileAction.WIFI -> {
                if (governor.canRunPrivileged) {
                    governor.runShell("svc", "wifi", if (newState) "enable" else "disable")
                } else {
                    try {
                        startScreen(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY))
                    } catch (_: Exception) {
                        openSettings(tile)
                    }
                }
            }

            // Mobile data: Shizuku privileged or native Floating Internet Panel
            TileAction.CELL -> {
                if (governor.canRunPrivileged) {
                    governor.runShell("svc", "data", if (newState) "enable" else "disable")
                } else {
                    try {
                        startScreen(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY))
                    } catch (_: Exception) {
                        openSettings(tile)
                    }
                }
            }

            // NFC: Shizuku privileged or native Floating NFC Panel
            TileAction.NFC -> {
                if (governor.canRunPrivileged) {
                    governor.runShell("svc", "nfc", if (newState) "enable" else "disable")
                } else {
                    try {
                        startScreen(Intent(Settings.Panel.ACTION_NFC))
                    } catch (_: Exception) {
                        openSettings(tile)
                    }
                }
            }

            // Volume: native Floating Volume Panel
            TileAction.VOLUME_PANEL -> {
                try {
                    startScreen(Intent(Settings.Panel.ACTION_VOLUME))
                } catch (_: Exception) {
                    openSettings(tile)
                }
            }

            // Bluetooth: Shizuku privileged (svc bluetooth) or Intent request enable
            TileAction.BT -> {
                if (governor.canRunPrivileged) {
                    governor.runShell("svc", "bluetooth", if (newState) "enable" else "disable")
                } else if (newState) {
                    try {
                        startScreen(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE))
                    } catch (_: Exception) {
                        openSettings(tile)
                    }
                } else {
                    openSettings(tile)
                }
            }

            // Airplane Mode: Shizuku privileged or internet connectivity panel
            TileAction.AIRPLANE -> {
                if (governor.canRunPrivileged) {
                    governor.runShell("cmd", "connectivity", "airplane-mode", if (newState) "enable" else "disable")
                } else {
                    try {
                        startScreen(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY))
                    } catch (_: Exception) {
                        openSettings(tile)
                    }
                }
            }

            // Hotspot / Tethering: Shizuku privileged or native tether settings
            TileAction.HOTSPOT -> {
                if (governor.canRunPrivileged) {
                    governor.runShell("cmd", "connectivity", "tether", if (newState) "start-tethering" else "stop-tethering")
                } else {
                    try {
                        startScreen(Intent("android.settings.TETHER_SETTINGS"))
                    } catch (_: Exception) {
                        openSettings(tile)
                    }
                }
            }

            // Dark Mode: Shizuku privileged or display settings
            TileAction.DARK -> {
                if (governor.canRunPrivileged) {
                    governor.runShell("cmd", "uimode", "night", if (newState) "yes" else "no")
                } else {
                    openSettings(tile)
                }
            }

            // Location: Shizuku privileged or location source settings
            TileAction.LOCATION -> {
                if (governor.canRunPrivileged) {
                    governor.runShell("cmd", "location", "set-location-enabled", if (newState) "true" else "false")
                } else {
                    openSettings(tile)
                }
            }

            // Extra Dim / Reduce Bright Colors
            TileAction.EXTRA_DIM -> {
                if (governor.canRunPrivileged) {
                    governor.setExtraDim(newState)
                } else {
                    openSettings(tile)
                }
            }

            // Night light / Eye Comfort Shield / Blue Light Filter
            TileAction.NIGHT_LIGHT -> {
                if (governor.canRunPrivileged) {
                    governor.putSetting("system", "blue_light_filter", if (newState) "1" else "0")
                    governor.putSetting("secure", "night_display_activated", if (newState) "1" else "0")
                } else {
                    openSettings(tile)
                }
            }

            // Always On Display
            TileAction.AOD -> {
                if (governor.canRunPrivileged) {
                    governor.setAlwaysOnDisplay(newState)
                } else {
                    // clickTile needs Shizuku too, so without it the tap did nothing.
                    openSettings(tile)
                }
            }

            // Dolby Atmos
            TileAction.DOLBY -> {
                if (governor.canRunPrivileged && android.os.Build.MANUFACTURER.equals("samsung", ignoreCase = true)) {
                    governor.clickTile("com.sec.android.app.soundalive/.DolbyTile")
                } else {
                    openSettings(tile)
                }
            }

            // Caffeinate / Screen Timeout cycle (30s -> 2m -> 5m -> 10m -> 30m -> 30s)
            TileAction.CAFFEINATE -> {
                val currentTimeout = try {
                    Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, 30000)
                } catch (_: Exception) { 30000 }
                val nextTimeout = when {
                    currentTimeout < 120_000   -> 120_000    // to 2m
                    currentTimeout < 300_000   -> 300_000    // to 5m
                    currentTimeout < 600_000   -> 600_000    // to 10m
                    currentTimeout < 1_800_000 -> 1_800_000  // to 30m
                    else                       -> 30_000     // wrap to 30s
                }
                if (governor.canRunPrivileged) {
                    governor.runShell("settings", "put", "system", "screen_off_timeout", nextTimeout.toString())
                } else if (Settings.System.canWrite(context)) {
                    try {
                        Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, nextTimeout)
                    } catch (_: Exception) {}
                } else {
                    launchWriteSettingsOrSettings(tile)
                }
                tileRepo?.refreshActiveStates()
            }

            // Anything else (vendor built-ins): click the SystemUI tile, which only works through Shizuku
            // and only for FULL_TOGGLE tiles; HyperOS drops the click, so open its settings.
            TileAction.SYSTEM_CLICK -> {
                if (clickTileIsDropped || !governor.canRunPrivileged || tile.capability != TileCapability.FULL_TOGGLE) {
                    openSettings(tile)
                } else {
                    governor.clickTile(tile.componentName ?: tile.id)
                }
            }
        }
    }

    /**
     * After a branch tried to switch a readable tile, wait for the real state to match. If it never
     * does (the system refused, a shell call failed silently...), open the tile's settings so one
     * tap finishes the job. Skipped when the branch already opened a screen.
     */
    private suspend fun verifyAfterAct(tile: TileDefinition, action: TileAction, newState: Boolean, before: Int) {
        val repo = tileRepo ?: return
        if (!action.hasReadableState() || screensOpened.get() != before) return
        val deadline = System.currentTimeMillis() + action.settleTimeoutMs()
        while (true) {
            if (repo.readActiveState(tile.id) == newState) return
            if (System.currentTimeMillis() >= deadline) break
            delay(150L)
        }
        android.util.Log.w("TileToggler", "${tile.id} ($action) did not switch to $newState; opening its settings")
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            android.widget.Toast.makeText(
                context,
                "Couldn't switch ${tile.label}, opened its settings",
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
        if (action == TileAction.BATTERY_SAVER) openBatterySaverScreens(tile) else openSettings(tile)
    }

    /** Samsung's power mode screen, else the stock battery saver screen; counts as leaving the shade. */
    private fun openBatterySaverScreens(tile: TileDefinition) {
        val screens = listOf(
            Intent("com.samsung.android.sm.ACTION_POWER_MODE_SETTINGS"),
            Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS),
        )
        val opened = screens.any { intent ->
            try {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
            } catch (_: Exception) { false }
        }
        if (opened) markLeftShade() else openSettings(tile)
    }

    private fun launchWriteSettingsOrSettings(tile: TileDefinition) {
        try {
            startScreen(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
                data = android.net.Uri.parse("package:${context.packageName}")
            })
        } catch (_: Exception) {
            openSettings(tile)
        }
    }

    /**
     * The first camera with a flash and its max torch strength (1 = no levels). Looked up once:
     * each lookup was several camera service binder calls, and two of the callers run on Main.
     */
    @Volatile private var cachedTorchCamera: Pair<String, Int>? = null

    private fun torchCamera(cm: CameraManager): Pair<String, Int>? {
        cachedTorchCamera?.let { return it }
        val cameraId = cm.cameraIdList.firstOrNull { id ->
            cm.getCameraCharacteristics(id)
                .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return null
        val maxStrength = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            cm.getCameraCharacteristics(cameraId).get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL) ?: 1
        } else 1
        return (cameraId to maxStrength).also { cachedTorchCamera = it }
    }

    private fun toggleFlashlight(on: Boolean) {
        try {
            val cm = context.getSystemService(CameraManager::class.java)
            val (cameraId, maxStrength) = torchCamera(cm) ?: return

            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                if (maxStrength > 1) {
                    if (on) {
                        val level = preferredTorchLevel.coerceIn(1, maxStrength)
                        cm.turnOnTorchWithStrengthLevel(cameraId, level)
                    } else {
                        cm.setTorchMode(cameraId, false)
                    }
                    return
                }
            }
            cm.setTorchMode(cameraId, on)
        } catch (_: Exception) {}
    }

    /** Saves [level] as the torch strength; with [apply], also lights the torch at that level now. */
    fun setTorchStrength(level: Int, apply: Boolean = true) {
        preferredTorchLevel = level
        settings?.let { s ->
            coroutineScope.launch { s.setTorchStrengthLevel(level) }
        }
        if (!apply) return
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) return
        try {
            val cm = context.getSystemService(CameraManager::class.java)
            val (cameraId, maxStrength) = torchCamera(cm) ?: return
            if (maxStrength > 1) {
                val clamped = level.coerceIn(1, maxStrength)
                cm.turnOnTorchWithStrengthLevel(cameraId, clamped)
            }
        } catch (_: Exception) {}
    }

    fun getTorchMaxStrength(): Int {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) return 1
        return try {
            val cm = context.getSystemService(CameraManager::class.java)
            torchCamera(cm)?.second ?: 1
        } catch (_: Exception) {
            1
        }
    }

    private fun openSettings(tile: TileDefinition) {
        val action = tile.settingsAction ?: when (tile.id.lowercase()) {
            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "battery", "batterymode" -> Intent.ACTION_POWER_USAGE_SUMMARY
            "vpn" -> Settings.ACTION_VPN_SETTINGS
            "cast" -> Settings.ACTION_CAST_SETTINGS
            "volume" -> Settings.ACTION_SOUND_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        if (!tryStartScreen(Intent(action)) && action != Settings.ACTION_SETTINGS) {
            tryStartScreen(Intent(Settings.ACTION_SETTINGS))
        }
    }

    /**
     * Opens [intent] as a new screen. On success the shade has to get out of the way: it is an
     * overlay on top of everything, so a screen opened under it looks like the tap did nothing.
     * Throws like startActivity, so callers can fall back.
     */
    private fun startScreen(intent: Intent): Boolean {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        markLeftShade()
        return true
    }

    private fun tryStartScreen(intent: Intent?): Boolean =
        intent != null && try { startScreen(intent) } catch (_: Exception) { false }

    /** HyperOS / MIUI: SystemUI drops `click-tile` for any tile whose service isn't already bound. */
    private val clickTileIsDropped: Boolean by lazy {
        val maker = "${android.os.Build.MANUFACTURER} ${android.os.Build.BRAND}".lowercase()
        maker.contains("xiaomi") || maker.contains("redmi") || maker.contains("poco")
    }

    /**
     * Opens the app behind a third-party tile: its tile preferences screen (what a long press on
     * the system tile opens), else the app itself, else its App info page.
     */
    /** Another app's tile: through Control Center on HyperOS (else its app), a plain click elsewhere. */
    private suspend fun pressAppTile(tile: TileDefinition) {
        val component = tile.componentName
        if (clickTileIsDropped) {
            // Control Center can only press tiles it has itself: HyperOS loads the ones placed in
            // its own Edit screen (before the "edit" marker in sysui_qs_tiles). Others: open the app.
            val inControlCenter = component != null && isInSystemControlCenter(component)
            if (!inControlCenter || !governor.pressTileViaControlCenter(component!!)) {
                openTileApp(tile, notInControlCenter = !inControlCenter)
            }
        } else {
            governor.clickTile(component ?: tile.id)
        }
    }

    /** Whether [component]'s tile is one of the system Control Center's own tiles. */
    private suspend fun isInSystemControlCenter(component: String): Boolean {
        val wanted = android.content.ComponentName.unflattenFromString(component) ?: return false
        val raw = try { governor.getCurrentTiles() } catch (_: Exception) { "" }
        // Keep only the tiles before "edit"; HyperOS ignores anything after it.
        return raw.trim().split(",").map { it.trim() }.takeWhile { it != "edit" }.any { spec ->
            if (!spec.startsWith("custom(") || !spec.endsWith(")")) return@any false
            android.content.ComponentName.unflattenFromString(spec.substring(7, spec.length - 1)) == wanted
        }
    }

    private fun openTileApp(tile: TileDefinition, notInControlCenter: Boolean = false) {
        val cn = tile.componentName?.let { android.content.ComponentName.unflattenFromString(it) } ?: return
        // Xiaomi's cast tile (MiLink) has no screen of its own: open the cast page.
        if (cn.packageName == "com.milink.service" && tryStartScreen(Intent(Settings.ACTION_CAST_SETTINGS))) return
        val pm = context.packageManager
        val prefs = Intent(android.service.quicksettings.TileService.ACTION_QS_TILE_PREFERENCES)
            .setPackage(cn.packageName)
            .putExtra(Intent.EXTRA_COMPONENT_NAME, cn)
        val opened = (pm.resolveActivity(prefs, 0) != null && tryStartScreen(prefs)) ||
            tryStartScreen(pm.getLaunchIntentForPackage(cn.packageName)) ||
            tryStartScreen(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(android.net.Uri.fromParts("package", cn.packageName, null))
            )
        if (opened) {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                android.widget.Toast.makeText(
                    context,
                    if (notInControlCenter) {
                        "Add \"${tile.label}\" to HyperOS Control Center (Edit) to switch it from here. Opened its app."
                    } else {
                        "HyperOS only lets Control Center press \"${tile.label}\", so its app was opened"
                    },
                    if (notInControlCenter) android.widget.Toast.LENGTH_LONG else android.widget.Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    /** Opens the default payment app (Google Wallet...), else the contactless payment settings. */
    private fun openWallet(tile: TileDefinition) {
        val pm = context.packageManager
        val defaultPkg = try {
            Settings.Secure.getString(context.contentResolver, "nfc_payment_default_component")
                ?.let { android.content.ComponentName.unflattenFromString(it)?.packageName }
        } catch (_: Exception) { null }
        val opened = listOfNotNull(defaultPkg, "com.google.android.apps.walletnfcrel")
            .any { tryStartScreen(pm.getLaunchIntentForPackage(it)) } ||
            tryStartScreen(Intent(Settings.ACTION_NFC_PAYMENT_SETTINGS))
        if (!opened) openSettings(tile)
    }
}
