package com.supershade.ui.shade

import android.util.Log
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.viewinterop.AndroidView

/** The layout an app drew for its notification, laid out the way the system shade does. */
private class Applied(val views: RemoteViews, val layoutId: Int, val view: View)

/**
 * Shows an app's own notification layout ([RemoteViews]): apps like fitness trackers' "live
 * activities" put all their content there and no title or text. Updates of the same layout are
 * re-applied in place (a workout timer ticks every second). [onFailed] runs when the layout can't be
 * shown (missing resources, a view Android won't inflate), so the caller can show text instead.
 */
@Composable
fun NotificationCustomView(
    views: RemoteViews,
    maxHeight: Dp,
    modifier: Modifier = Modifier,
    onFailed: () -> Unit = {},
) {
    var failedFor by remember { mutableStateOf<RemoteViews?>(null) }
    if (failedFor === views) return
    AndroidView(
        factory = { ctx -> FrameLayout(ctx) },
        update = { frame ->
            val previous = frame.tag as? Applied
            if (previous?.views === views) return@AndroidView
            val shown = try {
                if (previous != null && previous.layoutId == views.layoutId) {
                    views.reapply(frame.context, previous.view)
                    previous.view
                } else {
                    frame.removeAllViews()
                    views.apply(frame.context, frame).also { frame.addView(it) }
                }
            } catch (e: Exception) {
                // reapply can fail where a fresh apply works (a changed view type): try once more.
                try {
                    frame.removeAllViews()
                    views.apply(frame.context, frame).also { frame.addView(it) }
                } catch (e2: Exception) {
                    Log.w("NotificationCustomView", "Can't show a notification layout", e2)
                    null
                }
            }
            if (shown == null) {
                frame.tag = null
                failedFor = views
                onFailed()
            } else {
                frame.tag = Applied(views, views.layoutId, shown)
            }
        },
        modifier = modifier.fillMaxWidth().heightIn(max = maxHeight),
    )
}
