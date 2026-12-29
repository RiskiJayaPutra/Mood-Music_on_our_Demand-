package com.mood.app.data.remote.update

import com.mood.app.domain.model.AppUpdatePolicy
import com.mood.app.domain.model.AppUpdateStatus
import com.mood.app.ui.components.ReleaseNoteItem
import com.mood.app.ui.components.parseReleaseNoteItems
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ForceUpdatePolicyTest {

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
    fun policy_returnsTrueWhenCurrentBelowMinRequiredEvenIfMandatoryFlagFalse() {
        val result = AppUpdatePolicy.isMandatoryUpdate(
            currentVersionCode = 11,
            latestVersionCode = 13,
            minRequiredVersionCode = 12,
            mandatoryFlag = false,
        )
        assertTrue(result)
    }

    @Test
    fun policy_returnsTrueWhenMandatoryFlagTrueAndCurrentBelowLatest() {
        val result = AppUpdatePolicy.isMandatoryUpdate(
            currentVersionCode = 12,
            latestVersionCode = 13,
            minRequiredVersionCode = 0,
            mandatoryFlag = true,
        )
        assertTrue(result)
    }

    @Test
    fun policy_returnsFalseWhenCurrentAtOrAboveLatestEvenIfMandatoryFlagTrue() {
        val atLatest = AppUpdatePolicy.isMandatoryUpdate(
            currentVersionCode = 13,
            latestVersionCode = 13,
            minRequiredVersionCode = 13,
            mandatoryFlag = true,
        )
        val aboveLatest = AppUpdatePolicy.isMandatoryUpdate(
            currentVersionCode = 14,
            latestVersionCode = 13,
            minRequiredVersionCode = 13,
            mandatoryFlag = true,
        )
        assertFalse(atLatest)
        assertFalse(aboveLatest)
    }

    @Test
    fun policy_returnsFalseForOptionalUpdateAboveMinRequired() {
        val result = AppUpdatePolicy.isMandatoryUpdate(
            currentVersionCode = 12,
            latestVersionCode = 13,
            minRequiredVersionCode = 12,
            mandatoryFlag = false,
        )
        assertFalse(result)
    }

    @Test
    fun checker_parsesMandatoryManifestFieldsCleanly() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "versionCode": 13,
                  "versionName": "4.1.0",
                  "minRequiredVersionCode": 13,
                  "mandatory": true,
                  "title": "Pembaruan Wajib MOOD v4.1.0",
                  "message": "Versi lama sudah usang. Perbarui sekarang.",
                  "releaseNotes": "- Mesin rekomendasi v4.1\n- Download chunked lebih cepat",
                  "downloadUrl": "https://github.com/RiskiJayaPutra/Mood-Music_on_our_Demand-/releases/latest"
                }
                """.trimIndent(),
            ),
        )

        val checker = OkHttpAppUpdateChecker(
            okHttpClient = okHttpClient,
            json = json,
            manifestUrl = server.url("/release-manifest.json").toString(),
            currentVersionCode = 12,
            currentVersionName = "4.0.0",
            allowCleartextForTesting = true,
        )

        val status = checker.checkForUpdate()
        assertTrue(status is AppUpdateStatus.UpdateAvailable)
        status as AppUpdateStatus.UpdateAvailable
        assertEquals(13, status.latestVersionCode)
        assertEquals("4.1.0", status.latestVersionName)
        assertEquals(13, status.minRequiredVersionCode)
        assertTrue(status.isMandatory)
        assertEquals("Pembaruan Wajib MOOD v4.1.0", status.title)
        assertEquals("Versi lama sudah usang. Perbarui sekarang.", status.message)
        assertTrue(status.releaseNotes.contains("Mesin rekomendasi v4.1"))
        assertEquals(
            "https://github.com/RiskiJayaPutra/Mood-Music_on_our_Demand-/releases/latest",
            status.downloadUrl,
        )
    }

    @Test
    fun checker_parsesOptionalManifestWhenNotMandatoryAndAtMinRequired() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "versionCode": 14,
                  "versionName": "4.2.0",
                  "minRequiredVersionCode": 13,
                  "mandatory": false,
                  "title": "Pembaruan MOOD v4.2.0",
                  "message": "Fitur baru tersedia.",
                  "releaseNotes": "- Perbaikan ringan",
                  "downloadUrl": "https://github.com/RiskiJayaPutra/Mood-Music_on_our_Demand-/releases/latest"
                }
                """.trimIndent(),
            ),
        )

        val checker = OkHttpAppUpdateChecker(
            okHttpClient = okHttpClient,
            json = json,
            manifestUrl = server.url("/release-manifest.json").toString(),
            currentVersionCode = 13,
            currentVersionName = "4.1.0",
            allowCleartextForTesting = true,
        )

        val status = checker.checkForUpdate()
        assertTrue(status is AppUpdateStatus.UpdateAvailable)
        status as AppUpdateStatus.UpdateAvailable
        assertEquals(13, status.minRequiredVersionCode)
        assertFalse(status.isMandatory)
        assertEquals("Pembaruan MOOD v4.2.0", status.title)
        assertEquals("Fitur baru tersedia.", status.message)
    }

    @Test
    fun mergeUpdateCandidates_enforcesStricterMandatoryRequirement() {
        val optionalHttp = AppUpdateStatus.UpdateAvailable(
            currentVersionName = "4.0.0",
            currentVersionCode = 12,
            latestVersionName = "4.1.0",
            latestVersionCode = 13,
            downloadUrl = "https://github.com/RiskiJayaPutra/Mood-Music_on_our_Demand-/releases/latest",
            releaseNotes = "Catatan HTTP",
            minRequiredVersionCode = 10,
            isMandatory = false,
            title = "Update HTTP",
            message = "Pesan HTTP",
        )
        val mandatoryFirestore = AppUpdateStatus.UpdateAvailable(
            currentVersionName = "4.0.0",
            currentVersionCode = 12,
            latestVersionName = "4.1.0",
            latestVersionCode = 13,
            downloadUrl = "https://github.com/RiskiJayaPutra/Mood-Music_on_our_Demand-/releases/latest",
            releaseNotes = "",
            minRequiredVersionCode = 13,
            isMandatory = true,
            title = "Pembaruan Wajib",
            message = "Harus update",
        )

        val merged = OkHttpAppUpdateChecker.mergeUpdateCandidates(
            currentVersionCode = 12,
            httpUpdate = optionalHttp,
            firestoreUpdate = mandatoryFirestore,
        )
        assertNotNull(merged)
        assertTrue(merged!!.isMandatory)
        assertEquals(13, merged.minRequiredVersionCode)
        assertEquals("Pembaruan Wajib", merged.title)
        assertEquals("Catatan HTTP", merged.releaseNotes)
    }

    @Test
    fun parseReleaseNoteItems_parsesHeadingsBulletsAndPlainLinesCleanly() {
        val raw = """
            - Antrean 3-Zona FIFO: Lagu antrean manual kini diputar tepat setelah lagu aktif.
            • Foto Profil Artis: Menampilkan foto asli artis di Tentang Artis & Profil Artis.

            Perbaikan performa umum tanpa titik dua.
        """.trimIndent()

        val parsed = parseReleaseNoteItems(raw)
        assertEquals(
            listOf(
                ReleaseNoteItem(
                    heading = "Antrean 3-Zona FIFO",
                    body = "Lagu antrean manual kini diputar tepat setelah lagu aktif.",
                ),
                ReleaseNoteItem(
                    heading = "Foto Profil Artis",
                    body = "Menampilkan foto asli artis di Tentang Artis & Profil Artis.",
                ),
                ReleaseNoteItem(
                    heading = null,
                    body = "Perbaikan performa umum tanpa titik dua.",
                ),
            ),
            parsed,
        )
    }
}
