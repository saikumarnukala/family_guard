package family.guard

import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.location.LocationManager
import android.os.BatteryManager
import android.os.CancellationSignal
import android.os.Process
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import kotlin.coroutines.resume

object DeviceInsights {
    fun hasUsageAccess(context: Context): Boolean = context.getSystemService(AppOpsManager::class.java)
        .unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED
    fun report(context: Context, includeUsage: Boolean): JSONObject {
        val battery = context.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val result = JSONObject()
        if (battery in 0..100) result.put("battery", battery)
        if (includeUsage && hasUsageAccess(context)) {
            val start = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val stats = context.getSystemService(UsageStatsManager::class.java).queryAndAggregateUsageStats(start, System.currentTimeMillis())
            val usage = JSONArray()
            stats.values.sortedByDescending { it.totalTimeInForeground }.filter { it.totalTimeInForeground >= 60_000 }.take(30).forEach {
                val label = runCatching { context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(it.packageName, 0)).toString() }.getOrDefault(it.packageName)
                usage.put(JSONObject().put("name", label).put("minutes", it.totalTimeInForeground / 60_000))
            }
            result.put("usage", usage)
        }
        return result
    }
    @Suppress("MissingPermission")
    suspend fun location(context: Context): JSONObject? = withTimeoutOrNull(20_000) {
        val manager = context.getSystemService(LocationManager::class.java)
        val provider = when {
            manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            manager.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            else -> return@withTimeoutOrNull null
        }
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            suspendCancellableCoroutine { continuation ->
                val cancel = CancellationSignal()
                continuation.invokeOnCancellation { cancel.cancel() }
                manager.getCurrentLocation(provider, cancel, context.mainExecutor) { location ->
                    if (continuation.isActive) continuation.resume(location?.let {
                        JSONObject().put("latitude", it.latitude).put("longitude", it.longitude)
                    })
                }
            }
        } else {
            // Android 10 has no getCurrentLocation; accept only a recent cached fix.
            manager.getLastKnownLocation(provider)?.takeIf {
                android.os.SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos < 120_000_000_000L
            }?.let { JSONObject().put("latitude", it.latitude).put("longitude", it.longitude) }
        }
    }
}
