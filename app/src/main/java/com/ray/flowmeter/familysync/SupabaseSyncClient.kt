package com.ray.flowmeter.familysync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

object SupabaseHeaderBuilder {
    fun isLegacyJwt(apiKey: String): Boolean {
        val trimmed = apiKey.trim()
        return trimmed.isNotEmpty() &&
            !trimmed.startsWith("sb_") &&
            trimmed.count { it == '.' } == 2
    }

    fun buildHeaders(apiKey: String): Map<String, String> {
        val trimmed = apiKey.trim()
        val headers = linkedMapOf(
            "apikey" to trimmed,
            "Content-Type" to "application/json",
            "Accept" to "application/json",
        )
        if (isLegacyJwt(trimmed)) {
            headers["Authorization"] = "Bearer $trimmed"
        }
        return headers
    }
}

object SupabaseUrlValidator {
    sealed interface ValidationResult {
        data class Valid(val baseUrl: String) : ValidationResult
        data class Invalid(val reason: String, val isMissing: Boolean = false) : ValidationResult
    }

    fun validate(rawUrl: String): ValidationResult {
        val normalized = FamilySyncPreferences.normalizeSupabaseUrl(rawUrl)
        if (normalized.isEmpty()) {
            return ValidationResult.Invalid("Supabase URL is not configured.", isMissing = true)
        }
        if (FamilySyncPreferences.isPostgresConnectionString(normalized)) {
            return ValidationResult.Invalid("PostgreSQL connection strings are rejected; use the HTTPS Supabase URL.")
        }
        if (!normalized.startsWith("https://", ignoreCase = true)) {
            return ValidationResult.Invalid("Supabase URL must use HTTPS (https://...).")
        }
        val parsed = normalized.toHttpUrlOrNull()
            ?: return ValidationResult.Invalid("Supabase URL is not a valid HTTPS URL.")
        if (!parsed.isHttps) {
            return ValidationResult.Invalid("Supabase URL must use HTTPS.")
        }
        return ValidationResult.Valid(normalized)
    }
}

object HttpErrorClassifier {
    private val permanentHttpCodes = setOf(400, 401, 403, 404, 422)
    private val permanentPostgresCodes = setOf("28000", "42501")

    data class ParsedError(
        val httpCode: Int,
        val postgresCode: String?,
        val message: String,
        val isPermanent: Boolean,
    )

    fun parseError(httpCode: Int, responseBody: String): ParsedError {
        val parsedBody = runCatching {
            if (responseBody.isBlank()) null
            else FamilySyncJson.decodeFromString<PostgrestErrorBody>(responseBody)
        }.getOrNull()

        val pgCode = parsedBody?.code?.trim()?.takeIf { it.isNotEmpty() }
        val detail = listOfNotNull(
            parsedBody?.message?.trim()?.takeIf { it.isNotEmpty() },
            parsedBody?.hint?.trim()?.takeIf { it.isNotEmpty() },
        ).joinToString(" — ")

        val rawSnippet = if (detail.isEmpty() && responseBody.isNotBlank()) {
            responseBody.trim().take(200)
        } else {
            detail
        }

        val summary = buildString {
            append("HTTP ").append(httpCode)
            if (pgCode != null) {
                append(" (PG ").append(pgCode).append(")")
            }
            if (rawSnippet.isNotEmpty()) {
                append(": ").append(rawSnippet)
            }
        }

        val isPermanent = when {
            pgCode != null && pgCode in permanentPostgresCodes -> true
            httpCode in permanentHttpCodes -> true
            httpCode == 408 || httpCode == 429 || httpCode in 500..599 -> false
            httpCode in 400..499 -> true
            else -> false
        }

        return ParsedError(
            httpCode = httpCode,
            postgresCode = pgCode,
            message = summary,
            isPermanent = isPermanent,
        )
    }
}

class SupabaseSyncClient(
    private val callFactory: Call.Factory = createDefaultHttpClient(),
) {

    suspend fun pingSync(config: EffectiveFamilySyncConfig): PingOutcome = withContext(Dispatchers.IO) {
        if (config.apiKey.isBlank() || config.familySecret.isBlank()) {
            return@withContext PingOutcome.NotConfigured
        }
        val baseUrl = when (val validation = SupabaseUrlValidator.validate(config.supabaseUrl)) {
            is SupabaseUrlValidator.ValidationResult.Valid -> validation.baseUrl
            is SupabaseUrlValidator.ValidationResult.Invalid -> {
                return@withContext if (validation.isMissing) {
                    PingOutcome.NotConfigured
                } else {
                    PingOutcome.Failure(httpCode = null, postgresCode = null, message = validation.reason, isPermanent = true)
                }
            }
        }

        val bodyJson = FamilySyncJson.encodeToString(PingSyncRequest(pFamilySecret = config.familySecret))
        val request = buildPostRequest(
            url = "$baseUrl/rest/v1/rpc/ping_sync",
            apiKey = config.apiKey,
            jsonBody = bodyJson,
        )

        val startNanos = System.nanoTime()
        try {
            callFactory.newCall(request).execute().use { response ->
                val latencyMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)
                val responseText = response.body.string()

                if (!response.isSuccessful) {
                    val classified = HttpErrorClassifier.parseError(response.code, responseText)
                    return@withContext PingOutcome.Failure(
                        httpCode = classified.httpCode,
                        postgresCode = classified.postgresCode,
                        message = classified.message,
                        isPermanent = classified.isPermanent,
                    )
                }

                val parsed = runCatching {
                    FamilySyncJson.decodeFromString<PingSyncResponse>(responseText)
                }.getOrNull()

                if (parsed == null || !parsed.ok) {
                    return@withContext PingOutcome.Failure(
                        httpCode = response.code,
                        postgresCode = null,
                        message = "Unexpected ping_sync response: ${responseText.take(160)}",
                        isPermanent = true,
                    )
                }

                PingOutcome.Success(
                    latencyMs = latencyMs,
                    serverTime = parsed.serverTime,
                )
            }
        } catch (e: IOException) {
            PingOutcome.Failure(
                httpCode = null,
                postgresCode = null,
                message = e.message?.takeIf { it.isNotBlank() } ?: "Network error",
                isPermanent = false,
            )
        }
    }

    suspend fun syncDeviceUsage(
        config: EffectiveFamilySyncConfig,
        payload: DeviceUsagePayload,
    ): SyncOutcome = withContext(Dispatchers.IO) {
        if (config.apiKey.isBlank() || config.familySecret.isBlank()) {
            return@withContext SyncOutcome.NotConfigured
        }
        val baseUrl = when (val validation = SupabaseUrlValidator.validate(config.supabaseUrl)) {
            is SupabaseUrlValidator.ValidationResult.Valid -> validation.baseUrl
            is SupabaseUrlValidator.ValidationResult.Invalid -> {
                return@withContext if (validation.isMissing) {
                    SyncOutcome.NotConfigured
                } else {
                    SyncOutcome.PermanentFailure(httpCode = null, postgresCode = null, message = validation.reason)
                }
            }
        }

        val requestPayload = SyncDeviceUsageRequest(
            pFamilySecret = config.familySecret,
            pPayload = payload,
        )
        val bodyJson = FamilySyncJson.encodeToString(requestPayload)
        val request = buildPostRequest(
            url = "$baseUrl/rest/v1/rpc/sync_device_usage",
            apiKey = config.apiKey,
            jsonBody = bodyJson,
        )

        val todayWifiBytes = payload.days.firstOrNull()?.let { it.wifiRxBytes + it.wifiTxBytes } ?: 0L

        try {
            callFactory.newCall(request).execute().use { response ->
                val responseText = response.body.string()

                if (!response.isSuccessful) {
                    val classified = HttpErrorClassifier.parseError(response.code, responseText)
                    return@withContext if (classified.isPermanent) {
                        SyncOutcome.PermanentFailure(
                            httpCode = classified.httpCode,
                            postgresCode = classified.postgresCode,
                            message = classified.message,
                        )
                    } else {
                        SyncOutcome.TransientFailure(
                            httpCode = classified.httpCode,
                            message = classified.message,
                        )
                    }
                }

                val parsed = runCatching {
                    FamilySyncJson.decodeFromString<SyncDeviceUsageResponse>(responseText)
                }.getOrNull()

                if (parsed == null || !parsed.ok) {
                    return@withContext SyncOutcome.PermanentFailure(
                        httpCode = response.code,
                        postgresCode = null,
                        message = "Unexpected sync_device_usage response: ${responseText.take(160)}",
                    )
                }

                SyncOutcome.Success(
                    daysProcessed = parsed.daysProcessed,
                    heartbeatOnly = parsed.heartbeatOnly,
                    todayWifiBytes = todayWifiBytes,
                    serverTime = parsed.serverTime,
                )
            }
        } catch (e: IOException) {
            SyncOutcome.TransientFailure(
                httpCode = null,
                message = e.message?.takeIf { it.isNotBlank() } ?: "Network error",
            )
        }
    }

    private fun buildPostRequest(
        url: String,
        apiKey: String,
        jsonBody: String,
    ): Request {
        val builder = Request.Builder()
            .url(url)
            .post(jsonBody.toRequestBody(JSON_MEDIA_TYPE))

        for ((name, value) in SupabaseHeaderBuilder.buildHeaders(apiKey)) {
            builder.header(name, value)
        }
        return builder.build()
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun createDefaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}
