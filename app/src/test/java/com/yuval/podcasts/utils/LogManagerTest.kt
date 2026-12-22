package com.yuval.podcasts.utils

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
class LogManagerTest {

    private lateinit var context: Context

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "logs").deleteRecursively()
    }

    @Test
    fun exportLogsToStream_flushesPendingEntriesImmediately() {
        val logManager = LogManager(context)
        val note = "immediate-export-${System.nanoTime()}"

        logManager.i("TestTag", note)

        val out = ByteArrayOutputStream()
        logManager.exportLogsToStream(out)
        val exported = out.toString("UTF-8")

        assertTrue("Exported logs should contain newly logged entry immediately", exported.contains(note))
        val lines = exported.lines().filter { it.isNotBlank() }
        lines.forEach { line ->
            Json.decodeFromString<LogEntry>(line)
        }
    }

    @Test
    fun log_doesNotBlockWhileExportHoldsFileLock() {
        val logManager = LogManager(context)
        logManager.i("TestTag", "seed-entry")

        val exportHoldingFileLock = CountDownLatch(1)
        val allowExportToFinish = CountDownLatch(1)
        val concurrentLogFinished = CountDownLatch(1)

        val blockingStream = object : OutputStream() {
            override fun write(b: Int) {
                exportHoldingFileLock.countDown()
                allowExportToFinish.await(5, TimeUnit.SECONDS)
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                exportHoldingFileLock.countDown()
                allowExportToFinish.await(5, TimeUnit.SECONDS)
            }
        }

        val exportThread = thread {
            logManager.exportLogsToStream(blockingStream)
        }

        assertTrue("Export should acquire file lock and begin writing", exportHoldingFileLock.await(5, TimeUnit.SECONDS))

        val logThread = thread {
            logManager.i("TestTag", "concurrent-non-blocking-entry")
            concurrentLogFinished.countDown()
        }

        val completedWithoutBlocking = concurrentLogFinished.await(1, TimeUnit.SECONDS)
        allowExportToFinish.countDown()
        exportThread.join(5_000)
        logThread.join(5_000)

        assertTrue("log() must not block while file I/O holds fileLock", completedWithoutBlocking)

        val verifyOut = ByteArrayOutputStream()
        logManager.exportLogsToStream(verifyOut)
        assertTrue(
            "Concurrently logged entry must be persisted after export completes",
            verifyOut.toString("UTF-8").contains("concurrent-non-blocking-entry")
        )
    }

    @Test
    fun log_concurrentCalls_preserveMonotonicTimestampOrder() {
        val logManager = LogManager(context)
        val t0 = Instant.parse("2026-12-20T12:00:00.000Z")
        val callCounter = AtomicInteger(0)
        val thread1EnteredClock = CountDownLatch(1)
        val thread2Finished = CountDownLatch(1)

        logManager.clock = {
            if (callCounter.incrementAndGet() == 1) {
                thread1EnteredClock.countDown()
                thread2Finished.await(150, TimeUnit.MILLISECONDS)
                t0
            } else {
                t0.plusMillis(10)
            }
        }

        val t1 = thread {
            logManager.i("Test", "first")
        }

        assertTrue("Thread 1 should enter clock()", thread1EnteredClock.await(5, TimeUnit.SECONDS))

        val t2 = thread {
            logManager.i("Test", "second")
            thread2Finished.countDown()
        }

        t1.join(5_000)
        t2.join(5_000)

        val out = ByteArrayOutputStream()
        logManager.exportLogsToStream(out)
        val entries = out.toString("UTF-8")
            .lines()
            .filter { it.isNotBlank() }
            .map { Json.decodeFromString<LogEntry>(it) }

        assertEquals(2, entries.size)
        assertTrue(
            "Log timestamps must be monotonically non-decreasing, got ${entries[0].timestamp} then ${entries[1].timestamp}",
            entries[0].timestamp <= entries[1].timestamp
        )
    }

    @Test
    fun constructor_doesNotCreateLogDirectoryOnDisk() {
        val logDir = File(context.filesDir, "logs")
        assertTrue("Log directory should not exist before creating LogManager", !logDir.exists())

        val logManager = LogManager(context)
        assertTrue("LogManager constructor must not eagerly create logs directory", !logDir.exists())

        logManager.i("TestTag", "deferred-dir-entry")
        val out = ByteArrayOutputStream()
        logManager.exportLogsToStream(out)
        assertTrue("Log directory should be created when flushing logs", logDir.exists())
        assertTrue("Exported output should contain logged entry", out.toString("UTF-8").contains("deferred-dir-entry"))
    }
}
