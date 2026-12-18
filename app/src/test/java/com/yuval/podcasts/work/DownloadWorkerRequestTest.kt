package com.yuval.podcasts.work

import androidx.work.NetworkType
import androidx.work.OutOfQuotaPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DownloadWorkerRequestTest {

    @Test
    fun createWorkRequest_buildsWithCorrectParameters() {
        val request = DownloadWorker.createWorkRequest(isExpedited = false)

        assertTrue(request.workSpec.input.keyValueMap.isEmpty())

        // Verify Constraints
        val constraints = request.workSpec.constraints
        assertEquals(NetworkType.CONNECTED, constraints.requiredNetworkType)

        // Verify Expedited status (should be false)
        assertTrue(!request.workSpec.expedited)
    }

    @Test
    fun createWorkRequest_withExpeditedTrue_buildsExpeditedRequest() {
        val request = DownloadWorker.createWorkRequest(isExpedited = true)

        assertTrue(request.workSpec.expedited)
        assertEquals(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST, request.workSpec.outOfQuotaPolicy)
    }
}
