package com.supershade.plus

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Settings card: which apps keep the phone's own pop-up and which get SuperShade's.
 * Uses a plain Column (not LazyColumn) because the settings page already scrolls.
 */
@Composable
fun SystemPopupAppsCard() {
    val context = LocalContext.current
    PlusCard("Pop-ups per app") {
        var enabled by remember { mutableStateOf(SystemPopupApps.enabled(context)) }
        SwitchRow(
            "Only chosen apps use the phone's pop-up",
            "Other apps get SuperShade's pop-up. SuperShade lowers their high-priority notification channels one step through Shizuku (same sound and vibration, no system pop-up) and puts them back when you switch this off. Apps with call or alarm screens keep the phone's pop-up unless you change them.",
            enabled,
        ) {
            enabled = it
            SystemPopupApps.setEnabled(context, it)
        }

        val status by SystemPopupApps.status.collectAsState()
        val statusText: String? = when (status) {
            SystemPopupApps.Status.ACTIVE -> "Active"
            SystemPopupApps.Status.WORKING -> "Applying…"
            SystemPopupApps.Status.NO_SHIZUKU -> "Needs Shizuku running."
            SystemPopupApps.Status.REFUSED -> "The phone didn't allow it."
            SystemPopupApps.Status.NO_LISTENER -> "Needs notification access."
            SystemPopupApps.Status.OFF -> null
        }
        if (enabled && statusText != null) {
            val isError = status == SystemPopupApps.Status.NO_SHIZUKU ||
                status == SystemPopupApps.Status.REFUSED ||
                status == SystemPopupApps.Status.NO_LISTENER
            Text(
                statusText,
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
        }

        if (enabled) {
            Divider()
            AppChoiceList()
            Divider()
            TextButton(onClick = { SystemPopupApps.resetChoices(context) }) { Text("Reset to defaults") }
        }
    }
}

@Composable
private fun AppChoiceList() {
    val context = LocalContext.current
    val version by SystemPopupApps.version.collectAsState()
    var apps by remember { mutableStateOf<List<SystemPopupApps.AppEntry>?>(null) }
    val icons = remember { java.util.Collections.synchronizedMap(HashMap<String, ImageBitmap?>()) }
    var expanded by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf<SystemPopupApps.AppEntry?>(null) }

    LaunchedEffect(version) {
        apps = withContext(Dispatchers.IO) {
            val list = SystemPopupApps.apps(context)
            val pm = context.packageManager
            for (app in list) {
                if (!icons.containsKey(app.packageName)) {
                    icons[app.packageName] = try {
                        val bmp: Bitmap = pm.getApplicationIcon(app.packageName).toBitmap(96, 96)
                        bmp.asImageBitmap()
                    } catch (_: Exception) {
                        null
                    }
                }
            }
            list.sortedWith(compareByDescending<SystemPopupApps.AppEntry> { it.keepsSystemPopup }.thenBy { it.label.lowercase() })
        }
    }

    val list = apps.orEmpty()
    val keptCount = list.count { it.keepsSystemPopup }

    Row(
        Modifier.fillMaxWidth().clickable { expanded = !expanded }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Apps that keep the phone's pop-up", style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
            Text(
                if (apps == null) "Loading…" else "$keptCount ${if (keptCount == 1) "app" else "apps"}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
            contentDescription = if (expanded) "Collapse" else "Expand",
        )
    }

    if (expanded && apps != null) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            label = { Text("Search apps") },
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        )
        val q = query.trim()
        val shown = if (q.isEmpty()) list else list.filter {
            it.label.contains(q, ignoreCase = true) || it.packageName.contains(q, ignoreCase = true)
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            for (app in shown) {
                key(app.packageName) {
                    AppChoiceRow(app, icons[app.packageName]) { keep ->
                        if (!keep && app.autoKept) confirm = app
                        else SystemPopupApps.setKeepsSystemPopup(context, app.packageName, keep)
                    }
                }
            }
            if (shown.isEmpty()) {
                Text(
                    "No apps found.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
        }
    }

    confirm?.let { app ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            text = { Text("${app.label} may show calls or alarms. With SuperShade's pop-up, its call or alarm screen may not come up while you use the phone.") },
            confirmButton = {
                TextButton(onClick = {
                    SystemPopupApps.setKeepsSystemPopup(context, app.packageName, false)
                    confirm = null
                }) { Text("Switch anyway") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun AppChoiceRow(app: SystemPopupApps.AppEntry, icon: ImageBitmap?, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Image(icon, contentDescription = null, modifier = Modifier.size(36.dp))
        } else {
            Spacer(Modifier.size(36.dp))
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(app.label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (app.autoKept && !app.explicit) {
                Text("Calls or alarms", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.padding(start = 12.dp))
        Switch(checked = app.keepsSystemPopup, onCheckedChange = onChange)
    }
}
