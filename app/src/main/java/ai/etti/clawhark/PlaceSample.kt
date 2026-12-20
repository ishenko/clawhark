package ai.etti.clawhark

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.SystemClock
import java.util.Locale
import kotlin.math.ceil

/** Cached fixes only. Never request updates, start GPS, or assign upload-time coordinates. */
internal object PlaceSample {
    private const val PREFS = "pilot_places"
    private const val DEST = "destination"

    fun encode(offset: Long, lat: Double, lon: Double, ageMs: Long, accuracy: Float): String? {
        if (offset !in 0L..1800L || lat !in -90.0..90.0 || lon !in -180.0..180.0 ||
            ageMs !in 0L..600000L || !accuracy.isFinite() || accuracy <= 0 || accuracy > 500) return null
        return String.format(Locale.US, "%d,%.3f,%.3f,%d,%d",
            offset, lat, lon, ageMs, ceil(accuracy).toInt().coerceAtLeast(100))
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun allowed(context: Context) = PilotDelivery.enabled(context) &&
        context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun enabled(context: Context) = allowed(context) && prefs(context).getString(DEST, null) == PilotDelivery.host(context)

    @Synchronized
    fun set(context: Context, on: Boolean) {
        val editor = prefs(context).edit().clear()
        if (on && allowed(context)) editor.putString(DEST, PilotDelivery.host(context))
        editor.apply()
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    fun sample(context: Context, timestamp: String, offset: Long) {
        if (!enabled(context)) return
        val existing = prefs(context).getString(timestamp, null)
        val last = existing?.substringAfterLast(';')?.substringBefore(',')?.toLongOrNull()
        if (last != null && offset - last < 300) return
        val manager = context.getSystemService(LocationManager::class.java) ?: return
        if (!manager.isLocationEnabled) return
        val cached = listOf(LocationManager.PASSIVE_PROVIDER, LocationManager.NETWORK_PROVIDER,
            LocationManager.GPS_PROVIDER, "fused").mapNotNull { provider ->
            try {
                manager.getLastKnownLocation(provider)
            } catch (_: IllegalArgumentException) {
                null // Provider not installed on this watch.
            } catch (_: SecurityException) {
                null // Approximate-only grant, permission revoked or app in background.
            }
        }
        val point = cached.filter { it.hasAccuracy() && it.accuracy in 0f..500f }
            .maxByOrNull { it.elapsedRealtimeNanos } ?: return
        val age = SystemClock.elapsedRealtimeNanos() - point.elapsedRealtimeNanos
        if (age < 0) return
        val value = encode(offset, point.latitude, point.longitude, age / 1_000_000L, point.accuracy) ?: return
        prefs(context).edit().putString(timestamp, if (existing == null) value else "$existing;$value").apply()
    }

    fun forUpload(context: Context, timestamp: String): String? =
        if (enabled(context)) prefs(context).getString(timestamp, null) else null

    fun forget(context: Context, timestamp: String) {
        prefs(context).edit().remove(timestamp).apply()
    }
}
