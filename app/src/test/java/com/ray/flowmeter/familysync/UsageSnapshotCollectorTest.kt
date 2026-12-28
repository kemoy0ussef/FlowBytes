package com.ray.flowmeter.familysync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class UsageSnapshotCollectorTest {

    private data class FakeBucket(
        val uid: Int,
        val tag: Int,
        val rxBytes: Long,
        val txBytes: Long,
    )

    private class FakeLookup(
        private val packagesByUid: Map<Int, List<String>> = emptyMap(),
        private val launchablePkgs: Set<String> = emptySet(),
        private val labelsByPkg: Map<String, String> = emptyMap(),
        private val namesByUid: Map<Int, String> = emptyMap(),
    ) : UidPackageLookup {
        override fun getPackagesForUid(uid: Int): List<String> = packagesByUid[uid].orEmpty()
        override fun isLaunchable(pkg: String): Boolean = pkg in launchablePkgs
        override fun getApplicationLabel(pkg: String): String? = labelsByPkg[pkg]
        override fun getNameForUid(uid: Int): String? = namesByUid[uid]
    }

    private class FakeUsageSource(
        var usageAccessGranted: Boolean = true,
        var batteryUnrestricted: Boolean = true,
        var homeNetworkResult: Boolean? = true,
        var throwSecurityOnWifiQuery: Boolean = false,
        var throwMobileFailure: Boolean = false,
        var wifiTotals: RawTrafficTotals = RawTrafficTotals(5_500_000_000L, 250_000_000L),
        var mobileTotals: RawTrafficTotals = RawTrafficTotals(12_000_000L, 3_000_000L),
        var buckets: List<FakeBucket> = emptyList(),
    ) : PlatformUsageSource {
        var wifiQueriesExecuted = 0

        override fun hasUsageAccess(): Boolean = usageAccessGranted
        override fun isBatteryUnrestricted(): Boolean = batteryUnrestricted
        override fun detectIsHomeNetwork(homeGateway: String, homeDnsPrefix: String): Boolean? = homeNetworkResult

        override fun queryWifiDeviceTotal(startMs: Long, endMs: Long): RawTrafficTotals {
            wifiQueriesExecuted++
            if (throwSecurityOnWifiQuery) throw SecurityException("Usage stats revoked")
            return wifiTotals
        }

        override fun queryMobileDeviceTotalOrZero(startMs: Long, endMs: Long): RawTrafficTotals {
            return if (throwMobileFailure) RawTrafficTotals(0L, 0L) else mobileTotals
        }

        override fun readWifiAppBuckets(
            startMs: Long,
            endMs: Long,
            consumer: (uid: Int, tag: Int, rxBytes: Long, txBytes: Long) -> Unit,
        ) {
            wifiQueriesExecuted++
            if (throwSecurityOnWifiQuery) throw SecurityException("Usage stats revoked")
            for (b in buckets) {
                consumer(b.uid, b.tag, b.rxBytes, b.txBytes)
            }
        }
    }

    private val defaultConfig = EffectiveFamilySyncConfig(
        supabaseUrl = "https://example.supabase.co",
        apiKey = "sb_publishable_123",
        familySecret = "secret",
        homeGateway = "192.168.1.1",
        homeDnsPrefix = "163.121.128.",
        usingCustomOverrides = false,
    )

    private val fixedNowMs = LocalDate.of(2026, 11, 26)
        .atTime(20, 0)
        .atZone(ZoneId.of("Africa/Cairo"))
        .toInstant()
        .toEpochMilli()

    @Test
    fun `multiple buckets for same uid sum accurately past 5GB without int overflow and skip tagged buckets`() {
        val source = FakeUsageSource(
            buckets = listOf(
                // YouTube split across foreground/background/metered buckets totaling > 5 GB
                FakeBucket(uid = 10100, tag = 0, rxBytes = 3_000_000_000L, txBytes = 100_000_000L),
                FakeBucket(uid = 10100, tag = 0, rxBytes = 2_500_000_000L, txBytes = 50_000_000L),
                // Tagged sub-bucket that must be ignored
                FakeBucket(uid = 10100, tag = 42, rxBytes = 999_000_000L, txBytes = 999_000_000L),
                // Zero-byte app that must be omitted
                FakeBucket(uid = 10101, tag = 0, rxBytes = 0L, txBytes = 0L),
            )
        )
        val lookup = FakeLookup(
            packagesByUid = mapOf(
                10100 to listOf("com.google.android.youtube"),
                10101 to listOf("com.example.zero"),
            ),
            launchablePkgs = setOf("com.google.android.youtube"),
            labelsByPkg = mapOf(
                "com.google.android.youtube" to "YouTube",
                "com.example.zero" to "Zero App",
            ),
        )
        val collector = UsageSnapshotCollector(
            usageSource = source,
            uidLookup = lookup,
            clockMillis = { fixedNowMs },
            deviceMetadataProvider = { DeviceMetadata("Xiaomi Redmi Note 13", "14", "2.4.0-family") },
        )

        val payload = collector.collect(deviceId = "uuid-1", deviceName = "Ahmed", config = defaultConfig)
        assertTrue(payload.usageAccessGranted)
        assertEquals(7, payload.days.size)

        val today = payload.days.first()
        assertEquals(5_500_000_000L, today.wifiRxBytes)
        assertEquals(250_000_000L, today.wifiTxBytes)
        assertEquals(1, today.apps.size)
        val yt = today.apps.single()
        assertEquals("com.google.android.youtube", yt.pkg)
        assertEquals("YouTube", yt.name)
        assertEquals(5_500_000_000L, yt.rx)
        assertEquals(150_000_000L, yt.tx)
    }

    @Test
    fun `small apps under 1MB and apps beyond top 40 roll up into __other_small_apps__`() {
        val buckets = mutableListOf<FakeBucket>()
        val packages = mutableMapOf<Int, List<String>>()
        val labels = mutableMapOf<String, String>()

        // 42 large apps (> 1 MB each), ranked deterministically
        for (i in 1..42) {
            val uid = 20000 + i
            val pkg = "com.example.large$i"
            packages[uid] = listOf(pkg)
            labels[pkg] = "Large $i"
            buckets.add(FakeBucket(uid = uid, tag = 0, rxBytes = (100 - i) * 1_048_576L, txBytes = 1_000L))
        }
        // 2 small apps (< 1 MB)
        packages[30001] = listOf("com.example.small1")
        labels["com.example.small1"] = "Small 1"
        buckets.add(FakeBucket(uid = 30001, tag = 0, rxBytes = 400_000L, txBytes = 10_000L))

        packages[30002] = listOf("com.example.small2")
        labels["com.example.small2"] = "Small 2"
        buckets.add(FakeBucket(uid = 30002, tag = 0, rxBytes = 500_000L, txBytes = 20_000L))

        val source = FakeUsageSource(buckets = buckets)
        val collector = UsageSnapshotCollector(
            usageSource = source,
            uidLookup = FakeLookup(packagesByUid = packages, labelsByPkg = labels),
            clockMillis = { fixedNowMs },
            deviceMetadataProvider = { DeviceMetadata("Pixel 8", "15", "2.4.0-family") },
        )

        val payload = collector.collect("uuid-2", "Mom", defaultConfig)
        val apps = payload.days.first().apps
        // 40 large apps + 1 rolled-up __other_small_apps__ entry
        assertEquals(41, apps.size)
        val other = apps.last()
        assertEquals("__other_small_apps__", other.pkg)
        assertEquals("Other Small Apps", other.name)
        // Rank 41 (59 MB + 1000) + Rank 42 (58 MB + 1000) + small1 + small2
        val expectedOtherRx = (59L + 58L) * 1_048_576L + 400_000L + 500_000L
        val expectedOtherTx = 1_000L + 1_000L + 10_000L + 20_000L
        assertEquals(expectedOtherRx, other.rx)
        assertEquals(expectedOtherTx, other.tx)
    }

    @Test
    fun `special and shared uids resolve cleanly without duplicate rows`() {
        val source = FakeUsageSource(
            buckets = listOf(
                FakeBucket(uid = -4, tag = 0, rxBytes = 2_000_000L, txBytes = 0L),
                FakeBucket(uid = -5, tag = 0, rxBytes = 3_000_000L, txBytes = 0L),
                FakeBucket(uid = 1000, tag = 0, rxBytes = 4_000_000L, txBytes = 0L),
                FakeBucket(uid = 0, tag = 0, rxBytes = 5_000_000L, txBytes = 0L),
                FakeBucket(uid = 10500, tag = 0, rxBytes = 6_000_000L, txBytes = 0L),
                FakeBucket(uid = 9999, tag = 0, rxBytes = 7_000_000L, txBytes = 0L),
            )
        )
        val lookup = FakeLookup(
            packagesByUid = mapOf(
                10500 to listOf("com.shared.helper", "com.shared.main"),
            ),
            launchablePkgs = setOf("com.shared.main"),
            labelsByPkg = mapOf("com.shared.main" to "Main App"),
            namesByUid = mapOf(9999 to "media.codec"),
        )
        val collector = UsageSnapshotCollector(
            usageSource = source,
            uidLookup = lookup,
            clockMillis = { fixedNowMs },
            deviceMetadataProvider = { DeviceMetadata("Pixel", "14", "2.4.0-family") },
        )

        val apps = collector.collect("id", "Dad", defaultConfig).days.first().apps.associateBy { it.pkg }
        assertEquals("Uninstalled Apps", apps["android.uid.removed"]?.name)
        assertEquals("Hotspot / Tethering", apps["android.uid.tethering"]?.name)
        assertEquals("Android System", apps["android.uid.system"]?.name)
        assertEquals("OS Kernel / Root", apps["android.uid.root"]?.name)
        assertEquals("Main App (+1)", apps["com.shared.main"]?.name)
        assertNull(apps["com.shared.helper"])
        assertEquals("media.codec", apps["android.uid.9999"]?.name)
    }

    @Test
    fun `revoked usage access or SecurityException sends heartbeat-only payload without zero overwrite`() {
        val deniedSource = FakeUsageSource(usageAccessGranted = false)
        val collector1 = UsageSnapshotCollector(
            usageSource = deniedSource,
            uidLookup = FakeLookup(),
            clockMillis = { fixedNowMs },
            deviceMetadataProvider = { DeviceMetadata("Pixel", "14", "2.4.0-family") },
        )
        val heartbeat1 = collector1.collect("id", "   ", defaultConfig)
        assertFalse(heartbeat1.usageAccessGranted)
        assertTrue(heartbeat1.days.isEmpty())
        assertEquals(0, deniedSource.wifiQueriesExecuted)
        assertEquals("Android Device", heartbeat1.deviceName)

        val revokingSource = FakeUsageSource(usageAccessGranted = true, throwSecurityOnWifiQuery = true)
        val collector2 = UsageSnapshotCollector(
            usageSource = revokingSource,
            uidLookup = FakeLookup(),
            clockMillis = { fixedNowMs },
            deviceMetadataProvider = { DeviceMetadata("Pixel", "14", "2.4.0-family") },
        )
        val heartbeat2 = collector2.collect("id", "a".repeat(120), defaultConfig)
        assertFalse(heartbeat2.usageAccessGranted)
        assertTrue(heartbeat2.days.isEmpty())
        assertEquals(80, heartbeat2.deviceName.length)
    }

    @Test
    fun `home network detection handles gateway, dns prefix, blank config, and cellular`() {
        assertEquals(
            true,
            HomeNetworkDetector.evaluate(
                isOnWifi = true,
                defaultGateways = listOf("192.168.1.1"),
                dnsServers = listOf("8.8.8.8"),
                homeGateway = "192.168.1.1",
                homeDnsPrefix = "163.121.128.",
            ),
        )
        assertEquals(
            true,
            HomeNetworkDetector.evaluate(
                isOnWifi = true,
                defaultGateways = listOf("192.168.100.1"),
                dnsServers = listOf("163.121.128.134"),
                homeGateway = "192.168.1.1",
                homeDnsPrefix = "163.121.128.",
            ),
        )
        assertEquals(
            false,
            HomeNetworkDetector.evaluate(
                isOnWifi = true,
                defaultGateways = listOf("10.0.0.1"),
                dnsServers = listOf("1.1.1.1"),
                homeGateway = "192.168.1.1",
                homeDnsPrefix = "163.121.128.",
            ),
        )
        assertNull(
            HomeNetworkDetector.evaluate(
                isOnWifi = true,
                defaultGateways = listOf("192.168.1.1"),
                dnsServers = listOf("163.121.128.1"),
                homeGateway = "",
                homeDnsPrefix = "",
            ),
        )
        assertEquals(
            false,
            HomeNetworkDetector.evaluate(
                isOnWifi = false,
                defaultGateways = emptyList(),
                dnsServers = emptyList(),
                homeGateway = "",
                homeDnsPrefix = "",
            ),
        )
    }
}
