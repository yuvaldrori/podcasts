package com.yuval.podcasts.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkerParameters
import com.yuval.podcasts.data.Constants
import com.yuval.podcasts.data.repository.PodcastRepository
import com.yuval.podcasts.utils.LogManager
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit

@HiltWorker
class HardRefreshWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    repository: PodcastRepository,
    logManager: LogManager
) : BaseSyncWorker(
    appContext = appContext,
    workerParams = workerParams,
    repository = repository,
    logManager = logManager,
    forceRefresh = true,
    notificationId = Constants.NOTIFICATION_ID_HARD_REFRESH,
    workerTag = "HardRefreshWorker",
    useForegroundService = false
) {
    companion object {
        fun createPeriodicWorkRequest(): PeriodicWorkRequest {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.UNMETERED)
                .setRequiresCharging(true)
                .build()

            return PeriodicWorkRequestBuilder<HardRefreshWorker>(
                Constants.PERIODIC_HARD_REFRESH_INTERVAL_DAYS,
                TimeUnit.DAYS
            )
                .setConstraints(constraints)
                .setInitialDelay(Constants.PERIODIC_HARD_REFRESH_INTERVAL_DAYS, TimeUnit.DAYS)
                .build()
        }
    }
}
