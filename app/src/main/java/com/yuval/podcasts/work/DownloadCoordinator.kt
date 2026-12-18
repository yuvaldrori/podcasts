package com.yuval.podcasts.work

import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coordinates single-episode cancellation, queue drain signaling, and OPML-import pause/resume
 * across the single queue-draining [DownloadWorker] and repository/use-case callers.
 */
@Singleton
open class DownloadCoordinator @Inject constructor() {

    private enum class DrainState { IDLE, DRAINING, EXITING }

    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val pauseCount = MutableStateFlow(0)
    private val drainLock = Any()
    private var drainState = DrainState.IDLE
    private var drainRequested = false
    private var followUpEnqueued = false
    private val wakeSignals = Channel<Unit>(Channel.CONFLATED)

    val isPausedForImport: Boolean
        get() = pauseCount.value > 0

    open fun registerJob(episodeId: String, job: Job) {
        activeJobs[episodeId] = job
    }

    fun unregisterJob(episodeId: String, job: Job) {
        activeJobs.remove(episodeId, job)
    }

    fun cancelEpisode(episodeId: String) {
        activeJobs.remove(episodeId)?.cancel()
    }

    fun enterDrain() {
        synchronized(drainLock) {
            drainState = DrainState.DRAINING
            drainRequested = false
            followUpEnqueued = false
        }
    }

    fun tryExitDrain(): Boolean = synchronized(drainLock) {
        if (drainRequested) {
            drainRequested = false
            false
        } else {
            drainState = DrainState.EXITING
            followUpEnqueued = false
            true
        }
    }

    fun exitDrain() {
        synchronized(drainLock) {
            if (drainState == DrainState.DRAINING) {
                drainState = DrainState.EXITING
                followUpEnqueued = false
            }
        }
    }

    /**
     * Marks a queue drain request and wakes any sleeping drain loop. Returns `true` when the
     * previous worker has already left the active drain loop and no follow-up work has been queued
     * yet, signalling callers to chain a single follow-up worker via `APPEND_OR_REPLACE`.
     */
    fun requestDrain(): Boolean {
        val needsFollowUp = synchronized(drainLock) {
            drainRequested = true
            if (drainState == DrainState.EXITING && !followUpEnqueued) {
                followUpEnqueued = true
                true
            } else {
                false
            }
        }
        wakeSignals.trySend(Unit)
        return needsFollowUp
    }

    fun consumeDrainRequest(): Boolean = synchronized(drainLock) {
        val wasRequested = drainRequested
        drainRequested = false
        wasRequested
    }

    fun signalWake() {
        wakeSignals.trySend(Unit)
    }

    fun clearPendingWake() {
        wakeSignals.tryReceive()
    }

    suspend fun awaitWake() {
        wakeSignals.receive()
    }

    /**
     * Pauses download execution while [block] runs (reference-counted for concurrent callers)
     * and guarantees resumption in a `finally` block even on failure or cancellation.
     */
    suspend fun <T> withDownloadsPaused(block: suspend () -> T): T {
        pauseCount.update { it + 1 }
        return try {
            block()
        } finally {
            pauseCount.update { (it - 1).coerceAtLeast(0) }
        }
    }

    suspend fun awaitUnpaused() {
        pauseCount.first { it == 0 }
    }
}
