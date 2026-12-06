package com.supershade.domain.tile

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.view.accessibility.AccessibilityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper

/**
 * Starts accessibility services (Select to Speak and the like) from their Quick Settings tile.
 *
 * Their tile is a TileService that SystemUI only binds while its own panel is open, so
 * `cmd statusbar click-tile` from SuperShade's shade is dropped (logcat: "isBound: false").
 * Instead we do what the system does for an accessibility shortcut: ask the accessibility
 * manager, through Shizuku (shell holds MANAGE_ACCESSIBILITY and STATUS_BAR_SERVICE), to perform
 * the service's shortcut. The service then gets onClicked() on its accessibility button callback,
 * exactly as with the system tile.
 *
 * Only used for services that are enabled and ask for the accessibility button, so the call
 * starts them rather than switching them off.
 */
class AccessibilityTileLauncher(private val context: Context) {

    /** The enabled accessibility service whose QS tile is [tileComponent], or null. */
    fun serviceForTile(tileComponent: String?): ComponentName? {
        if (tileComponent == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val tile = ComponentName.unflattenFromString(tileComponent) ?: return null
        val am = context.getSystemService(AccessibilityManager::class.java) ?: return null
        val info = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .firstOrNull { service ->
                val si = service.resolveInfo?.serviceInfo ?: return@firstOrNull false
                si.packageName == tile.packageName && service.tileServiceName?.let {
                    ComponentName(si.packageName, it) == tile
                } == true
            } ?: return null
        if (info.flags and AccessibilityServiceInfo.FLAG_REQUEST_ACCESSIBILITY_BUTTON == 0) return null
        val si = info.resolveInfo.serviceInfo
        return ComponentName(si.packageName, si.name)
    }

    /** Performs [service]'s accessibility shortcut. Returns false if it couldn't be sent. */
    suspend fun launch(service: ComponentName): Boolean = withContext(Dispatchers.IO) {
        try {
            if (!Shizuku.pingBinder() || Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                return@withContext false
            }
            val binder = ShizukuBinderWrapper(SystemServiceHelper.getSystemService(Context.ACCESSIBILITY_SERVICE))
            val manager = Class.forName("android.view.accessibility.IAccessibilityManager\$Stub")
                .getMethod("asInterface", IBinder::class.java)
                .invoke(null, binder) ?: return@withContext false
            val target = service.flattenToString()
            val methods = manager.javaClass.methods

            // Android 15+: performAccessibilityShortcut(displayId, shortcutType, targetName).
            // The target must be registered for the shortcut type used, so pick the one that has it.
            val perform = methods.firstOrNull {
                it.name == "performAccessibilityShortcut" && it.parameterTypes.size == 3
            }
            val getTargets = methods.firstOrNull {
                it.name == "getAccessibilityShortcutTargets" && it.parameterTypes.size == 2
            }
            if (perform != null && getTargets != null) {
                for (type in listOf(SHORTCUT_QUICK_SETTINGS, SHORTCUT_SOFTWARE)) {
                    val targets = getTargets.invoke(manager, type, 0) as? List<*> ?: continue
                    if (targets.any { it?.toString() == target }) {
                        perform.invoke(manager, DISPLAY_DEFAULT, type, target)
                        return@withContext true
                    }
                }
            }

            // Older releases: press the accessibility button for this service, like the nav bar does.
            val buttonClick = methods.firstOrNull {
                it.name == "notifyAccessibilityButtonClicked" && it.parameterTypes.size == 2
            } ?: return@withContext false
            buttonClick.invoke(manager, DISPLAY_DEFAULT, target)
            true
        } catch (e: Throwable) {
            Log.w(TAG, "Could not start accessibility service $service", e)
            false
        }
    }

    private companion object {
        const val TAG = "A11yTileLauncher"
        const val DISPLAY_DEFAULT = 0
        // UserShortcutType values from AOSP ShortcutConstants.
        const val SHORTCUT_SOFTWARE = 1
        const val SHORTCUT_QUICK_SETTINGS = 1 shl 4
    }
}
