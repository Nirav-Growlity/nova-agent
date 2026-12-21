package com.nova.agent.routines.triggers

import com.nova.agent.context.Facts
import com.nova.agent.context.SavedPlace
import com.nova.agent.core.EventLog
import com.nova.agent.routines.Routine
import com.nova.agent.routines.TriggerEvent
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Where a remembered place is, set by the user standing there ("Use where I am now"). Kept only
 * on the phone, encrypted (PlacePinStore). [addressHash] ties it to the address it was set for: change
 * the address or forget the place and the pin is dropped.
 */
data class PlacePin(val placeKey: String, val lat: Double, val lon: Double, val addressHash: String)

object PlacePins {
    fun pin(place: SavedPlace, lat: Double, lon: Double) = PlacePin(Facts.matchKey(place.name), lat, lon, hash(place.address))

    /** Pins whose place is still remembered with the same address. */
    fun prune(pins: List<PlacePin>, places: List<SavedPlace>): List<PlacePin> {
        val current = places.associate { Facts.matchKey(it.name) to hash(it.address) }
        return pins.filter { current[it.placeKey] == it.addressHash }
    }

    fun hash(address: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(address.trim().lowercase(Locale.ROOT).toByteArray())
        return bytes.take(12).joinToString("") { "%02x".format(it) }
    }

    fun encode(pins: List<PlacePin>): String =
        pins.joinToString("\n") { "${it.placeKey}\t${it.lat}\t${it.lon}\t${it.addressHash}" }

    fun decode(text: String): List<PlacePin> = text.lines().mapNotNull { line ->
        val f = line.split('\t')
        if (f.size != 4 || f[0].isBlank() || f[3].isBlank()) return@mapNotNull null
        val lat = f[1].toDoubleOrNull()?.takeIf { it in -90.0..90.0 } ?: return@mapNotNull null
        val lon = f[2].toDoubleOrNull()?.takeIf { it in -180.0..180.0 } ?: return@mapNotNull null
        PlacePin(f[0], lat, lon, f[3])
    }
}

/**
 * Per routine: a hash of its fence, the time it last fired, and which first report to ignore.
 * LocationManager reports where the phone is when a fence is added ("entering" when already inside,
 * "exiting" when outside); that is not an arrival or a departure.
 */
data class FenceState(val signature: String, val ignoreEnter: Boolean, val ignoreExit: Boolean, val lastFire: Long)

/** Arrive/leave decisions. Pure, unit-tested. */
object PlaceGate {
    /** GPS wobble at the edge can report enter/exit/enter within minutes; one fire per half hour. */
    const val DEBOUNCE_MS = 30 * 60_000L

    fun armed(signature: String, inside: Boolean?, lastFire: Long) =
        FenceState(signature, ignoreEnter = inside == true, ignoreExit = inside == false, lastFire = lastFire)

    /** Returns whether the routine fires, and the new state. */
    fun event(state: FenceState, arriving: Boolean, entering: Boolean, now: Long): Pair<Boolean, FenceState> {
        val ignored = if (entering) state.ignoreEnter else state.ignoreExit
        val cleared = state.copy(ignoreEnter = false, ignoreExit = false)
        if (ignored || entering != arriving) return false to cleared
        if (state.lastFire != 0L && now - state.lastFire < DEBOUNCE_MS && now >= state.lastFire) return false to cleared
        return true to cleared.copy(lastFire = now)
    }
}

/** LocationManager proximity alerts, one per routine (faked in tests). */
interface FencePort {
    fun isRegistered(routineId: String): Boolean
    fun add(routineId: String, lat: Double, lon: Double, radiusM: Float)
    fun remove(routineId: String)
}

interface FenceStatePort {
    fun load(): Map<String, FenceState>
    fun save(state: Map<String, FenceState>)
}

/**
 * Registers a fence for every arrival or leaving trigger whose place is remembered and pinned, and
 * removes the rest. A fence is only re-added when it changed or is gone (a reboot or an app update
 * clears them), so the arm-time report isn't repeated on every app start. Coordinates go only to
 * LocationManager: never to the log, the saved state or Claude.
 */
class FenceScheduler(
    private val routines: suspend () -> List<Routine>,
    private val places: suspend () -> List<SavedPlace>,
    private val pins: suspend () -> List<PlacePin>,
    private val port: FencePort,
    private val state: FenceStatePort,
    /** Fine and background location are granted. */
    private val allowed: () -> Boolean,
    /** Whether the last known fix is inside the circle; null when there is no recent fix. */
    private val insideNow: (lat: Double, lon: Double, radiusM: Float) -> Boolean?,
    private val fire: suspend (Routine) -> Unit,
    private val clock: () -> Long,
    private val log: EventLog,
) {
    private val lock = Mutex()

    private data class Fence(val routine: Routine, val pin: PlacePin, val arriving: Boolean, val signature: String)

    suspend fun rearm(reason: String, force: Boolean = false) = lock.withLock {
        val wanted = if (allowed()) fences() else emptyMap()
        val before = state.load()
        val after = HashMap<String, FenceState>()
        (before.keys - wanted.keys).forEach { port.remove(it) }
        for ((id, f) in wanted) {
            val prev = before[id]?.takeIf { it.signature == f.signature }
            if (prev != null && !force && port.isRegistered(id)) {
                after[id] = prev
                continue
            }
            port.remove(id)
            port.add(id, f.pin.lat, f.pin.lon, RADIUS_M)
            after[id] = PlaceGate.armed(f.signature, insideNow(f.pin.lat, f.pin.lon, RADIUS_M), prev?.lastFire ?: 0L)
        }
        state.save(after)
        if (wanted.isEmpty() && !allowed() && placeTriggers().isNotEmpty()) {
            log.info("TRIGGER place triggers need location \"Allow all the time\" ($reason)")
        } else if (wanted.isNotEmpty()) {
            log.info("TRIGGER ${wanted.size} place ${if (wanted.size == 1) "trigger" else "triggers"} armed ($reason)")
        }
    }

    /** A proximity alert for [routineId]: [entering] the circle, or leaving it. */
    suspend fun onEvent(routineId: String, entering: Boolean) {
        val routine = lock.withLock {
            val all = state.load()
            val s = all[routineId] ?: return@withLock null
            val routine = routines().firstOrNull { it.id == routineId } ?: return@withLock null
            val event = routine.trigger?.event as? TriggerEvent.Place ?: return@withLock null
            val (fires, next) = PlaceGate.event(s, event.arriving, entering, clock())
            state.save(all + (routineId to next))
            if (fires) log.info("TRIGGER \"${routine.name}\": ${if (event.arriving) "arrived at" else "left"} ${event.place}")
            routine.takeIf { fires }
        } ?: return
        fire(routine)
    }

    private suspend fun placeTriggers() = routines().filter { it.trigger?.event is TriggerEvent.Place }

    private suspend fun fences(): Map<String, Fence> {
        val remembered = places()
        val pinned = PlacePins.prune(pins(), remembered).associateBy { it.placeKey }
        return placeTriggers().mapNotNull { r ->
            val e = r.trigger!!.event as TriggerEvent.Place
            val pin = pinned[Facts.matchKey(e.place)] ?: return@mapNotNull null
            r.id to Fence(r, pin, e.arriving, signature(r.id, pin, e.arriving))
        }.toMap()
    }

    companion object {
        const val RADIUS_M = 150f

        private fun signature(id: String, pin: PlacePin, arriving: Boolean): String {
            val text = "$id\u0000${pin.placeKey}\u0000${pin.lat}\u0000${pin.lon}\u0000$arriving"
            val bytes = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            return bytes.take(12).joinToString("") { "%02x".format(it) }
        }
    }
}
