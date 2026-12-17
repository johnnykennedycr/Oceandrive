package com.overdrive.launcher

import com.overdrive.rails.RailsClient
import com.overdrive.rails.VehicleCommand
import com.overdrive.rails.VehicleSnapshot

/** Shared climate bar key actions, used by both the home bar and the system-wide bar. */
object ClimateActions {
    fun send(action: String, snap: VehicleSnapshot?, cfg: BarConfig, rails: RailsClient?) {
        val s = snap
        fun tempZone(driver: Boolean): Int = when {
            cfg.zones == "single" -> 0
            cfg.zones == "dual" -> if (driver) 1 else 2
            s != null && s.climateZones == 2 -> if (driver) 1 else 2
            else -> 0
        }
        fun send(cmd: VehicleCommand) {
            try { rails?.command(cmd, null) } catch (_: Throwable) {}
        }
        when (action) {
            "temp_driver_up" -> send(VehicleCommand(VehicleCommand.CLIMATE_STEP_TEMP).also { it.intArg = tempZone(true); it.floatArg = 0.5f })
            "temp_driver_down" -> send(VehicleCommand(VehicleCommand.CLIMATE_STEP_TEMP).also { it.intArg = tempZone(true); it.floatArg = -0.5f })
            "temp_pass_up" -> send(VehicleCommand(VehicleCommand.CLIMATE_STEP_TEMP).also { it.intArg = tempZone(false); it.floatArg = 0.5f })
            "temp_pass_down" -> send(VehicleCommand(VehicleCommand.CLIMATE_STEP_TEMP).also { it.intArg = tempZone(false); it.floatArg = -0.5f })
            "fan_cycle" -> {
                if (s == null || s.climateOn != VehicleSnapshot.YES) send(VehicleCommand.climateOn(Float.NaN))
                else {
                    val cur = if (s.fanLevel == VehicleSnapshot.UNKNOWN) 0 else s.fanLevel
                    val next = if (cur >= 7 || cur <= 0) 1 else cur + 1
                    send(VehicleCommand(VehicleCommand.CLIMATE_SET_FAN).also { it.intArg = next })
                }
            }
            "fan_up" -> {
                val cur = if (s == null || s.fanLevel == VehicleSnapshot.UNKNOWN) 0 else s.fanLevel
                val next = (cur + 1).coerceAtMost(7)
                if (s == null || s.climateOn != VehicleSnapshot.YES) send(VehicleCommand.climateOn(Float.NaN))
                send(VehicleCommand(VehicleCommand.CLIMATE_SET_FAN).also { it.intArg = next })
            }
            "fan_down" -> {
                val cur = if (s == null || s.fanLevel == VehicleSnapshot.UNKNOWN) 0 else s.fanLevel
                val next = (cur - 1).coerceAtLeast(0)
                send(VehicleCommand(VehicleCommand.CLIMATE_SET_FAN).also { it.intArg = next })
            }
            "seat_cycle" -> {
                val vent = cfg.seatKeys == "ventilation" || cfg.seatKeys == "vent"
                val cur = if (vent) (s?.seatVent?.getOrNull(0) ?: 0) else (s?.seatHeat?.getOrNull(0) ?: 0)
                val next = (cur + 1) % 3
                send(VehicleCommand.seat(if (vent) VehicleCommand.SEAT_SET_VENT else VehicleCommand.SEAT_SET_HEAT, 0, next))
            }
            "defrost_front" -> {
                val on = s?.defrostFront == VehicleSnapshot.YES
                send(VehicleCommand(VehicleCommand.CLIMATE_SET_DEFROST).also { it.intArg = 0; it.intArg2 = if (on) 0 else 1 })
            }
            "defrost_rear" -> {
                val on = s?.defrostRear == VehicleSnapshot.YES
                send(VehicleCommand(VehicleCommand.CLIMATE_SET_DEFROST).also { it.intArg = 1; it.intArg2 = if (on) 0 else 1 })
            }
            "recirc" -> {
                val on = s?.recirc == VehicleSnapshot.YES
                send(VehicleCommand.climateSwitch(VehicleCommand.CLIMATE_SET_RECIRC, !on))
            }
        }
    }
}
