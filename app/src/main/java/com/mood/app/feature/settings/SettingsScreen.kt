package com.mood.app.feature.settings

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mood.app.R
import com.mood.app.domain.model.AppThemeMode
import com.mood.app.domain.model.AppUpdateStatus
import com.mood.app.domain.model.AudioQualityPreference
import com.mood.app.domain.model.EqualizerPreset
import com.mood.app.domain.model.UserSettings
import com.mood.app.ui.components.AudioEffectsBottomSheet
import com.mood.app.ui.components.CollectUiEvents
import com.mood.app.ui.components.MoodConfirmDialog
import com.mood.app.ui.components.MoodFilterChip
import com.mood.app.ui.components.OptionalUpdateDialog
import com.mood.app.ui.theme.MoodTestTags
import java.util.Locale

/**
 * Settings screen managing Autoplay, streaming bitrate quality, Wi-Fi downloads, cache, and account sign-out.
 */
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onShowMessage: (String) -> Unit,
    onOpenOfflineLibrary: () -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(),
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            viewModel.exportBackup { jsonPayload ->
                runCatching {
                    val stream = context.contentResolver.openOutputStream(uri)
                        ?: error(context.getString(R.string.settings_backup_open_save_location_error))
                    stream.use { output ->
                        output.write(jsonPayload.toByteArray(Charsets.UTF_8))
                        output.flush()
                    }
                }
            }
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            viewModel.prepareImportBackup {
                runCatching {
                    val stream = context.contentResolver.openInputStream(uri)
                        ?: error(context.getString(R.string.settings_backup_open_file_error))
                    stream.use { input ->
                        readBoundedUtf8(input, MAX_BACKUP_FILE_BYTES)
                    }
                }
            }
        }
    }

    LifecycleResumeEffect(viewModel) {
        viewModel.refreshStorageUsage()
        onPauseOrDispose {}
    }

    CollectUiEvents(
        events = viewModel.events,
        onEvent = onShowMessage,
    )

    SettingsScreenContent(
        uiState = uiState,
        onBack = onBack,
        onOpenOfflineLibrary = onOpenOfflineLibrary,
        contentPadding = contentPadding,
        onSetThemeMode = viewModel::setThemeMode,
        onSetAutoplayEnabled = viewModel::setAutoplayEnabled,
        onSetLoudnessNormalizationEnabled = viewModel::setLoudnessNormalizationEnabled,
        onSetCrossfadeDurationSec = viewModel::setCrossfadeDurationSec,
        onSetOfflineModeEnabled = viewModel::setOfflineModeEnabled,
        onSetAudioQuality = viewModel::setAudioQuality,
        onSetDownloadOverWifiOnly = viewModel::setDownloadOverWifiOnly,
        onSetWifiAutoSyncEnabled = viewModel::setWifiAutoSyncEnabled,
        onSetWifiAutoSyncMaxTracks = viewModel::setWifiAutoSyncMaxTracks,
        onTriggerWifiOfflineSyncNow = viewModel::triggerWifiOfflineSyncNow,
        onSetStreamCacheMaxMb = viewModel::setStreamCacheMaxMb,
        onClearStreamCache = viewModel::clearStreamCache,
        onClearExcludedLocalFolders = viewModel::clearExcludedLocalFolders,
        onSetCrossDeviceResumeEnabled = viewModel::setCrossDeviceResumeEnabled,
        onExportBackupClick = { exportBackupLauncher.launch("mood-backup.mood.json") },
        onImportBackupClick = { importBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
        onConfirmImportBackup = viewModel::confirmImportBackup,
        onDismissImportPreview = viewModel::dismissImportPreview,
        onCheckForUpdates = viewModel::checkForUpdates,
        onDownloadUpdate = { update ->
            viewModel.startInAppUpdateDownload(
                update = update,
                onFallbackToBrowser = { url ->
                    viewModel.dismissUpdateDialog()
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    }.onFailure {
                        onShowMessage(context.getString(R.string.settings_update_open_link_error))
                    }
                },
            )
        },
        onCancelUpdateDownload = viewModel::cancelUpdateDownload,
        onInstallApk = viewModel::installDownloadedApk,
        onOpenInstallSettings = viewModel::openInstallUnknownSourcesSettings,
        onOpenUpdateBrowserFallback = { url ->
            viewModel.dismissUpdateDialog()
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }.onFailure {
                onShowMessage(context.getString(R.string.settings_update_open_link_error))
            }
        },
        onDismissUpdateDialog = viewModel::dismissUpdateDialog,
        onShareDiagnosticReport = {
            val report = viewModel.buildDiagnosticReport()
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(
                    Intent.EXTRA_SUBJECT,
                    context.getString(R.string.settings_diagnostic_report_subject, uiState.appVersionLabel),
                )
                putExtra(Intent.EXTRA_TEXT, report)
            }
            runCatching {
                context.startActivity(
                    Intent.createChooser(
                        shareIntent,
                        context.getString(R.string.settings_share_diagnostic_title),
                    ),
                )
            }.onFailure {
                onShowMessage(context.getString(R.string.settings_no_app_to_share_log))
            }
        },
        onSignOut = viewModel::signOut,
        onClearDeleteAccountError = viewModel::clearDeleteAccountError,
        onDeleteAccount = viewModel::deleteAccount,
        onSetEqualizerEnabled = viewModel::setEqualizerEnabled,
        onSelectEqualizerPreset = viewModel::selectEqualizerPreset,
        onSetEqualizerBandGain = viewModel::setEqualizerBandGain,
        onSetBassBoostDb = viewModel::setBassBoostDb,
        onResetEqualizer = viewModel::resetEqualizer,
        onSetPlaybackSpeed = viewModel::setPlaybackSpeed,
        onSetPlaybackPitch = viewModel::setPlaybackPitch,
        onResetSpeedAndPitch = viewModel::resetSpeedAndPitch,
        onSetBluetoothEqAutoSwitchEnabled = viewModel::setBluetoothEqAutoSwitchEnabled,
        onSetBluetoothDeviceEqPreset = viewModel::setBluetoothDeviceEqPreset,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreenContent(
    uiState: SettingsUiState,
    onBack: () -> Unit = {},
    onOpenOfflineLibrary: () -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(),
    onSetThemeMode: (AppThemeMode) -> Unit = {},
    onSetAutoplayEnabled: (Boolean) -> Unit = {},
    onSetLoudnessNormalizationEnabled: (Boolean) -> Unit = {},
    onSetCrossfadeDurationSec: (Int) -> Unit = {},
    onSetOfflineModeEnabled: (Boolean) -> Unit = {},
    onSetAudioQuality: (AudioQualityPreference) -> Unit = {},
    onSetDownloadOverWifiOnly: (Boolean) -> Unit = {},
    onSetWifiAutoSyncEnabled: (Boolean) -> Unit = {},
    onSetWifiAutoSyncMaxTracks: (Int) -> Unit = {},
    onTriggerWifiOfflineSyncNow: () -> Unit = {},
    onSetStreamCacheMaxMb: (Int) -> Unit = {},
    onClearStreamCache: () -> Unit = {},
    onClearExcludedLocalFolders: () -> Unit = {},
    onSetCrossDeviceResumeEnabled: (Boolean) -> Unit = {},
    onExportBackupClick: () -> Unit = {},
    onImportBackupClick: () -> Unit = {},
    onConfirmImportBackup: () -> Unit = {},
    onDismissImportPreview: () -> Unit = {},
    onCheckForUpdates: () -> Unit = {},
    onDownloadUpdate: (AppUpdateStatus.UpdateAvailable) -> Unit = {},
    onCancelUpdateDownload: () -> Unit = {},
    onInstallApk: (String) -> Unit = {},
    onOpenInstallSettings: () -> Unit = {},
    onOpenUpdateBrowserFallback: (String) -> Unit = {},
    onDismissUpdateDialog: () -> Unit = {},
    onShareDiagnosticReport: () -> Unit = {},
    onSignOut: () -> Unit = {},
    onClearDeleteAccountError: () -> Unit = {},
    onDeleteAccount: (password: String?) -> Unit = {},
    onSetEqualizerEnabled: (Boolean) -> Unit = {},
    onSelectEqualizerPreset: (EqualizerPreset) -> Unit = {},
    onSetEqualizerBandGain: (Int, Float) -> Unit = { _, _ -> },
    onSetBassBoostDb: (Float) -> Unit = {},
    onResetEqualizer: () -> Unit = {},
    onSetPlaybackSpeed: (Float) -> Unit = {},
    onSetPlaybackPitch: (Float) -> Unit = {},
    onResetSpeedAndPitch: () -> Unit = {},
    onSetBluetoothEqAutoSwitchEnabled: (Boolean) -> Unit = {},
    onSetBluetoothDeviceEqPreset: (String, EqualizerPreset?) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    var showSignOutDialog by remember { mutableStateOf(false) }
    var showDeleteAccountDialog by remember { mutableStateOf(false) }
    var showClearCacheDialog by remember { mutableStateOf(false) }
    var showAudioEffectsSheet by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.background)
                .padding(top = contentPadding.calculateTopPadding()),
            windowInsets = WindowInsets(0, 0, 0, 0),
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
            ),
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.settings_back_cd),
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
            },
            title = {
                Text(
                    text = stringResource(R.string.settings_screen_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            },
        )

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .widthIn(max = 720.dp)
                .fillMaxWidth()
                .align(Alignment.CenterHorizontally)
                .testTag(MoodTestTags.SETTINGS_LIST),
            contentPadding = PaddingValues(
                bottom = contentPadding.calculateBottomPadding() + 28.dp,
            ),
        ) {
            item(key = "settings-account") {
                SettingsSectionLabel(title = stringResource(R.string.settings_section_account))
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = uiState.userDisplayName?.takeIf { it.isNotBlank() }
                                        ?: stringResource(R.string.settings_default_user_name),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (!uiState.userEmail.isNullOrBlank()) {
                                    Text(
                                        text = uiState.userEmail.orEmpty(),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            OutlinedButton(
                                onClick = { showSignOutDialog = true },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.Logout,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.settings_sign_out_action))
                            }
                        }

                        SettingsDivider()

                        SettingsActionRow(
                            icon = Icons.Rounded.DeleteForever,
                            title = stringResource(R.string.settings_delete_account_title),
                            subtitle = stringResource(R.string.settings_delete_account_subtitle),
                            enabled = !uiState.isDeletingAccount,
                            destructive = true,
                            onClick = {
                                onClearDeleteAccountError()
                                showDeleteAccountDialog = true
                            },
                        )
                    }
                }
            }

            item(key = "settings-appearance") {
                SettingsSectionLabel(title = stringResource(R.string.settings_section_appearance))
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Palette,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = stringResource(R.string.settings_theme_mode_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }

                        AppThemeMode.entries.forEach { mode ->
                            SettingsRadioOptionRow(
                                title = mode.displayTitle,
                                subtitle = mode.subtitle,
                                selected = uiState.settings.themeMode == mode,
                                onClick = { onSetThemeMode(mode) },
                            )
                        }
                    }
                }
            }

            item(key = "settings-playback") {
                SettingsSectionLabel(title = stringResource(R.string.settings_section_playback))
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        SettingsToggleRow(
                            icon = Icons.AutoMirrored.Rounded.QueueMusic,
                            title = stringResource(R.string.settings_autoplay_title),
                            subtitle = stringResource(R.string.settings_autoplay_subtitle),
                            checked = uiState.settings.autoplayEnabled,
                            onCheckedChange = onSetAutoplayEnabled,
                        )

                        SettingsDivider()

                        SettingsToggleRow(
                            icon = Icons.Rounded.Equalizer,
                            title = stringResource(R.string.settings_loudness_norm_title),
                            subtitle = stringResource(R.string.settings_loudness_norm_subtitle),
                            checked = uiState.settings.loudnessNormalizationEnabled,
                            onCheckedChange = onSetLoudnessNormalizationEnabled,
                        )

                        SettingsDivider()

                        CrossfadeSelectorRow(
                            selectedSeconds = uiState.settings.crossfadeDurationSec,
                            onSelectSeconds = onSetCrossfadeDurationSec,
                        )

                        SettingsDivider()

                        val eqSummary = if (uiState.settings.equalizer.enabled) {
                            stringResource(
                                R.string.settings_eq_summary_enabled,
                                uiState.settings.equalizer.preset.displayTitle,
                                String.format(Locale.US, "%.1f", uiState.settings.equalizer.bassBoostDb),
                            )
                        } else {
                            stringResource(R.string.settings_eq_summary_off)
                        }
                        val speedSummary = stringResource(
                            R.string.settings_playback_speed_x,
                            String.format(Locale.US, "%.2f", uiState.settings.playbackSpeed),
                        )
                        SettingsActionRow(
                            icon = Icons.Rounded.Tune,
                            title = stringResource(R.string.settings_audio_effects_title),
                            subtitle = stringResource(
                                R.string.settings_audio_effects_subtitle,
                                eqSummary,
                                speedSummary,
                            ),
                            onClick = { showAudioEffectsSheet = true },
                        )
                    }
                }
            }

            item(key = "settings-audio-network") {
                SettingsSectionLabel(title = stringResource(R.string.settings_section_audio_network))
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        SettingsToggleRow(
                            icon = Icons.Rounded.CloudOff,
                            title = stringResource(R.string.settings_offline_mode_title),
                            subtitle = stringResource(R.string.settings_offline_mode_subtitle),
                            checked = uiState.settings.offlineModeEnabled,
                            onCheckedChange = onSetOfflineModeEnabled,
                        )

                        SettingsDivider()

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = stringResource(R.string.settings_audio_quality_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }

                        AudioQualityPreference.entries.forEach { quality ->
                            SettingsRadioOptionRow(
                                title = quality.displayTitle,
                                subtitle = quality.subtitle,
                                selected = uiState.settings.audioQuality == quality,
                                onClick = { onSetAudioQuality(quality) },
                            )
                        }

                        SettingsDivider()

                        SettingsToggleRow(
                            icon = Icons.Rounded.Wifi,
                            title = stringResource(R.string.settings_download_wifi_only_title),
                            subtitle = stringResource(R.string.settings_download_wifi_only_subtitle),
                            checked = uiState.settings.downloadOverWifiOnly,
                            onCheckedChange = onSetDownloadOverWifiOnly,
                        )

                        SettingsDivider()

                        SettingsToggleRow(
                            icon = Icons.Rounded.CloudSync,
                            title = stringResource(R.string.settings_wifi_auto_sync_title),
                            subtitle = stringResource(R.string.settings_wifi_auto_sync_subtitle),
                            checked = uiState.settings.wifiAutoSyncEnabled,
                            onCheckedChange = onSetWifiAutoSyncEnabled,
                        )

                        if (uiState.settings.wifiAutoSyncEnabled) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 48.dp, end = 16.dp, bottom = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_wifi_auto_sync_cap_label),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    UserSettings.WIFI_AUTO_SYNC_MAX_TRACK_OPTIONS.forEach { cap ->
                                        MoodFilterChip(
                                            selected = uiState.settings.wifiAutoSyncMaxTracks == cap,
                                            onClick = { onSetWifiAutoSyncMaxTracks(cap) },
                                            label = stringResource(R.string.settings_track_count_label, cap),
                                        )
                                    }
                                }
                                OutlinedButton(
                                    onClick = onTriggerWifiOfflineSyncNow,
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.CloudSync,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(stringResource(R.string.settings_wifi_auto_sync_now_button))
                                }
                            }
                        }
                    }
                }
            }

            item(key = "settings-storage") {
                SettingsSectionLabel(title = stringResource(R.string.settings_section_storage))
                SettingsStorageCard(
                    offlineDownloadsBytes = uiState.storageUsage.offlineDownloadsBytes,
                    streamCacheBytes = uiState.storageUsage.streamCacheBytes,
                    streamCacheMaxMb = uiState.settings.streamCacheMaxMb,
                    isClearingCache = uiState.isClearingCache,
                    excludedLocalFolders = uiState.settings.excludedLocalFolders,
                    onOpenOfflineLibrary = onOpenOfflineLibrary,
                    onRequestClearCache = { showClearCacheDialog = true },
                    onSetStreamCacheMaxMb = onSetStreamCacheMaxMb,
                    onClearExcludedLocalFolders = onClearExcludedLocalFolders,
                )
            }

            item(key = "settings-backup-sync") {
                SettingsSectionLabel(title = stringResource(R.string.settings_section_backup_sync))
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        SettingsToggleRow(
                            icon = Icons.Rounded.CloudSync,
                            title = stringResource(R.string.settings_cross_device_resume_title),
                            subtitle = stringResource(R.string.settings_cross_device_resume_subtitle),
                            checked = uiState.settings.crossDeviceResumeEnabled,
                            onCheckedChange = onSetCrossDeviceResumeEnabled,
                        )

                        SettingsDivider()

                        SettingsActionRow(
                            icon = Icons.Rounded.FileUpload,
                            title = stringResource(R.string.settings_export_backup_title),
                            subtitle = stringResource(R.string.settings_export_backup_subtitle),
                            enabled = !uiState.isBackupBusy,
                            isLoading = uiState.isExportingBackup,
                            onClick = onExportBackupClick,
                        )

                        SettingsDivider()

                        SettingsActionRow(
                            icon = Icons.Rounded.FileDownload,
                            title = stringResource(R.string.settings_import_backup_title),
                            subtitle = stringResource(R.string.settings_import_backup_subtitle),
                            enabled = !uiState.isBackupBusy,
                            isLoading = uiState.isImportingBackup,
                            onClick = onImportBackupClick,
                        )
                    }
                }
            }

            item(key = "settings-release-diagnostics") {
                SettingsSectionLabel(title = stringResource(R.string.settings_section_release_diagnostics))
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                ) {
                    Column {
                        SettingsActionRow(
                            icon = Icons.Rounded.SystemUpdate,
                            title = stringResource(R.string.settings_check_update_title),
                            subtitle = stringResource(
                                R.string.settings_installed_version_subtitle,
                                uiState.appVersionLabel,
                            ),
                            enabled = !uiState.isCheckingUpdate,
                            isLoading = uiState.isCheckingUpdate,
                            onClick = onCheckForUpdates,
                        )

                        SettingsDivider()

                        SettingsActionRow(
                            icon = Icons.Rounded.BugReport,
                            title = stringResource(R.string.settings_share_diagnostic_title),
                            subtitle = stringResource(R.string.settings_share_diagnostic_subtitle),
                            onClick = onShareDiagnosticReport,
                        )
                    }
                }
            }
        }
    }

    uiState.availableUpdate?.let { update ->
        OptionalUpdateDialog(
            update = update,
            downloadState = uiState.updateDownloadState,
            onDownloadUpdate = { onDownloadUpdate(update) },
            onCancelDownload = onCancelUpdateDownload,
            onInstallApk = onInstallApk,
            onOpenInstallSettings = onOpenInstallSettings,
            onOpenBrowserFallback = { onOpenUpdateBrowserFallback(update.downloadUrl) },
            onDismiss = onDismissUpdateDialog,
        )
    }

    uiState.pendingBackupImport?.let { pending ->
        val preview = pending.preview
        val settingsLine = if (preview.hasSettings) {
            stringResource(R.string.settings_import_backup_includes_settings)
        } else {
            stringResource(R.string.settings_import_backup_library_only)
        }
        MoodConfirmDialog(
            title = stringResource(R.string.settings_import_backup_dialog_title),
            message = stringResource(
                R.string.settings_import_backup_dialog_message,
                preview.likedTrackCount,
                preview.playlistCount,
                settingsLine,
            ),
            confirmLabel = stringResource(R.string.settings_import_backup_confirm),
            isDestructive = false,
            onConfirm = onConfirmImportBackup,
            onDismiss = onDismissImportPreview,
        )
    }

    if (showClearCacheDialog) {
        MoodConfirmDialog(
            title = stringResource(R.string.settings_clear_cache_dialog_title),
            message = stringResource(
                R.string.settings_clear_cache_dialog_message,
                formatByteSize(uiState.storageUsage.streamCacheBytes),
            ),
            confirmLabel = stringResource(R.string.settings_clear_action),
            isDestructive = true,
            onConfirm = {
                showClearCacheDialog = false
                onClearStreamCache()
            },
            onDismiss = { showClearCacheDialog = false },
        )
    }

    if (showSignOutDialog) {
        MoodConfirmDialog(
            title = stringResource(R.string.settings_sign_out_dialog_title),
            message = stringResource(R.string.settings_sign_out_dialog_message),
            confirmLabel = stringResource(R.string.settings_sign_out_action),
            isDestructive = true,
            onConfirm = {
                showSignOutDialog = false
                onSignOut()
            },
            onDismiss = { showSignOutDialog = false },
        )
    }

    if (showDeleteAccountDialog) {
        DeleteAccountDialog(
            userEmail = uiState.userEmail,
            isDeleting = uiState.isDeletingAccount,
            errorMessage = uiState.deleteAccountError,
            onConfirmDelete = onDeleteAccount,
            onDismiss = {
                if (!uiState.isDeletingAccount) {
                    showDeleteAccountDialog = false
                    onClearDeleteAccountError()
                }
            },
        )
    }

    if (showAudioEffectsSheet) {
        AudioEffectsBottomSheet(
            equalizer = uiState.settings.equalizer,
            playbackSpeed = uiState.settings.playbackSpeed,
            playbackPitch = uiState.settings.playbackPitch,
            accentColor = MaterialTheme.colorScheme.primary,
            onToggleEqualizer = onSetEqualizerEnabled,
            onSelectPreset = onSelectEqualizerPreset,
            onBandGainChange = onSetEqualizerBandGain,
            onBassBoostChange = onSetBassBoostDb,
            onResetEqualizer = onResetEqualizer,
            onSpeedChange = onSetPlaybackSpeed,
            onPitchChange = onSetPlaybackPitch,
            onResetSpeedAndPitch = onResetSpeedAndPitch,
            activeBluetoothDevice = uiState.activeBluetoothDevice,
            bluetoothEqAutoSwitchEnabled = uiState.settings.bluetoothEqAutoSwitchEnabled,
            bluetoothEqPresets = uiState.settings.bluetoothEqPresets,
            onToggleBluetoothAutoSwitch = onSetBluetoothEqAutoSwitchEnabled,
            onSelectBluetoothDevicePreset = onSetBluetoothDeviceEqPreset,
            onDismiss = { showAudioEffectsSheet = false },
        )
    }
}
