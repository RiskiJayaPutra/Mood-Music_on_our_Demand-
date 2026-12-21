package com.mood.app.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mood.app.R
import com.mood.app.domain.model.AppUpdateDownloadState
import com.mood.app.domain.model.AppUpdateStatus
import com.mood.app.ui.theme.MoodTypography
import java.util.Locale

private val ForceUpdateDarkColorScheme = darkColorScheme(
    primary = Color(0xFFF5F7FA),
    onPrimary = Color(0xFF090A0D),
    secondary = Color(0xFFD2D7E0),
    onSecondary = Color(0xFF090A0D),
    background = Color(0xFF090A0D),
    onBackground = Color(0xFFF5F7FA),
    surface = Color(0xFF13161D),
    onSurface = Color(0xFFF5F7FA),
    surfaceVariant = Color(0xFF1B1F29),
    onSurfaceVariant = Color(0xFFA2AAB8),
    outline = Color(0xFF2B3140),
)

/**
 * Full-screen non-dismissible mandatory update gate styled in MOOD's dark monochrome aesthetic.
 * Supports in-app APK downloading with live progress and SHA-256 verification.
 */
@Composable
fun ForceUpdateScreen(
    update: AppUpdateStatus.UpdateAvailable,
    isRechecking: Boolean,
    downloadState: AppUpdateDownloadState = AppUpdateDownloadState.Idle,
    onDownloadUpdate: () -> Unit,
    onCancelDownload: () -> Unit = {},
    onInstallApk: (String) -> Unit = {},
    onOpenInstallSettings: () -> Unit = {},
    onOpenBrowserFallback: () -> Unit = {},
    onRecheck: () -> Unit,
) {
    // Prevent bypassing mandatory update via hardware/gesture back.
    BackHandler(enabled = true) {}

    MaterialTheme(
        colorScheme = ForceUpdateDarkColorScheme,
        typography = MoodTypography,
    ) {
        val cs = MaterialTheme.colorScheme
        val displayTitle = update.title.ifBlank {
            "Perbarui MOOD ke v${update.latestVersionName}"
        }
        val displayMessage = update.message.ifBlank {
            "Versi MOOD yang kamu gunakan sudah tidak didukung. Perbarui sekarang untuk melanjutkan pemutaran dengan stabilitas dan fitur terbaru."
        }
        val releaseNoteLines = update.releaseNotes
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        Surface(
            modifier = Modifier.fillMaxSize(),
            color = cs.background,
            contentColor = cs.onBackground,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(cs.background)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 440.dp)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(modifier = Modifier.height(12.dp))

                    Surface(
                        shape = CircleShape,
                        color = cs.surface,
                        border = BorderStroke(1.5.dp, cs.onBackground.copy(alpha = 0.22f)),
                        modifier = Modifier.size(80.dp),
                    ) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.ic_launcher_monochrome),
                                contentDescription = "Logo MOOD",
                                contentScale = ContentScale.Fit,
                                colorFilter = ColorFilter.tint(cs.onBackground),
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(CircleShape),
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = cs.surfaceVariant,
                        border = BorderStroke(1.dp, cs.onBackground.copy(alpha = 0.24f)),
                    ) {
                        Text(
                            text = "PEMBARUAN WAJIB",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.6.sp,
                            ),
                            color = cs.onBackground,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        )
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    Text(
                        text = displayTitle,
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontWeight = FontWeight.Bold,
                        ),
                        color = cs.onBackground,
                        textAlign = TextAlign.Center,
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = cs.surface,
                        border = BorderStroke(1.dp, cs.outline),
                    ) {
                        Text(
                            text = "v${update.currentVersionName} \u2192 v${update.latestVersionName}",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.4.sp,
                            ),
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        )
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    Text(
                        text = displayMessage,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            lineHeight = 22.sp,
                        ),
                        color = cs.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )

                    if (releaseNoteLines.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(20.dp))

                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = cs.surface,
                            border = BorderStroke(1.dp, cs.outline),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                            ) {
                                Text(
                                    text = "Yang Baru di v${update.latestVersionName}",
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = cs.onSurface,
                                )

                                Spacer(modifier = Modifier.height(10.dp))
                                HorizontalDivider(color = cs.outline.copy(alpha = 0.8f))
                                Spacer(modifier = Modifier.height(10.dp))

                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 200.dp)
                                        .verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    releaseNoteLines.forEach { line ->
                                        Text(
                                            text = line,
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                lineHeight = 19.sp,
                                            ),
                                            color = cs.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (downloadState !is AppUpdateDownloadState.Idle) {
                        Spacer(modifier = Modifier.height(18.dp))
                        UpdateDownloadProgressCard(
                            downloadState = downloadState,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    Spacer(modifier = Modifier.height(22.dp))

                    when (downloadState) {
                        is AppUpdateDownloadState.Idle -> {
                            Button(
                                onClick = onDownloadUpdate,
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = cs.primary,
                                    contentColor = cs.onPrimary,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(54.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SystemUpdate,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = "Unduh & Perbarui Sekarang",
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = FontWeight.Bold,
                                    ),
                                )
                            }
                        }

                        is AppUpdateDownloadState.Downloading -> {
                            OutlinedButton(
                                onClick = onCancelDownload,
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(1.dp, cs.outline),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = cs.onSurface,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Batalkan Unduhan",
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        }

                        is AppUpdateDownloadState.Verifying -> {
                            Button(
                                onClick = {},
                                enabled = false,
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(54.dp),
                            ) {
                                Text("Memverifikasi SHA-256...")
                            }
                        }

                        is AppUpdateDownloadState.ReadyToInstall -> {
                            Button(
                                onClick = { onInstallApk(downloadState.apkFilePath) },
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = cs.primary,
                                    contentColor = cs.onPrimary,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(54.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.InstallMobile,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = "Pasang Sekarang",
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = FontWeight.Bold,
                                    ),
                                )
                            }
                        }

                        is AppUpdateDownloadState.NeedsInstallPermission -> {
                            Button(
                                onClick = onOpenInstallSettings,
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = cs.primary,
                                    contentColor = cs.onPrimary,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(54.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Security,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = "Izinkan Pasang Aplikasi",
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = FontWeight.Bold,
                                    ),
                                )
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = { onInstallApk(downloadState.apkFilePath) },
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(1.dp, cs.outline),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp),
                            ) {
                                Text("Sudah Diizinkan, Pasang Sekarang")
                            }
                        }

                        is AppUpdateDownloadState.Error -> {
                            Button(
                                onClick = onDownloadUpdate,
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = cs.primary,
                                    contentColor = cs.onPrimary,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(54.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Coba Unduh Ulang",
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = FontWeight.Bold,
                                    ),
                                )
                            }
                            if (downloadState.fallbackUrl.isNotBlank()) {
                                Spacer(modifier = Modifier.height(10.dp))
                                OutlinedButton(
                                    onClick = onOpenBrowserFallback,
                                    shape = RoundedCornerShape(16.dp),
                                    border = BorderStroke(1.dp, cs.outline),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(48.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.OpenInBrowser,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Unduh Lewat Browser")
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedButton(
                        onClick = onRecheck,
                        enabled = !isRechecking && downloadState !is AppUpdateDownloadState.Downloading &&
                            downloadState !is AppUpdateDownloadState.Verifying,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, cs.outline),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = cs.onSurface,
                            disabledContentColor = cs.onSurfaceVariant,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        if (isRechecking) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = cs.onSurface,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "Memeriksa...",
                                style = MaterialTheme.typography.labelLarge,
                            )
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Periksa Ulang",
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                }
            }
        }
    }
}

/**
 * Dismissible update dialog presented for non-mandatory future releases, with built-in
 * in-app APK download progress, SHA-256 verification status, and installer handoff.
 */
@Composable
fun OptionalUpdateDialog(
    update: AppUpdateStatus.UpdateAvailable,
    downloadState: AppUpdateDownloadState = AppUpdateDownloadState.Idle,
    onDownloadUpdate: () -> Unit,
    onCancelDownload: () -> Unit = {},
    onInstallApk: (String) -> Unit = {},
    onOpenInstallSettings: () -> Unit = {},
    onOpenBrowserFallback: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val dialogTitle = update.title.ifBlank {
        "Pembaruan Tersedia (v${update.latestVersionName})"
    }
    val dialogMessage = update.message.ifBlank {
        "Versi baru MOOD v${update.latestVersionName} telah tersedia (saat ini v${update.currentVersionName})."
    }
    val isBusy = downloadState is AppUpdateDownloadState.Downloading ||
        downloadState is AppUpdateDownloadState.Verifying

    AlertDialog(
        onDismissRequest = {
            if (!isBusy) onDismiss()
        },
        icon = {
            Icon(
                imageVector = Icons.Rounded.SystemUpdate,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        title = {
            Text(
                text = dialogTitle,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = dialogMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (update.releaseNotes.isNotBlank()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
                    Text(
                        text = update.releaseNotes,
                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (downloadState !is AppUpdateDownloadState.Idle) {
                    UpdateDownloadProgressCard(
                        downloadState = downloadState,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            when (downloadState) {
                is AppUpdateDownloadState.Idle -> {
                    Button(onClick = onDownloadUpdate) {
                        Text("Perbarui Sekarang")
                    }
                }

                is AppUpdateDownloadState.Downloading -> {
                    TextButton(onClick = onCancelDownload) {
                        Text("Batalkan")
                    }
                }

                is AppUpdateDownloadState.Verifying -> {
                    TextButton(onClick = {}, enabled = false) {
                        Text("Memverifikasi...")
                    }
                }

                is AppUpdateDownloadState.ReadyToInstall -> {
                    Button(onClick = { onInstallApk(downloadState.apkFilePath) }) {
                        Text("Pasang Sekarang")
                    }
                }

                is AppUpdateDownloadState.NeedsInstallPermission -> {
                    Button(onClick = onOpenInstallSettings) {
                        Text("Izinkan Pasang")
                    }
                }

                is AppUpdateDownloadState.Error -> {
                    Button(onClick = onDownloadUpdate) {
                        Text("Coba Lagi")
                    }
                }
            }
        },
        dismissButton = {
            when (downloadState) {
                is AppUpdateDownloadState.NeedsInstallPermission -> {
                    TextButton(onClick = { onInstallApk(downloadState.apkFilePath) }) {
                        Text("Pasang")
                    }
                }

                is AppUpdateDownloadState.Error -> {
                    if (downloadState.fallbackUrl.isNotBlank()) {
                        TextButton(onClick = onOpenBrowserFallback) {
                            Text("Buka Browser")
                        }
                    } else {
                        TextButton(onClick = onDismiss) {
                            Text("Tutup")
                        }
                    }
                }

                is AppUpdateDownloadState.Downloading,
                is AppUpdateDownloadState.Verifying -> Unit

                else -> {
                    TextButton(onClick = onDismiss) {
                        Text("Nanti")
                    }
                }
            }
        },
    )
}

@Composable
private fun UpdateDownloadProgressCard(
    downloadState: AppUpdateDownloadState,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = cs.surfaceVariant.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, cs.outline.copy(alpha = 0.7f)),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (downloadState) {
                is AppUpdateDownloadState.Downloading -> {
                    val percentLabel = if (downloadState.percent >= 0) "${downloadState.percent}%" else "..."
                    val sizeLabel = if (downloadState.totalBytes > 0L) {
                        "${formatUpdateMb(downloadState.downloadedBytes)} / ${formatUpdateMb(downloadState.totalBytes)}"
                    } else {
                        formatUpdateMb(downloadState.downloadedBytes)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Mengunduh pembaruan ($percentLabel)",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = cs.onSurface,
                        )
                        Text(
                            text = sizeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    if (downloadState.percent >= 0) {
                        LinearProgressIndicator(
                            progress = { (downloadState.percent / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(999.dp)),
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(999.dp)),
                        )
                    }
                }

                is AppUpdateDownloadState.Verifying -> {
                    Text(
                        text = "Memverifikasi integritas SHA-256...",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = cs.onSurface,
                    )
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(999.dp)),
                    )
                }

                is AppUpdateDownloadState.ReadyToInstall -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "APK terverifikasi aman (SHA-256 valid). Siap dipasang.",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurface,
                        )
                    }
                }

                is AppUpdateDownloadState.NeedsInstallPermission -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Security,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "Aktifkan izin \"Pasang aplikasi tidak dikenal\" untuk MOOD, lalu ketuk Pasang.",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurface,
                        )
                    }
                }

                is AppUpdateDownloadState.Error -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = cs.error,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = downloadState.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.error,
                        )
                    }
                }

                is AppUpdateDownloadState.Idle -> Unit
            }
        }
    }
}

private fun formatUpdateMb(bytes: Long): String {
    if (bytes <= 0L) return "0.0 MB"
    val mb = bytes.toDouble() / (1024.0 * 1024.0)
    return String.format(Locale.US, "%.1f MB", mb)
}
