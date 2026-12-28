package com.ray.flowmeter.familysync

import android.app.AppOpsManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.RemoteException
import com.ray.flowmeter.BuildConfig
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DecimalStyle
import java.util.Locale

data class DayWindow(
    val dateIso: String,
    val startMs: Long,
    val endMs: Long,
)

object DateWindowBuilder {
    const val DEFAULT_TIMEZONE_ID = "Africa/Cairo"
    private const val ROLLING_DAYS = 7

    private val ISO_DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE
        .withLocale(Locale.US)
        .withDecimalStyle(DecimalStyle.of(Locale.US))

    fun resolveZoneId(preferredId: String = DEFAULT_TIMEZONE_ID): ZoneId {
        return try {
            ZoneId.of(preferredId)
        } catch (_: Exception) {
            ZoneId.systemDefault()
        }
    }

    fun buildRollingSevenDays(
        nowMs: Long,
        zoneId: ZoneId = resolveZoneId(),
    ): List<DayWindow> {
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        val windows = ArrayList<DayWindow>(ROLLING_DAYS)
        for (offset in 0 until ROLLING_DAYS) {
            val date = today.minusDays(offset.toLong())
            val startMs = date.atStartOfDay(zoneId).toInstant().toEpochMilli()
            val endMs = if (date == today) {
                nowMs
            } else {
                date.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
            }
            if (endMs <= startMs) continue
            windows.add(
                DayWindow(
                    dateIso = date.format(ISO_DATE_FORMATTER),
                    startMs = startMs,
                    endMs = endMs,
                )
            )
        }
        return windows
    }
}

object HomeNetworkDetector {
    fun evaluate(
        isOnWifi: Boolean,
        defaultGateways: List<String>,
        dnsServers: List<String>,
        homeGateway: String,
        homeDnsPrefix: String,
    ): Boolean? {
        if (!isOnWifi) return false

        val cleanGateway = homeGateway.trim()
        val cleanDnsPrefix = homeDnsPrefix.trim()
        if (cleanGateway.isEmpty() && cleanDnsPrefix.isEmpty()) {
            return null
        }

        val gatewayMatched = cleanGateway.isNotEmpty() &&
            defaultGateways.any { it.trim() == cleanGateway }
        val dnsMatched = cleanDnsPrefix.isNotEmpty() &&
            dnsServers.any { it.trim().startsWith(cleanDnsPrefix) }

        return gatewayMatched || dnsMatched
    }
}

data class RawTrafficTotals(
    val rxBytes: Long,
    val txBytes: Long,
)

data class ResolvedUidApp(
    val pkg: String,
    val name: String,
)

interface UidPackageLookup {
    fun getPackagesForUid(uid: Int): List<String>
    fun isLaunchable(pkg: String): Boolean
    fun getApplicationLabel(pkg: String): String?
    fun getNameForUid(uid: Int): String?
}

interface PlatformUsageSource {
    fun hasUsageAccess(): Boolean
    fun isBatteryUnrestricted(): Boolean
    fun detectIsHomeNetwork(homeGateway: String, homeDnsPrefix: String): Boolean?
    fun queryWifiDeviceTotal(startMs: Long, endMs: Long): RawTrafficTotals
    fun queryMobileDeviceTotalOrZero(startMs: Long, endMs: Long): RawTrafficTotals
    fun readWifiAppBuckets(
        startMs: Long,
        endMs: Long,
        consumer: (uid: Int, tag: Int, rxBytes: Long, txBytes: Long) -> Unit,
    )
}

object WifiAppAggregator {
    const val TAG_NONE = 0
    const val UID_REMOVED = -4
    const val UID_TETHERING = -5
    const val UID_SYSTEM = 1000
    const val UID_ROOT = 0
    const val SMALL_APP_THRESHOLD_BYTES = 1_048_576L // 1 MB
    const val MAX_INDIVIDUAL_APPS = 40
    const val OTHER_SMALL_APPS_PKG = "__other_small_apps__"
    const val OTHER_SMALL_APPS_NAME = "Other Small Apps"

    class BucketAccumulator {
        private val rxByUid = HashMap<Int, Long>()
        private val txByUid = HashMap<Int, Long>()

        fun add(uid: Int, tag: Int, rxBytes: Long, txBytes: Long) {
            if (tag != TAG_NONE) return
            val safeRx = rxBytes.coerceAtLeast(0L)
            val safeTx = txBytes.coerceAtLeast(0L)
            if (safeRx == 0L && safeTx == 0L) return
            rxByUid[uid] = (rxByUid[uid] ?: 0L) + safeRx
            txByUid[uid] = (txByUid[uid] ?: 0L) + safeTx
        }

        fun totalsByUid(): Map<Int, RawTrafficTotals> {
            val result = LinkedHashMap<Int, RawTrafficTotals>(rxByUid.size)
            for (uid in rxByUid.keys) {
                result[uid] = RawTrafficTotals(
                    rxBytes = rxByUid[uid] ?: 0L,
                    txBytes = txByUid[uid] ?: 0L,
                )
            }
            return result
        }
    }

    fun resolveUid(
        uid: Int,
        lookup: UidPackageLookup,
        cache: MutableMap<Int, ResolvedUidApp>,
    ): ResolvedUidApp {
        cache[uid]?.let { return it }

        val resolved = when (uid) {
            UID_REMOVED -> ResolvedUidApp("android.uid.removed", "Uninstalled Apps")
            UID_TETHERING -> ResolvedUidApp("android.uid.tethering", "Hotspot / Tethering")
            UID_SYSTEM -> ResolvedUidApp("android.uid.system", "Android System")
            UID_ROOT -> ResolvedUidApp("android.uid.root", "OS Kernel / Root")
            else -> {
                val sortedPackages = lookup.getPackagesForUid(uid)
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .sorted()

                if (sortedPackages.isEmpty()) {
                    val sysName = lookup.getNameForUid(uid)
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?: "System (UID $uid)"
                    ResolvedUidApp("android.uid.$uid", sysName)
                } else {
                    val primaryPkg = sortedPackages.firstOrNull { lookup.isLaunchable(it) }
                        ?: sortedPackages.first()
                    val label = lookup.getApplicationLabel(primaryPkg)
                        ?.replace(Regex("\\s+"), " ")
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?: primaryPkg
                    val finalLabel = if (sortedPackages.size > 1) {
                        "$label (+${sortedPackages.size - 1})"
                    } else {
                        label
                    }
                    ResolvedUidApp(primaryPkg, finalLabel)
                }
            }
        }

        cache[uid] = resolved
        return resolved
    }

    fun buildAppBreakdown(
        uidTotals: Map<Int, RawTrafficTotals>,
        lookup: UidPackageLookup,
        uidCache: MutableMap<Int, ResolvedUidApp>,
    ): List<AppUsageEntry> {
        if (uidTotals.isEmpty()) return emptyList()

        // Merge by pkg after UID resolution so multi-profile / dual-app UIDs never emit duplicate pkg keys.
        val mergedByPkg = LinkedHashMap<String, AppUsageEntry>(uidTotals.size)
        for ((uid, totals) in uidTotals) {
            if (totals.rxBytes <= 0L && totals.txBytes <= 0L) continue
            val resolved = resolveUid(uid, lookup, uidCache)
            val existing = mergedByPkg[resolved.pkg]
            if (existing == null) {
                mergedByPkg[resolved.pkg] = AppUsageEntry(
                    pkg = resolved.pkg,
                    name = resolved.name,
                    rx = totals.rxBytes,
                    tx = totals.txBytes,
                )
            } else {
                mergedByPkg[resolved.pkg] = existing.copy(
                    rx = existing.rx + totals.rxBytes,
                    tx = existing.tx + totals.txBytes,
                )
            }
        }

        val sortedApps = mergedByPkg.values
            .filter { it.rx > 0L || it.tx > 0L }
            .sortedWith(
                compareByDescending<AppUsageEntry> { it.rx + it.tx }
                    .thenBy { it.pkg }
            )

        if (sortedApps.isEmpty()) return emptyList()

        val kept = ArrayList<AppUsageEntry>(minOf(sortedApps.size, MAX_INDIVIDUAL_APPS + 1))
        var otherRx = 0L
        var otherTx = 0L

        for (entry in sortedApps) {
            val total = entry.rx + entry.tx
            if (total >= SMALL_APP_THRESHOLD_BYTES && kept.size < MAX_INDIVIDUAL_APPS) {
                kept.add(entry)
            } else {
                otherRx += entry.rx
                otherTx += entry.tx
            }
        }

        if (otherRx > 0L || otherTx > 0L) {
            kept.add(
                AppUsageEntry(
                    pkg = OTHER_SMALL_APPS_PKG,
                    name = OTHER_SMALL_APPS_NAME,
                    rx = otherRx,
                    tx = otherTx,
                )
            )
        }

        return kept
    }
}

class AndroidUidPackageLookup(private val packageManager: PackageManager) : UidPackageLookup {
    override fun getPackagesForUid(uid: Int): List<String> {
        return try {
            packageManager.getPackagesForUid(uid)?.toList().orEmpty()
        } catch (_: SecurityException) {
            emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    override fun isLaunchable(pkg: String): Boolean {
        return try {
            packageManager.getLaunchIntentForPackage(pkg) != null
        } catch (_: Exception) {
            false
        }
    }

    override fun getApplicationLabel(pkg: String): String? {
        return try {
            val appInfo = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(appInfo).toString()
        } catch (_: Exception) {
            null
        }
    }

    override fun getNameForUid(uid: Int): String? {
        return try {
            packageManager.getNameForUid(uid)
        } catch (_: SecurityException) {
            null
        } catch (_: Exception) {
            null
        }
    }
}

class AndroidPlatformUsageSource(context: Context) : PlatformUsageSource {
    private val appContext = context.applicationContext
    private val networkStatsManager: NetworkStatsManager? =
        appContext.getSystemService(Context.NETWORK_STATS_SERVICE) as? NetworkStatsManager
    private val connectivityManager: ConnectivityManager? =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val powerManager: PowerManager? =
        appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val appOpsManager: AppOpsManager? =
        appContext.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager

    override fun hasUsageAccess(): Boolean {
        val manager = appOpsManager ?: return false
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            manager.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                appContext.packageName,
            )
        } else {
            manager.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                appContext.packageName,
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    override fun isBatteryUnrestricted(): Boolean {
        return powerManager?.isIgnoringBatteryOptimizations(appContext.packageName) ?: false
    }

    @Suppress("DEPRECATION")
    override fun detectIsHomeNetwork(homeGateway: String, homeDnsPrefix: String): Boolean? {
        val cm = connectivityManager ?: return false
        val activeNetwork = cm.activeNetwork ?: return false
        val activeCaps = cm.getNetworkCapabilities(activeNetwork) ?: return false

        val wifiNetwork = when {
            activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> activeNetwork
            activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> {
                cm.allNetworks.firstOrNull { network ->
                    val caps = cm.getNetworkCapabilities(network)
                    caps != null &&
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                }
            }
            else -> null
        }

        if (wifiNetwork == null) {
            return HomeNetworkDetector.evaluate(
                isOnWifi = false,
                defaultGateways = emptyList(),
                dnsServers = emptyList(),
                homeGateway = homeGateway,
                homeDnsPrefix = homeDnsPrefix,
            )
        }

        val linkProps = cm.getLinkProperties(wifiNetwork)
        val gateways = linkProps?.routes.orEmpty().mapNotNull { route ->
            if (route.isDefaultRoute) route.gateway?.hostAddress else null
        }
        val dnsServers = linkProps?.dnsServers.orEmpty().mapNotNull { it.hostAddress }

        return HomeNetworkDetector.evaluate(
            isOnWifi = true,
            defaultGateways = gateways,
            dnsServers = dnsServers,
            homeGateway = homeGateway,
            homeDnsPrefix = homeDnsPrefix,
        )
    }

    @Suppress("DEPRECATION")
    override fun queryWifiDeviceTotal(startMs: Long, endMs: Long): RawTrafficTotals {
        val nsm = networkStatsManager
            ?: throw IllegalStateException("NetworkStatsManager unavailable on this device")
        val bucket = nsm.querySummaryForDevice(ConnectivityManager.TYPE_WIFI, null, startMs, endMs)
        return RawTrafficTotals(
            rxBytes = bucket?.rxBytes?.coerceAtLeast(0L) ?: 0L,
            txBytes = bucket?.txBytes?.coerceAtLeast(0L) ?: 0L,
        )
    }

    @Suppress("DEPRECATION")
    override fun queryMobileDeviceTotalOrZero(startMs: Long, endMs: Long): RawTrafficTotals {
        val nsm = networkStatsManager ?: return RawTrafficTotals(0L, 0L)
        return try {
            val bucket = nsm.querySummaryForDevice(ConnectivityManager.TYPE_MOBILE, null, startMs, endMs)
            RawTrafficTotals(
                rxBytes = bucket?.rxBytes?.coerceAtLeast(0L) ?: 0L,
                txBytes = bucket?.txBytes?.coerceAtLeast(0L) ?: 0L,
            )
        } catch (_: SecurityException) {
            RawTrafficTotals(0L, 0L)
        } catch (_: RemoteException) {
            RawTrafficTotals(0L, 0L)
        } catch (_: IllegalArgumentException) {
            RawTrafficTotals(0L, 0L)
        }
    }

    @Suppress("DEPRECATION")
    override fun readWifiAppBuckets(
        startMs: Long,
        endMs: Long,
        consumer: (uid: Int, tag: Int, rxBytes: Long, txBytes: Long) -> Unit,
    ) {
        val nsm = networkStatsManager
            ?: throw IllegalStateException("NetworkStatsManager unavailable on this device")
        val stats: NetworkStats? = nsm.querySummary(ConnectivityManager.TYPE_WIFI, null, startMs, endMs)
        if (stats == null) return
        try {
            val bucket = NetworkStats.Bucket()
            while (stats.hasNextBucket()) {
                stats.getNextBucket(bucket)
                consumer(bucket.uid, bucket.tag, bucket.rxBytes, bucket.txBytes)
            }
        } finally {
            stats.close()
        }
    }
}

data class DeviceMetadata(
    val deviceModel: String,
    val androidVersion: String,
    val appVersion: String,
) {
    companion object {
        fun fromBuild(): DeviceMetadata = DeviceMetadata(
            deviceModel = FamilySyncPreferences.defaultDeviceModelName(),
            androidVersion = Build.VERSION.RELEASE.orEmpty().ifBlank { Build.VERSION.SDK_INT.toString() },
            appVersion = "${BuildConfig.VERSION_NAME}-family",
        )
    }
}

class UsageSnapshotCollector(
    private val usageSource: PlatformUsageSource,
    private val uidLookup: UidPackageLookup,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val deviceMetadataProvider: () -> DeviceMetadata = { DeviceMetadata.fromBuild() },
    private val preferredTimezoneId: String = DateWindowBuilder.DEFAULT_TIMEZONE_ID,
) {

    fun hasUsageAccess(): Boolean = usageSource.hasUsageAccess()

    fun isBatteryUnrestricted(): Boolean = usageSource.isBatteryUnrestricted()

    fun collect(
        deviceId: String,
        deviceName: String,
        config: EffectiveFamilySyncConfig,
    ): DeviceUsagePayload {
        val zoneId = DateWindowBuilder.resolveZoneId(preferredTimezoneId)
        val metadata = deviceMetadataProvider()
        val sanitizedName = FamilySyncPreferences.sanitizeDeviceName(deviceName)
        val batteryUnrestricted = usageSource.isBatteryUnrestricted()
        val isHomeNetwork = usageSource.detectIsHomeNetwork(
            homeGateway = config.homeGateway,
            homeDnsPrefix = config.homeDnsPrefix,
        )

        if (!usageSource.hasUsageAccess()) {
            return buildHeartbeatPayload(
                deviceId = deviceId,
                deviceName = sanitizedName,
                metadata = metadata,
                batteryUnrestricted = batteryUnrestricted,
                isHomeNetwork = isHomeNetwork,
                timezoneId = zoneId.id,
            )
        }

        val nowMs = clockMillis()
        val windows = DateWindowBuilder.buildRollingSevenDays(nowMs = nowMs, zoneId = zoneId)
        val uidCache = HashMap<Int, ResolvedUidApp>()
        val days = ArrayList<DailyUsageEntry>(windows.size)

        try {
            for (window in windows) {
                val wifiTotals = usageSource.queryWifiDeviceTotal(window.startMs, window.endMs)
                val mobileTotals = usageSource.queryMobileDeviceTotalOrZero(window.startMs, window.endMs)

                val accumulator = WifiAppAggregator.BucketAccumulator()
                usageSource.readWifiAppBuckets(window.startMs, window.endMs) { uid, tag, rx, tx ->
                    accumulator.add(uid, tag, rx, tx)
                }

                val apps = WifiAppAggregator.buildAppBreakdown(
                    uidTotals = accumulator.totalsByUid(),
                    lookup = uidLookup,
                    uidCache = uidCache,
                )

                days.add(
                    DailyUsageEntry(
                        date = window.dateIso,
                        wifiRxBytes = wifiTotals.rxBytes.coerceAtLeast(0L),
                        wifiTxBytes = wifiTotals.txBytes.coerceAtLeast(0L),
                        mobileRxBytes = mobileTotals.rxBytes.coerceAtLeast(0L),
                        mobileTxBytes = mobileTotals.txBytes.coerceAtLeast(0L),
                        apps = apps,
                    )
                )
            }
        } catch (_: SecurityException) {
            return buildHeartbeatPayload(
                deviceId = deviceId,
                deviceName = sanitizedName,
                metadata = metadata,
                batteryUnrestricted = batteryUnrestricted,
                isHomeNetwork = isHomeNetwork,
                timezoneId = zoneId.id,
            )
        }

        return DeviceUsagePayload(
            deviceId = deviceId,
            deviceName = sanitizedName,
            deviceModel = metadata.deviceModel,
            androidVersion = metadata.androidVersion,
            appVersion = metadata.appVersion,
            usageAccessGranted = true,
            batteryUnrestricted = batteryUnrestricted,
            isHomeNetwork = isHomeNetwork,
            timezone = zoneId.id,
            days = days,
        )
    }

    private fun buildHeartbeatPayload(
        deviceId: String,
        deviceName: String,
        metadata: DeviceMetadata,
        batteryUnrestricted: Boolean,
        isHomeNetwork: Boolean?,
        timezoneId: String,
    ): DeviceUsagePayload = DeviceUsagePayload(
        deviceId = deviceId,
        deviceName = deviceName,
        deviceModel = metadata.deviceModel,
        androidVersion = metadata.androidVersion,
        appVersion = metadata.appVersion,
        usageAccessGranted = false,
        batteryUnrestricted = batteryUnrestricted,
        isHomeNetwork = isHomeNetwork,
        timezone = timezoneId,
        days = emptyList(),
    )
}
