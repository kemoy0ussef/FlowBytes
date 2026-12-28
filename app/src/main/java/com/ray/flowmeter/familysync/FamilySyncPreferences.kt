package com.ray.flowmeter.familysync

import android.content.Context
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.ray.flowmeter.BuildConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import java.util.Locale
import java.util.UUID

private val Context.familySyncDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "family_sync_preferences"
)

data class FamilySyncPreferencesState(
    val syncEnabled: Boolean,
    val menuUnlocked: Boolean,
    val deviceId: String,
    val deviceName: String,
    val supabaseUrlOverride: String,
    val apiKeyOverride: String,
    val familySecretOverride: String,
    val lastSuccessfulSyncEpochMs: Long,
    val lastAttemptEpochMs: Long,
    val lastSyncStatus: String,
    val lastSyncError: String,
    val lastDaysSynced: Int,
)

class FamilySyncPreferences(private val context: Context) {

    private object Keys {
        val SYNC_ENABLED = booleanPreferencesKey("sync_enabled")
        val MENU_UNLOCKED = booleanPreferencesKey("family_sync_menu_unlocked")
        val DEVICE_ID = stringPreferencesKey("device_id")
        val DEVICE_NAME = stringPreferencesKey("device_name")
        val SUPABASE_URL_OVERRIDE = stringPreferencesKey("supabase_url_override")
        val API_KEY_OVERRIDE = stringPreferencesKey("api_key_override")
        val FAMILY_SECRET_OVERRIDE = stringPreferencesKey("family_secret_override")
        val LAST_SUCCESSFUL_SYNC_EPOCH_MS = longPreferencesKey("last_successful_sync_epoch_ms")
        val LAST_ATTEMPT_EPOCH_MS = longPreferencesKey("last_attempt_epoch_ms")
        val LAST_SYNC_STATUS = stringPreferencesKey("last_sync_status")
        val LAST_SYNC_ERROR = stringPreferencesKey("last_sync_error")
        val LAST_DAYS_SYNCED = intPreferencesKey("last_days_synced")
    }

    private val rawPrefs: Flow<Preferences> = context.familySyncDataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }

    val stateFlow: Flow<FamilySyncPreferencesState> = rawPrefs
        .map { prefs -> prefs.toState() }
        .distinctUntilChanged()

    suspend fun getState(): FamilySyncPreferencesState = stateFlow.first()

    suspend fun getOrCreateDeviceId(): String {
        val existing = rawPrefs.first()[Keys.DEVICE_ID]
        if (!existing.isNullOrBlank()) return existing

        var resolvedId = ""
        context.familySyncDataStore.edit { prefs ->
            val current = prefs[Keys.DEVICE_ID]
            resolvedId = if (!current.isNullOrBlank()) {
                current
            } else {
                UUID.randomUUID().toString().also { prefs[Keys.DEVICE_ID] = it }
            }
        }
        return resolvedId
    }

    suspend fun setSyncEnabled(enabled: Boolean) {
        context.familySyncDataStore.edit { prefs ->
            prefs[Keys.SYNC_ENABLED] = enabled
        }
    }

    suspend fun setMenuUnlocked(unlocked: Boolean) {
        context.familySyncDataStore.edit { prefs ->
            prefs[Keys.MENU_UNLOCKED] = unlocked
        }
    }

    suspend fun setDeviceName(name: String) {
        val sanitized = sanitizeDeviceName(name)
        context.familySyncDataStore.edit { prefs ->
            prefs[Keys.DEVICE_NAME] = sanitized
        }
    }

    suspend fun saveServerOverrides(
        supabaseUrl: String,
        apiKey: String,
        familySecret: String,
    ) {
        val normalizedUrl = normalizeSupabaseUrl(supabaseUrl)
        require(!isPostgresConnectionString(normalizedUrl)) {
            "PostgreSQL connection strings cannot be stored in the app. Use the HTTPS Supabase URL."
        }
        context.familySyncDataStore.edit { prefs ->
            prefs[Keys.SUPABASE_URL_OVERRIDE] = normalizedUrl
            prefs[Keys.API_KEY_OVERRIDE] = apiKey.trim()
            prefs[Keys.FAMILY_SECRET_OVERRIDE] = familySecret.trim()
        }
    }

    suspend fun clearServerOverrides() {
        context.familySyncDataStore.edit { prefs ->
            prefs.remove(Keys.SUPABASE_URL_OVERRIDE)
            prefs.remove(Keys.API_KEY_OVERRIDE)
            prefs.remove(Keys.FAMILY_SECRET_OVERRIDE)
        }
    }

    suspend fun recordSyncResult(
        attemptEpochMs: Long,
        status: String,
        error: String = "",
        daysSynced: Int? = null,
        successfulSyncEpochMs: Long? = null,
    ) {
        context.familySyncDataStore.edit { prefs ->
            prefs[Keys.LAST_ATTEMPT_EPOCH_MS] = attemptEpochMs
            prefs[Keys.LAST_SYNC_STATUS] = status
            prefs[Keys.LAST_SYNC_ERROR] = error
            if (daysSynced != null) {
                prefs[Keys.LAST_DAYS_SYNCED] = daysSynced
            }
            if (successfulSyncEpochMs != null) {
                prefs[Keys.LAST_SUCCESSFUL_SYNC_EPOCH_MS] = successfulSyncEpochMs
            }
        }
    }

    fun resolveEffectiveConfig(state: FamilySyncPreferencesState): EffectiveFamilySyncConfig {
        val urlOverride = normalizeSupabaseUrl(state.supabaseUrlOverride)
        val keyOverride = state.apiKeyOverride.trim()
        val secretOverride = state.familySecretOverride.trim()

        val usingOverrides = urlOverride.isNotEmpty() || keyOverride.isNotEmpty() || secretOverride.isNotEmpty()

        val effectiveUrl = urlOverride.ifEmpty { normalizeSupabaseUrl(BuildConfig.FAMILY_SYNC_SUPABASE_URL) }
        val effectiveKey = keyOverride.ifEmpty { BuildConfig.FAMILY_SYNC_API_KEY.trim() }
        val effectiveSecret = secretOverride.ifEmpty { BuildConfig.FAMILY_SYNC_SECRET.trim() }

        return EffectiveFamilySyncConfig(
            supabaseUrl = effectiveUrl,
            apiKey = effectiveKey,
            familySecret = effectiveSecret,
            homeGateway = BuildConfig.FAMILY_SYNC_HOME_GATEWAY.trim(),
            homeDnsPrefix = BuildConfig.FAMILY_SYNC_HOME_DNS_PREFIX.trim(),
            usingCustomOverrides = usingOverrides,
        )
    }

    private fun Preferences.toState(): FamilySyncPreferencesState {
        val defaultEnabled = hasDefaultBuildConfigCredentials()
        return FamilySyncPreferencesState(
            syncEnabled = this[Keys.SYNC_ENABLED] ?: defaultEnabled,
            menuUnlocked = this[Keys.MENU_UNLOCKED] ?: false,
            deviceId = this[Keys.DEVICE_ID].orEmpty(),
            deviceName = sanitizeDeviceName(this[Keys.DEVICE_NAME] ?: defaultDeviceModelName()),
            supabaseUrlOverride = this[Keys.SUPABASE_URL_OVERRIDE].orEmpty(),
            apiKeyOverride = this[Keys.API_KEY_OVERRIDE].orEmpty(),
            familySecretOverride = this[Keys.FAMILY_SECRET_OVERRIDE].orEmpty(),
            lastSuccessfulSyncEpochMs = this[Keys.LAST_SUCCESSFUL_SYNC_EPOCH_MS] ?: 0L,
            lastAttemptEpochMs = this[Keys.LAST_ATTEMPT_EPOCH_MS] ?: 0L,
            lastSyncStatus = this[Keys.LAST_SYNC_STATUS] ?: FamilySyncStatus.NEVER,
            lastSyncError = this[Keys.LAST_SYNC_ERROR].orEmpty(),
            lastDaysSynced = this[Keys.LAST_DAYS_SYNCED] ?: 0,
        )
    }

    companion object {
        fun hasDefaultBuildConfigCredentials(): Boolean =
            BuildConfig.FAMILY_SYNC_SUPABASE_URL.isNotBlank() &&
                BuildConfig.FAMILY_SYNC_API_KEY.isNotBlank() &&
                BuildConfig.FAMILY_SYNC_SECRET.isNotBlank()

        fun sanitizeDeviceName(raw: String?): String =
            (raw ?: "").trim().ifEmpty { "Android Device" }.take(80)

        fun defaultDeviceModelName(
            manufacturer: String = Build.MANUFACTURER.orEmpty(),
            model: String = Build.MODEL.orEmpty(),
        ): String {
            val cleanMfg = manufacturer.trim()
            val cleanModel = model.trim()
            val combined = when {
                cleanMfg.isEmpty() && cleanModel.isEmpty() -> "Android Device"
                cleanMfg.isEmpty() -> cleanModel
                cleanModel.isEmpty() -> cleanMfg
                cleanModel.startsWith(cleanMfg, ignoreCase = true) -> cleanModel
                else -> {
                    val titledMfg = cleanMfg.replaceFirstChar {
                        if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString()
                    }
                    "$titledMfg $cleanModel"
                }
            }
            return sanitizeDeviceName(combined)
        }

        fun normalizeSupabaseUrl(url: String): String =
            url.trim().trimEnd('/')

        fun isPostgresConnectionString(url: String): Boolean {
            val lower = url.trim().lowercase(Locale.US)
            return lower.startsWith("postgresql://") || lower.startsWith("postgres://")
        }
    }
}
