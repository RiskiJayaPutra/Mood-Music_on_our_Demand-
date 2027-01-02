package com.mood.app.feature.settings

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.FolderOff
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mood.app.domain.model.AppThemeMode
import com.mood.app.domain.model.AudioQualityPreference
import com.mood.app.domain.model.UserSettings
import com.mood.app.ui.components.AudioEffectsBottomSheet
import com.mood.app.ui.components.CollectUiEvents
import com.mood.app.ui.components.MoodConfirmDialog
import com.mood.app.ui.components.MoodContentDialog
import com.mood.app.ui.components.MoodFilterChip
import com.mood.app.ui.components.OptionalUpdateDialog
import com.mood.app.ui.components.MoodSwitch
import com.mood.app.ui.theme.MoodTestTags
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale

/**
 * Settings screen managing Autoplay, streaming bitrate quality, Wi-Fi downloads, cache, and account sign-out.
 */
@OptIn(ExperimentalMaterial3Api::class)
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
    var showSignOutDialog by remember { mutableStateOf(false) }
    var showDeleteAccountDialog by remember { mutableStateOf(false) }
    var showClearCacheDialog by remember { mutableStateOf(false) }
    var showAudioEffectsSheet by remember { mutableStateOf(false) }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            viewModel.exportBackup { jsonPayload ->
                runCatching {
                    val stream = context.contentResolver.openOutputStream(uri)
                        ?: error("Tidak bisa membuka lokasi penyimpanan")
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
                        ?: error("Tidak bisa membuka file backup")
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

    Column(modifier = Modifier.fillMaxSize()) {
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
                        contentDescription = "Kembali",
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
            },
            title = {
                Text(
                    text = "Pengaturan",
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
            SettingsSectionLabel(title = "Akun")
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
                                text = uiState.userDisplayName?.takeIf { it.isNotBlank() } ?: "MOOD Listener",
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
                            Text("Keluar")
                        }
                    }

                    SettingsDivider()

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !uiState.isDeletingAccount) {
                                viewModel.clearDeleteAccountError()
                                showDeleteAccountDialog = true
                            }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteForever,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Hapus Akun",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.error,
                            )
                            Text(
                                text = "Hapus akun MOOD dan seluruh data tersinkron secara permanen",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error.copy(alpha = 0.78f),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }

        item(key = "settings-appearance") {
            SettingsSectionLabel(title = "Tampilan & Tema")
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
                            text = "Mode Tema Aplikasi",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }

                    AppThemeMode.entries.forEach { mode ->
                        val selected = uiState.settings.themeMode == mode
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.setThemeMode(mode) }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = { viewModel.setThemeMode(mode) },
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = mode.displayTitle,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = mode.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }

        item(key = "settings-playback") {
            SettingsSectionLabel(title = "Pemutaran & Audio Engine")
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
                        title = "Autoplay Next Music",
                        subtitle = "Putar lagu rekomendasi mirip secara otomatis setelah antrean habis",
                        checked = uiState.settings.autoplayEnabled,
                        onCheckedChange = viewModel::setAutoplayEnabled,
                    )

                    SettingsDivider()

                    SettingsToggleRow(
                        icon = Icons.Rounded.Equalizer,
                        title = "Normalisasi Volume",
                        subtitle = "Seimbangkan kenyaringan audio antar lagu dari upload berbeda",
                        checked = uiState.settings.loudnessNormalizationEnabled,
                        onCheckedChange = viewModel::setLoudnessNormalizationEnabled,
                    )

                    SettingsDivider()

                    CrossfadeSelectorRow(
                        selectedSeconds = uiState.settings.crossfadeDurationSec,
                        onSelectSeconds = viewModel::setCrossfadeDurationSec,
                    )

                    SettingsDivider()

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showAudioEffectsSheet = true }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Equalizer, Bass Boost & Speed",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            val eqSummary = if (uiState.settings.equalizer.enabled) {
                                "${uiState.settings.equalizer.preset.displayTitle} · Bass +${String.format(Locale.US, "%.1f", uiState.settings.equalizer.bassBoostDb)} dB"
                            } else {
                                "EQ Mati"
                            }
                            val speedSummary = String.format(Locale.US, "%.2fx", uiState.settings.playbackSpeed)
                            Text(
                                text = "$eqSummary · Tempo $speedSummary",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }

        item(key = "settings-audio-network") {
            SettingsSectionLabel(title = "Audio & Unduhan")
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
                        title = "Mode Offline",
                        subtitle = "Putar hanya lagu yang sudah diunduh & musik lokal tanpa koneksi internet",
                        checked = uiState.settings.offlineModeEnabled,
                        onCheckedChange = viewModel::setOfflineModeEnabled,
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
                            text = "Kualitas Audio Streaming & Download",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }

                    AudioQualityPreference.entries.forEach { quality ->
                        val selected = uiState.settings.audioQuality == quality
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.setAudioQuality(quality) }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = { viewModel.setAudioQuality(quality) },
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = quality.displayTitle,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = quality.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    SettingsDivider()

                    SettingsToggleRow(
                        icon = Icons.Rounded.Wifi,
                        title = "Unduh lewat Wi-Fi Saja",
                        subtitle = "Tunda unduhan offline ketika memakai jaringan seluler",
                        checked = uiState.settings.downloadOverWifiOnly,
                        onCheckedChange = viewModel::setDownloadOverWifiOnly,
                    )

                    SettingsDivider()

                    SettingsToggleRow(
                        icon = Icons.Rounded.CloudSync,
                        title = "Auto-Sync Offline di Wi-Fi",
                        subtitle = "Otomatis simpan lagu Disukai & Sering Diputar saat Wi-Fi aktif agar hemat kuota",
                        checked = uiState.settings.wifiAutoSyncEnabled,
                        onCheckedChange = viewModel::setWifiAutoSyncEnabled,
                    )

                    if (uiState.settings.wifiAutoSyncEnabled) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 48.dp, end = 16.dp, bottom = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "Batas lagu tersimpan otomatis",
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
                                        onClick = { viewModel.setWifiAutoSyncMaxTracks(cap) },
                                        label = "$cap lagu",
                                    )
                                }
                            }
                            OutlinedButton(
                                onClick = viewModel::triggerWifiOfflineSyncNow,
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CloudSync,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Sinkronkan Sekarang (Wi-Fi)")
                            }
                        }
                    }
                }
            }
        }

        item(key = "settings-storage") {
            SettingsSectionLabel(title = "Penyimpanan & Cache")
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
                            .clickable(onClick = onOpenOfflineLibrary)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DownloadDone,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Lagu Offline",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "Ketuk untuk kelola daftar lagu offline",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = formatByteSize(uiState.storageUsage.offlineDownloadsBytes),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = "Kelola lagu offline",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    SettingsDivider()

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Cache Streaming",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "${formatByteSize(uiState.storageUsage.streamCacheBytes)} / ${formatCacheCapLabel(uiState.settings.streamCacheMaxMb)} terpakai · Lagu diputar ulang 0 MB kuota",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Button(
                                onClick = { showClearCacheDialog = true },
                                enabled = !uiState.isClearingCache && uiState.storageUsage.streamCacheBytes > 0L,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                    contentColor = MaterialTheme.colorScheme.onSurface,
                                ),
                            ) {
                                if (uiState.isClearingCache) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteSweep,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Bersihkan")
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            UserSettings.STREAM_CACHE_OPTIONS_MB.forEach { capMb ->
                                MoodFilterChip(
                                    selected = capMb == uiState.settings.streamCacheMaxMb,
                                    onClick = { viewModel.setStreamCacheMaxMb(capMb) },
                                    label = formatCacheCapLabel(capMb),
                                )
                            }
                        }
                    }

                    if (uiState.settings.excludedLocalFolders.isNotEmpty()) {
                        SettingsDivider()

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.FolderOff,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Folder Audio Dikecualikan (${uiState.settings.excludedLocalFolders.size})",
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = uiState.settings.excludedLocalFolders.sorted().joinToString(", "),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            TextButton(onClick = viewModel::clearExcludedLocalFolders) {
                                Text("Reset")
                            }
                        }
                    }
                }
            }
        }

        item(key = "settings-backup-sync") {
            SettingsSectionLabel(title = "Backup & Sinkronisasi")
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
                        title = "Lanjutkan Pemutaran Lintas Perangkat",
                        subtitle = "Sinkronkan lagu terakhir dan posisi putar ke akun MOOD-mu",
                        checked = uiState.settings.crossDeviceResumeEnabled,
                        onCheckedChange = viewModel::setCrossDeviceResumeEnabled,
                    )

                    SettingsDivider()

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !uiState.isBackupBusy) {
                                exportBackupLauncher.launch("mood-backup.mood.json")
                            }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FileUpload,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Ekspor Cadangan Pustaka",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Simpan daftar lagu disukai, playlist, dan pengaturan audio ke file cadangan",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        if (uiState.isExportingBackup) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }

                    SettingsDivider()

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !uiState.isBackupBusy) {
                                importBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                            }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FileDownload,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Impor Cadangan Pustaka",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Pulihkan pustaka & preferensi dari file cadangan tanpa duplikasi",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        if (uiState.isImportingBackup) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }

        item(key = "settings-release-diagnostics") {
            SettingsSectionLabel(title = "Rilis & Diagnostik")
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            ) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !uiState.isCheckingUpdate) {
                                viewModel.checkForUpdates()
                            }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SystemUpdate,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Cek Update Aplikasi",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Versi terpasang ${uiState.appVersionLabel}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        if (uiState.isCheckingUpdate) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    SettingsDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                val report = viewModel.buildDiagnosticReport()
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, "MOOD Diagnostic Report ${uiState.appVersionLabel}")
                                    putExtra(Intent.EXTRA_TEXT, report)
                                }
                                runCatching {
                                    context.startActivity(Intent.createChooser(shareIntent, "Bagikan Log Diagnostik"))
                                }.onFailure {
                                    onShowMessage("Tidak ada aplikasi untuk membagikan log")
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.BugReport,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Bagikan Log Diagnostik",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Laporan error aman (tanpa email/token) untuk pelaporan bug",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
        }
    }

    uiState.availableUpdate?.let { update ->
        OptionalUpdateDialog(
            update = update,
            downloadState = uiState.updateDownloadState,
            onDownloadUpdate = {
                viewModel.startInAppUpdateDownload(
                    update = update,
                    onFallbackToBrowser = { url ->
                        viewModel.dismissUpdateDialog()
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        }.onFailure {
                            onShowMessage("Gagal membuka tautan update")
                        }
                    },
                )
            },
            onCancelDownload = viewModel::cancelUpdateDownload,
            onInstallApk = viewModel::installDownloadedApk,
            onOpenInstallSettings = viewModel::openInstallUnknownSourcesSettings,
            onOpenBrowserFallback = {
                viewModel.dismissUpdateDialog()
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(update.downloadUrl)))
                }.onFailure {
                    onShowMessage("Gagal membuka tautan update")
                }
            },
            onDismiss = viewModel::dismissUpdateDialog,
        )
    }

    uiState.pendingBackupImport?.let { pending ->
        val preview = pending.preview
        val settingsLine = if (preview.hasSettings) "Pengaturan audio & EQ juga akan dipulihkan." else "Hanya data pustaka yang dipulihkan."
        MoodConfirmDialog(
            title = "Impor Backup MOOD?",
            message = "File berisi ${preview.likedTrackCount} lagu disukai dan ${preview.playlistCount} playlist. $settingsLine Playlist dengan nama sama akan digabung tanpa duplikasi.",
            confirmLabel = "Impor Sekarang",
            isDestructive = false,
            onConfirm = viewModel::confirmImportBackup,
            onDismiss = viewModel::dismissImportPreview,
        )
    }

    if (showClearCacheDialog) {
        MoodConfirmDialog(
            title = "Bersihkan Cache Streaming?",
            message = "Sebesar ${formatByteSize(uiState.storageUsage.streamCacheBytes)} cache segmen sementara akan dihapus. Lagu offline yang sudah diunduh tidak terpengaruh.",
            confirmLabel = "Bersihkan",
            isDestructive = true,
            onConfirm = {
                showClearCacheDialog = false
                viewModel.clearStreamCache()
            },
            onDismiss = { showClearCacheDialog = false },
        )
    }

    if (showSignOutDialog) {
        MoodConfirmDialog(
            title = "Keluar dari MOOD?",
            message = "Pemutaran akan dihentikan. Lagu dan pustaka tersinkron tetap tersimpan aman di akunmu.",
            confirmLabel = "Keluar",
            isDestructive = true,
            onConfirm = {
                showSignOutDialog = false
                viewModel.signOut()
            },
            onDismiss = { showSignOutDialog = false },
        )
    }

    if (showDeleteAccountDialog) {
        DeleteAccountDialog(
            userEmail = uiState.userEmail,
            isDeleting = uiState.isDeletingAccount,
            errorMessage = uiState.deleteAccountError,
            onConfirmDelete = { password -> viewModel.deleteAccount(password) },
            onDismiss = {
                if (!uiState.isDeletingAccount) {
                    showDeleteAccountDialog = false
                    viewModel.clearDeleteAccountError()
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
            onToggleEqualizer = viewModel::setEqualizerEnabled,
            onSelectPreset = viewModel::selectEqualizerPreset,
            onBandGainChange = viewModel::setEqualizerBandGain,
            onBassBoostChange = viewModel::setBassBoostDb,
            onResetEqualizer = viewModel::resetEqualizer,
            onSpeedChange = viewModel::setPlaybackSpeed,
            onPitchChange = viewModel::setPlaybackPitch,
            onResetSpeedAndPitch = viewModel::resetSpeedAndPitch,
            activeBluetoothDevice = uiState.activeBluetoothDevice,
            bluetoothEqAutoSwitchEnabled = uiState.settings.bluetoothEqAutoSwitchEnabled,
            bluetoothEqPresets = uiState.settings.bluetoothEqPresets,
            onToggleBluetoothAutoSwitch = viewModel::setBluetoothEqAutoSwitchEnabled,
            onSelectBluetoothDevicePreset = viewModel::setBluetoothDeviceEqPreset,
            onDismiss = { showAudioEffectsSheet = false },
        )
    }
}

@Composable
private fun DeleteAccountDialog(
    userEmail: String?,
    isDeleting: Boolean,
    errorMessage: String?,
    onConfirmDelete: (password: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var step by remember { mutableStateOf(1) }
    var confirmationText by remember { mutableStateOf("") }
    var passwordInput by remember { mutableStateOf("") }
    val canConfirm = confirmationText.trim().equals("HAPUS", ignoreCase = true)

    MoodContentDialog(
        title = if (step == 1) "Hapus Akun MOOD?" else "Konfirmasi Penghapusan",
        titleColor = MaterialTheme.colorScheme.error,
        onDismissRequest = onDismiss,
        confirmButton = {
            if (step == 1) {
                Button(
                    onClick = { step = 2 },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Lanjutkan")
                }
            } else {
                Button(
                    onClick = { onConfirmDelete(passwordInput.takeIf { it.isNotBlank() }) },
                    enabled = canConfirm && !isDeleting,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    if (isDeleting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onError,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text("Hapus Permanen")
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isDeleting,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Batal")
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (step == 1) {
                Text(
                    text = "Tindakan ini permanen dan tidak bisa dibatalkan. Akun, daftar lagu disukai, dan playlist yang tersinkron di cloud akan dihapus.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!userEmail.isNullOrBlank()) {
                    Text(
                        text = "Akun: $userEmail",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            } else {
                Text(
                    text = "Ketik HAPUS untuk mengonfirmasi penghapusan akun secara permanen.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = confirmationText,
                    onValueChange = { confirmationText = it },
                    label = { Text("Ketik HAPUS") },
                    singleLine = true,
                    enabled = !isDeleting,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!userEmail.isNullOrBlank()) {
                    OutlinedTextField(
                        value = passwordInput,
                        onValueChange = { passwordInput = it },
                        label = { Text("Kata sandi (opsional untuk akun email)") },
                        singleLine = true,
                        enabled = !isDeleting,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (!errorMessage.isNullOrBlank()) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
    )
}

@Composable
private fun SettingsSectionLabel(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 8.dp)
            .semantics { heading() },
    )
}

@Composable
private fun SettingsToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        MoodSwitch(
            checked = checked,
            onCheckedChange = null,
        )
    }
}

@Composable
private fun CrossfadeSelectorRow(
    selectedSeconds: Int,
    onSelectSeconds: (Int) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Rounded.BlurOn,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Crossfade Antar Lagu",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = if (selectedSeconds <= 0) {
                        "Mati · transisi standar antar lagu"
                    } else {
                        "Padukan akhir dan awal lagu selama $selectedSeconds detik"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            UserSettings.CROSSFADE_OPTIONS_SEC.forEach { seconds ->
                val label = if (seconds == 0) "Mati" else "${seconds}d"
                MoodFilterChip(
                    selected = seconds == selectedSeconds,
                    onClick = { onSelectSeconds(seconds) },
                    label = label,
                )
            }
        }
    }
}

private const val MAX_BACKUP_FILE_BYTES = 5 * 1024 * 1024

internal fun readBoundedUtf8(input: InputStream, maxBytes: Int): String {
    val buffer = ByteArray(8192)
    val output = ByteArrayOutputStream()
    var total = 0
    while (true) {
        val read = input.read(buffer)
        if (read <= 0) break
        total += read
        require(total <= maxBytes) {
            "Ukuran file backup melebihi batas 5 MB"
        }
        output.write(buffer, 0, read)
    }
    return output.toString(Charsets.UTF_8.name())
}

internal fun formatCacheCapLabel(maxMb: Int): String =
    if (maxMb >= 1024 && maxMb % 1024 == 0) "${maxMb / 1024} GB" else "$maxMb MB"

internal fun formatByteSize(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    if (safe < 1024L) return "$safe B"
    val kb = safe / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
    val gb = mb / 1024.0
    return String.format(Locale.US, "%.2f GB", gb)
}
