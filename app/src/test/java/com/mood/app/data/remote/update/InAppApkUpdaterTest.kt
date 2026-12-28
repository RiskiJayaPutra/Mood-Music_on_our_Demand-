package com.mood.app.data.remote.update

import com.mood.app.domain.model.AppUpdateDownloadState
import com.mood.app.domain.model.AppUpdateStatus
import java.io.File
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class InAppApkUpdaterTest {

    private lateinit var server: MockWebServer
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        tempDir = createTempDirectory("mood-apk-updater-test").toFile()
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    private fun sampleApkBytes(): ByteArray {
        // Starts with PK\x03\x04 ZIP/APK magic bytes followed by deterministic payload
        val header = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
        val payload = ByteArray(4096) { i -> (i % 251).toByte() }
        return header + payload
    }

    private fun sha256Hex(bytes: ByteArray): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
    }

    private fun sampleUpdate(
        apkUrl: String,
        sha256: String,
    ) = AppUpdateStatus.UpdateAvailable(
        currentVersionName = "4.4.0",
        currentVersionCode = 17,
        latestVersionName = "5.0.0",
        latestVersionCode = 18,
        downloadUrl = "https://github.com/RiskiJayaPutra/Mood-Music_on_our_Demand-/releases/latest",
        releaseNotes = "Fase 4",
        apkUrl = apkUrl,
        sha256 = sha256,
    )

    @Test
    fun downloadAndVerify_validApkAndMatchingSha256_returnsReadyToInstall() = runTest {
        val bytes = sampleApkBytes()
        val expectedSha = sha256Hex(bytes)
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(bytes)))

        var launchedFile: File? = null
        val updater = InAppApkUpdater(
            okHttpClient = OkHttpClient(),
            updatesDir = tempDir,
            canInstallProvider = { true },
            launchInstallerAction = { file ->
                launchedFile = file
                true
            },
            openUnknownSourcesAction = { true },
            allowCleartextForTesting = true,
        )

        val update = sampleUpdate(server.url("/MOOD-v5.0.0.apk").toString(), expectedSha)
        assertTrue(updater.supportsInAppDownload(update))

        val state = updater.downloadAndVerify(update)
        assertTrue("Expected ReadyToInstall but got $state", state is AppUpdateDownloadState.ReadyToInstall)
        val ready = state as AppUpdateDownloadState.ReadyToInstall
        assertEquals(expectedSha, ready.verifiedSha256)
        assertTrue(File(ready.apkFilePath).exists())
        assertTrue(updater.launchInstaller(ready.apkFilePath))
        assertEquals(File(ready.apkFilePath).canonicalPath, launchedFile?.canonicalPath)
    }

    @Test
    fun downloadAndVerify_sha256Mismatch_deletesFileAndReturnsError() = runTest {
        val bytes = sampleApkBytes()
        val wrongSha = "0".repeat(64)
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(bytes)))

        val updater = InAppApkUpdater(
            okHttpClient = OkHttpClient(),
            updatesDir = tempDir,
            canInstallProvider = { true },
            launchInstallerAction = { true },
            openUnknownSourcesAction = { true },
            allowCleartextForTesting = true,
        )

        val state = updater.downloadAndVerify(
            sampleUpdate(server.url("/MOOD-v5.0.0.apk").toString(), wrongSha),
        )
        assertTrue("Expected Error on SHA mismatch but got $state", state is AppUpdateDownloadState.Error)
        val remainingApks = tempDir.listFiles()?.filter { it.name.endsWith(".apk") || it.name.endsWith(".part") }.orEmpty()
        assertTrue("Tampered APK must be deleted immediately", remainingApks.isEmpty())
    }

    @Test
    fun downloadAndVerify_htmlPayloadInsteadOfApk_rejectsMagicBytes() = runTest {
        val html = "<html><body>Not an APK</body></html>".toByteArray(Charsets.UTF_8)
        val sha = sha256Hex(html)
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(html)))

        val updater = InAppApkUpdater(
            okHttpClient = OkHttpClient(),
            updatesDir = tempDir,
            canInstallProvider = { true },
            launchInstallerAction = { true },
            openUnknownSourcesAction = { true },
            allowCleartextForTesting = true,
        )

        val state = updater.downloadAndVerify(
            sampleUpdate(server.url("/MOOD-v5.0.0.apk").toString(), sha),
        )
        assertTrue("Expected Error for non-APK HTML body", state is AppUpdateDownloadState.Error)
        assertTrue(tempDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun downloadAndVerify_needsInstallPermission_returnsNeedsInstallPermissionState() = runTest {
        val bytes = sampleApkBytes()
        val expectedSha = sha256Hex(bytes)
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(bytes)))

        val updater = InAppApkUpdater(
            okHttpClient = OkHttpClient(),
            updatesDir = tempDir,
            canInstallProvider = { false },
            launchInstallerAction = { true },
            openUnknownSourcesAction = { true },
            allowCleartextForTesting = true,
        )

        val state = updater.downloadAndVerify(
            sampleUpdate(server.url("/MOOD-v5.0.0.apk").toString(), expectedSha),
        )
        assertTrue(
            "Expected NeedsInstallPermission when canRequestPackageInstalls is false",
            state is AppUpdateDownloadState.NeedsInstallPermission,
        )
        val path = (state as AppUpdateDownloadState.NeedsInstallPermission).apkFilePath
        assertTrue(File(path).exists())
        assertFalse(updater.launchInstaller(path))
    }

    @Test
    fun isAllowedApkUrl_enforcesHttpsAndTrustedHosts() {
        assertTrue(
            InAppApkUpdater.isAllowedApkUrl(
                "https://github.com/RiskiJayaPutra/Mood-Music_on_our_Demand-/releases/download/v5.0.0/MOOD-v5.0.0.apk",
                allowCleartextForTesting = false,
            ),
        )
        assertTrue(
            InAppApkUpdater.isAllowedApkUrl(
                "https://objects.githubusercontent.com/github-production-release-asset-123/MOOD.apk",
                allowCleartextForTesting = false,
            ),
        )
        assertFalse(
            InAppApkUpdater.isAllowedApkUrl(
                "http://github.com/RiskiJayaPutra/Mood/releases/download/v5.0.0/MOOD.apk",
                allowCleartextForTesting = false,
            ),
        )
        assertFalse(
            InAppApkUpdater.isAllowedApkUrl(
                "https://evil-mirror.example.com/MOOD-v5.0.0.apk",
                allowCleartextForTesting = false,
            ),
        )
    }

    @Test
    fun supportsInAppDownload_andDownloadAndVerify_failClosedWhenSha256MissingOrInvalid() = runTest {
        val updater = InAppApkUpdater(
            okHttpClient = OkHttpClient(),
            updatesDir = tempDir,
            canInstallProvider = { true },
            launchInstallerAction = { true },
            openUnknownSourcesAction = { true },
            allowCleartextForTesting = true,
        )

        val missingSha = sampleUpdate(server.url("/MOOD-v5.0.0.apk").toString(), "")
        val invalidSha = sampleUpdate(server.url("/MOOD-v5.0.0.apk").toString(), "not-a-valid-sha256")

        assertFalse(updater.supportsInAppDownload(missingSha))
        assertFalse(updater.supportsInAppDownload(invalidSha))
        assertTrue(updater.downloadAndVerify(missingSha) is AppUpdateDownloadState.Error)
        assertTrue(updater.downloadAndVerify(invalidSha) is AppUpdateDownloadState.Error)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun downloadAndVerify_reusesVerifiedCachedApkWithoutRedownloading() = runTest {
        val bytes = sampleApkBytes()
        val expectedSha = sha256Hex(bytes)
        File(tempDir, "mood-update-v18.apk").writeBytes(bytes)

        val updater = InAppApkUpdater(
            okHttpClient = OkHttpClient(),
            updatesDir = tempDir,
            canInstallProvider = { true },
            launchInstallerAction = { true },
            openUnknownSourcesAction = { true },
            allowCleartextForTesting = true,
        )

        val state = updater.downloadAndVerify(
            sampleUpdate(server.url("/MOOD-v5.0.0.apk").toString(), expectedSha),
        )
        assertTrue("Expected cached ReadyToInstall but got $state", state is AppUpdateDownloadState.ReadyToInstall)
        assertEquals(expectedSha, (state as AppUpdateDownloadState.ReadyToInstall).verifiedSha256)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun downloadAndVerify_rejectsRedirectToUntrustedHostBeforeFollowing() = runTest {
        val bytes = sampleApkBytes()
        val expectedSha = sha256Hex(bytes)
        server.enqueue(
            MockResponse()
                .setResponseCode(302)
                .addHeader("Location", "https://evil-mirror.example.com/MOOD-v5.0.0.apk"),
        )

        val updater = InAppApkUpdater(
            okHttpClient = OkHttpClient(),
            updatesDir = tempDir,
            canInstallProvider = { true },
            launchInstallerAction = { true },
            openUnknownSourcesAction = { true },
            allowCleartextForTesting = true,
        )

        val state = updater.downloadAndVerify(
            sampleUpdate(server.url("/MOOD-v5.0.0.apk").toString(), expectedSha),
        )
        assertTrue("Expected Error on untrusted redirect but got $state", state is AppUpdateDownloadState.Error)
        assertEquals(1, server.requestCount)
    }
}
