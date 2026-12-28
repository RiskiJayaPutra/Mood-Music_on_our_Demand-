package com.mood.app.media.service

import android.content.Intent
import androidx.media3.common.Player
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import java.util.concurrent.ExecutionException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MoodPlaybackServiceLifecycleTest {

    @Test
    fun `task removed while track is actively playing stops player clears queue and tears down service in order`() {
        val events = mutableListOf<String>()
        val player = mockk<Player>(relaxed = true).apply {
            every { playWhenReady } returns true
            every { isPlaying } returns true
            every { mediaItemCount } returns 3
            every { playbackState } returns Player.STATE_READY
            every { setPlayWhenReady(false) } answers { events += "playWhenReady=false" }
            every { pause() } answers { events += "pause" }
            every { stop() } answers { events += "stop" }
            every { clearMediaItems() } answers { events += "clearMediaItems" }
        }

        MoodPlaybackService.performTaskRemovedShutdown(
            activePlayer = player,
            sessionPlayer = player,
            stopCrossfadeAndReleaseSpare = { events += "stopCrossfade" },
            abandonAudioFocus = { events += "abandonAudioFocus" },
            stopForegroundAndRemoveNotification = { events += "stopForegroundRemove" },
            stopService = { events += "stopService" },
        )

        assertEquals(
            listOf(
                "stopCrossfade",
                "playWhenReady=false",
                "pause",
                "stop",
                "clearMediaItems",
                "abandonAudioFocus",
                "stopForegroundRemove",
                "stopService",
            ),
            events,
        )
        verifyOrder {
            player.setPlayWhenReady(false)
            player.pause()
            player.stop()
            player.clearMediaItems()
        }
        verify(exactly = 1) { player.setPlayWhenReady(false) }
        verify(exactly = 1) { player.pause() }
        verify(exactly = 1) { player.stop() }
        verify(exactly = 1) { player.clearMediaItems() }
    }

    @Test
    fun `task removed stops both active and distinct session players`() {
        val activePlayer = mockk<Player>(relaxed = true).apply {
            every { playWhenReady } returns true
            every { isPlaying } returns true
            every { mediaItemCount } returns 2
            every { playbackState } returns Player.STATE_READY
        }
        val sessionPlayer = mockk<Player>(relaxed = true).apply {
            every { playWhenReady } returns true
            every { isPlaying } returns true
            every { mediaItemCount } returns 2
            every { playbackState } returns Player.STATE_READY
        }
        var crossfadeStopped = false
        var focusAbandoned = false
        var foregroundRemoved = false
        var serviceStopped = false

        MoodPlaybackService.performTaskRemovedShutdown(
            activePlayer = activePlayer,
            sessionPlayer = sessionPlayer,
            stopCrossfadeAndReleaseSpare = { crossfadeStopped = true },
            abandonAudioFocus = { focusAbandoned = true },
            stopForegroundAndRemoveNotification = { foregroundRemoved = true },
            stopService = { serviceStopped = true },
        )

        verifyOrder {
            activePlayer.setPlayWhenReady(false)
            activePlayer.pause()
            activePlayer.stop()
            activePlayer.clearMediaItems()
        }
        verifyOrder {
            sessionPlayer.setPlayWhenReady(false)
            sessionPlayer.pause()
            sessionPlayer.stop()
            sessionPlayer.clearMediaItems()
        }
        assertTrue(crossfadeStopped)
        assertTrue(focusAbandoned)
        assertTrue(foregroundRemoved)
        assertTrue(serviceStopped)
    }

    @Test
    fun `task removed handles null players safely and completes service teardown`() {
        val events = mutableListOf<String>()

        MoodPlaybackService.performTaskRemovedShutdown(
            activePlayer = null,
            sessionPlayer = null,
            stopCrossfadeAndReleaseSpare = { events += "stopCrossfade" },
            abandonAudioFocus = { events += "abandonAudioFocus" },
            stopForegroundAndRemoveNotification = { events += "stopForegroundRemove" },
            stopService = { events += "stopService" },
        )

        assertEquals(
            listOf(
                "stopCrossfade",
                "abandonAudioFocus",
                "stopForegroundRemove",
                "stopService",
            ),
            events,
        )
    }

    @Test
    fun `task removed handles already paused empty player safely`() {
        val player = mockk<Player>(relaxed = true).apply {
            every { playWhenReady } returns false
            every { isPlaying } returns false
            every { mediaItemCount } returns 0
            every { playbackState } returns Player.STATE_IDLE
        }
        var crossfadeStopped = false
        var focusAbandoned = false
        var foregroundRemoved = false
        var serviceStopped = false

        MoodPlaybackService.performTaskRemovedShutdown(
            activePlayer = player,
            sessionPlayer = null,
            stopCrossfadeAndReleaseSpare = { crossfadeStopped = true },
            abandonAudioFocus = { focusAbandoned = true },
            stopForegroundAndRemoveNotification = { foregroundRemoved = true },
            stopService = { serviceStopped = true },
        )

        verifyOrder {
            player.setPlayWhenReady(false)
            player.pause()
            player.stop()
            player.clearMediaItems()
        }
        assertTrue(crossfadeStopped)
        assertTrue(focusAbandoned)
        assertTrue(foregroundRemoved)
        assertTrue(serviceStopped)
    }

    @Test
    fun `task removed still tears down focus notification and service if player throws`() {
        val player = mockk<Player>(relaxed = true).apply {
            every { playWhenReady } returns true
            every { isPlaying } returns true
            every { mediaItemCount } returns 1
            every { pause() } throws IllegalStateException("already released")
        }
        var focusAbandoned = false
        var foregroundRemoved = false
        var serviceStopped = false

        MoodPlaybackService.performTaskRemovedShutdown(
            activePlayer = player,
            sessionPlayer = null,
            stopCrossfadeAndReleaseSpare = {},
            abandonAudioFocus = { focusAbandoned = true },
            stopForegroundAndRemoveNotification = { foregroundRemoved = true },
            stopService = { serviceStopped = true },
        )

        verify(exactly = 1) { player.setPlayWhenReady(false) }
        verify(exactly = 1) { player.stop() }
        verify(exactly = 1) { player.clearMediaItems() }
        assertTrue(focusAbandoned)
        assertTrue(foregroundRemoved)
        assertTrue(serviceStopped)
    }

    @Test
    fun `service onTaskRemoved detaches foreground notification and stops itself`() {
        val service = Robolectric.buildService(MoodPlaybackService::class.java).get()

        service.onTaskRemoved(Intent(Intent.ACTION_MAIN))

        val shadowService = Shadows.shadowOf(service)
        assertTrue(shadowService.isForegroundStopped)
        assertTrue(shadowService.notificationShouldRemoved)
        assertTrue(shadowService.isStoppedBySelf)
    }

    @Test
    fun `launchFutureResult completes on success maps errors handles cancellation and never hangs on cancelled scope`() {
        val activeScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val okFuture = MoodPlaybackService.launchFutureResult(
                scope = activeScope,
                context = Dispatchers.Unconfined,
            ) { "ok" }
            assertEquals("ok", okFuture.get())

            val mappedErrorFuture = MoodPlaybackService.launchFutureResult(
                scope = activeScope,
                context = Dispatchers.Unconfined,
                onError = { "fallback:${it.message}" },
            ) {
                throw IllegalStateException("io-boom")
            }
            assertEquals("fallback:io-boom", mappedErrorFuture.get())

            val unmappedErrorFuture = MoodPlaybackService.launchFutureResult<String>(
                scope = activeScope,
                context = Dispatchers.Unconfined,
            ) {
                throw IllegalStateException("fatal-boom")
            }
            assertTrue(unmappedErrorFuture.isDone)
            assertFalse(unmappedErrorFuture.isCancelled)
            try {
                unmappedErrorFuture.get()
                fail("Expected ExecutionException")
            } catch (expected: ExecutionException) {
                assertTrue(expected.cause is IllegalStateException)
                assertEquals("fatal-boom", expected.cause?.message)
            }

            val cancelledFuture = MoodPlaybackService.launchFutureResult<String>(
                scope = activeScope,
                context = Dispatchers.Unconfined,
            ) {
                throw CancellationException("cancelled")
            }
            assertTrue(cancelledFuture.isDone)
            assertTrue(cancelledFuture.isCancelled)
        } finally {
            activeScope.cancel()
        }

        val cancelledScopeFuture = MoodPlaybackService.launchFutureResult(
            scope = activeScope,
            context = Dispatchers.Unconfined,
        ) { "never-runs" }
        assertTrue(cancelledScopeFuture.isDone)
        assertTrue(cancelledScopeFuture.isCancelled)
    }
}
