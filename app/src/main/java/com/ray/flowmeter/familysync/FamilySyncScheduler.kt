package com.ray.flowmeter.familysync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

object FamilySyncScheduler {
    const val PERIODIC_WORK_NAME = "family_usage_periodic_sync"
    const val CATCHUP_WORK_NAME = "family_usage_catchup_sync"

    private const val REPEAT_INTERVAL_HOURS = 2L
    private const val FLEX_INTERVAL_MINUTES = 30L
    private const val INITIAL_BACKOFF_MINUTES = 15L

    private fun connectedConstraints(): Constraints = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    fun schedulePeriodic(
        context: Context,
        replaceExisting: Boolean = false,
    ) {
        val workManager = WorkManager.getInstance(context.applicationContext)
        val request = PeriodicWorkRequestBuilder<FamilyUsageSyncWorker>(
            REPEAT_INTERVAL_HOURS,
            TimeUnit.HOURS,
            FLEX_INTERVAL_MINUTES,
            TimeUnit.MINUTES,
        )
            .setConstraints(connectedConstraints())
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                INITIAL_BACKOFF_MINUTES,
                TimeUnit.MINUTES,
            )
            .build()

        workManager.enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            if (replaceExisting) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    fun cancelPeriodic(context: Context) {
        val workManager = WorkManager.getInstance(context.applicationContext)
        workManager.cancelUniqueWork(PERIODIC_WORK_NAME)
        workManager.cancelUniqueWork(CATCHUP_WORK_NAME)
    }

    fun enqueueThrottledCatchUp(
        context: Context,
        minIntervalMs: Long = FamilySyncRepository.FOREGROUND_STALE_INTERVAL_MS,
    ) {
        val workManager = WorkManager.getInstance(context.applicationContext)
        val request = OneTimeWorkRequestBuilder<FamilyUsageSyncWorker>()
            .setConstraints(connectedConstraints())
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                INITIAL_BACKOFF_MINUTES,
                TimeUnit.MINUTES,
            )
            .setInputData(
                workDataOf(
                    FamilyUsageSyncWorker.KEY_THROTTLED to true,
                    FamilyUsageSyncWorker.KEY_MIN_INTERVAL_MS to minIntervalMs,
                )
            )
            .build()

        workManager.enqueueUniqueWork(
            CATCHUP_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request,
        )
    }

    suspend fun syncSchedulingWithPreferences(context: Context, triggerCatchUp: Boolean = false) {
        val appContext = context.applicationContext
        val repository = FamilySyncGraph.getRepository(appContext)
        val prefs = FamilySyncPreferences(appContext)
        val state = prefs.getState()
        repository.ensureDeviceId()

        if (state.syncEnabled) {
            schedulePeriodic(appContext, replaceExisting = false)
            if (triggerCatchUp) {
                enqueueThrottledCatchUp(appContext)
            }
        } else {
            cancelPeriodic(appContext)
        }
    }
}
