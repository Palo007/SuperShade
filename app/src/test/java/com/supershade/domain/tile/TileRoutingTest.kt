package com.supershade.domain.tile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TileRoutingTest {
    private fun assertRoute(expected: TileAction, id: String, component: String? = null) =
        assertEquals("route for '$id'", expected, tileActionFor(id, component))

    @Test fun connectivity() {
        assertRoute(TileAction.WIFI, "wifi")
        assertRoute(TileAction.WIFI, "internet")
        assertRoute(TileAction.CELL, "cell")
        assertRoute(TileAction.CELL, "cellular")
        assertRoute(TileAction.BT, "bt")
        assertRoute(TileAction.NFC, "nfc")
        assertRoute(TileAction.AIRPLANE, "airplane")
        assertRoute(TileAction.HOTSPOT, "hotspot")
        assertRoute(TileAction.LOCATION, "location")
    }

    @Test fun displayAndSound() {
        assertRoute(TileAction.ROTATION, "rotation")
        assertRoute(TileAction.ROTATION, "RotationLock")
        assertRoute(TileAction.DARK, "dark")
        assertRoute(TileAction.DARK, "UiModeNight")
        assertRoute(TileAction.NIGHT_LIGHT, "night")
        assertRoute(TileAction.NIGHT_LIGHT, "BlueLightFilter")
        assertRoute(TileAction.NIGHT_LIGHT, "eyecomfort")
        assertRoute(TileAction.EXTRA_DIM, "ReduceBrightColors")
        assertRoute(TileAction.PAPER_MODE, "papermode")
        assertRoute(TileAction.DND, "dnd")
        assertRoute(TileAction.DND, "quietmode")
        assertRoute(TileAction.RINGER, "mute")
        assertRoute(TileAction.RINGER, "SoundMode")
        assertRoute(TileAction.VOLUME_PANEL, "volume")
        assertRoute(TileAction.FLASHLIGHT, "flashlight")
    }

    @Test fun utilities() {
        assertRoute(TileAction.BATTERY_SAVER, "batterysaver")
        assertRoute(TileAction.BATTERY_SAVER, "battery")
        assertRoute(TileAction.SYNC, "sync")
        assertRoute(TileAction.CAFFEINATE, "caffeine")
        assertRoute(TileAction.AOD, "alwayson")
        assertRoute(TileAction.AOD, "aod")
        assertRoute(TileAction.SCREEN_RECORD, "screen_record")
        assertRoute(TileAction.WALLET, "wallet")
    }

    @Test fun vendorTilesAreNotMisrouted() {
        assertRoute(TileAction.DOLBY, "dolbyatomssound")
        assertRoute(TileAction.OPEN_SETTINGS, "datasaver")
        assertRoute(TileAction.OPEN_SETTINGS, "settings")
        assertRoute(TileAction.OPEN_SETTINGS, "cast")
        assertRoute(TileAction.OPEN_SETTINGS, "vpn")
        assertRoute(TileAction.OPEN_SETTINGS, "alarm")
        assertRoute(TileAction.SYSTEM_CLICK, "powershare")
        assertRoute(TileAction.SYSTEM_CLICK, "somethingunknown")
    }

    @Test fun appTiles() {
        assertRoute(TileAction.APP_TILE, "custom(com.example/.SoundDataBtTile)")
        assertRoute(
            TileAction.APP_TILE,
            "custom(com.milink.service/com.milink.ui.service.MiLinkTileService)",
            "com.milink.service/com.milink.ui.service.MiLinkTileService",
        )
        assertRoute(TileAction.APP_TILE, "com.example/.WifiDarkTile")
    }

    @Test fun systemUiComponentsResolveByCanonicalId() {
        assertRoute(TileAction.WIFI, "com.android.systemui/.qs.tiles.WifiTile")
        assertRoute(TileAction.BT, "com.android.systemui/.qs.tiles.BluetoothTile")
        assertRoute(TileAction.SYSTEM_CLICK, "com.android.systemui/.qs.tiles.SomethingNewTile")
        for ((id, component) in TILE_COMPONENTS) {
            assertNotEquals("component of '$id'", TileAction.APP_TILE, tileActionFor(component))
        }
    }

    @Test fun tileComponentsRouteLikeTheirIds() {
        for ((id, component) in TILE_COMPONENTS) {
            assertEquals("'$id' vs its component", tileActionFor(id), tileActionFor(component))
        }
    }

    @Test fun knownTilesNeverThrowAndToggleTilesAreNotSettingsOnly() {
        // One-handed mode is FULL_TOGGLE in the catalogue but has no switch we can drive.
        val deliberatelySettingsOnly = setOf("onehanded")
        for ((key, value) in KNOWN_TILES) {
            val action = tileActionFor(key)
            if (value.second == TileCapability.FULL_TOGGLE &&
                canonicalTileId(key).lowercase() !in deliberatelySettingsOnly
            ) {
                assertNotEquals("FULL_TOGGLE '$key' must not only open settings", TileAction.OPEN_SETTINGS, action)
            }
        }
    }

    @Test fun readableStateAndTimeouts() {
        assertTrue(TileAction.WIFI.hasReadableState())
        assertTrue(TileAction.PAPER_MODE.hasReadableState())
        for (a in listOf(TileAction.RINGER, TileAction.CAFFEINATE, TileAction.AOD, TileAction.DOLBY,
            TileAction.SCREEN_RECORD, TileAction.APP_TILE, TileAction.SYSTEM_CLICK,
            TileAction.OPEN_SETTINGS, TileAction.WALLET, TileAction.VOLUME_PANEL)) {
            assertTrue("$a", !a.hasReadableState())
        }
        assertEquals(4000L, TileAction.AIRPLANE.settleTimeoutMs())
        assertEquals(5000L, TileAction.WIFI.settleTimeoutMs())
        assertEquals(1200L, TileAction.DARK.settleTimeoutMs())
    }

    @Test fun otherAppsTileWithAliasLikeIdIsAnAppTile() {
        assertRoute(TileAction.APP_TILE, "quick_share", "com.google.android.gms/.nearby.sharing.SharingTileService")
        assertRoute(TileAction.APP_TILE, "hotspot", "com.example.tether/.TetherTile")
        // SystemUI's own component keeps its built-in route.
        assertRoute(TileAction.DND, "dnd", "com.android.systemui/.qs.tiles.DndTile")
    }
}
