package com.supershade.domain.tile

/** What a quick tile does when tapped. Chosen by an exact table, never by substring matching. */
enum class TileAction {
    WIFI, CELL, BT, NFC, AIRPLANE, HOTSPOT, LOCATION, ROTATION, DARK, NIGHT_LIGHT, EXTRA_DIM,
    DND, RINGER, FLASHLIGHT, BATTERY_SAVER, SYNC, CAFFEINATE, AOD, DOLBY, PAPER_MODE,
    SCREEN_RECORD, VOLUME_PANEL, WALLET, OPEN_SETTINGS, APP_TILE, SYSTEM_CLICK,
}

private const val SYSTEMUI_PACKAGE = "com.android.systemui"

/** Canonical (lowercase) ids whose tap just opens a settings screen. */
private val OPEN_SETTINGS_IDS = setOf(
    "settings", "cast", "vpn", "alarm", "datasaver", "onehanded",
    "qr_code_scanner", "font_scaling", "hearing_devices", "controls", "notes", "modes",
    "smartthings", "quickconnect", "private_share", "privateshare",
)

private val EXACT_ROUTES: Map<String, TileAction> = mapOf(
    "wifi" to TileAction.WIFI,
    "cell" to TileAction.CELL,
    "bt" to TileAction.BT,
    "nfc" to TileAction.NFC,
    "airplane" to TileAction.AIRPLANE,
    "hotspot" to TileAction.HOTSPOT,
    "location" to TileAction.LOCATION,
    "rotation" to TileAction.ROTATION,
    "dark" to TileAction.DARK,
    "night" to TileAction.NIGHT_LIGHT,
    "extra_dim" to TileAction.EXTRA_DIM,
    "dnd" to TileAction.DND,
    "mute" to TileAction.RINGER,
    "flashlight" to TileAction.FLASHLIGHT,
    "battery" to TileAction.BATTERY_SAVER,
    "sync" to TileAction.SYNC,
    "caffeinate" to TileAction.CAFFEINATE,
    "aod" to TileAction.AOD,
    "dolby" to TileAction.DOLBY,
    "papermode" to TileAction.PAPER_MODE,
    "screenrecord" to TileAction.SCREEN_RECORD,
    "volume" to TileAction.VOLUME_PANEL,
    "wallet" to TileAction.WALLET,
)

private fun routeByCanonicalId(token: String): TileAction {
    val canonical = canonicalTileId(token).trim().lowercase()
    return EXACT_ROUTES[canonical]
        ?: if (canonical in OPEN_SETTINGS_IDS) TileAction.OPEN_SETTINGS else TileAction.SYSTEM_CLICK
}

fun tileActionFor(id: String, componentName: String? = null): TileAction {
    val trimmed = id.trim()
    val isComponentId = trimmed.startsWith("custom(") || trimmed.contains("/")
    if (!isComponentId) {
        // An ordinary-looking id can still belong to another app's tile (its service name was
        // canonicalized, e.g. Quick Share -> "quick_share"): that's an app tile, not a built-in.
        val pkg = componentName?.takeIf { it.contains("/") }?.substringBefore("/")?.trim()
        if (!pkg.isNullOrEmpty() && pkg != SYSTEMUI_PACKAGE) return TileAction.APP_TILE
        return routeByCanonicalId(trimmed)
    }

    val fromId = if (trimmed.startsWith("custom(") && trimmed.endsWith(")")) {
        trimmed.substring(7, trimmed.length - 1).trim()
    } else trimmed
    val component = componentName?.takeIf { it.contains("/") } ?: fromId
    val pkg = component.substringBefore("/", "")
    if (pkg != SYSTEMUI_PACKAGE) return TileAction.APP_TILE
    // A SystemUI built-in referenced by component: resolve by its class name.
    return routeByCanonicalId(component.substringAfter("/"))
}

// HOTSPOT is left out: its state is read through a hidden WifiManager method that often fails.
fun TileAction.hasReadableState(): Boolean = when (this) {
    TileAction.WIFI, TileAction.CELL, TileAction.BT, TileAction.NFC, TileAction.AIRPLANE,
    TileAction.LOCATION, TileAction.ROTATION, TileAction.DARK,
    TileAction.NIGHT_LIGHT, TileAction.EXTRA_DIM, TileAction.DND, TileAction.FLASHLIGHT,
    TileAction.BATTERY_SAVER, TileAction.SYNC, TileAction.PAPER_MODE -> true
    else -> false
}

/** How long to wait for a switched state to show up before treating the toggle as failed. */
fun TileAction.settleTimeoutMs(): Long = when (this) {
    // Radios report "off" for the whole enabling phase, which can take a few seconds.
    TileAction.WIFI, TileAction.BT, TileAction.NFC -> 5000L
    TileAction.AIRPLANE, TileAction.HOTSPOT -> 4000L
    TileAction.CELL, TileAction.LOCATION -> 2500L
    else -> 1200L
}
