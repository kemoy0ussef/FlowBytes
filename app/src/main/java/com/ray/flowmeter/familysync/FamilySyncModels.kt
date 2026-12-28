package com.ray.flowmeter.familysync

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val FamilySyncJson: Json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

@Serializable
data class PingSyncRequest(
    @SerialName("p_family_secret")
    val pFamilySecret: String,
)

@Serializable
data class PingSyncResponse(
    @SerialName("ok")
    val ok: Boolean = false,
    @SerialName("server_time")
    val serverTime: String? = null,
)

@Serializable
data class SyncDeviceUsageRequest(
    @SerialName("p_family_secret")
    val pFamilySecret: String,
    @SerialName("p_payload")
    val pPayload: DeviceUsagePayload,
)

@Serializable
data class DeviceUsagePayload(
    @SerialName("device_id")
    val deviceId: String,
    @SerialName("device_name")
    val deviceName: String,
    @SerialName("device_model")
    val deviceModel: String,
    @SerialName("android_version")
    val androidVersion: String,
    @SerialName("app_version")
    val appVersion: String,
    @SerialName("usage_access_granted")
    val usageAccessGranted: Boolean,
    @SerialName("battery_unrestricted")
    val batteryUnrestricted: Boolean,
    @SerialName("is_home_network")
    val isHomeNetwork: Boolean?,
    @SerialName("timezone")
    val timezone: String,
    @SerialName("days")
    val days: List<DailyUsageEntry>,
)

@Serializable
data class DailyUsageEntry(
    @SerialName("date")
    val date: String,
    @SerialName("wifi_rx_bytes")
    val wifiRxBytes: Long,
    @SerialName("wifi_tx_bytes")
    val wifiTxBytes: Long,
    @SerialName("mobile_rx_bytes")
    val mobileRxBytes: Long,
    @SerialName("mobile_tx_bytes")
    val mobileTxBytes: Long,
    @SerialName("apps")
    val apps: List<AppUsageEntry>,
)

@Serializable
data class AppUsageEntry(
    @SerialName("pkg")
    val pkg: String,
    @SerialName("name")
    val name: String,
    @SerialName("rx")
    val rx: Long,
    @SerialName("tx")
    val tx: Long,
)

@Serializable
data class SyncDeviceUsageResponse(
    @SerialName("ok")
    val ok: Boolean = false,
    @SerialName("device_id")
    val deviceId: String? = null,
    @SerialName("days_processed")
    val daysProcessed: Int = 0,
    @SerialName("heartbeat_only")
    val heartbeatOnly: Boolean = false,
    @SerialName("server_time")
    val serverTime: String? = null,
)

@Serializable
data class PostgrestErrorBody(
    @SerialName("code")
    val code: String? = null,
    @SerialName("message")
    val message: String? = null,
    @SerialName("details")
    val details: String? = null,
    @SerialName("hint")
    val hint: String? = null,
)

object FamilySyncStatus {
    const val NEVER = "NEVER"
    const val SUCCESS = "SUCCESS"
    const val HEARTBEAT_ONLY = "HEARTBEAT_ONLY"
    const val ERROR = "ERROR"
    const val NOT_CONFIGURED = "NOT_CONFIGURED"
}

data class EffectiveFamilySyncConfig(
    val supabaseUrl: String,
    val apiKey: String,
    val familySecret: String,
    val homeGateway: String,
    val homeDnsPrefix: String,
    val usingCustomOverrides: Boolean,
) {
    fun isConfigured(): Boolean =
        supabaseUrl.isNotBlank() && apiKey.isNotBlank() && familySecret.isNotBlank()
}

sealed interface SyncOutcome {
    data class Success(
        val daysProcessed: Int,
        val heartbeatOnly: Boolean,
        val todayWifiBytes: Long,
        val serverTime: String?,
    ) : SyncOutcome

    data object Disabled : SyncOutcome

    data object NotConfigured : SyncOutcome

    data object Throttled : SyncOutcome

    data class PermanentFailure(
        val httpCode: Int?,
        val postgresCode: String?,
        val message: String,
    ) : SyncOutcome

    data class TransientFailure(
        val httpCode: Int?,
        val message: String,
    ) : SyncOutcome
}

sealed interface PingOutcome {
    data class Success(
        val latencyMs: Long,
        val serverTime: String?,
    ) : PingOutcome

    data object NotConfigured : PingOutcome

    data class Failure(
        val httpCode: Int?,
        val postgresCode: String?,
        val message: String,
        val isPermanent: Boolean,
    ) : PingOutcome
}
