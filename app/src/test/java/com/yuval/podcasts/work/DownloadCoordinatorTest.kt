package com.yuval.podcasts.work

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DownloadCoordinatorTest {

    @Test
    fun withDownloadsPaused_tracksReferenceCountAndResumesAwaitersOnCompletion() = runTest {
        val coordinator = DownloadCoordinator()
        assertFalse(coordinator.isPausedForImport)

        val waiterStarted = CompletableDeferred<Unit>()
        val unpausedSignal = CompletableDeferred<Unit>()
        lateinit var waiter: Job

        coordinator.withDownloadsPaused {
            assertTrue(coordinator.isPausedForImport)

            waiter = launch(start = CoroutineStart.UNDISPATCHED) {
                waiterStarted.complete(Unit)
                coordinator.awaitUnpaused()
                unpausedSignal.complete(Unit)
            }
            waiterStarted.await()

            // Nested pause keeps downloads paused until both scopes exit
            coordinator.withDownloadsPaused {
                assertTrue(coordinator.isPausedForImport)
            }
            assertTrue(coordinator.isPausedForImport)
            assertFalse(unpausedSignal.isCompleted)
        }

        assertFalse(coordinator.isPausedForImport)
        waiter.join()
        assertTrue(unpausedSignal.isCompleted)
    }

    @Test
    fun withDownloadsPaused_resumesOnThrownException() = runTest {
        val coordinator = DownloadCoordinator()

        try {
            coordinator.withDownloadsPaused {
                assertTrue(coordinator.isPausedForImport)
                throw IllegalStateException("boom")
            }
            fail("Expected IllegalStateException to be thrown")
        } catch (_: IllegalStateException) {
            // expected
        }

        assertFalse(coordinator.isPausedForImport)
        coordinator.awaitUnpaused()
    }

    @Test
    fun withDownloadsPaused_resumesOnCancellationException() = runTest {
        val coordinator = DownloadCoordinator()
        val entered = CompletableDeferred<Unit>()
        val job = launch {
            coordinator.withDownloadsPaused {
                entered.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
        }

        entered.await()
        assertTrue(coordinator.isPausedForImport)
        job.cancelAndJoin()

        assertFalse(coordinator.isPausedForImport)
        coordinator.awaitUnpaused()
    }

    @Test
    fun cancelEpisode_cancelsOnlyTargetJobAndLeavesSiblingsActive() = runTest {
        val coordinator = DownloadCoordinator()
        val job1 = Job()
        val job2 = Job()

        coordinator.registerJob("ep1", job1)
        coordinator.registerJob("ep2", job2)

        coordinator.cancelEpisode("ep1")

        assertTrue(job1.isCancelled)
        assertFalse(job2.isCancelled)

        coordinator.unregisterJob("ep2", job2)
        job2.cancelAndJoin()
    }

    @Test
    fun unregisterJob_doesNotRemoveNewerRegisteredJob() = runTest {
        val coordinator = DownloadCoordinator()
        val oldJob = Job()
        val newJob = Job()

        coordinator.registerJob("ep1", oldJob)
        coordinator.registerJob("ep1", newJob)
        coordinator.unregisterJob("ep1", oldJob)

        coordinator.cancelEpisode("ep1")

        assertFalse(oldJob.isCancelled)
        assertTrue(newJob.isCancelled)
    }

    @Test
    fun requestDrain_andConsumeDrainRequest_resetsFlagAtomically() {
        val coordinator = DownloadCoordinator()
        assertFalse(coordinator.consumeDrainRequest())

        coordinator.requestDrain()
        assertTrue(coordinator.consumeDrainRequest())
        assertFalse(coordinator.consumeDrainRequest())
    }

    @Test
    fun requestDrain_andSignalWake_resumeAwaitWake() = runTest {
        val coordinator = DownloadCoordinator()
        val woke1 = CompletableDeferred<Unit>()
        val waiter1 = launch(start = CoroutineStart.UNDISPATCHED) {
            coordinator.awaitWake()
            woke1.complete(Unit)
        }
        assertFalse(woke1.isCompleted)
        coordinator.requestDrain()
        waiter1.join()
        assertTrue(woke1.isCompleted)
        assertTrue(coordinator.consumeDrainRequest())

        val woke2 = CompletableDeferred<Unit>()
        val waiter2 = launch(start = CoroutineStart.UNDISPATCHED) {
            coordinator.awaitWake()
            woke2.complete(Unit)
        }
        assertFalse(woke2.isCompleted)
        coordinator.signalWake()
        waiter2.join()
        assertTrue(woke2.isCompleted)
    }

    @Test
    fun clearPendingWake_discardsBufferedSignalUntilNextWake() = runTest {
        val coordinator = DownloadCoordinator()
        coordinator.signalWake()
        coordinator.clearPendingWake()

        val woke = CompletableDeferred<Unit>()
        val waiter = launch(start = CoroutineStart.UNDISPATCHED) {
            coordinator.awaitWake()
            woke.complete(Unit)
        }
        assertFalse("Buffered wake signal must be discarded by clearPendingWake", woke.isCompleted)

        coordinator.signalWake()
        waiter.join()
        assertTrue(woke.isCompleted)
    }

    @Test
    fun drainStateMachine_signalsSingleFollowUpAfterExitAndResetsOnEnterDrain() {
        val coordinator = DownloadCoordinator()

        // IDLE -> initial enqueue keeps KEEP
        assertFalse(coordinator.requestDrain())
        assertTrue(coordinator.consumeDrainRequest())

        // DRAINING -> enqueue while draining keeps KEEP; tryExitDrain stays inside if requested
        coordinator.enterDrain()
        assertFalse(coordinator.requestDrain())
        assertFalse(coordinator.tryExitDrain())
        assertTrue(coordinator.tryExitDrain())

        // EXITING -> first requestDrain asks for APPEND_OR_REPLACE, subsequent ones keep KEEP
        assertTrue(coordinator.requestDrain())
        assertFalse(coordinator.requestDrain())

        // Next worker entering drain loop resets EXITING/followUpEnqueued state, and exitDrain transitions cleanly
        coordinator.enterDrain()
        assertFalse(coordinator.requestDrain())
        coordinator.exitDrain()
        assertTrue(coordinator.requestDrain())
    }
}
