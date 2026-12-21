package com.nova.agent.routines.triggers

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.CancellationSignal
import android.os.SystemClock
import com.nova.agent.context.SavedPlace
import com.nova.agent.core.EventLog
import com.nova.agent.graph
import com.nova.agent.security.EncryptedListStore
import com.nova.agent.security.KeystoreCipher
import com.nova.agent.security.Sealer
import java.io.File
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Place pins, encrypted with their own Keystore key in app storage that is excluded from backup.
 * Only the user sets one (standing there); pins whose place was forgotten or whose address changed
 * are dropped ([prune]).
 */
class PlacePinStore(
    dir: File,
    scope: CoroutineScope,
    log: EventLog,
    sealer: Sealer = KeystoreCipher(KEY_ALIAS),
    io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val store = EncryptedListStore(File(dir, FILE), sealer, scope, log, io, "Place pins", PlacePins::encode, PlacePins::decode)
    val all: StateFlow<List<PlacePin>> = store.all

    suspend fun awaitLoaded() = store.awaitLoaded()
    fun pins(): List<PlacePin> = store.current

    suspend fun set(place: SavedPlace, lat: Double, lon: Double) {
        val pin = PlacePins.pin(place, lat, lon)
        store.update { list -> list.filterNot { it.placeKey == pin.placeKey } + pin }
    }

    suspend fun prune(places: List<SavedPlace>) = store.update { list ->
        val kept = PlacePins.prune(list, places)
        if (kept.size == list.size) list else kept
    }

    suspend fun clear() = store.clear()

    companion object {
        const val FILE = "memory/pins.bin"
        const val KEY_ALIAS = "nova_pins_v1"
    }
}

/** Location permission and fixes, on the phone only. */
class Locator(private val context: Context) {
    private val manager = context.getSystemService(LocationManager::class.java)

    val hasFine: Boolean get() = granted(Manifest.permission.ACCESS_FINE_LOCATION)
    val hasBackground: Boolean get() = granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)

    private fun granted(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    /**
     * A fix for "Use where I am now", or null (no permission, location off, timed out). A last-known
     * fix from the last two minutes is used as is; otherwise every enabled provider is asked at once
     * and the first answer wins (without Play Services the fused provider may never answer).
     */
    @SuppressLint("MissingPermission")
    suspend fun current(timeoutMs: Long = 20_000): Location? {
        if (!hasFine) return null
        newest(FRESH_MS)?.let { return it }
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER)
            .filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
        if (providers.isEmpty()) return null
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val signals = providers.map { CancellationSignal() }
                cont.invokeOnCancellation { signals.forEach(CancellationSignal::cancel) }
                providers.forEachIndexed { i, p ->
                    runCatching {
                        manager.getCurrentLocation(p, signals[i], context.mainExecutor) { fix ->
                            if (fix != null && cont.isActive) {
                                signals.forEach(CancellationSignal::cancel)
                                cont.resume(fix)
                            }
                        }
                    }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun newest(maxAgeMs: Long): Location? =
        manager.allProviders.mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            // Age by the boot clock: a fix's wall-clock time can be off (GNSS time, a clock change).
            .maxByOrNull { it.elapsedRealtimeNanos }
            ?.takeIf { (SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos) / 1_000_000 < maxAgeMs }

    /**
     * Whether the phone is inside the circle: the newest fix from the last 10 minutes, else a fresh one
     * (up to 10 s). Null when there is none; the fix never leaves this function.
     */
    @SuppressLint("MissingPermission")
    suspend fun insideNow(lat: Double, lon: Double, radiusM: Float): Boolean? {
        if (!hasFine) return null
        val fix = newest(RECENT_MS) ?: current(INSIDE_WAIT_MS) ?: return null
        val d = FloatArray(1)
        Location.distanceBetween(fix.latitude, fix.longitude, lat, lon, d)
        return d[0] <= radiusM
    }

    private companion object {
        const val RECENT_MS = 10 * 60_000L
        const val FRESH_MS = 2 * 60_000L
        const val INSIDE_WAIT_MS = 10_000L
    }
}

/**
 * Framework proximity alerts (no Google Play Services). One explicit PendingIntent per routine to
 * the non-exported [FenceReceiver]; it must be mutable because LocationManager adds the
 * entering/leaving extra.
 */
class AndroidFences(private val context: Context, private val locator: Locator, private val log: EventLog) : FencePort {
    private val manager = context.getSystemService(LocationManager::class.java)

    override fun isRegistered(routineId: String) = pending(routineId, PendingIntent.FLAG_NO_CREATE) != null

    @SuppressLint("MissingPermission")
    override fun add(routineId: String, lat: Double, lon: Double, radiusM: Float) {
        if (!locator.hasFine) return
        val pi = pending(routineId, PendingIntent.FLAG_UPDATE_CURRENT) ?: return
        try {
            manager.addProximityAlert(lat, lon, radiusM, -1, pi)
        } catch (e: Exception) {
            log.error("TRIGGER couldn't add a place trigger (${e.javaClass.simpleName})")
            pi.cancel()
        }
    }

    override fun remove(routineId: String) {
        val pi = pending(routineId, PendingIntent.FLAG_NO_CREATE) ?: return
        runCatching { manager.removeProximityAlert(pi) }
        pi.cancel()
    }

    private fun pending(routineId: String, flags: Int): PendingIntent? = PendingIntent.getBroadcast(
        context, 0,
        Intent(FenceReceiver.ACTION_FENCE, Uri.fromParts(FenceReceiver.SCHEME, routineId, null), context, FenceReceiver::class.java),
        PendingIntent.FLAG_MUTABLE or flags,
    )
}

/** Fence state in SharedPreferences: hashes, two flags and a time per routine. */
class FencePrefs(context: Context) : FenceStatePort {
    private val prefs = context.getSharedPreferences("nova_fence_state", Context.MODE_PRIVATE)

    override fun load(): Map<String, FenceState> = prefs.all.mapNotNull { (id, v) ->
        val f = (v as? String)?.split('|') ?: return@mapNotNull null
        if (f.size != 4) return@mapNotNull null
        id to FenceState(f[0], f[1] == "1", f[2] == "1", f[3].toLongOrNull() ?: 0L)
    }.toMap()

    override fun save(state: Map<String, FenceState>) {
        prefs.edit().clear().apply {
            state.forEach { (id, s) ->
                putString(id, "${s.signature}|${if (s.ignoreEnter) 1 else 0}|${if (s.ignoreExit) 1 else 0}|${s.lastFire}")
            }
        }.commit()
    }
}

/** A place trigger's proximity alert. Not exported: only LocationManager holds its PendingIntent. */
class FenceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_FENCE || intent.data?.scheme != SCHEME) return
        val routineId = intent.data?.schemeSpecificPart?.takeIf { it.isNotBlank() } ?: return
        if (!intent.hasExtra(LocationManager.KEY_PROXIMITY_ENTERING)) return
        val entering = intent.getBooleanExtra(LocationManager.KEY_PROXIMITY_ENTERING, false)
        val pending = goAsync()
        val graph = context.graph
        graph.scope.launch {
            try {
                graph.fences.onEvent(routineId, entering)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                graph.log.error("TRIGGER place event failed (${e.javaClass.simpleName})")
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_FENCE = "com.nova.agent.action.FENCE"
        const val SCHEME = "nova-fence"
    }
}
