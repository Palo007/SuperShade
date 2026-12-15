package com.supershade.ui.shade

import android.content.Context
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.drawable.toBitmap
import com.supershade.domain.notification.model.ShadeNotification
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * App icons and notification avatars, decoded once. Without it every card started with no icon
 * (a letter placeholder) and loaded it again on every insert, re-post and shade open, so icons
 * blinked in whenever the list changed.
 */
object IconCache {
    // ~48 px ARGB icons are ~9 KB each, 96 px avatars ~36 KB: a few MB at most.
    private val apps = LruCache<String, ImageBitmap>(96)
    private val large = LruCache<String, ImageBitmap>(64)

    private fun appKey(pkg: String, sizePx: Int) = "$pkg@$sizePx"
    private fun largeKey(n: ShadeNotification, sizePx: Int) = "${n.key}@${n.postTime}@$sizePx"

    fun cachedApp(pkg: String, sizePx: Int = 48): ImageBitmap? = apps.get(appKey(pkg, sizePx))

    /** Blocking (PackageManager + decode): call off the main thread. */
    fun loadApp(context: Context, pkg: String, sizePx: Int = 48): ImageBitmap? {
        apps.get(appKey(pkg, sizePx))?.let { return it }
        val bmp = try {
            context.packageManager.getApplicationIcon(pkg)
                .toBitmap(sizePx, sizePx, android.graphics.Bitmap.Config.ARGB_8888)
                .asImageBitmap()
        } catch (_: Exception) { null } ?: return null
        apps.put(appKey(pkg, sizePx), bmp)
        return bmp
    }

    fun cachedLarge(n: ShadeNotification, sizePx: Int = 96): ImageBitmap? =
        if (n.largeIcon == null) null else large.get(largeKey(n, sizePx))

    /** Blocking (may decode a bitmap or read a URI): call off the main thread. */
    fun loadLarge(context: Context, n: ShadeNotification, sizePx: Int = 96): ImageBitmap? {
        val icon = n.largeIcon ?: return null
        large.get(largeKey(n, sizePx))?.let { return it }
        val bmp = try {
            icon.loadDrawable(context)
                ?.toBitmap(sizePx, sizePx, android.graphics.Bitmap.Config.ARGB_8888)
                ?.asImageBitmap()
        } catch (_: Exception) { null } ?: return null
        large.put(largeKey(n, sizePx), bmp)
        return bmp
    }
}

/** The app's icon: from the cache at once when it was seen before, else loaded off the main thread. */
@Composable
fun rememberAppIcon(packageName: String, sizePx: Int = 48): ImageBitmap? {
    val context = LocalContext.current
    val icon by produceState(IconCache.cachedApp(packageName, sizePx), packageName, sizePx) {
        // Not gated on value == null: produceState keeps the previous key's bitmap when its keys change.
        // Drop the old app's icon at once (blank until loaded) rather than show it on the new one.
        val cached = IconCache.cachedApp(packageName, sizePx)
        value = cached
        if (cached == null) value = withContext(Dispatchers.IO) { IconCache.loadApp(context, packageName, sizePx) }
    }
    return icon
}

/**
 * The notification's large icon (avatar), keyed on the notification's key and post time: the
 * `Icon` object itself compares by identity and is a new one on every post.
 */
@Composable
fun rememberLargeIcon(notification: ShadeNotification, sizePx: Int = 96): ImageBitmap? {
    val context = LocalContext.current
    val hasIcon = notification.largeIcon != null
    val icon by produceState(IconCache.cachedLarge(notification, sizePx), notification.key, notification.postTime, hasIcon, sizePx) {
        // Always re-resolved: an update may bring a new avatar, or drop it.
        value = if (!hasIcon) null else IconCache.cachedLarge(notification, sizePx)
            ?: withContext(Dispatchers.IO) { IconCache.loadLarge(context, notification, sizePx) }
    }
    return icon
}
