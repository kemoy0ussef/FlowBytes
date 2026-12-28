package com.ray.flowmeter.familysync

import android.content.Context
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class FamilySyncRepository(
    private val preferences: FamilySyncPreferences,
    private val collector: UsageSnapshotCollector,
    private val client: SupabaseSyncClient,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
) {
    private val syncMutex = Mutex()

    val stateFlow: Flow<FamilySyncPreferencesState> = preferences.stateFlow

    fun hasUsageAccess(): Boolean = collector.hasUsageAccess()

    fun isBatteryUnrestricted(): Boolean = collector.isBatteryUnrestricted()

    fun resolveEffectiveConfig(state: FamilySyncPreferencesState): EffectiveFamilySyncConfig =
        preferences.resolveEffectiveConfig(state)

    suspend fun ensureDeviceId(): String = preferences.getOrCreateDeviceId()

    suspend fun setSyncEnabled(enabled: Boolean) {
        preferences.setSyncEnabled(enabled)
    }

    suspend fun setMenuUnlocked(unlocked: Boolean) {
        preferences.setMenuUnlocked(unlocked)
    }

    suspend fun setDeviceName(name: String) {
        preferences.setDeviceName(name)
    }

    suspend fun saveServerOverrides(supabaseUrl: String, apiKey: String, familySecret: String) {
        preferences.saveServerOverrides(supabaseUrl, apiKey, familySecret)
    }

    suspend fun clearServerOverrides() {
        preferences.clearServerOverrides()
    }

    suspend fun testConnection(): PingOutcome {
        val state = preferences.getState()
        val config = preferences.resolveEffectiveConfig(state)
        return client.pingSync(config)
    }

    suspend fun syncIfStale(
        minIntervalMs: Long,
        minErrorCooldownMs: Long = DEFAULT_ERROR_COOLDOWN_MS,
    ): SyncOutcome {
        val initialState = preferences.getState()
        val quickGate = evaluateStaleGate(initialState, minIntervalMs, minErrorCooldownMs)
        if (quickGate != null) return quickGate

        return syncMutex.withLock {
            val freshState = preferences.getState()
            val lockedGate = evaluateStaleGate(freshState, minIntervalMs, minErrorCooldownMs)
            if (lockedGate != null) return@withLock lockedGate

            executeSyncLocked(freshState, bypassEnabledCheck = false)
        }
    }

    suspend fun syncNow(bypassEnabledCheck: Boolean = false): SyncOutcome {
        return syncMutex.withLock {
            val state = preferences.getState()
            executeSyncLocked(state, bypassEnabledCheck = bypassEnabledCheck)
        }
    }

    private fun evaluateStaleGate(
        state: FamilySyncPreferencesState,
        minIntervalMs: Long,
        minErrorCooldownMs: Long,
    ): SyncOutcome? {
        if (!state.syncEnabled) return SyncOutcome.Disabled
        val config = preferences.resolveEffectiveConfig(state)
        if (!config.isConfigured()) return SyncOutcome.NotConfigured

        val now = clockMillis()
        val needsFullResyncAfterPermissionGrant =
            state.lastSyncStatus == FamilySyncStatus.HEARTBEAT_ONLY && collector.hasUsageAccess()

        if (!needsFullResyncAfterPermissionGrant &&
            state.lastSuccessfulSyncEpochMs > 0L &&
            (now - state.lastSuccessfulSyncEpochMs) < minIntervalMs
        ) {
            return SyncOutcome.Throttled
        }

        if (state.lastSyncStatus == FamilySyncStatus.ERROR &&
            state.lastAttemptEpochMs > 0L &&
            (now - state.lastAttemptEpochMs) < minErrorCooldownMs
        ) {
            return SyncOutcome.Throttled
        }

        return null
    }

    private suspend fun executeSyncLocked(
        state: FamilySyncPreferencesState,
        bypassEnabledCheck: Boolean,
    ): SyncOutcome {
        if (!bypassEnabledCheck && !state.syncEnabled) {
            return SyncOutcome.Disabled
        }

        val now = clockMillis()
        val config = preferences.resolveEffectiveConfig(state)
        if (!config.isConfigured()) {
            preferences.recordSyncResult(
                attemptEpochMs = now,
                status = FamilySyncStatus.NOT_CONFIGURED,
                error = "Supabase URL, API key, or Family Secret is not configured.",
            )
            return SyncOutcome.NotConfigured
        }

        val deviceId = preferences.getOrCreateDeviceId()
        val payload = try {
            collector.collect(
                deviceId = deviceId,
                deviceName = state.deviceName,
                config = config,
            )
        } catch (e: Exception) {
            val message = "Failed to collect usage stats: ${e.message ?: e.javaClass.simpleName}"
            preferences.recordSyncResult(
                attemptEpochMs = now,
                status = FamilySyncStatus.ERROR,
                error = message,
            )
            return SyncOutcome.TransientFailure(httpCode = null, message = message)
        }

        val outcome = client.syncDeviceUsage(config, payload)
        when (outcome) {
            is SyncOutcome.Success -> {
                val status = if (outcome.heartbeatOnly) {
                    FamilySyncStatus.HEARTBEAT_ONLY
                } else {
                    FamilySyncStatus.SUCCESS
                }
                preferences.recordSyncResult(
                    attemptEpochMs = now,
                    status = status,
                    error = "",
                    daysSynced = outcome.daysProcessed,
                    successfulSyncEpochMs = now,
                )
            }
            SyncOutcome.NotConfigured -> {
                preferences.recordSyncResult(
                    attemptEpochMs = now,
                    status = FamilySyncStatus.NOT_CONFIGURED,
                    error = "Supabase URL, API key, or Family Secret is not configured.",
                )
            }
            is SyncOutcome.PermanentFailure -> {
                preferences.recordSyncResult(
                    attemptEpochMs = now,
                    status = FamilySyncStatus.ERROR,
                    error = outcome.message,
                )
            }
            is SyncOutcome.TransientFailure -> {
                preferences.recordSyncResult(
                    attemptEpochMs = now,
                    status = FamilySyncStatus.ERROR,
                    error = outcome.message,
                )
            }
            SyncOutcome.Disabled, SyncOutcome.Throttled -> Unit
        }
        return outcome
    }

    companion object {
        const val DEFAULT_ERROR_COOLDOWN_MS = 15 * 60 * 1000L
        const val SERVICE_STALE_INTERVAL_MS = 2 * 60 * 60 * 1000L
        const val FOREGROUND_STALE_INTERVAL_MS = 30 * 60 * 1000L

        fun create(context: Context): FamilySyncRepository {
            val appContext = context.applicationContext
            val preferences = FamilySyncPreferences(appContext)
            val collector = UsageSnapshotCollector(
                usageSource = AndroidPlatformUsageSource(appContext),
                uidLookup = AndroidUidPackageLookup(appContext.packageManager),
            )
            val client = SupabaseSyncClient()
            return FamilySyncRepository(
                preferences = preferences,
                collector = collector,
                client = client,
            )
        }
    }
}
