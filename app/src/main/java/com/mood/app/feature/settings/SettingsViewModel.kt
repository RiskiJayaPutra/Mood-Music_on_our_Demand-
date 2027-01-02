package com.mood.app.feature.settings

import android.content.Context
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mood.app.BuildConfig
import com.mood.app.MoodApplication
import dagger.hilt.android.qualifiers.ApplicationContext
import com.mood.app.domain.backup.BackupPreview
import com.mood.app.domain.diagnostics.AppDiagnosticLogger
import com.mood.app.domain.diagnostics.DiagnosticEntry
import com.mood.app.domain.diagnostics.DiagnosticReportFormatter
import com.mood.app.domain.diagnostics.DiagnosticSeverity
import com.mood.app.domain.model.AppThemeMode
import com.mood.app.domain.model.AppUpdateDownloadState
import com.mood.app.domain.model.AppUpdateStatus
import com.mood.app.domain.model.AudioQualityPreference
import com.mood.app.domain.model.DownloadState
import com.mood.app.domain.model.EqualizerPreset
import com.mood.app.domain.model.StorageUsageSummary
import com.mood.app.domain.model.UserSettings
import com.mood.app.domain.repository.AppUpdateChecker
import com.mood.app.domain.repository.AppUpdateInstaller
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.DownloadRepository
import com.mood.app.domain.repository.PlayerRepository
import com.mood.app.domain.repository.SettingsRepository
import com.mood.app.domain.usecase.LibraryBackupUseCase
import com.mood.app.domain.usecase.SignOutUseCase
import com.mood.app.media.audio.BluetoothAudioDeviceObserver
import com.mood.app.media.audio.ConnectedAudioOutput
import com.mood.app.media.download.WifiOfflineSyncScheduler
import com.mood.app.ui.components.toReadableMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PendingBackupImport(
    val rawJson: String,
    val preview: BackupPreview,
)

data class SettingsUiState(
    val userDisplayName: String? = null,
    val userEmail: String? = null,
    val settings: UserSettings = UserSettings(),
    val storageUsage: StorageUsageSummary = StorageUsageSummary(),
    val isClearingCache: Boolean = false,
    val appVersionLabel: String = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
    val isCheckingUpdate: Boolean = false,
    val availableUpdate: AppUpdateStatus.UpdateAvailable? = null,
    val updateDownloadState: AppUpdateDownloadState = AppUpdateDownloadState.Idle,
    val isExportingBackup: Boolean = false,
    val isImportingBackup: Boolean = false,
    val pendingBackupImport: PendingBackupImport? = null,
    val activeBluetoothDevice: ConnectedAudioOutput? = null,
    val isDeletingAccount: Boolean = false,
    val deleteAccountError: String? = null,
) {
    val isBackupBusy: Boolean get() = isExportingBackup || isImportingBackup
}

/**
 * Manages playback, streaming quality, Wi-Fi download, storage inspection, backup/sync, diagnostics, update checks, and sign-out on Settings.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class SettingsViewModel private constructor(
    private val settingsRepository: SettingsRepository,
    private val authRepository: AuthRepository,
    private val appUpdateChecker: AppUpdateChecker,
    private val appUpdateInstaller: AppUpdateInstaller?,
    private val diagnosticLogger: AppDiagnosticLogger,
    private val libraryBackupUseCase: LibraryBackupUseCase?,
    private val signOutUseCase: SignOutUseCase?,
    private val playerRepository: PlayerRepository?,
    private val downloadRepository: DownloadRepository?,
    private val wifiOfflineSyncScheduler: WifiOfflineSyncScheduler?,
    private val bluetoothAudioDeviceObserver: BluetoothAudioDeviceObserver?,
    private val lastCrashLogProvider: () -> String?,
    @Suppress("UNUSED_PARAMETER") internalMarker: Unit,
) : ViewModel() {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        settingsRepository: SettingsRepository,
        authRepository: AuthRepository,
        appUpdateChecker: AppUpdateChecker,
        appUpdateInstaller: AppUpdateInstaller,
        diagnosticLogger: AppDiagnosticLogger,
        libraryBackupUseCase: LibraryBackupUseCase,
        signOutUseCase: SignOutUseCase,
        playerRepository: PlayerRepository,
        downloadRepository: DownloadRepository,
        wifiOfflineSyncScheduler: WifiOfflineSyncScheduler,
        bluetoothAudioDeviceObserver: BluetoothAudioDeviceObserver,
    ) : this(
        settingsRepository = settingsRepository,
        authRepository = authRepository,
        appUpdateChecker = appUpdateChecker,
        appUpdateInstaller = appUpdateInstaller,
        diagnosticLogger = diagnosticLogger,
        libraryBackupUseCase = libraryBackupUseCase,
        signOutUseCase = signOutUseCase,
        playerRepository = playerRepository,
        downloadRepository = downloadRepository,
        wifiOfflineSyncScheduler = wifiOfflineSyncScheduler,
        bluetoothAudioDeviceObserver = bluetoothAudioDeviceObserver,
        lastCrashLogProvider = { MoodApplication.readLastCrashLog(context.filesDir) },
        internalMarker = Unit,
    )

    constructor(
        settingsRepository: SettingsRepository,
        authRepository: AuthRepository,
        appUpdateChecker: AppUpdateChecker,
        diagnosticLogger: AppDiagnosticLogger,
        libraryBackupUseCase: LibraryBackupUseCase,
        signOutUseCase: SignOutUseCase,
        playerRepository: PlayerRepository,
        downloadRepository: DownloadRepository,
    ) : this(
        settingsRepository = settingsRepository,
        authRepository = authRepository,
        appUpdateChecker = appUpdateChecker,
        appUpdateInstaller = null,
        diagnosticLogger = diagnosticLogger,
        libraryBackupUseCase = libraryBackupUseCase,
        signOutUseCase = signOutUseCase,
        playerRepository = playerRepository,
        downloadRepository = downloadRepository,
        wifiOfflineSyncScheduler = null,
        bluetoothAudioDeviceObserver = null,
        lastCrashLogProvider = { null },
        internalMarker = Unit,
    )

    constructor(
        settingsRepository: SettingsRepository,
        authRepository: AuthRepository,
        appUpdateChecker: AppUpdateChecker,
        diagnosticLogger: AppDiagnosticLogger,
    ) : this(
        settingsRepository = settingsRepository,
        authRepository = authRepository,
        appUpdateChecker = appUpdateChecker,
        appUpdateInstaller = null,
        diagnosticLogger = diagnosticLogger,
        libraryBackupUseCase = null,
        signOutUseCase = null,
        playerRepository = null,
        downloadRepository = null,
        wifiOfflineSyncScheduler = null,
        bluetoothAudioDeviceObserver = null,
        lastCrashLogProvider = { null },
        internalMarker = Unit,
    )

    constructor(
        settingsRepository: SettingsRepository,
        authRepository: AuthRepository,
    ) : this(
        settingsRepository = settingsRepository,
        authRepository = authRepository,
        appUpdateChecker = AppUpdateChecker {
            AppUpdateStatus.NotConfigured(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
        },
        appUpdateInstaller = null,
        diagnosticLogger = object : AppDiagnosticLogger {
            override fun record(severity: DiagnosticSeverity, tag: String, message: String) = Unit
            override fun entriesSnapshot(): List<DiagnosticEntry> = emptyList()
            override fun clear() = Unit
        },
        libraryBackupUseCase = null,
        signOutUseCase = null,
        playerRepository = null,
        downloadRepository = null,
        wifiOfflineSyncScheduler = null,
        bluetoothAudioDeviceObserver = null,
        lastCrashLogProvider = { null },
        internalMarker = Unit,
    )

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    private val _events = Channel<String>(Channel.BUFFERED)
    val events: Flow<String> = _events.receiveAsFlow()

    init {
        combine(
            authRepository.currentUser,
            settingsRepository.settings,
        ) { user, userSettings ->
            user to userSettings
        }
            .onEach { (user, userSettings) ->
                _uiState.update {
                    it.copy(
                        userDisplayName = user?.displayName,
                        userEmail = user?.email,
                        settings = userSettings,
                    )
                }
            }
            .launchIn(viewModelScope)

        appUpdateInstaller?.downloadState
            ?.onEach { downloadState ->
                _uiState.update { it.copy(updateDownloadState = downloadState) }
            }
            ?.launchIn(viewModelScope)

        bluetoothAudioDeviceObserver?.activeBluetoothOutput
            ?.onEach { device ->
                _uiState.update { it.copy(activeBluetoothDevice = device) }
            }
            ?.launchIn(viewModelScope)

        refreshStorageUsage()

        downloadRepository?.let { dlRepo ->
            authRepository.currentUser
                .flatMapLatest { user ->
                    if (user == null) {
                        flowOf(0)
                    } else {
                        dlRepo.observeDownloadStates(user.uid)
                            .map { states -> states.values.count { it is DownloadState.Completed } }
                            .distinctUntilChanged()
                    }
                }
                .onEach { refreshStorageUsage() }
                .launchIn(viewModelScope)
        }
    }

    fun refreshStorageUsage() {
        viewModelScope.launch {
            val summary = settingsRepository.getStorageUsage()
            _uiState.update { it.copy(storageUsage = summary) }
        }
    }

    fun setAutoplayEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setAutoplayEnabled(enabled)
        }
    }

    fun setAudioQuality(quality: AudioQualityPreference) {
        viewModelScope.launch {
            settingsRepository.setAudioQuality(quality)
            _events.trySend("Kualitas audio diubah ke ${quality.displayTitle}")
        }
    }

    fun setDownloadOverWifiOnly(wifiOnly: Boolean) {
        viewModelScope.launch {
            settingsRepository.setDownloadOverWifiOnly(wifiOnly)
            _events.trySend(
                if (wifiOnly) "Unduhan hanya lewat Wi-Fi aktif" else "Unduhan lewat data seluler diizinkan",
            )
        }
    }

    fun setWifiAutoSyncEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setWifiAutoSyncEnabled(enabled)
            _events.trySend(
                if (enabled) {
                    "Auto-Sync Offline di Wi-Fi aktif (maks ${_uiState.value.settings.wifiAutoSyncMaxTracks} lagu)"
                } else {
                    "Auto-Sync Offline di Wi-Fi dimatikan"
                },
            )
        }
    }

    fun setWifiAutoSyncMaxTracks(maxTracks: Int) {
        val sanitized = UserSettings.sanitizeWifiAutoSyncMaxTracks(maxTracks)
        viewModelScope.launch {
            settingsRepository.setWifiAutoSyncMaxTracks(sanitized)
            _events.trySend("Batas Auto-Sync Wi-Fi diatur ke $sanitized lagu")
        }
    }

    fun triggerWifiOfflineSyncNow() {
        val scheduler = wifiOfflineSyncScheduler
        if (scheduler == null) {
            _events.trySend("Penjadwal sinkronisasi belum siap")
            return
        }
        scheduler.triggerImmediateWifiSync()
        _events.trySend("Sinkronisasi offline dijadwalkan saat terhubung Wi-Fi")
    }

    fun setLoudnessNormalizationEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setLoudnessNormalizationEnabled(enabled)
            _events.trySend(
                if (enabled) "Normalisasi volume diaktifkan" else "Normalisasi volume dimatikan",
            )
        }
    }

    fun setCrossfadeDurationSec(seconds: Int) {
        viewModelScope.launch {
            settingsRepository.setCrossfadeDurationSec(seconds)
            val label = if (seconds <= 0) "Mati" else "$seconds detik"
            _events.trySend("Crossfade diatur ke $label")
        }
    }

    fun setStreamCacheMaxMb(maxMb: Int) {
        val sanitizedMb = UserSettings.sanitizeStreamCacheMaxMb(maxMb)
        viewModelScope.launch {
            settingsRepository.setStreamCacheMaxMb(sanitizedMb)
            val summary = settingsRepository.getStorageUsage()
            _uiState.update { it.copy(storageUsage = summary) }
            val label = formatCacheCapLabel(sanitizedMb)
            _events.trySend("Batas cache streaming diatur ke $label")
        }
    }

    fun setEqualizerEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setEqualizerEnabled(enabled)
        }
    }

    fun selectEqualizerPreset(preset: EqualizerPreset) {
        viewModelScope.launch {
            settingsRepository.selectEqualizerPreset(preset)
        }
    }

    fun setEqualizerBandGain(bandIndex: Int, gainDb: Float) {
        viewModelScope.launch {
            settingsRepository.setEqualizerBandGain(bandIndex, gainDb)
        }
    }

    fun setBassBoostDb(gainDb: Float) {
        viewModelScope.launch {
            settingsRepository.setBassBoostDb(gainDb)
        }
    }

    fun resetEqualizer() {
        viewModelScope.launch {
            settingsRepository.resetEqualizer()
            _events.trySend("Equalizer direset ke Flat")
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        viewModelScope.launch {
            settingsRepository.setPlaybackSpeed(speed)
        }
    }

    fun setPlaybackPitch(pitch: Float) {
        viewModelScope.launch {
            settingsRepository.setPlaybackPitch(pitch)
        }
    }

    fun resetSpeedAndPitch() {
        viewModelScope.launch {
            settingsRepository.resetSpeedAndPitch()
        }
    }

    fun setBluetoothEqAutoSwitchEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setBluetoothEqAutoSwitchEnabled(enabled)
        }
    }

    fun setBluetoothDeviceEqPreset(deviceKey: String, preset: EqualizerPreset?) {
        viewModelScope.launch {
            settingsRepository.setBluetoothDeviceEqPreset(deviceKey, preset)
            val label = preset?.displayTitle ?: "Default"
            _events.trySend("Auto-EQ perangkat diatur ke $label")
        }
    }

    fun setCrossDeviceResumeEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setCrossDeviceResumeEnabled(enabled)
            _events.trySend(
                if (enabled) {
                    "Sinkronisasi posisi lintas perangkat diaktifkan"
                } else {
                    "Sinkronisasi posisi lintas perangkat dimatikan"
                },
            )
        }
    }

    fun setOfflineModeEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setOfflineModeEnabled(enabled)
            _events.trySend(
                if (enabled) {
                    "Mode Offline aktif. Hanya memutar lagu tersimpan & lokal."
                } else {
                    "Mode Offline dimatikan"
                },
            )
        }
    }

    fun setThemeMode(mode: AppThemeMode) {
        viewModelScope.launch {
            settingsRepository.setThemeMode(mode)
            _events.trySend("Tema diubah ke ${mode.displayTitle}")
        }
    }

    fun clearExcludedLocalFolders() {
        viewModelScope.launch {
            settingsRepository.setExcludedLocalFolders(emptySet())
            _events.trySend("Semua folder audio lokal ditampilkan kembali")
        }
    }

    fun exportBackup(writeContent: suspend (String) -> Result<Unit>) {
        val useCase = libraryBackupUseCase
        if (useCase == null) {
            _events.trySend("Fitur backup belum tersedia")
            return
        }
        val uid = authRepository.currentUser.value?.uid
        if (uid.isNullOrBlank()) {
            _events.trySend("Masuk terlebih dahulu untuk mengekspor backup")
            return
        }
        if (_uiState.value.isBackupBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(isExportingBackup = true) }
            try {
                val result = withContext(Dispatchers.IO) {
                    useCase.exportBackupJson(uid).fold(
                        onSuccess = { json -> writeContent(json) },
                        onFailure = { Result.failure(it) },
                    )
                }
                result.fold(
                    onSuccess = { _events.trySend("Cadangan pustaka berhasil disimpan") },
                    onFailure = { err ->
                        _events.trySend(err.message ?: "Gagal menyimpan file cadangan")
                    },
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _events.trySend(t.message ?: "Gagal menyimpan file cadangan")
            } finally {
                _uiState.update { it.copy(isExportingBackup = false) }
            }
        }
    }

    fun prepareImportBackup(readContent: suspend () -> Result<String>) {
        val useCase = libraryBackupUseCase
        if (useCase == null) {
            _events.trySend("Fitur cadangan belum tersedia")
            return
        }
        val uid = authRepository.currentUser.value?.uid
        if (uid.isNullOrBlank()) {
            _events.trySend("Masuk terlebih dahulu untuk mengimpor cadangan")
            return
        }
        if (_uiState.value.isBackupBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(isImportingBackup = true) }
            try {
                val previewResult = withContext(Dispatchers.IO) {
                    readContent().fold(
                        onSuccess = { raw ->
                            useCase.previewBackupJson(raw).map { preview ->
                                PendingBackupImport(rawJson = raw, preview = preview)
                            }
                        },
                        onFailure = { Result.failure(it) },
                    )
                }
                previewResult.fold(
                    onSuccess = { pending ->
                        _uiState.update { it.copy(pendingBackupImport = pending) }
                    },
                    onFailure = { err ->
                        _events.trySend(err.message ?: "File cadangan tidak valid")
                    },
                )
            } finally {
                _uiState.update { it.copy(isImportingBackup = false) }
            }
        }
    }

    fun dismissImportPreview() {
        _uiState.update { it.copy(pendingBackupImport = null) }
    }

    fun confirmImportBackup() {
        val pending = _uiState.value.pendingBackupImport ?: return
        _uiState.update { it.copy(pendingBackupImport = null) }
        importBackup { Result.success(pending.rawJson) }
    }

    fun importBackup(readContent: suspend () -> Result<String>) {
        val useCase = libraryBackupUseCase
        if (useCase == null) {
            _events.trySend("Fitur cadangan belum tersedia")
            return
        }
        val uid = authRepository.currentUser.value?.uid
        if (uid.isNullOrBlank()) {
            _events.trySend("Masuk terlebih dahulu untuk mengimpor cadangan")
            return
        }
        if (_uiState.value.isBackupBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(isImportingBackup = true) }
            try {
                val result = withContext(Dispatchers.IO) {
                    readContent().fold(
                        onSuccess = { raw -> useCase.importBackupJson(uid, raw) },
                        onFailure = { Result.failure(it) },
                    )
                }
                result.fold(
                    onSuccess = { summary ->
                        val parts = buildList {
                            add("+${summary.likedTracksAdded} lagu disukai")
                            if (summary.playlistsImported > 0) add("${summary.playlistsImported} playlist baru")
                            if (summary.playlistsMerged > 0) add("${summary.playlistsMerged} playlist digabung")
                            if (summary.failedOperations > 0) add("${summary.failedOperations} gagal")
                        }
                        _events.trySend("Impor selesai: ${parts.joinToString(", ")}")
                    },
                    onFailure = { err ->
                        _events.trySend(err.message ?: "File cadangan tidak valid")
                    },
                )
            } finally {
                _uiState.update { it.copy(isImportingBackup = false) }
            }
        }
    }

    fun clearStreamCache() {
        if (_uiState.value.isClearingCache) return
        viewModelScope.launch {
            _uiState.update { it.copy(isClearingCache = true) }
            try {
                val activeTrackId = playerRepository?.playbackState?.value?.currentTrack?.id
                val updated = settingsRepository.clearStreamCache(excludeTrackId = activeTrackId)
                _uiState.update { it.copy(storageUsage = updated) }
                _events.trySend("Cache streaming dibersihkan")
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                _events.trySend("Gagal membersihkan cache streaming")
            } finally {
                _uiState.update { it.copy(isClearingCache = false) }
            }
        }
    }

    fun checkForUpdates() {
        if (_uiState.value.isCheckingUpdate) return
        viewModelScope.launch {
            _uiState.update { it.copy(isCheckingUpdate = true) }
            try {
                when (val status = appUpdateChecker.checkForUpdate()) {
                    is AppUpdateStatus.UpdateAvailable -> {
                        _uiState.update { it.copy(availableUpdate = status) }
                    }
                    is AppUpdateStatus.UpToDate -> {
                        _events.trySend("MOOD sudah versi terbaru (v${status.currentVersionName})")
                    }
                    is AppUpdateStatus.NotConfigured -> {
                        _events.trySend("Versi saat ini v${status.currentVersionName} (${status.currentVersionCode})")
                    }
                    is AppUpdateStatus.Error -> {
                        _events.trySend(status.message)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                _events.trySend("Gagal memeriksa pembaruan aplikasi")
            } finally {
                _uiState.update { it.copy(isCheckingUpdate = false) }
            }
        }
    }

    fun dismissUpdateDialog() {
        appUpdateInstaller?.resetState()
        _uiState.update { it.copy(availableUpdate = null) }
    }

    fun startInAppUpdateDownload(
        update: AppUpdateStatus.UpdateAvailable,
        onFallbackToBrowser: (String) -> Unit,
    ) {
        val installer = appUpdateInstaller
        if (installer == null || !installer.supportsInAppDownload(update)) {
            onFallbackToBrowser(update.downloadUrl)
            return
        }
        viewModelScope.launch {
            val result = installer.downloadAndVerify(update)
            if (result is AppUpdateDownloadState.ReadyToInstall) {
                if (!installer.launchInstaller(result.apkFilePath)) {
                    _events.trySend("Gagal membuka installer Android")
                }
            }
        }
    }

    fun cancelUpdateDownload() {
        appUpdateInstaller?.cancelDownload()
    }

    fun installDownloadedApk(apkFilePath: String) {
        val installer = appUpdateInstaller ?: return
        if (!installer.launchInstaller(apkFilePath)) {
            if (!installer.canInstallPackages()) {
                installer.openUnknownSourcesSettings()
            } else {
                _events.trySend("Gagal membuka paket APK pembaruan")
            }
        }
    }

    fun openInstallUnknownSourcesSettings() {
        val installer = appUpdateInstaller ?: return
        if (!installer.openUnknownSourcesSettings()) {
            _events.trySend("Buka Pengaturan perangkat untuk mengizinkan pemasangan APK")
        }
    }

    fun buildDiagnosticReport(): String {
        val deviceSummary = "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})"
        val state = _uiState.value
        return DiagnosticReportFormatter.formatReport(
            appVersionName = BuildConfig.VERSION_NAME,
            appVersionCode = BuildConfig.VERSION_CODE,
            buildType = BuildConfig.BUILD_TYPE,
            deviceSummary = deviceSummary,
            settings = state.settings,
            entries = diagnosticLogger.entriesSnapshot(),
            streamCacheUsedBytes = state.storageUsage.streamCacheBytes,
            offlineDownloadsUsedBytes = state.storageUsage.offlineDownloadsBytes,
            lastCrashLog = runCatching { lastCrashLogProvider() }.getOrNull(),
        )
    }

    fun signOut() {
        viewModelScope.launch {
            if (signOutUseCase != null) {
                signOutUseCase.invoke()
            } else {
                authRepository.signOut()
            }
        }
    }

    fun clearDeleteAccountError() {
        _uiState.update { it.copy(deleteAccountError = null) }
    }

    fun deleteAccount(password: String?) {
        if (_uiState.value.isDeletingAccount) return
        viewModelScope.launch {
            _uiState.update { it.copy(isDeletingAccount = true, deleteAccountError = null) }
            try {
                playerRepository?.stopAndClearOnLogout()
                authRepository.deleteAccount(password).fold(
                    onSuccess = {
                        _uiState.update { it.copy(isDeletingAccount = false, deleteAccountError = null) }
                        _events.trySend("Akun berhasil dihapus.")
                    },
                    onFailure = { err ->
                        _uiState.update {
                            it.copy(
                                isDeletingAccount = false,
                                deleteAccountError = err.toReadableMessage(),
                            )
                        }
                    },
                )
            } finally {
                if (_uiState.value.isDeletingAccount) {
                    _uiState.update { it.copy(isDeletingAccount = false) }
                }
            }
        }
    }
}
