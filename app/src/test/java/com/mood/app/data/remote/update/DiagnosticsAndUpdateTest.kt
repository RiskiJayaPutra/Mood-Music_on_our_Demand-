package com.mood.app.data.remote.update

import com.mood.app.data.diagnostics.InMemoryDiagnosticLogger
import com.mood.app.domain.diagnostics.DiagnosticRedactor
import com.mood.app.domain.diagnostics.DiagnosticReportFormatter
import com.mood.app.domain.diagnostics.DiagnosticSeverity
import com.mood.app.domain.model.AppUpdateStatus
import com.mood.app.domain.model.UserProfile
import com.mood.app.domain.model.UserSettings
import com.mood.app.domain.repository.AppUpdateChecker
import com.mood.app.domain.repository.AuthRepository
import com.mood.app.domain.repository.SettingsRepository
import com.mood.app.feature.MainDispatcherRule
import com.mood.app.feature.settings.SettingsViewModel
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DiagnosticsAndUpdateTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private lateinit var server: MockWebServer
    private val json = Json { ignoreUnknownKeys = true }
    private val okHttpClient = OkHttpClient()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun diagnosticRedactorAndLogger_stripSensitiveFieldsAndBoundEntries() {
        var now = 1_700_000_000_000L
        val logger = InMemoryDiagnosticLogger(maxEntries = 3, clock = { now++ })

        logger.record(
            DiagnosticSeverity.WARN,
            "Net",
            "Request failed url=https://api.example?client_id=secret123&user=test@mood.app Authorization: Bearer abc.def",
        )
        logger.record(DiagnosticSeverity.INFO, "Sync", "token=xyz999 key=AIzaSyDummyKeyValue1234567890")
        logger.record(DiagnosticSeverity.ERROR, "Player", "timeout 1")
        logger.record(DiagnosticSeverity.ERROR, "Player", "timeout 2")

        val entries = logger.entriesSnapshot()
        assertEquals(3, entries.size)
        assertEquals("Sync", entries.first().tag)
        assertFalse(entries.first().message.contains("AIzaSyDummy"))
        assertFalse(entries.first().message.contains("xyz999"))
        assertTrue(entries.first().message.contains("key=***"))
        assertTrue(DiagnosticRedactor.redact("AIzaSyDummyKeyValue1234567890").contains("AIza***"))

        val redactedSample = DiagnosticRedactor.redact(
            "client_id=myid user@example.com Bearer tok123",
        )
        assertFalse(redactedSample.contains("myid"))
        assertFalse(redactedSample.contains("user@example.com"))
        assertFalse(redactedSample.contains("tok123"))

        val report = DiagnosticReportFormatter.formatReport(
            appVersionName = "3.0.0",
            appVersionCode = 3,
            buildType = "release",
            deviceSummary = "Xiaomi 2511FPC34G",
            settings = UserSettings(crossfadeDurationSec = 5),
            entries = entries,
        )
        assertTrue(report.contains("App: v3.0.0 (3) [release]"))
        assertTrue(report.contains("crossfadeSec=5"))
        assertTrue(report.contains("Player: timeout 2"))
    }

    @Test
    fun updateChecker_returnsNotConfiguredWhenBlank() = runTest {
        val checker = OkHttpAppUpdateChecker(
            okHttpClient = okHttpClient,
            json = json,
            manifestUrl = "   ",
            currentVersionCode = 3,
            currentVersionName = "3.0.0",
        )
        val status = checker.checkForUpdate()
        assertTrue(status is AppUpdateStatus.NotConfigured)
    }

    @Test
    fun updateChecker_detectsNewVersionAndRejectsInsecureDownloadUrl() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "versionCode": 4,
                  "versionName": "3.0.1",
                  "downloadUrl": "https://github.com/mood/releases/mood-v3.0.1.apk",
                  "releaseNotes": "Perbaikan audio dan equalizer"
                }
                """.trimIndent(),
            ),
        )
        val logger = InMemoryDiagnosticLogger()
        val checker = OkHttpAppUpdateChecker(
            okHttpClient = okHttpClient,
            json = json,
            manifestUrl = server.url("/version.json").toString(),
            currentVersionCode = 3,
            currentVersionName = "3.0.0",
            diagnosticLogger = logger,
            allowCleartextForTesting = true,
        )

        val available = checker.checkForUpdate()
        assertTrue(available is AppUpdateStatus.UpdateAvailable)
        available as AppUpdateStatus.UpdateAvailable
        assertEquals("3.0.1", available.latestVersionName)
        assertEquals(4, available.latestVersionCode)

        // Reject http:// downloadUrl
        server.enqueue(
            MockResponse().setBody(
                """{"versionCode": 5, "versionName": "3.1.0", "downloadUrl": "http://insecure.example/app.apk"}""",
            ),
        )
        val rejected = checker.checkForUpdate()
        assertTrue(rejected is AppUpdateStatus.Error)

        // HTTP 500 logs diagnostic warning
        server.enqueue(MockResponse().setResponseCode(500))
        val httpErr = checker.checkForUpdate()
        assertTrue(httpErr is AppUpdateStatus.Error)
        assertEquals(1, logger.entriesSnapshot().size)
    }

    @Test
    fun updateChecker_clearsApkUrlWhenSha256IsNonBlankAndInvalid() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "versionCode": 6,
                  "versionName": "3.2.0",
                  "downloadUrl": "https://github.com/mood/releases/latest",
                  "apkUrl": "https://github.com/mood/releases/download/v3.2.0/mood.apk",
                  "sha256": "corrupted-short-hash",
                  "releaseNotes": "Corrupted manifest checksum"
                }
                """.trimIndent(),
            ),
        )
        val logger = InMemoryDiagnosticLogger()
        val checker = OkHttpAppUpdateChecker(
            okHttpClient = okHttpClient,
            json = json,
            manifestUrl = server.url("/version.json").toString(),
            currentVersionCode = 3,
            currentVersionName = "3.0.0",
            diagnosticLogger = logger,
            allowCleartextForTesting = true,
        )

        val status = checker.checkForUpdate()
        assertTrue(status is AppUpdateStatus.UpdateAvailable)
        status as AppUpdateStatus.UpdateAvailable
        assertEquals("", status.apkUrl)
        assertEquals("", status.sha256)
        assertEquals("https://github.com/mood/releases/latest", status.downloadUrl)
        assertTrue(logger.entriesSnapshot().isNotEmpty())
    }

    @Test
    fun settingsViewModel_checksUpdatesAndBuildsDiagnosticReport() = runTest {
        val settingsRepository = mockk<SettingsRepository>(relaxed = true)
        every { settingsRepository.settings } returns MutableStateFlow(UserSettings())
        val authRepository = mockk<AuthRepository>(relaxed = true)
        every { authRepository.currentUser } returns MutableStateFlow(UserProfile(uid = "u1", email = "a@b.c", displayName = "Anang"))
        val checker = mockk<AppUpdateChecker>()
        coEvery { checker.checkForUpdate() } returns AppUpdateStatus.UpdateAvailable(
            currentVersionName = "3.0.0",
            currentVersionCode = 3,
            latestVersionName = "3.1.0",
            latestVersionCode = 4,
            downloadUrl = "https://example.com/mood.apk",
            releaseNotes = "Equalizer baru",
        )
        val logger = InMemoryDiagnosticLogger().apply {
            record(DiagnosticSeverity.INFO, "Init", "Started build v3")
        }

        val vm = SettingsViewModel(
            settingsRepository = settingsRepository,
            authRepository = authRepository,
            appUpdateChecker = checker,
            diagnosticLogger = logger,
        )
        vm.checkForUpdates()
        advanceUntilIdle()

        assertEquals("3.1.0", vm.uiState.value.availableUpdate?.latestVersionName)
        vm.dismissUpdateDialog()
        assertNull(vm.uiState.value.availableUpdate)

        val report = vm.buildDiagnosticReport()
        assertTrue(report.contains("Init: Started build v3"))
        assertFalse(report.contains("a@b.c"))
    }
}
