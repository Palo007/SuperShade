package com.supershade.domain.tile

import android.app.AlarmManager
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.res.Configuration
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.nfc.NfcAdapter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.app.NotificationManager
import com.supershade.settings.ShadeSettings
import com.supershade.shizuku.StatusBarGovernor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TileRepository(
    private val context: Context,
    private val governor: StatusBarGovernor,
    private val settings: ShadeSettings? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val componentToId: Map<String, String> =
        TILE_COMPONENTS.entries.associate { (id, comp) -> comp to id }

    private val _tiles = MutableStateFlow<List<TileDefinition>>(
        DEFAULT_TILES.map { id ->
            val canonical = canonicalTileId(id)
            val (label, capability) = KNOWN_TILES[canonical]
                ?: KNOWN_TILES[id]
                ?: (humanizeTileLabel(canonical) to TileCapability.SETTINGS_INTENT)
            TileDefinition(
                id = canonical,
                label = label,
                isActive = false,
                capability = capability,
                componentName = TILE_COMPONENTS[canonical] ?: TILE_COMPONENTS[id],
                settingsAction = TILE_SETTINGS_ACTIONS[canonical] ?: TILE_SETTINGS_ACTIONS[id],
                subtitle = null,
            )
        }
    )
    val tiles: StateFlow<List<TileDefinition>> = _tiles.asStateFlow()

    @Volatile private var torchEnabled = false

    // Loads and state refreshes each run one at a time; requests made meanwhile fold into one
    // more run. Before, every reload/broadcast started its own job: a burst of volume broadcasts
    // ran many full refreshes (each one a `cmd wifi status` for the Wi-Fi name), and a slow,
    // older load could finish last and put back an outdated tile list.
    private val loadRequests = Channel<Unit>(Channel.CONFLATED)
    private val stateRequests = Channel<Unit>(Channel.CONFLATED)

    /** Whether the shade is showing; system broadcasts skip the refresh while it's closed. */
    @Volatile private var shadeOpen = true

    /** sysui_qs_tiles read through Shizuku, reused until it changes (or [SYSTEM_TILES_TTL_MS]). */
    @Volatile private var systemTilesRaw = ""
    @Volatile private var systemTilesAt = 0L
    /** When the list last changed; a fetch that started before that is stale. */
    @Volatile private var systemTilesChangedAt = 0L

    /** Icon and PackageManager label per tile token; cleared when any app is installed or changed. */
    private class AppTileLook(val icon: androidx.compose.ui.graphics.ImageBitmap?, val label: String?)
    private val lookCache = java.util.concurrent.ConcurrentHashMap<String, AppTileLook>()

    init {
        // Track torch state without polling so the flashlight tile stays accurate
        try {
            val cm = context.getSystemService(CameraManager::class.java)
            cm.registerTorchCallback(object : CameraManager.TorchCallback() {
                override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                    torchEnabled = enabled
                    _tiles.update { list ->
                        list.map { tile ->
                            if (tileActionFor(tile.id, tile.componentName) == TileAction.FLASHLIGHT) tile.copy(isActive = enabled)
                            else tile
                        }
                    }
                }
            }, Handler(Looper.getMainLooper()))
        } catch (e: Exception) {}

        try {
            val filter = android.content.IntentFilter().apply {
                addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
                addAction(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
                addAction(android.content.Intent.ACTION_AIRPLANE_MODE_CHANGED)
                addAction(LocationManager.MODE_CHANGED_ACTION)
                addAction(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED)
                addAction(android.media.AudioManager.RINGER_MODE_CHANGED_ACTION)
                addAction("android.media.VOLUME_CHANGED_ACTION")
                addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            }
            val receiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(c: Context?, intent: android.content.Intent?) {
                    onSystemStateChanged()
                }
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
        } catch (e: Exception) {}

        try {
            context.contentResolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.ACCELEROMETER_ROTATION),
                false,
                object : android.database.ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) {
                        onSystemStateChanged()
                    }
                }
            )
        } catch (e: Exception) {}

        // The system tile list only changes when Control Center is edited.
        try {
            context.contentResolver.registerContentObserver(
                Settings.Secure.getUriFor(SYSUI_QS_TILES),
                false,
                object : android.database.ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) {
                        systemTilesChangedAt = SystemClock.elapsedRealtime()
                    }
                }
            )
        } catch (e: Exception) {}

        // A new or updated app can change a tile's icon or label.
        try {
            val filter = android.content.IntentFilter().apply {
                addAction(android.content.Intent.ACTION_PACKAGE_ADDED)
                addAction(android.content.Intent.ACTION_PACKAGE_REPLACED)
                addAction(android.content.Intent.ACTION_PACKAGE_REMOVED)
                addAction(android.content.Intent.ACTION_PACKAGE_CHANGED)
                addDataScheme("package")
            }
            val receiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(c: Context?, intent: android.content.Intent?) {
                    lookCache.clear()
                }
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
        } catch (e: Exception) {}

        scope.launch {
            for (request in loadRequests) {
                try { loadTiles() } catch (e: CancellationException) { throw e } catch (_: Exception) {}
            }
        }
        scope.launch {
            for (request in stateRequests) {
                try { updateActiveStates() } catch (e: CancellationException) { throw e } catch (_: Exception) {}
            }
        }

        loadRequests.trySend(Unit)

        // enabledTiles is mapped from the whole DataStore, so it re-emits on every settings write
        // (a torch slider drag wrote one per step): only an actual change reloads.
        settings?.enabledTiles
            ?.distinctUntilChanged()
            ?.onEach { loadRequests.trySend(Unit) }
            ?.launchIn(scope)

        governor.isCommanderConnected
            .onEach { connected ->
                if (connected) {
                    systemTilesChangedAt = SystemClock.elapsedRealtime()
                    loadRequests.trySend(Unit)
                }
            }
            .launchIn(scope)
    }

    /** Public reload entry-point — callers can trigger a fresh fetch. */
    fun reload() {
        loadRequests.trySend(Unit)
    }

    /**
     * The shade opened or closed. While closed, system broadcasts (volume steps, radio changes...)
     * don't refresh the tiles: nothing shows them, and opening the shade reloads everything.
     */
    fun setShadeOpen(open: Boolean) {
        shadeOpen = open
    }

    private fun onSystemStateChanged() {
        if (shadeOpen) stateRequests.trySend(Unit)
    }

    fun setTileActiveOptimistic(id: String, active: Boolean) {
        _tiles.update { list ->
            list.map { tile -> if (tile.id == id) tile.copy(isActive = active) else tile }
        }
    }

    fun refreshActiveStates() {
        stateRequests.trySend(Unit)
    }

    private fun updateActiveStates() {
        // Read the states first, then apply them by id to whatever list is current, so a load
        // that finished meanwhile isn't replaced by the older list.
        val states = _tiles.value.associate { tile ->
            (tile.id to tile.componentName) to
                (queryTileActiveState(tile.id, tile.componentName) to queryTileSubtitle(tile.id, tile.componentName))
        }
        _tiles.update { list ->
            list.map { tile ->
                val (active, subtitle) = states[tile.id to tile.componentName] ?: return@map tile
                tile.copy(isActive = active, subtitle = subtitle)
            }
        }
    }

    private suspend fun systemTiles(): String {
        val now = SystemClock.elapsedRealtime()
        val cached = systemTilesRaw
        val at = systemTilesAt
        if (cached.isNotBlank() && at > systemTilesChangedAt && now - at < SYSTEM_TILES_TTL_MS) return cached
        val raw = governor.getCurrentTiles()
        if (raw.isNotBlank()) {
            systemTilesRaw = raw
            systemTilesAt = now
        }
        return raw
    }

    private suspend fun loadTiles() {
        val userConfigured = try { settings?.enabledTiles?.first() ?: emptyList() } catch (_: Exception) { emptyList() }
        val tokens = if (userConfigured.isNotEmpty()) {
            userConfigured
        } else {
            val raw = systemTiles()
            if (raw.isNotBlank()) raw.split(",").map { it.trim() }
            else DEFAULT_TILES
        }

        _tiles.value = tokens.map { token ->
            val id = componentToId[token] ?: token
            val canonical = canonicalTileId(id)
            val known = KNOWN_TILES[id] ?: KNOWN_TILES[canonical]
            val componentName = when {
                TILE_COMPONENTS.containsKey(id) -> TILE_COMPONENTS[id]
                TILE_COMPONENTS.containsKey(canonical) -> TILE_COMPONENTS[canonical]
                token.startsWith("custom(") && token.endsWith(")") -> token.substring(7, token.length - 1).trim()
                token.contains("/") -> token
                else -> null
            }

            // PackageManager lookups and the icon bitmap don't change between shade opens: cached.
            val look = if (componentName != null) {
                lookCache.getOrPut(token) { resolveAppTileLook(id, componentName) }
            } else null
            val customIcon = look?.icon

            // Resolve friendly label: KNOWN_TILES -> PackageManager ServiceInfo -> humanizeTileLabel
            val label = known?.first ?: look?.label ?: humanizeTileLabel(id)

            val capability = known?.second ?: TileCapability.FULL_TOGGLE
            val isActive = queryTileActiveState(id, componentName)
            TileDefinition(
                id = canonical,
                label = label,
                isActive = isActive,
                capability = capability,
                componentName = componentName,
                settingsAction = TILE_SETTINGS_ACTIONS[canonical] ?: TILE_SETTINGS_ACTIONS[id],
                subtitle = queryTileSubtitle(canonical, componentName),
                customIcon = customIcon,
            )
        }
    }

    /** The real app/service icon and label behind [componentName]; label null means "humanize the id". */
    private fun resolveAppTileLook(id: String, componentName: String): AppTileLook {
        val pm = context.packageManager
        val cn = android.content.ComponentName.unflattenFromString(componentName)
        val serviceInfo = try { cn?.let { pm.getServiceInfo(it, 0) } } catch (_: Exception) { null }

        var customIcon: androidx.compose.ui.graphics.ImageBitmap? = null
        var iconFailed = cn != null && serviceInfo == null
        if (cn != null && serviceInfo != null) {
            try {
                val iconDrawable = serviceInfo.loadIcon(pm) ?: pm.getApplicationIcon(cn.packageName)
                customIcon = drawableToImageBitmap(iconDrawable)
            } catch (_: Exception) { iconFailed = true }
        }
        if (iconFailed) {
            try {
                val pkg = if (id.startsWith("custom(") && id.contains("/")) {
                    id.substringAfter("custom(").substringBefore("/")
                } else if (id.contains("/")) id.substringBefore("/") else null
                if (pkg != null) {
                    customIcon = drawableToImageBitmap(pm.getApplicationIcon(pkg))
                }
            } catch (_: Exception) {}
        }

        val label = if (cn != null && serviceInfo != null) {
            try {
                val loaded = serviceInfo.loadLabel(pm).toString()
                if (loaded.isNotBlank() && !loaded.contains(".") && !loaded.endsWith("TileService") && !loaded.endsWith("Service")) {
                    loaded
                } else {
                    humanizeTileLabel(if (loaded.isNotBlank()) loaded else componentName)
                }
            } catch (_: Exception) { null }
        } else null
        return AppTileLook(customIcon, label)
    }

    private fun drawableToImageBitmap(drawable: android.graphics.drawable.Drawable): androidx.compose.ui.graphics.ImageBitmap? {
        return try {
            val d = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
                drawable is android.graphics.drawable.AdaptiveIconDrawable
            ) {
                drawable.foreground ?: drawable
            } else {
                drawable
            }
            val width = d.intrinsicWidth.takeIf { it > 0 } ?: 96
            val height = d.intrinsicHeight.takeIf { it > 0 } ?: 96
            val bitmap = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            d.setBounds(0, 0, canvas.width, canvas.height)
            d.draw(canvas)
            bitmap.asImageBitmap()
        } catch (_: Exception) { null }
    }

    fun setTileActive(id: String, active: Boolean) {
        val target = canonicalTileId(id)
        _tiles.update { list ->
            list.map { if (canonicalTileId(it.id) == target) it.copy(isActive = active) else it }
        }
    }

    private fun queryTileSubtitle(id: String, componentName: String? = null): String? {
        val key = id.lowercase()
        if (key.startsWith("custom(") || key.contains("/")) return null
        if (isOtherAppsTile(id, componentName)) return null
        val canon = canonicalTileId(id).lowercase()
        return try {
            when (tileActionFor(id)) {
                TileAction.WIFI -> {
                    val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
                    if (wm?.isWifiEnabled != true) return null
                    com.supershade.util.WifiNames.current(context, governor) ?: "Connected"
                }
                TileAction.BT -> {
                    val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                    val adapter = bm?.adapter
                    if (adapter?.isEnabled != true) return null
                    try {
                        @Suppress("MissingPermission")
                        val bonded = adapter.bondedDevices?.filter { dev ->
                            try {
                                val isConnectedMethod = dev.javaClass.getMethod("isConnected")
                                (isConnectedMethod.invoke(dev) as? Boolean) == true
                            } catch (_: Exception) { false }
                        }
                        val name = bonded?.firstOrNull()?.name
                        if (!name.isNullOrBlank()) name else "On"
                    } catch (_: Exception) { "On" }
                }
                TileAction.RINGER, TileAction.VOLUME_PANEL -> {
                    val am = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
                    when (am?.ringerMode) {
                        android.media.AudioManager.RINGER_MODE_VIBRATE -> "Vibrate"
                        android.media.AudioManager.RINGER_MODE_SILENT  -> "Mute"
                        android.media.AudioManager.RINGER_MODE_NORMAL  -> "Sound"
                        else -> null
                    }
                }
                TileAction.ROTATION -> {
                    val auto = Settings.System.getInt(context.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
                    if (auto) "Auto rotate" else "Portrait"
                }
                TileAction.BATTERY_SAVER -> {
                    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                    if (pm?.isPowerSaveMode == true) "Power saving" else null
                }
                TileAction.FLASHLIGHT -> {
                    if (torchEnabled) "On" else null
                }
                TileAction.HOTSPOT -> {
                    val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                    val isAp = try {
                        val m = wm?.javaClass?.getDeclaredMethod("isWifiApEnabled")
                        m?.isAccessible = true
                        (m?.invoke(wm) as? Boolean) == true
                    } catch (_: Exception) { false }
                    if (isAp) "Active" else null
                }
                TileAction.DND -> {
                    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    when (nm?.currentInterruptionFilter) {
                        NotificationManager.INTERRUPTION_FILTER_PRIORITY -> "Priority only"
                        NotificationManager.INTERRUPTION_FILTER_ALARMS   -> "Alarms only"
                        NotificationManager.INTERRUPTION_FILTER_NONE     -> "Silent"
                        else -> null
                    }
                }
                TileAction.CAFFEINATE -> {
                    val timeout = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, 30000)
                    when {
                        timeout >= 1_800_000 -> "30m"
                        timeout >= 600_000   -> "10m"
                        timeout >= 300_000   -> "5m"
                        timeout >= 120_000   -> "2m"
                        else                 -> "30s"
                    }
                }
                else -> when (canon) {
                    "alarm" -> {
                        val am = context.getSystemService(AlarmManager::class.java)
                        val next = am?.nextAlarmClock
                        if (next != null)
                            com.supershade.util.ClockFormat.time(Date(next.triggerTime))
                        else null
                    }
                    "powermenu" -> "Power"
                    "screenshot" -> "Capture"
                    else -> null
                }
            }
        } catch (_: Exception) { null }
    }

    /** Current real state of [id], for verifying a toggle took effect. */
    fun readActiveState(id: String): Boolean = queryTileActiveState(id)

    /**
     * Another app's tile whose service name canonicalized to a built-in id (a torch app's
     * "FlashlightTileService" becomes "flashlight"): it must not show the built-in's state.
     */
    private fun isOtherAppsTile(id: String, componentName: String?): Boolean =
        componentName != null && tileActionFor(id, componentName) == TileAction.APP_TILE

    private fun queryTileActiveState(id: String, componentName: String? = null): Boolean {
        val key = id.lowercase()
        // Other apps' tiles: their state lives in their own TileService, which SuperShade can't read.
        // Matching words inside the component name ("data", "bt", "sync"...) gave them random states.
        if (key.startsWith("custom(") || key.contains("/")) return false
        if (isOtherAppsTile(id, componentName)) return false
        return try {
            when (tileActionFor(id)) {
                TileAction.PAPER_MODE -> {
                    Settings.System.getInt(context.contentResolver, "screen_paper_mode_enabled", 0) == 1
                }
                TileAction.WIFI -> {
                    val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                    wm?.isWifiEnabled == true
                }
                TileAction.BT -> {
                    val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                    bm?.adapter?.isEnabled == true
                }
                TileAction.DARK -> {
                    (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
                }
                TileAction.ROTATION -> {
                    Settings.System.getInt(context.contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
                }
                TileAction.AIRPLANE -> {
                    Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
                }
                TileAction.LOCATION -> {
                    val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
                    lm?.isLocationEnabled == true
                }
                TileAction.NFC -> {
                    val nfc = NfcAdapter.getDefaultAdapter(context)
                    nfc?.isEnabled == true
                }
                TileAction.DND -> {
                    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    (nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL) != NotificationManager.INTERRUPTION_FILTER_ALL
                }
                TileAction.BATTERY_SAVER -> {
                    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                    pm?.isPowerSaveMode == true
                }
                TileAction.FLASHLIGHT -> torchEnabled
                TileAction.CELL -> {
                    val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? android.telephony.TelephonyManager
                    try { tm?.isDataEnabled == true } catch (_: Exception) { false }
                }
                TileAction.HOTSPOT -> {
                    val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                    try {
                        val m = wm?.javaClass?.getDeclaredMethod("isWifiApEnabled")
                        m?.isAccessible = true
                        (m?.invoke(wm) as? Boolean) == true
                    } catch (_: Exception) { false }
                }
                TileAction.RINGER -> {
                    val am = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
                    am?.ringerMode == android.media.AudioManager.RINGER_MODE_NORMAL
                }
                TileAction.SYNC -> {
                    android.content.ContentResolver.getMasterSyncAutomatically()
                }
                TileAction.EXTRA_DIM -> {
                    Settings.Secure.getInt(context.contentResolver, "reduce_bright_colors_activated", 0) == 1
                }
                TileAction.NIGHT_LIGHT -> {
                    Settings.System.getInt(context.contentResolver, "blue_light_filter", 0) == 1 ||
                    Settings.Secure.getInt(context.contentResolver, "night_display_activated", 0) == 1
                }
                TileAction.AOD -> {
                    Settings.Secure.getInt(context.contentResolver, "aod_mode", 0) == 1 ||
                    Settings.Secure.getInt(context.contentResolver, "doze_always_on", 0) == 1
                }
                TileAction.CAFFEINATE -> {
                    val timeout = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, 30000)
                    timeout > 30000
                }
                else -> false
            }
        } catch (e: Exception) {
            false
        }
    }

    private companion object {
        const val SYSUI_QS_TILES = "sysui_qs_tiles"
        /** Fallback in case the change observer for the system tile list never fires. */
        const val SYSTEM_TILES_TTL_MS = 60_000L
    }
}
