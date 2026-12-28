package com.ray.flowmeter.familysync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

class FamilyUsageSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val repository = FamilySyncGraph.getRepository(applicationContext)
        val throttled = inputData.getBoolean(KEY_THROTTLED, false)
        val minIntervalMs = inputData.getLong(
            KEY_MIN_INTERVAL_MS,
            FamilySyncRepository.FOREGROUND_STALE_INTERVAL_MS,
        )

        val outcome = if (throttled) {
            repository.syncIfStale(minIntervalMs = minIntervalMs)
        } else {
            repository.syncNow(bypassEnabledCheck = false)
        }

        return mapOutcomeToWorkerResult(outcome, runAttemptCount)
    }

    companion object {
        const val KEY_THROTTLED = "throttled"
        const val KEY_MIN_INTERVAL_MS = "min_interval_ms"
        const val MAX_RETRY_ATTEMPTS = 4

        fun mapOutcomeToWorkerResult(
            outcome: SyncOutcome,
            runAttemptCount: Int,
        ): Result = when (outcome) {
            is SyncOutcome.Success,
            SyncOutcome.Disabled,
            SyncOutcome.NotConfigured,
            SyncOutcome.Throttled -> Result.success()

            is SyncOutcome.PermanentFailure -> Result.failure()

            is SyncOutcome.TransientFailure -> {
                if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
                    Result.retry()
                } else {
                    Result.failure()
                }
            }
        }
    }
}
