package com.wave.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.wave.data.settings.AppSettings
import com.wave.ui.components.FloatingDialog
import com.wave.ui.components.SheetButton
import com.wave.ui.island.DynamicIsland
import com.wave.ui.theme.AppIcons
import com.wave.ui.theme.Icon
import com.wave.ui.theme.Text

/**
 * Prompts the user for "Display over other apps" before turning on the Dynamic Island overlay pill.
 */
@Composable
internal fun DynamicIslandDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var asked by remember { mutableStateOf(false) }
    var declined by remember { mutableStateOf(false) }

    LifecycleResumeEffect(Unit) {
        if (asked) {
            if (DynamicIsland.allowed(context)) {
                AppSettings.updateUi { it.copy(dynamicIsland = true) }
                onDismiss()
            } else {
                declined = true
            }
        }
        onPauseOrDispose { }
    }

    FloatingDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(ImageVector.vectorResource(AppIcons.PictureInPicture), null) },
        title = { Text("Dynamic Island") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Shows a compact music pill at the top of the screen over other apps while music plays. Tap it to expand controls for Play/Pause, Previous, Next, Seek, and Like, or swipe up to dismiss.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "Android needs your permission for this. On the next page, allow display over other apps, then come back.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (declined) {
                    Text(
                        "Display over other apps wasn't allowed, so Dynamic Island stays off.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            SheetButton(
                text = "Open settings",
                onClick = {
                    asked = runCatching { context.startActivity(DynamicIsland.permissionIntent(context)) }.isSuccess
                    if (!asked) declined = true
                },
            )
        },
        dismissButton = { SheetButton(text = "Not now", onClick = onDismiss) },
    )
}
