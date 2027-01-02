package com.mood.app.ui.permissions

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.mood.app.ui.components.MoodContentDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import com.mood.app.R

private const val PREFS_NOTIFICATION_PROMPT = "mood_permission_prefs"
private const val KEY_NOTIF_PROMPT_SHOWN = "post_notifications_prompt_shown"

/**
 * Shows a friendly rationale dialog before requesting [Manifest.permission.POST_NOTIFICATIONS]
 * on Android 13+ (API 33+), persisted via SharedPreferences so users are not repeatedly
 * interrupted across sessions. Playback and downloads remain non-blocking if declined.
 */
@Composable
fun NotificationPermissionEffect(
    shouldRequest: Boolean,
    onResult: (granted: Boolean) -> Unit = {},
) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return

    val context = LocalContext.current
    var hasHandled by rememberSaveable { mutableStateOf(false) }
    var showRationaleDialog by rememberSaveable { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        context.getSharedPreferences(PREFS_NOTIFICATION_PROMPT, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_NOTIF_PROMPT_SHOWN, true)
            .apply()
        onResult(granted)
    }

    LaunchedEffect(shouldRequest, hasHandled) {
        if (!shouldRequest || hasHandled) return@LaunchedEffect

        val alreadyGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED

        if (alreadyGranted) {
            hasHandled = true
            onResult(true)
            return@LaunchedEffect
        }

        val alreadyPrompted = context.getSharedPreferences(PREFS_NOTIFICATION_PROMPT, Context.MODE_PRIVATE)
            .getBoolean(KEY_NOTIF_PROMPT_SHOWN, false)
        hasHandled = true
        if (!alreadyPrompted) {
            showRationaleDialog = true
        }
    }

    if (showRationaleDialog) {
        MoodContentDialog(
            title = stringResource(R.string.cmp_permission_notif_title),
            onDismissRequest = {
                showRationaleDialog = false
                context.getSharedPreferences(PREFS_NOTIFICATION_PROMPT, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_NOTIF_PROMPT_SHOWN, true)
                    .apply()
                onResult(false)
            },
            confirmButton = {
                Button(
                    onClick = {
                        showRationaleDialog = false
                        permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    },
                ) {
                    Text(stringResource(R.string.cmp_permission_notif_allow))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showRationaleDialog = false
                        context.getSharedPreferences(PREFS_NOTIFICATION_PROMPT, Context.MODE_PRIVATE)
                            .edit()
                            .putBoolean(KEY_NOTIF_PROMPT_SHOWN, true)
                            .apply()
                        onResult(false)
                    },
                ) {
                    Text(stringResource(R.string.cmp_action_later))
                }
            },
        ) {
            Text(
                text = stringResource(R.string.cmp_permission_notif_message),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
