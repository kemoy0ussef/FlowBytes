package com.ray.flowmeter.familysync

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.Locale

sealed interface VersionTapResult {
    data object AlreadyUnlocked : VersionTapResult
    data object Quiet : VersionTapResult
    data class Countdown(val stepsRemaining: Int) : VersionTapResult
    data object UnlockedNow : VersionTapResult
}

class DeveloperTapUnlockTracker(
    private val requiredTaps: Int = 7,
    private val maxGapMs: Long = 2_000L,
    private val countdownThreshold: Int = 3,
) {
    private var tapCount = 0
    private var lastTapMs = 0L

    fun onTap(nowMs: Long, isAlreadyUnlocked: Boolean): VersionTapResult {
        if (isAlreadyUnlocked) {
            tapCount = 0
            return VersionTapResult.AlreadyUnlocked
        }
        if (lastTapMs == 0L || (nowMs - lastTapMs) > maxGapMs) {
            tapCount = 1
        } else {
            tapCount++
        }
        lastTapMs = nowMs

        if (tapCount >= requiredTaps) {
            tapCount = 0
            lastTapMs = 0L
            return VersionTapResult.UnlockedNow
        }

        val remaining = requiredTaps - tapCount
        return if (tapCount >= countdownThreshold) {
            VersionTapResult.Countdown(remaining)
        } else {
            VersionTapResult.Quiet
        }
    }

    fun reset() {
        tapCount = 0
        lastTapMs = 0L
    }
}

data class FamilySyncUiState(
    val syncEnabled: Boolean = false,
    val menuUnlocked: Boolean = false,
    val deviceId: String = "",
    val deviceName: String = "",
    val supabaseUrlOverride: String = "",
    val apiKeyOverride: String = "",
    val familySecretOverride: String = "",
    val usingCustomOverrides: Boolean = false,
    val isConfigured: Boolean = false,
    val lastSuccessfulSyncEpochMs: Long = 0L,
    val lastAttemptEpochMs: Long = 0L,
    val lastSyncStatus: String = FamilySyncStatus.NEVER,
    val lastSyncError: String = "",
    val lastDaysSynced: Int = 0,
    val usageAccessGranted: Boolean = false,
    val batteryUnrestricted: Boolean = false,
    val isSyncing: Boolean = false,
    val isTestingConnection: Boolean = false,
    val lastConnectionTestResult: String? = null,
    val lastConnectionTestIsError: Boolean = false,
)

class FamilySyncViewModel(
    private val applicationContext: Context,
) : ViewModel() {

    private val repository = FamilySyncGraph.getRepository(applicationContext)
    private val tapUnlockTracker = DeveloperTapUnlockTracker()

    private val _uiState = MutableStateFlow(FamilySyncUiState())
    val uiState: StateFlow<FamilySyncUiState> = _uiState.asStateFlow()

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarEvents: SharedFlow<String> = _snackbarEvents.asSharedFlow()

    init {
        viewModelScope.launch {
            repository.ensureDeviceId()
        }
        refreshPermissions()
        viewModelScope.launch {
            repository.stateFlow.collectLatest { prefsState ->
                val effectiveConfig = repository.resolveEffectiveConfig(prefsState)
                _uiState.value = _uiState.value.copy(
                    syncEnabled = prefsState.syncEnabled,
                    menuUnlocked = prefsState.menuUnlocked,
                    deviceId = prefsState.deviceId,
                    deviceName = prefsState.deviceName,
                    supabaseUrlOverride = prefsState.supabaseUrlOverride,
                    apiKeyOverride = prefsState.apiKeyOverride,
                    familySecretOverride = prefsState.familySecretOverride,
                    usingCustomOverrides = effectiveConfig.usingCustomOverrides,
                    isConfigured = effectiveConfig.isConfigured(),
                    lastSuccessfulSyncEpochMs = prefsState.lastSuccessfulSyncEpochMs,
                    lastAttemptEpochMs = prefsState.lastAttemptEpochMs,
                    lastSyncStatus = prefsState.lastSyncStatus,
                    lastSyncError = prefsState.lastSyncError,
                    lastDaysSynced = prefsState.lastDaysSynced,
                    usageAccessGranted = repository.hasUsageAccess(),
                    batteryUnrestricted = repository.isBatteryUnrestricted(),
                )
            }
        }
    }

    fun refreshPermissions() {
        _uiState.value = _uiState.value.copy(
            usageAccessGranted = repository.hasUsageAccess(),
            batteryUnrestricted = repository.isBatteryUnrestricted(),
        )
    }

    fun onVersionTapped(): VersionTapResult {
        val result = tapUnlockTracker.onTap(
            nowMs = SystemClock.elapsedRealtime(),
            isAlreadyUnlocked = _uiState.value.menuUnlocked,
        )
        if (result is VersionTapResult.UnlockedNow) {
            _uiState.value = _uiState.value.copy(menuUnlocked = true)
            viewModelScope.launch {
                repository.setMenuUnlocked(true)
            }
        }
        return result
    }

    fun hideFromSettings() {
        tapUnlockTracker.reset()
        _uiState.value = _uiState.value.copy(menuUnlocked = false)
        viewModelScope.launch {
            repository.setMenuUnlocked(false)
        }
    }

    fun setSyncEnabled(enabled: Boolean) {
        viewModelScope.launch {
            repository.setSyncEnabled(enabled)
            if (enabled) {
                FamilySyncScheduler.schedulePeriodic(applicationContext, replaceExisting = true)
            } else {
                FamilySyncScheduler.cancelPeriodic(applicationContext)
            }
        }
    }

    fun saveDeviceName(name: String) {
        viewModelScope.launch {
            repository.setDeviceName(name)
            _snackbarEvents.tryEmit("Device name saved")
        }
    }

    fun syncNow() {
        if (_uiState.value.isSyncing) return
        viewModelScope.launch {
            refreshPermissions()
            _uiState.value = _uiState.value.copy(isSyncing = true)
            try {
                val outcome = repository.syncNow(bypassEnabledCheck = true)
                refreshPermissions()
                val msg = when (outcome) {
                    is SyncOutcome.Success -> {
                        if (outcome.heartbeatOnly) {
                            "Heartbeat sent (Usage Access missing)"
                        } else {
                            "Synced ${outcome.daysProcessed} days (Today: ${formatBytesAscii(outcome.todayWifiBytes)} Wi-Fi)"
                        }
                    }
                    SyncOutcome.NotConfigured -> "Configure Supabase URL, API Key, and Family Secret first."
                    is SyncOutcome.PermanentFailure -> "Sync failed: ${outcome.message}"
                    is SyncOutcome.TransientFailure -> "Sync failed (retryable): ${outcome.message}"
                    SyncOutcome.Disabled, SyncOutcome.Throttled -> "Sync skipped"
                }
                _snackbarEvents.tryEmit(msg)
            } finally {
                _uiState.value = _uiState.value.copy(isSyncing = false)
            }
        }
    }

    fun testConnection() {
        if (_uiState.value.isTestingConnection) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isTestingConnection = true)
            try {
                when (val outcome = repository.testConnection()) {
                    is PingOutcome.Success -> {
                        val text = "Connected (${outcome.latencyMs} ms)"
                        _uiState.value = _uiState.value.copy(
                            lastConnectionTestResult = text,
                            lastConnectionTestIsError = false,
                        )
                        _snackbarEvents.tryEmit(text)
                    }
                    PingOutcome.NotConfigured -> {
                        val text = "Missing Supabase URL, API Key, or Family Secret."
                        _uiState.value = _uiState.value.copy(
                            lastConnectionTestResult = text,
                            lastConnectionTestIsError = true,
                        )
                        _snackbarEvents.tryEmit(text)
                    }
                    is PingOutcome.Failure -> {
                        val text = "Connection failed: ${outcome.message}"
                        _uiState.value = _uiState.value.copy(
                            lastConnectionTestResult = text,
                            lastConnectionTestIsError = true,
                        )
                        _snackbarEvents.tryEmit(text)
                    }
                }
            } finally {
                _uiState.value = _uiState.value.copy(isTestingConnection = false)
            }
        }
    }

    fun saveServerOverrides(supabaseUrl: String, apiKey: String, familySecret: String) {
        viewModelScope.launch {
            val trimmedUrl = FamilySyncPreferences.normalizeSupabaseUrl(supabaseUrl)
            if (FamilySyncPreferences.isPostgresConnectionString(trimmedUrl)) {
                _snackbarEvents.tryEmit("PostgreSQL connection strings are not allowed. Use the HTTPS Supabase URL.")
                return@launch
            }
            if (trimmedUrl.isNotEmpty()) {
                when (val validation = SupabaseUrlValidator.validate(trimmedUrl)) {
                    is SupabaseUrlValidator.ValidationResult.Invalid -> {
                        _snackbarEvents.tryEmit(validation.reason)
                        return@launch
                    }
                    is SupabaseUrlValidator.ValidationResult.Valid -> Unit
                }
            }

            repository.saveServerOverrides(trimmedUrl, apiKey, familySecret)
            if (_uiState.value.syncEnabled) {
                FamilySyncScheduler.schedulePeriodic(applicationContext, replaceExisting = true)
            }
            _snackbarEvents.tryEmit("Server settings saved")
        }
    }

    fun resetServerOverrides() {
        viewModelScope.launch {
            repository.clearServerOverrides()
            if (_uiState.value.syncEnabled) {
                FamilySyncScheduler.schedulePeriodic(applicationContext, replaceExisting = true)
            }
            _snackbarEvents.tryEmit("Reset to built-in defaults")
        }
    }

    companion object {
        fun formatBytesAscii(bytes: Long): String {
            val safe = bytes.coerceAtLeast(0L)
            return when {
                safe >= 1_073_741_824L -> String.format(Locale.US, "%.2f GB", safe / 1_073_741_824.0)
                safe >= 1_048_576L -> String.format(Locale.US, "%.1f MB", safe / 1_048_576.0)
                safe >= 1_024L -> String.format(Locale.US, "%.0f KB", safe / 1_024.0)
                else -> "$safe B"
            }
        }
    }
}
