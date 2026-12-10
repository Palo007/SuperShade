package com.supershade.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

class StatusBarGovernor(
    private val context: Context,
    private val connector: ShizukuPlusConnector,
) {

    @Volatile private var commander: IShadeCommander? = null
    @Volatile private var shouldDisableExpansion = false

    private val _isCommanderConnected = kotlinx.coroutines.flow.MutableStateFlow(false)
    val isCommanderConnected: kotlinx.coroutines.flow.StateFlow<Boolean> = _isCommanderConnected
    val canRunPrivileged: Boolean get() = _isCommanderConnected.value || connector.hasPermission()

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val serviceArgs: Shizuku.UserServiceArgs get() {
        val ver = try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode.toInt()
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0).versionCode
            }
        } catch (e: Exception) { 1 }
        return Shizuku.UserServiceArgs(
            ComponentName(context.packageName, ShadeCommanderService::class.java.name)
        ).daemon(false).processNameSuffix("commander").debuggable(false).version(ver)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            android.util.Log.i("StatusBarGovernor", "ShadeCommanderService bound successfully via Shizuku!")
            commander = IShadeCommander.Stub.asInterface(service)
            _isCommanderConnected.value = true
            if (shouldDisableExpansion) {
                serviceScope.launch {
                    disableExpansion()
                }
            }
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            android.util.Log.w("StatusBarGovernor", "ShadeCommanderService disconnected")
            commander = null
            _isCommanderConnected.value = false
        }
    }

    init {
        connector.isConnected
            .onEach { connected ->
                if (connected && connector.hasPermission()) {
                    bindService()
                    if (shouldDisableExpansion) disableExpansion()
                }
            }
            .launchIn(CoroutineScope(SupervisorJob() + Dispatchers.Main))

        connector.hasPermissionFlow
            .onEach { granted ->
                if (granted && connector.isConnected.value) {
                    bindService()
                    if (shouldDisableExpansion) disableExpansion()
                }
            }
            .launchIn(CoroutineScope(SupervisorJob() + Dispatchers.Main))
    }

    fun bindService() {
        if (!connector.hasPermission()) {
            android.util.Log.d("StatusBarGovernor", "bindService skipped: Shizuku permission not granted")
            return
        }
        if (_isCommanderConnected.value && commander != null) return
        try {
            android.util.Log.i("StatusBarGovernor", "Binding Shizuku UserService...")
            Shizuku.bindUserService(serviceArgs, serviceConnection)
        } catch (e: Exception) {
            android.util.Log.e("StatusBarGovernor", "bindUserService failed", e)
        }
    }

    fun unbindService() {
        try {
            Shizuku.unbindUserService(serviceArgs, serviceConnection, false)
        } catch (e: Exception) {}
        commander = null
        _isCommanderConnected.value = false
    }

    private fun executeShizukuProcess(cmd: Array<String>): java.lang.Process? {
        return try {
            val method = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java,
            ).apply { isAccessible = true }
            method.invoke(null, cmd, null, null) as? java.lang.Process
        } catch (e: Exception) {
            null
        }
    }

    suspend fun runShell(vararg args: String): Boolean = withContext(Dispatchers.IO) {
        try {
            if (!connector.hasPermission()) return@withContext false
            val cmd = Array(args.size) { args[it] }
            val direct = commander?.exec(cmd)
            if (direct != null) return@withContext direct
            val proc = executeShizukuProcess(cmd)
            proc?.waitFor() == 0
        } catch (e: Exception) { false }
    }

    suspend fun runShellOutput(vararg args: String): String = withContext(Dispatchers.IO) {
        try {
            if (!connector.hasPermission()) return@withContext ""
            val cmd = Array(args.size) { args[it] }
            val direct = commander?.execForOutput(cmd)
            if (!direct.isNullOrEmpty()) return@withContext direct
            val proc = executeShizukuProcess(cmd)
            val output = proc?.inputStream?.bufferedReader()?.use { it.readText() }?.trim().orEmpty()
            proc?.waitFor()
            output
        } catch (e: Exception) { "" }
    }

    /**
     * The app on screen (the top resumed activity's package), or null without Shizuku.
     * Used so the media pop-up doesn't announce a song in the very app you're looking at.
     */
    suspend fun foregroundPackage(): String? {
        val out = runShellOutput("sh", "-c", "dumpsys activity activities | grep -m2 -E 'topResumedActivity|mResumedActivity'")
        return Regex("""\su\d+\s+([a-zA-Z0-9._]+)/""").find(out)?.groupValues?.get(1)
    }

    /** A place [pkg]'s media can play: phone speaker, earbuds, a cast device. */
    data class AudioOutput(val id: String, val name: String, val type: Int, val selected: Boolean) {
        val isBluetooth get() = type == TYPE_BLUETOOTH_A2DP || type == TYPE_BLE_HEADSET || type == TYPE_HEARING_AID
        val isSpeaker get() = type == TYPE_BUILTIN_SPEAKER

        companion object {
            // MediaRoute2Info.TYPE_* values (API 34 constants, kept here for older SDK stubs).
            const val TYPE_BUILTIN_SPEAKER = 2
            const val TYPE_WIRED_HEADSET = 3
            const val TYPE_WIRED_HEADPHONES = 4
            const val TYPE_BLUETOOTH_A2DP = 8
            const val TYPE_HEARING_AID = 23
            const val TYPE_BLE_HEADSET = 26
        }
    }

    /** Outputs for the app playing [pkg], or null when the Shizuku helper isn't available. */
    suspend fun listAudioOutputs(pkg: String): List<AudioOutput>? = withContext(Dispatchers.IO) {
        val c = commander ?: run { bindService(); return@withContext null }
        try {
            val arr = org.json.JSONArray(c.listAudioOutputs(pkg))
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                AudioOutput(o.getString("id"), o.getString("name"), o.getInt("type"), o.getBoolean("selected"))
            }
        } catch (e: Exception) {
            android.util.Log.w("StatusBarGovernor", "listAudioOutputs failed", e)
            null
        }
    }

    suspend fun selectAudioOutput(pkg: String, routeId: String): Boolean = withContext(Dispatchers.IO) {
        try { commander?.selectAudioOutput(pkg, routeId) == true } catch (_: Exception) { false }
    }

    /**
     * Sets the Shizuku helper's own status bar disable flags. Unlike `cmd statusbar`, these are
     * dropped by the system when the helper dies, so they can't outlive SuperShade.
     */
    fun setHelperDisableFlags(what1: Int, what2: Int): Boolean {
        helperFlags = what1 to what2
        // Control Center is open on the user's request: the flags apply once it has closed.
        if (holdingSystemPanel) return true
        return try { commander?.setStatusBarDisabled(what1, what2) == true } catch (e: Exception) { false }
    }

    /** The helper's flags as last set, so [pressTileViaControlCenter] can lift and restore them. */
    @Volatile private var helperFlags = 0 to 0
    /** Set during [pressTileViaControlCenter], so periodic re-blocks (StrictBlock) don't cut it short. */
    @Volatile private var pressingControlCenter = false
    /** Set while Control Center is open by [openSystemControlCenter]; every block waits until [releaseSystemPanel]. */
    @Volatile private var holdingSystemPanel = false
    private val controlCenterLock = kotlinx.coroutines.sync.Mutex()

    /**
     * Presses another app's Quick Settings tile the only way HyperOS allows: through its own
     * Control Center. SystemUI binds a tile's service only while the panel is open, and drops
     * `click-tile` for unbound tiles ("CustomTileExt ... isBound: false"), so: lift SuperShade's
     * panel block, open Control Center, wait for the tiles to bind, press, close, block again.
     * Control Center shows for about half a second. Returns false without Shizuku.
     */
    suspend fun pressTileViaControlCenter(component: String): Boolean = withContext(Dispatchers.IO) {
        if (!connector.hasPermission()) return@withContext false
        controlCenterLock.withLock {
            val (h1, h2) = helperFlags
            val helperBlocked = h1 != 0 || h2 != 0
            pressingControlCenter = true
            try {
                if (helperBlocked) {
                    try { commander?.setStatusBarDisabled(0, 0) } catch (_: Exception) {}
                }
                runShell("cmd", "statusbar", "send-disable-flag", "none")
                if (!runShell("cmd", "statusbar", "expand-settings")) return@withLock false
                kotlinx.coroutines.delay(CONTROL_CENTER_BIND_MS)
                runShell("cmd", "statusbar", "click-tile", component)
            } finally {
                // Must run even if the tap's coroutine was cancelled, or Control Center stays open
                // with the block lifted.
                withContext(kotlinx.coroutines.NonCancellable) {
                    kotlinx.coroutines.delay(CONTROL_CENTER_AFTER_CLICK_MS)
                    runShell("cmd", "statusbar", "collapse")
                    pressingControlCenter = false
                    // The live wishes, not the ones from before the press: SuperShade may have been
                    // switched off (or the helper flags changed) meanwhile.
                    if (shouldDisableExpansion) disableExpansion()
                    if (helperBlocked && helperFlags == (h1 to h2)) {
                        try { commander?.setStatusBarDisabled(h1, h2) } catch (_: Exception) {}
                    }
                }
            }
        }
    }

    /**
     * Opens HyperOS's own Control Center for the user (SuperShade's swipe left). SuperShade's
     * blocks are lifted and stay lifted, so the panel can be used, until [releaseSystemPanel]
     * is called once it has closed. Returns false without Shizuku or if it couldn't be opened.
     */
    suspend fun openSystemControlCenter(): Boolean = withContext(Dispatchers.IO) {
        if (!connector.hasPermission()) return@withContext false
        controlCenterLock.withLock {
            holdingSystemPanel = true
            try { commander?.setStatusBarDisabled(0, 0) } catch (_: Exception) {}
            runShell("cmd", "statusbar", "send-disable-flag", "none")
            val opened = runShell("cmd", "statusbar", "expand-settings")
            if (!opened) withContext(kotlinx.coroutines.NonCancellable) { reblockLocked() }
            opened
        }
    }

    /** Control Center opened by [openSystemControlCenter] has closed (or never came): block again. */
    suspend fun releaseSystemPanel() = withContext(Dispatchers.IO) {
        if (!holdingSystemPanel) return@withContext
        controlCenterLock.withLock {
            if (holdingSystemPanel) withContext(kotlinx.coroutines.NonCancellable) { reblockLocked() }
        }
    }

    val isHoldingSystemPanel: Boolean get() = holdingSystemPanel

    /** Whether [openSystemControlCenter] can run (it needs Shizuku's permission, not just the helper). */
    val canOpenControlCenter: Boolean get() = connector.hasPermission()

    private suspend fun reblockLocked() {
        holdingSystemPanel = false
        // The live wishes: SuperShade may have been switched off or the helper flags changed meanwhile.
        if (shouldDisableExpansion) disableExpansion()
        val (h1, h2) = helperFlags
        if (h1 != 0 || h2 != 0) {
            try { commander?.setStatusBarDisabled(h1, h2) } catch (_: Exception) {}
        }
    }

    /** Starts the helper's home screen swipe watch; "maxX maxY" of the touchscreen, "" without one, null without the helper. */
    fun startHomeSwipe(listener: IHomeSwipeListener): String? =
        try { commander?.startHomeSwipe(listener) } catch (e: Exception) {
            android.util.Log.w("StatusBarGovernor", "startHomeSwipe failed", e)
            null
        }

    fun stopHomeSwipe() {
        try { commander?.stopHomeSwipe() } catch (_: Exception) {}
    }

    /** Starts the helper's raw volume key reader; false if it isn't connected or found no keys. */
    fun startKeyWatch(listener: IKeyWatchListener): Boolean =
        try { commander?.startKeyWatch(listener) ?: false } catch (e: Exception) {
            android.util.Log.w("StatusBarGovernor", "startKeyWatch failed", e)
            false
        }

    fun stopKeyWatch() {
        try { commander?.stopKeyWatch() } catch (_: Exception) {}
    }

    fun runShellBlocking(vararg args: String): Boolean {
        return try {
            if (!connector.hasPermission()) return false
            val cmd = Array(args.size) { args[it] }
            val direct = commander?.exec(cmd)
            if (direct != null) return direct
            val proc = executeShizukuProcess(cmd)
            proc?.waitFor() == 0
        } catch (e: Exception) { false }
    }

    suspend fun disableExpansion(): Boolean {
        shouldDisableExpansion = true
        // A Control Center press is under way; it blocks again itself when it's done.
        if (pressingControlCenter || holdingSystemPanel) return true
        return runShell("cmd", "statusbar", "send-disable-flag", "statusbar-expansion") ||
            runShell("/system/bin/cmd", "statusbar", "send-disable-flag", "statusbar-expansion") ||
            runShell("sh", "-c", "cmd statusbar send-disable-flag statusbar-expansion")
    }

    /**
     * Completely restores the native system status bar and all elements (clock, icons,
     * Good Lock QuickStar battery bar, notification icons, and expansion).
     */
    suspend fun restoreSystemStatusBar(): Boolean = withContext(Dispatchers.IO) {
        shouldDisableExpansion = false
        // 1. Reset all disable flags to none (clears any lingering expansion/system-icons flags)
        val res1 = runShell("cmd", "statusbar", "send-disable-flag", "none")
        // 2. Collapse any stuck panels
        val res2 = runShell("cmd", "statusbar", "collapse")
        // 3. Notify SystemUI & Good Lock to restore custom bars / layout
        runShell("am", "broadcast", "-a", "android.intent.action.CLOSE_SYSTEM_DIALOGS")
        res1 || res2
    }

    fun restoreSystemStatusBarBlocking(): Boolean {
        shouldDisableExpansion = false
        val res1 = runShellBlocking("cmd", "statusbar", "send-disable-flag", "none")
        val res2 = runShellBlocking("cmd", "statusbar", "collapse")
        runShellBlocking("am", "broadcast", "-a", "android.intent.action.CLOSE_SYSTEM_DIALOGS")
        return res1 || res2
    }

    suspend fun enableExpansion(): Boolean = restoreSystemStatusBar()

    /**
     * Plus: turns the system's own pop-up (heads-up) notifications on or off for the whole phone,
     * so SuperShade's pop-ups don't come with a second, system one on top.
     */
    suspend fun setSystemHeadsUp(enabled: Boolean): Boolean =
        runShell("settings", "put", "global", "heads_up_notifications_enabled", if (enabled) "1" else "0")

    fun setSystemHeadsUpBlocking(enabled: Boolean): Boolean =
        runShellBlocking("settings", "put", "global", "heads_up_notifications_enabled", if (enabled) "1" else "0")

    fun enableExpansionBlocking(): Boolean = restoreSystemStatusBarBlocking()

    suspend fun clickTile(component: String): Boolean =
        runShell("cmd", "statusbar", "click-tile", component)

    suspend fun getCurrentTiles(): String =
        runShellOutput("settings", "get", "secure", "sysui_qs_tiles")

    suspend fun collapse(): Boolean =
        runShell("cmd", "statusbar", "collapse") ||
        runShell("/system/bin/cmd", "statusbar", "collapse") ||
        runShell("sh", "-c", "cmd statusbar collapse")

    suspend fun expandSettings(): Boolean =
        runShell("cmd", "statusbar", "expand-settings")

    // --- Direct Settings Control via Shizuku ---

    suspend fun putSetting(table: String, key: String, value: String): Boolean =
        runShell("settings", "put", table, key, value)

    suspend fun getSetting(table: String, key: String): String =
        runShellOutput("settings", "get", table, key)

    // --- Privileged Hardware & System Toggles ---

    suspend fun setWifi(enabled: Boolean): Boolean =
        runShell("svc", "wifi", if (enabled) "enable" else "disable")

    suspend fun setData(enabled: Boolean): Boolean =
        runShell("svc", "data", if (enabled) "enable" else "disable")

    suspend fun setBluetooth(enabled: Boolean): Boolean =
        runShell("svc", "bluetooth", if (enabled) "enable" else "disable")

    suspend fun setNfc(enabled: Boolean): Boolean =
        runShell("svc", "nfc", if (enabled) "enable" else "disable")

    suspend fun setAirplaneMode(enabled: Boolean): Boolean =
        runShell("cmd", "connectivity", "airplane-mode", if (enabled) "enable" else "disable")

    suspend fun setLocationEnabled(enabled: Boolean): Boolean =
        runShell("cmd", "location", "set-location-enabled", if (enabled) "true" else "false")

    suspend fun setUiModeNight(night: Boolean): Boolean =
        runShell("cmd", "uimode", "night", if (night) "yes" else "no")

    suspend fun setDnd(enabled: Boolean): Boolean =
        runShell("cmd", "notification", "set_dnd", if (enabled) "on" else "off")

    suspend fun setBatterySaver(enabled: Boolean): Boolean =
        runShell("cmd", "power", "set-mode", if (enabled) "1" else "0")

    suspend fun setHotspot(enabled: Boolean): Boolean =
        runShell("cmd", "connectivity", "tether", if (enabled) "start-tethering" else "stop-tethering")

    suspend fun setAutoRotate(enabled: Boolean): Boolean =
        putSetting("system", "accelerometer_rotation", if (enabled) "1" else "0")

    suspend fun setExtraDim(enabled: Boolean): Boolean =
        putSetting("secure", "reduce_bright_colors_activated", if (enabled) "1" else "0")

    suspend fun setAlwaysOnDisplay(enabled: Boolean): Boolean {
        val s1 = putSetting("secure", "aod_mode", if (enabled) "1" else "0")
        val s2 = putSetting("secure", "doze_always_on", if (enabled) "1" else "0")
        return s1 || s2
    }

    // --- Privileged Power & System Actions ---

    suspend fun restartSystemUI(): Boolean =
        runShell("pkill", "-f", "com.android.systemui")

    suspend fun reboot(reason: String? = null): Boolean = withContext(Dispatchers.IO) {
        when (reason?.lowercase()) {
            "recovery" -> {
                runShell("cmd", "power", "reboot", "recovery") ||
                runShell("setprop", "sys.powerctl", "reboot,recovery")
            }
            "bootloader", "download" -> {
                runShell("cmd", "power", "reboot", "bootloader") ||
                runShell("reboot", "bootloader") ||
                runShell("reboot", "download")
            }
            "systemui", "soft" -> {
                restartSystemUI()
            }
            else -> {
                runShell("svc", "power", "reboot") ||
                runShell("cmd", "power", "reboot") ||
                runShell("reboot")
            }
        }
    }

    suspend fun shutdown(): Boolean = withContext(Dispatchers.IO) {
        runShell("svc", "power", "shutdown") ||
        runShell("cmd", "power", "shutdown") ||
        runShell("reboot", "-p")
    }

    suspend fun lockScreen(): Boolean =
        runShell("input", "keyevent", "26")

    suspend fun takeScreenshot(): Boolean =
        runShell("input", "keyevent", "120")

    private companion object {
        /** Control Center open long enough for SystemUI to bind its tiles' services. */
        const val CONTROL_CENTER_BIND_MS = 450L
        /** Lets the tile handle the click before the panel closes again. */
        const val CONTROL_CENTER_AFTER_CLICK_MS = 250L
    }
}
