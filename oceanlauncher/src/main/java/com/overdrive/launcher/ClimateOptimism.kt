package com.overdrive.launcher

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.overdrive.rails.CommandResult
import com.overdrive.rails.RailsClient
import com.overdrive.rails.VehicleCommand
import com.overdrive.rails.VehicleSnapshot
import kotlin.math.abs

/**
 * Instant climate feedback for the launcher's own controls.
 *
 * Climate snapshots are updated by the core poll (several seconds on DiLink 3), so the bar, sheet and
 * panels used to show the old temperature/fan/switches until the next poll and gave no sign a tap had
 * been heard. This keeps a short-lived override per climate field: the command is sent to core and
 * the override is shown at once; it is dropped when the real snapshot catches up, when core rejects
 * the command, or after a hold so a stuck command never lies forever. Switches the car never reads
 * back (A/C compressor / fan-only) stay as confirmed until the car or a later command says otherwise.
 */
object ClimateOptimism {
    interface Listener {
        fun onClimateChanged()
    }

    private enum class Field {
        CLIMATE_ON, CLIMATE_AUTO, SYNC, FAN, RECIRC, DEFROST_FRONT, DEFROST_REAR,
        STEERING_HEAT, AIR_DIRECTION, AC_COMPRESSOR, VENT_ONLY,
        SEAT_HEAT_0, SEAT_HEAT_1, SEAT_VENT_0, SEAT_VENT_1,
        DRIVER_TEMP, PASSENGER_TEMP
    }

    private class Pending(
        val field: Field,
        var owner: Long,
        var intTarget: Int = 0,
        var floatTarget: Float = Float.NaN,
        var baseInt: Int = VehicleSnapshot.UNKNOWN,
        var baseFloat: Float = Float.NaN,
        var expiresAt: Long,
        var confirmed: Boolean = false,
        var latch: Boolean = false
    )

    private const val PENDING_MS = 12_000L
    private const val CONFIRMED_HOLD_MS = 8_000L
    private const val TEMP_MIN = 17f
    private const val TEMP_MAX = 33f
    private const val FAN_MIN = 1
    private const val FAN_MAX = 7

    private val main = Handler(Looper.getMainLooper())
    private val listeners = ArrayList<Listener>()
    private val pending = LinkedHashMap<Field, Pending>()
    private var raw: VehicleSnapshot? = null
    private var ownerSeq = 1L

    private val expiryRunnable = Runnable {
        expireDue()
        scheduleExpiry()
    }

    fun addListener(l: Listener) {
        if (!listeners.contains(l)) listeners.add(l)
    }

    fun removeListener(l: Listener) {
        listeners.remove(l)
    }

    /** Main thread. Call with the raw snapshot from core (a copy the caller does not mutate). */
    fun observe(snapshot: VehicleSnapshot) {
        raw = snapshot
        if (reconcile()) notifyListeners()
        scheduleExpiry()
    }

    /** The snapshot with the pending climate feedback applied; returns [source] untouched when idle. */
    fun effective(source: VehicleSnapshot?): VehicleSnapshot? {
        if (source == null) return null
        if (pending.isEmpty()) return source
        val out = source.copy()
        for (p in pending.values) applyOverride(out, p)
        return out
    }

    /**
     * Sends [cmd] to core and applies its optimistic state at once. [callback] receives the same
     * REQUESTED / CONFIRMED / REVERTED results as [RailsClient.command].
     */
    fun send(cmd: VehicleCommand, rails: RailsClient?, callback: RailsClient.CommandCallback? = null) {
        val owner = ownerSeq++
        val now = SystemClock.uptimeMillis()
        if (applyCommand(cmd, owner, now)) notifyListeners()
        scheduleExpiry()
        if (rails == null) {
            if (removeOwned(owner)) notifyListeners()
            callback?.onCommandResult(CommandResult.of(cmd, CommandResult.PHASE_REVERTED,
                CommandResult.REASON_NOT_CONNECTED, "not connected to core"))
            return
        }
        try {
            rails.command(cmd, object : RailsClient.CommandCallback {
                override fun onCommandResult(result: CommandResult) {
                    when (result.phase) {
                        CommandResult.PHASE_REQUESTED -> {}
                        CommandResult.PHASE_CONFIRMED -> onConfirmed(owner)
                        else -> if (removeOwned(owner)) notifyListeners()
                    }
                    callback?.onCommandResult(result)
                }
            })
        } catch (t: Throwable) {
            if (removeOwned(owner)) notifyListeners()
            callback?.onCommandResult(CommandResult.of(cmd, CommandResult.PHASE_REVERTED,
                CommandResult.REASON_NOT_CONNECTED, t.message ?: "not sent"))
        }
    }

    // ── Command → optimistic target ──────────────────────────────────────────────────────────────────────

    private fun applyCommand(cmd: VehicleCommand, owner: Long, now: Long): Boolean {
        var changed = false
        val s = raw
        when (cmd.type) {
            VehicleCommand.CLIMATE_ON -> {
                val wasOff = effInt(Field.CLIMATE_ON) != VehicleSnapshot.YES
                changed = setInt(Field.CLIMATE_ON, VehicleSnapshot.YES, owner, now) or changed
                if (wasOff && s != null) {
                    val fan = effInt(Field.FAN)
                    if (fan == VehicleSnapshot.UNKNOWN || fan <= 0) {
                        changed = setInt(Field.FAN, 1, owner, now) or changed
                    }
                }
            }
            VehicleCommand.CLIMATE_OFF -> changed = setInt(Field.CLIMATE_ON, VehicleSnapshot.NO, owner, now) or changed
            VehicleCommand.CLIMATE_SET_TEMP -> {
                val t = cmd.floatArg
                if (!t.isNaN()) {
                    val clamped = t.coerceIn(TEMP_MIN, TEMP_MAX)
                    when (cmd.intArg) {
                        1 -> changed = setFloat(Field.DRIVER_TEMP, clamped, owner, now) or changed
                        2 -> changed = setFloat(Field.PASSENGER_TEMP, clamped, owner, now) or changed
                        else -> {
                            changed = setFloat(Field.DRIVER_TEMP, clamped, owner, now) or changed
                            changed = setFloat(Field.PASSENGER_TEMP, clamped, owner, now) or changed
                        }
                    }
                }
            }
            VehicleCommand.CLIMATE_STEP_TEMP -> {
                val f = cmd.floatArg
                if (!f.isNaN() && f != 0f) {
                    var n = Math.round(f)
                    if (n == 0) n = if (f > 0f) 1 else -1
                    if (cmd.intArg == 2) {
                        val cur = effFloat(Field.PASSENGER_TEMP)
                        if (!cur.isNaN()) {
                            val delta = n * notchStep(cur)
                            changed = setFloat(Field.PASSENGER_TEMP, (cur + delta).coerceIn(TEMP_MIN, TEMP_MAX), owner, now) or changed
                        }
                    } else {
                        val cur = effFloat(Field.DRIVER_TEMP)
                        if (!cur.isNaN()) {
                            val delta = n * notchStep(cur)
                            val target = (cur + delta).coerceIn(TEMP_MIN, TEMP_MAX)
                            changed = setFloat(Field.DRIVER_TEMP, target, owner, now) or changed
                            if (cmd.intArg == 0) changed = setFloat(Field.PASSENGER_TEMP, target, owner, now) or changed
                        }
                    }
                }
            }
            VehicleCommand.CLIMATE_SET_FAN -> {
                if (cmd.intArg in FAN_MIN..FAN_MAX) changed = setInt(Field.FAN, cmd.intArg, owner, now) or changed
            }
            VehicleCommand.CLIMATE_STEP_FAN -> {
                val cur = effInt(Field.FAN)
                if (cur != VehicleSnapshot.UNKNOWN && cur > 0) {
                    val next = (cur + cmd.intArg).coerceIn(FAN_MIN, FAN_MAX)
                    changed = setInt(Field.FAN, next, owner, now) or changed
                }
            }
            VehicleCommand.CLIMATE_SET_AUTO ->
                changed = setInt(Field.CLIMATE_AUTO, if (cmd.intArg == 1) VehicleSnapshot.YES else VehicleSnapshot.NO, owner, now) or changed
            VehicleCommand.CLIMATE_SET_SYNC ->
                changed = setInt(Field.SYNC, if (cmd.intArg == 1) VehicleSnapshot.YES else VehicleSnapshot.NO, owner, now) or changed
            VehicleCommand.CLIMATE_SET_FAN_ONLY -> {
                val fanOnly = cmd.intArg == 1
                changed = setInt(Field.VENT_ONLY, if (fanOnly) VehicleSnapshot.YES else VehicleSnapshot.NO, owner, now) or changed
                changed = setInt(Field.AC_COMPRESSOR, if (fanOnly) VehicleSnapshot.NO else VehicleSnapshot.YES, owner, now) or changed
            }
            VehicleCommand.CLIMATE_SET_RECIRC ->
                changed = setInt(Field.RECIRC, if (cmd.intArg == 1) VehicleSnapshot.YES else VehicleSnapshot.NO, owner, now) or changed
            VehicleCommand.CLIMATE_SET_DEFROST -> {
                val field = if (cmd.intArg == 1) Field.DEFROST_REAR else Field.DEFROST_FRONT
                changed = setInt(field, if (cmd.intArg2 == 1) VehicleSnapshot.YES else VehicleSnapshot.NO, owner, now) or changed
            }
            VehicleCommand.CLIMATE_SET_AIRFLOW -> changed = setInt(Field.AIR_DIRECTION, cmd.intArg, owner, now) or changed
            VehicleCommand.CLIMATE_SET_STEERING_HEAT ->
                changed = setInt(Field.STEERING_HEAT, if (cmd.intArg == 1) VehicleSnapshot.YES else VehicleSnapshot.NO, owner, now) or changed
            VehicleCommand.SEAT_SET_HEAT -> {
                val field = if (cmd.intArg == 1) Field.SEAT_HEAT_1 else Field.SEAT_HEAT_0
                changed = setInt(field, cmd.intArg2.coerceIn(0, 2), owner, now) or changed
            }
            VehicleCommand.SEAT_SET_VENT -> {
                val field = if (cmd.intArg == 1) Field.SEAT_VENT_1 else Field.SEAT_VENT_0
                changed = setInt(field, cmd.intArg2.coerceIn(0, 2), owner, now) or changed
            }
        }
        return changed
    }

    /** A Celsius dial changes 1 °C per notch; a Fahrenheit dial read back in °C moves ~0.56 °C per notch. */
    private fun notchStep(curC: Float): Float {
        if (!curC.isFinite()) return 1f
        return if (abs(curC - Math.round(curC)) > 0.05f) 5f / 9f else 1f
    }

    private fun setInt(field: Field, target: Int, owner: Long, now: Long): Boolean {
        val rv = rawInt(field)
        val existing = pending[field]
        val oldTarget = existing?.intTarget
        if (rv != VehicleSnapshot.UNKNOWN && rv == target) {
            if (existing == null) return false
            pending.remove(field)
            return true
        }
        val base = existing?.baseInt ?: rv
        val p = existing ?: Pending(field, owner, expiresAt = now + PENDING_MS)
        p.owner = owner
        p.intTarget = target
        p.baseInt = base
        p.confirmed = false
        p.latch = false
        p.expiresAt = now + PENDING_MS
        pending[field] = p
        return oldTarget != target || existing == null
    }

    private fun setFloat(field: Field, target: Float, owner: Long, now: Long): Boolean {
        val rv = rawFloat(field)
        if (rv.isNaN()) return false
        val existing = pending[field]
        val oldTarget = existing?.floatTarget
        if (abs(rv - target) <= 0.05f) {
            if (existing == null) return false
            pending.remove(field)
            return true
        }
        val base = existing?.baseFloat ?: rv
        val p = existing ?: Pending(field, owner, expiresAt = now + PENDING_MS)
        p.owner = owner
        p.floatTarget = target
        p.baseFloat = base
        p.confirmed = false
        p.latch = false
        p.expiresAt = now + PENDING_MS
        pending[field] = p
        return oldTarget == null || abs(oldTarget - target) > 0.01f
    }

    // ── Results, reconciliation and expiry ──────────────────────────────────────────────────────────────

    private fun onConfirmed(owner: Long) {
        val now = SystemClock.uptimeMillis()
        for (p in pending.values) {
            if (p.owner != owner) continue
            p.confirmed = true
            if (isFloatField(p.field) || isNumericIntField(p.field)) {
                p.expiresAt = maxOf(p.expiresAt, now + CONFIRMED_HOLD_MS)
            } else if (rawInt(p.field) == VehicleSnapshot.UNKNOWN && p.baseInt == VehicleSnapshot.UNKNOWN) {
                // DiLink 3 never reads the compressor / fan-only switch back: keep the accepted state.
                p.latch = true
            } else {
                p.expiresAt = maxOf(p.expiresAt, now + CONFIRMED_HOLD_MS)
            }
        }
        if (reconcile()) notifyListeners()
        scheduleExpiry()
    }

    private fun removeOwned(owner: Long): Boolean {
        var changed = false
        val it = pending.entries.iterator()
        while (it.hasNext()) {
            if (it.next().value.owner == owner) {
                it.remove()
                changed = true
            }
        }
        return changed
    }

    /** Drops overrides core rejected; returns true when what is shown changed. */
    private fun expireDue(): Boolean {
        var changed = false
        val now = SystemClock.uptimeMillis()
        val it = pending.entries.iterator()
        while (it.hasNext()) {
            val p = it.next().value
            if (p.latch) continue
            if (now >= p.expiresAt) {
                it.remove()
                changed = true
            }
        }
        if (changed) notifyListeners()
        return changed
    }

    private fun scheduleExpiry() {
        main.removeCallbacks(expiryRunnable)
        var next = Long.MAX_VALUE
        for (p in pending.values) {
            if (!p.latch) next = minOf(next, p.expiresAt)
        }
        if (next != Long.MAX_VALUE) {
            val delay = (next - SystemClock.uptimeMillis()).coerceAtLeast(50L)
            main.postDelayed(expiryRunnable, delay)
        }
    }

    /** Returns true when a stale/bad override was dropped and the visible state changes. */
    private fun reconcile(): Boolean {
        var visualChanged = false
        val now = SystemClock.uptimeMillis()
        val it = pending.entries.iterator()
        while (it.hasNext()) {
            val p = it.next().value
            if (isFloatField(p.field)) {
                val rv = rawFloat(p.field)
                val target = p.floatTarget
                if (!rv.isNaN() && abs(rv - target) <= 0.26f) {
                    it.remove()
                    continue
                }
                if (now >= p.expiresAt) {
                    it.remove()
                    visualChanged = true
                    continue
                }
                if (!rv.isNaN() && !p.confirmed && p.baseFloat.isFinite()) {
                    val lo = minOf(p.baseFloat, target) - 0.3f
                    val hi = maxOf(p.baseFloat, target) + 0.3f
                    if (rv < lo || rv > hi) {
                        it.remove()
                        visualChanged = true
                    }
                }
            } else {
                val rv = rawInt(p.field)
                val target = p.intTarget
                if (rv == target) {
                    it.remove()
                    continue
                }
                if (p.latch) {
                    if (rv != VehicleSnapshot.UNKNOWN) {
                        it.remove()
                        visualChanged = true
                    }
                    continue
                }
                if (now >= p.expiresAt) {
                    it.remove()
                    visualChanged = true
                    continue
                }
                if (rv != p.baseInt) {
                    if (isNumericIntField(p.field) && p.baseInt != VehicleSnapshot.UNKNOWN) {
                        val lo = minOf(p.baseInt, target)
                        val hi = maxOf(p.baseInt, target)
                        if (rv < lo || rv > hi) {
                            it.remove()
                            visualChanged = true
                        }
                    } else if (rv != VehicleSnapshot.UNKNOWN || p.baseInt != VehicleSnapshot.UNKNOWN) {
                        it.remove()
                        visualChanged = true
                    }
                }
            }
        }
        return visualChanged
    }

    private fun isFloatField(f: Field) = f == Field.DRIVER_TEMP || f == Field.PASSENGER_TEMP

    private fun isNumericIntField(f: Field) = f == Field.FAN

    // ── Raw / effective values ──────────────────────────────────────────────────────────────────────────

    private fun rawInt(f: Field): Int {
        val s = raw ?: return VehicleSnapshot.UNKNOWN
        return when (f) {
            Field.CLIMATE_ON -> s.climateOn
            Field.CLIMATE_AUTO -> s.climateAuto
            Field.SYNC -> s.sync
            Field.FAN -> s.fanLevel
            Field.RECIRC -> s.recirc
            Field.DEFROST_FRONT -> s.defrostFront
            Field.DEFROST_REAR -> s.defrostRear
            Field.STEERING_HEAT -> s.steeringHeat
            Field.AIR_DIRECTION -> s.airDirection
            Field.AC_COMPRESSOR -> s.acCompressor
            Field.VENT_ONLY -> s.ventOnly
            Field.SEAT_HEAT_0 -> s.seatHeat.getOrElse(0) { VehicleSnapshot.UNKNOWN }
            Field.SEAT_HEAT_1 -> s.seatHeat.getOrElse(1) { VehicleSnapshot.UNKNOWN }
            Field.SEAT_VENT_0 -> s.seatVent.getOrElse(0) { VehicleSnapshot.UNKNOWN }
            Field.SEAT_VENT_1 -> s.seatVent.getOrElse(1) { VehicleSnapshot.UNKNOWN }
            Field.DRIVER_TEMP -> VehicleSnapshot.UNKNOWN
            Field.PASSENGER_TEMP -> VehicleSnapshot.UNKNOWN
        }
    }

    private fun rawFloat(f: Field): Float {
        val s = raw ?: return Float.NaN
        return when (f) {
            Field.DRIVER_TEMP -> s.driverTempC
            Field.PASSENGER_TEMP -> s.passengerTempC
            else -> Float.NaN
        }
    }

    private fun effInt(f: Field): Int = pending[f]?.intTarget ?: rawInt(f)

    private fun effFloat(f: Field): Float {
        pending[f]?.let { return it.floatTarget }
        return rawFloat(f)
    }

    private fun applyOverride(out: VehicleSnapshot, p: Pending) {
        when (p.field) {
            Field.CLIMATE_ON -> out.climateOn = p.intTarget
            Field.CLIMATE_AUTO -> out.climateAuto = p.intTarget
            Field.SYNC -> out.sync = p.intTarget
            Field.FAN -> out.fanLevel = p.intTarget
            Field.RECIRC -> out.recirc = p.intTarget
            Field.DEFROST_FRONT -> out.defrostFront = p.intTarget
            Field.DEFROST_REAR -> out.defrostRear = p.intTarget
            Field.STEERING_HEAT -> out.steeringHeat = p.intTarget
            Field.AIR_DIRECTION -> out.airDirection = p.intTarget
            Field.AC_COMPRESSOR -> out.acCompressor = p.intTarget
            Field.VENT_ONLY -> out.ventOnly = p.intTarget
            Field.SEAT_HEAT_0 -> if (out.seatHeat.isNotEmpty()) out.seatHeat[0] = p.intTarget
            Field.SEAT_HEAT_1 -> if (out.seatHeat.size > 1) out.seatHeat[1] = p.intTarget
            Field.SEAT_VENT_0 -> if (out.seatVent.isNotEmpty()) out.seatVent[0] = p.intTarget
            Field.SEAT_VENT_1 -> if (out.seatVent.size > 1) out.seatVent[1] = p.intTarget
            Field.DRIVER_TEMP -> out.driverTempC = p.floatTarget
            Field.PASSENGER_TEMP -> out.passengerTempC = p.floatTarget
        }
    }

    private fun notifyListeners() {
        for (l in listeners.toTypedArray()) {
            try {
                l.onClimateChanged()
            } catch (_: Throwable) {
            }
        }
    }
}
