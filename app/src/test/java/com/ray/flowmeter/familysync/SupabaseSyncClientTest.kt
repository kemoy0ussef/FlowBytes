package com.ray.flowmeter.familysync

import androidx.work.ListenableWorker
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SupabaseSyncClientTest {

    private fun testConfig(
        url: String = "https://example.supabase.co",
        apiKey: String = "sb_publishable_test_12345",
        secret: String = "family-secret",
    ) = EffectiveFamilySyncConfig(
        supabaseUrl = url,
        apiKey = apiKey,
        familySecret = secret,
        homeGateway = "192.168.1.1",
        homeDnsPrefix = "163.121.128.",
        usingCustomOverrides = false,
    )

    private class FakeCallFactory(
        private val handler: (Request) -> Response,
    ) : Call.Factory {
        val capturedRequests = mutableListOf<Request>()

        private val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    capturedRequests.add(request)
                    handler(request)
                }
            )
            .build()

        override fun newCall(request: Request): Call = client.newCall(request)
    }

    private fun jsonResponse(request: Request, code: Int, body: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("HTTP $code")
            .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
            .build()

    @Test
    fun `header builder sends apikey only for sb_publishable key`() {
        val headers = SupabaseHeaderBuilder.buildHeaders("sb_publishable_0yALDFMwUKj8as1iTDwE0A_bn1BMiMZ")
        assertEquals("sb_publishable_0yALDFMwUKj8as1iTDwE0A_bn1BMiMZ", headers["apikey"])
        assertEquals("application/json", headers["Content-Type"])
        assertEquals("application/json", headers["Accept"])
        assertNull(headers["Authorization"])
    }

    @Test
    fun `header builder sends both apikey and Bearer Authorization for legacy JWT`() {
        val legacyJwt = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJyb2xlIjoiYW5vbiJ9.signature"
        val headers = SupabaseHeaderBuilder.buildHeaders(legacyJwt)
        assertEquals(legacyJwt, headers["apikey"])
        assertEquals("Bearer $legacyJwt", headers["Authorization"])
    }

    @Test
    fun `url validator rejects postgresql connection strings and http`() {
        val pg = SupabaseUrlValidator.validate("postgresql://postgres:pw@db.example.com:5432/postgres")
        assertTrue(pg is SupabaseUrlValidator.ValidationResult.Invalid)

        val http = SupabaseUrlValidator.validate("http://example.supabase.co")
        assertTrue(http is SupabaseUrlValidator.ValidationResult.Invalid)

        val valid = SupabaseUrlValidator.validate("https://example.supabase.co/")
        assertTrue(valid is SupabaseUrlValidator.ValidationResult.Valid)
        assertEquals("https://example.supabase.co", (valid as SupabaseUrlValidator.ValidationResult.Valid).baseUrl)
    }

    @Test
    fun `heartbeat payload serializes explicit null is_home_network and empty days`() {
        val payload = DeviceUsagePayload(
            deviceId = "dev-123",
            deviceName = "Mom",
            deviceModel = "Xiaomi Redmi Note 13",
            androidVersion = "14",
            appVersion = "2.4.0-family",
            usageAccessGranted = false,
            batteryUnrestricted = true,
            isHomeNetwork = null,
            timezone = "Africa/Cairo",
            days = emptyList(),
        )
        val jsonStr = FamilySyncJson.encodeToString(
            SyncDeviceUsageRequest(pFamilySecret = "sec", pPayload = payload)
        )
        val root = FamilySyncJson.parseToJsonElement(jsonStr).jsonObject
        val pPayload = root["p_payload"]!!.jsonObject
        assertEquals("sec", root["p_family_secret"]!!.jsonPrimitive.content)
        assertEquals("false", pPayload["usage_access_granted"]!!.jsonPrimitive.content)
        assertEquals("null", pPayload["is_home_network"]!!.jsonPrimitive.content)
        assertEquals(0, pPayload["days"]!!.jsonArray.size)
    }

    @Test
    fun `pingSync calls rpc endpoint with apikey header only and parses latency`() = runTest {
        val factory = FakeCallFactory { req ->
            jsonResponse(req, 200, """{"ok":true,"server_time":"2026-11-26T19:00:00Z"}""")
        }
        val client = SupabaseSyncClient(factory)
        val result = client.pingSync(testConfig())

        assertTrue(result is PingOutcome.Success)
        val req = factory.capturedRequests.single()
        assertEquals("POST", req.method)
        assertEquals("https://example.supabase.co/rest/v1/rpc/ping_sync", req.url.toString())
        assertEquals("sb_publishable_test_12345", req.header("apikey"))
        assertNull(req.header("Authorization"))
    }

    @Test
    fun `syncDeviceUsage maps HTTP 200, permanent auth errors, and transient network errors`() = runTest {
        val samplePayload = DeviceUsagePayload(
            deviceId = "dev-1",
            deviceName = "Ahmed",
            deviceModel = "Pixel 8",
            androidVersion = "15",
            appVersion = "2.4.0-family",
            usageAccessGranted = true,
            batteryUnrestricted = true,
            isHomeNetwork = true,
            timezone = "Africa/Cairo",
            days = listOf(
                DailyUsageEntry(
                    date = "2026-11-26",
                    wifiRxBytes = 2048L,
                    wifiTxBytes = 1024L,
                    mobileRxBytes = 0L,
                    mobileTxBytes = 0L,
                    apps = emptyList(),
                )
            ),
        )

        // HTTP 200 -> Success -> Worker Result.success()
        val okClient = SupabaseSyncClient(FakeCallFactory { req ->
            jsonResponse(
                req,
                200,
                """{"ok":true,"device_id":"dev-1","days_processed":7,"heartbeat_only":false,"server_time":"2026-11-26T19:00:00Z"}""",
            )
        })
        val okOutcome = okClient.syncDeviceUsage(testConfig(), samplePayload)
        assertTrue(okOutcome is SyncOutcome.Success)
        assertEquals(3072L, (okOutcome as SyncOutcome.Success).todayWifiBytes)
        assertEquals(ListenableWorker.Result.success(), FamilyUsageSyncWorker.mapOutcomeToWorkerResult(okOutcome, 0))

        // HTTP 401 / 403 / 400 / PG 28000 -> PermanentFailure -> Worker Result.failure() (no retry)
        for (code in listOf(400, 401, 403)) {
            val authClient = SupabaseSyncClient(FakeCallFactory { req ->
                jsonResponse(req, code, """{"code":"28000","message":"Invalid family secret"}""")
            })
            val outcome = authClient.syncDeviceUsage(testConfig(), samplePayload)
            assertTrue("Expected PermanentFailure for HTTP $code", outcome is SyncOutcome.PermanentFailure)
            assertEquals(
                ListenableWorker.Result.failure(),
                FamilyUsageSyncWorker.mapOutcomeToWorkerResult(outcome, runAttemptCount = 0),
            )
        }

        // HTTP 500 with Postgres 28000 -> PermanentFailure
        val pgAuthClient = SupabaseSyncClient(FakeCallFactory { req ->
            jsonResponse(req, 500, """{"code":"28000","message":"Unauthorized"}""")
        })
        assertTrue(pgAuthClient.syncDeviceUsage(testConfig(), samplePayload) is SyncOutcome.PermanentFailure)

        // HTTP 500 / 503 / 429 -> TransientFailure -> retry when attempt < 4, failure at attempt >= 4
        for (code in listOf(429, 500, 503)) {
            val serverErrClient = SupabaseSyncClient(FakeCallFactory { req ->
                jsonResponse(req, code, """{"message":"Upstream error"}""")
            })
            val outcome = serverErrClient.syncDeviceUsage(testConfig(), samplePayload)
            assertTrue("Expected TransientFailure for HTTP $code", outcome is SyncOutcome.TransientFailure)
            assertEquals(
                ListenableWorker.Result.retry(),
                FamilyUsageSyncWorker.mapOutcomeToWorkerResult(outcome, runAttemptCount = 0),
            )
            assertEquals(
                ListenableWorker.Result.retry(),
                FamilyUsageSyncWorker.mapOutcomeToWorkerResult(outcome, runAttemptCount = 3),
            )
            assertEquals(
                ListenableWorker.Result.failure(),
                FamilyUsageSyncWorker.mapOutcomeToWorkerResult(outcome, runAttemptCount = 4),
            )
        }

        // IOException -> TransientFailure
        val ioErrClient = SupabaseSyncClient(FakeCallFactory { _ ->
            throw IOException("timeout")
        })
        val ioOutcome = ioErrClient.syncDeviceUsage(testConfig(), samplePayload)
        assertTrue(ioOutcome is SyncOutcome.TransientFailure)
        assertFalse(FamilyUsageSyncWorker.mapOutcomeToWorkerResult(ioOutcome, 1) == ListenableWorker.Result.success())
    }
}
