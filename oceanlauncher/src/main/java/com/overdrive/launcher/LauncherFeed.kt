package com.overdrive.launcher

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import com.overdrive.glasskit.GlassDataBoard
import com.overdrive.glasskit.card.CardApp
import com.overdrive.glasskit.card.CardApps
import com.overdrive.glasskit.card.CardBattery
import com.overdrive.glasskit.card.CardBody
import com.overdrive.glasskit.card.CardCall
import com.overdrive.glasskit.card.CardCharge
import com.overdrive.glasskit.card.CardClimate
import com.overdrive.glasskit.card.CardContact
import com.overdrive.glasskit.card.CardDepart
import com.overdrive.glasskit.card.CardKeys
import com.overdrive.glasskit.card.CardMedia
import com.overdrive.glasskit.card.CardMotion
import com.overdrive.glasskit.card.CardNav
import com.overdrive.glasskit.card.CardPhone
import com.overdrive.glasskit.card.CardPlace
import com.overdrive.glasskit.card.CardPlaces
import com.overdrive.glasskit.card.CardSentry
import com.overdrive.glasskit.card.CardTrip
import com.overdrive.glasskit.card.CardTyres
import com.overdrive.glasskit.card.CardWeather
import com.overdrive.glasskit.card.NONE
import com.overdrive.glasskit.card.NO
import com.overdrive.glasskit.card.YES
import com.overdrive.app.overlay.glass.GlassSeatsView
import com.overdrive.app.overlay.glass.GlassShortcutsView
import com.overdrive.rails.VehicleSnapshot
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.roundToInt

/** Turns core's launcher summary, vehicle rails and aux feeds into the glass cards' state slots. */
class LauncherFeed(private val board: GlassDataBoard, private val phone: PhoneData = PhoneData()) {

    data class PhoneData(
        val permitted: Boolean = true,
        val connected: Int = NONE,
        val device: String? = null,
        val favourites: List<CardContact> = emptyList(),
        val recents: List<CardCall> = emptyList()
    )

    data class LiveSample(
        val kmh: Float, val kw: Float, val accel: Float, val brake: Float,
        val frontRpm: Float, val rearRpm: Float, val bsLeft: Int, val bsRight: Int, val bsAny: Int,
        val driveKw: Float = Float.NaN
    ) {
        val rpm: Float get() = when {
            frontRpm.isNaN() && rearRpm.isNaN() -> Float.NaN
            frontRpm.isNaN() -> abs(rearRpm)
            rearRpm.isNaN() -> abs(frontRpm)
            else -> maxOf(abs(frontRpm), abs(rearRpm))
        }
    }

    var lastSnapshot: VehicleSnapshot? = null
        private set
    private var summary: JSONObject? = null
    private var summaryAt: Long = 0L
    private var weather: JSONObject? = null
    private var weatherVersion = 0
    private var weatherStatus = NONE
    private var media: MediaNowService.MediaSnapshot? = null
    private var phoneData: PhoneData = phone
    private var apps: CardApps = CardApps()
    private var chargePeakKw: Float = 0f
    private var chargeStartedAtMs: Long = 0L
    private var charging: Boolean = false
    var online: Boolean = false
        private set

    var mode: DriveMode = DriveMode.PARK
        private set
    var onModeChanged: ((DriveMode) -> Unit)? = null
    var onSummaryChanged: ((JSONObject) -> Unit)? = null
    var onSnapshotChanged: ((VehicleSnapshot?) -> Unit)? = null
    var onWeatherChanged: (() -> Unit)? = null
    var onValuesChanged: (() -> Unit)? = null
    private var calibratedRangeKm: Int? = null
    private var lastCardSig: String = ""
    private var weatherPlace: String? = null
    val summaryCalibratedRangeKm: Int? get() = calibratedRangeKm

    // ── Summary fields ──────────────────────────────────────────────────────────────────────────────────────

    private fun obj(o: JSONObject?, k: String): JSONObject? = o?.optJSONObject(k)
    private fun num(o: JSONObject?, k: String): Float? {
        if (o == null || !o.has(k) || o.isNull(k)) return null
        val v = o.optDouble(k, Double.NaN)
        return if (v.isFinite()) v.toFloat() else null
    }
    private fun dbl(o: JSONObject?, k: String): Double? {
        if (o == null || !o.has(k) || o.isNull(k)) return null
        val v = o.optDouble(k, Double.NaN)
        return if (v.isFinite()) v else null
    }
    private fun str(o: JSONObject?, k: String): String? =
        if (o == null || !o.has(k) || o.isNull(k)) null else o.optString(k).takeIf { it.isNotEmpty() }
    private fun bool(o: JSONObject?, k: String): Boolean? =
        if (o == null || !o.has(k) || o.isNull(k)) null else o.optBoolean(k)

    fun summaryObject(): JSONObject? = summary
    fun weatherObject(): JSONObject? = weather

    /** Latest summary values for the top strip and car hero. */
    val envPlace: String? get() = str(obj(summary, "env"), "place")
    val envTempC: Float? get() = num(obj(summary, "env"), "tempC")
    val envCondition: String? get() = str(obj(summary, "env"), "condition")
    val envIsNight: Boolean? get() = bool(obj(summary, "env"), "isNight")
    val airPmIn: Int? get() = num(obj(summary, "air"), "pm25Inside")?.roundToInt()
    val airPmOut: Int? get() = num(obj(summary, "air"), "pm25Outside")?.roundToInt()
    val carModelId: String? get() = str(obj(summary, "vehicle"), "modelId")
    val carModelName: String? get() = str(obj(summary, "vehicle"), "name")
    val carIsPhev: Boolean get() = bool(obj(summary, "vehicle"), "isPhev") ?: false
    val carDriveSide: String get() = str(obj(summary, "vehicle"), "driveSide") ?: "rhd"
    val summaryGear: String? get() = str(obj(summary, "state"), "gear")
    val summaryChargingActive: Boolean get() = bool(obj(summary, "charging"), "active") ?: false
    val summaryLocked: Boolean? get() = bool(obj(summary, "state"), "locked")
    val summaryDriverLocked: Boolean? get() = bool(obj(summary, "state"), "driverLocked")
    val summaryAcc: String? get() = str(obj(summary, "state"), "acc")
    val summarySocPct: Float? get() = num(obj(summary, "range"), "socPct") ?: num(obj(summary, "battery"), "socPct")
    val summaryRangeKm: Float? get() = num(obj(summary, "range"), "totalKm")
    val summaryElecRangeKm: Float? get() = num(obj(summary, "range"), "elecKm")
    val summaryFuelRangeKm: Float? get() = num(obj(summary, "range"), "fuelKm")
    val summaryFuelPct: Float? get() = num(obj(summary, "range"), "fuelPct")
    val summaryChargingKw: Float? get() { val c = obj(summary, "charging"); if (bool(c, "kwEstimated") == true) return null; return num(c, "kw") }
    val summaryChargingTarget: Int? get() = num(obj(summary, "charging"), "targetPct")?.roundToInt()
    val summaryChargeEtaMin: Int? get() = num(obj(summary, "charging"), "etaMin")?.roundToInt()
    val summaryChargeDc: Boolean? get() = bool(obj(summary, "charging"), "dc")
    val summaryTrip: JSONObject? get() = obj(summary, "trip")
    val summaryPowerKw: Float? get() = num(obj(summary, "power"), "packKw")
    val summaryVehicleColor: Int? get() {
        val hex = str(obj(summary, "vehicle"), "color") ?: return null
        return try { android.graphics.Color.parseColor(hex) } catch (_: Throwable) { null }
    }
    val summaryWeatherTemp: Float? get() = weatherTemperature()
    fun weatherTemperature(): Float? {
        val f = obj(weather, "forecast")
        return num(f, "t")
    }
    fun airQuality(): Int? {
        val a = obj(weather, "air")
        return num(a, "us")?.roundToInt()?.takeIf { it != NONE }
    }
    val lastWeatherAirPm25: Float? get() = num(obj(weather, "air"), "pm")

    /** Called on the main thread when a summary poll succeeds. */
    fun applySummary(json: JSONObject, atMs: Long = System.currentTimeMillis()) {
        val oldPlace = envPlace
        summary = json
        // Learned range rides the summary too, so the chip does not depend only on
        // the heavier widgets-values endpoint.
        num(obj(json, "range"), "calibratedKm")?.takeIf { it > 0f }?.let {
            calibratedRangeKm = it.roundToInt()
        }
        summaryAt = atMs
        online = true
        board.live = true
        board.offline = false
        board.readingsAtMs = atMs
        rebuildCards()
        // Parked or charging there is no live poll: the Drive panel's figures ride this summary
        // cadence instead (snapshot speed, summary pack kW, signed), never a new poll.
        if (mode != DriveMode.DRIVE) sampleParked()
        if (envPlace != oldPlace || weather == null) {
            rebuildWeather()
            board.publish()
        }
        updateMode()
        onSummaryChanged?.invoke(json)
    }

    /** Parked/charging figures for the Drive panel, from the snapshot and summary already held. */
    private fun sampleParked() {
        val s = lastSnapshot
        val kmh = s?.speedKmh?.takeIf { !it.isNaN() }
            ?: if (s?.gear == VehicleSnapshot.GEAR_P) 0f else Float.NaN
        board.sample(SystemClock.uptimeMillis(), kmh, summaryPowerKw ?: Float.NaN)
    }

    /**
     * A summary poll answered "unchanged": core is alive and the readings held are still the
     * current ones, so live/offline must clear and the parked figures must be re-fed. Returning
     * early here left the board offline forever after three failed polls (every car command
     * refused as "Waiting for OverDrive…") and the Drive panel on dashes while parked.
     */
    fun applySummaryUnchanged(atMs: Long = System.currentTimeMillis()) {
        online = true
        board.live = true
        board.offline = false
        board.readingsAtMs = atMs
        if (mode != DriveMode.DRIVE) sampleParked()
        board.publish()
    }

    fun markOffline() {
        online = false
        board.live = false
        board.offline = true
        board.publish()
    }

    /** Called on the main thread with a merged rails snapshot (copy to keep). */
    fun applySnapshot(s: VehicleSnapshot) {
        val copy = s.copy()
        lastSnapshot = copy
        var dirty = false
        if (!online && copy.live) {
            online = true
            board.live = true
            dirty = true
        }
        // Speed alone changes at up to 20 Hz while driving and none of the cards show it (the live sample does):
        // only rebuild the card slots when a field they actually read changed.
        if (cardSignature(copy) != lastCardSig) {
            rebuildCards()
            updateMode()
            dirty = false
        }
        if (dirty) board.publish()
        onSnapshotChanged?.invoke(copy)
    }

    fun applyWeather(json: JSONObject?) {
        weather = json
        rebuildWeather()
        board.publish()
        onWeatherChanged?.invoke()
    }

    fun applyMedia(m: MediaNowService.MediaSnapshot?) {
        media = m
        rebuildMedia()
        board.publish()
    }

    fun applyPhone(p: PhoneData) {
        phoneData = p
        applyPhoneInternal(p)
        board.publish()
    }

    fun applyApps(a: CardApps) {
        apps = a
        rebuildAppsAndPlaces()
        board.publish()
    }

    fun appLabel(pkg: String): String? = apps.apps[pkg]?.label

    /** One live sample from /api/widgets/live. */
    fun applyLive(atMs: Long, l: LiveSample) {
        board.sample(atMs, l.kmh, l.kw, l.accel, l.brake, l.rpm)
    }

    // ── Card building ──────────────────────────────────────────────────────────────────────────────────────

    private fun rebuildCards() {
        val s = lastSnapshot
        val sum = summary
        val r = obj(sum, "range")
        val bat = obj(sum, "battery")
        val ch = obj(sum, "charging")
        val st = obj(sum, "state")
        val veh = obj(sum, "vehicle")
        val env = obj(sum, "env")
        val pw = obj(sum, "power")
        val trip = obj(sum, "trip")
        val ty = obj(sum, "tyres")
        val bs = obj(sum, "blindSpot")

        val chargingNow = chargingNow(s, ch)
        val gear = when {
            s != null && s.gear != VehicleSnapshot.UNKNOWN -> s.gear
            else -> when (str(st, "gear")) {
                "P" -> VehicleSnapshot.GEAR_P; "R" -> VehicleSnapshot.GEAR_R; "N" -> VehicleSnapshot.GEAR_N
                "D" -> VehicleSnapshot.GEAR_D; else -> VehicleSnapshot.UNKNOWN
            }
        }
        val soc = when {
            s != null && !s.socPct.isNaN() -> s.socPct
            else -> num(r, "socPct") ?: num(bat, "socPct") ?: Float.NaN
        }
        val phev = (s != null && s.phev == VehicleSnapshot.YES) || bool(veh, "isPhev") == true
        val carRangeKm = when {
            s != null && s.rangeKm != VehicleSnapshot.UNKNOWN -> s.rangeKm
            else -> num(r, "totalKm")?.roundToInt() ?: NONE
        }
        // OverDrive's learned/personalized range (the battery widget's headline) replaces the car's raw figure.
        val rangeKm = calibratedRangeKm ?: carRangeKm
        val elecRange = when {
            s != null && s.elecRangeKm != VehicleSnapshot.UNKNOWN -> s.elecRangeKm
            else -> num(r, "elecKm")?.roundToInt() ?: NONE
        }
        val fuelRange = when {
            s != null && s.fuelRangeKm != VehicleSnapshot.UNKNOWN -> s.fuelRangeKm
            else -> num(r, "fuelKm")?.roundToInt() ?: NONE
        }
        val fuelPct: Int = when {
            s != null && !s.fuelPct.isNaN() -> s.fuelPct.roundToInt()
            else -> num(r, "fuelPct")?.roundToInt() ?: NONE
        }
        val chState = s?.chargeState ?: VehicleSnapshot.UNKNOWN
        val cells: IntArray? = if (s != null && !s.cellMinV.isNaN() && !s.cellMaxV.isNaN()) {
            // rail fields are volts (typically 3.2-4.2); older cores may already send mV
            val mn = s.cellMinV; val mx = s.cellMaxV
            intArrayOf((if (mn < 20f) mn * 1000 else mn).roundToInt(), (if (mx < 20f) mx * 1000 else mx).roundToInt())
        } else null
        val aux = s?.aux12V
        val auxDeci = if (aux != null && !aux.isNaN() && aux > 0f) (aux * 10).roundToInt() else NONE
        val auxState = if (auxDeci == NONE) NONE else if (auxDeci >= 118) YES else NO
        val packTemp = s?.packTempC?.takeIf { !it.isNaN() }?.roundToInt() ?: num(bat, "tempC")?.roundToInt() ?: NONE
        val soh = s?.sohPct?.takeIf { !it.isNaN() }?.roundToInt() ?: num(bat, "healthPct")?.roundToInt() ?: NONE
        val rangeAtDriving = noneOrRangeAtDriving()
        var fuelRangeTotal = if (phev) fuelRange else NONE
        if (!phev) fuelRangeTotal = NONE
        board.setCard(
            CardKeys.BATTERY,
            CardBattery(
                socPct = if (soc.isNaN()) NONE else soc.roundToInt(),
                rangeKm = rangeKm,
                rangeAtDrivingKm = rangeAtDriving,
                aux12v = auxState,
                aux12vDeci = auxDeci,
                cellMinMv = cells?.getOrNull(0) ?: NONE,
                cellMaxMv = cells?.getOrNull(1) ?: NONE,
                packTempC = packTemp,
                sohPct = soh,
                phev = phev,
                fuelPct = if (phev) fuelPct else NONE,
                fuelRangeKm = fuelRangeTotal,
                charging = chargingNow,
                plugged = if (s != null) (chState == VehicleSnapshot.CHARGE_PLUGGED || chState == VehicleSnapshot.CHARGE_CHARGING || chState == VehicleSnapshot.CHARGE_DISCHARGING) else (bool(ch, "active") == true),
                departMin = NONE,
                elecRangeKm = elecRange
            )
        )

        // Charging session tracking
        if (chargingNow) {
            if (!charging) {
                chargePeakKw = 0f
                chargeStartedAtMs = System.currentTimeMillis()
            }
            val kw = chargingKw(s, ch)
            if (kw != null && kw > chargePeakKw) chargePeakKw = kw
        } else {
            chargePeakKw = 0f
            chargeStartedAtMs = 0L
        }
        charging = chargingNow
        val dcFlag = when {
            s != null && s.chargeDc == VehicleSnapshot.YES -> YES
            s != null && s.chargeDc == VehicleSnapshot.NO -> NO
            bool(ch, "dc") == true -> YES
            bool(ch, "dc") == false -> NO
            else -> NONE
        }
        val kwNow = chargingKw(s, ch)
        val chargeTarget = when {
            s != null && s.chargeTargetPct != VehicleSnapshot.UNKNOWN && s.chargeTargetPct in 50..100 -> s.chargeTargetPct
            else -> num(ch, "targetPct")?.roundToInt() ?: NONE
        }
        val eta = when {
            s != null && s.chargeEtaMin != VehicleSnapshot.UNKNOWN && s.chargeEtaMin > 0 -> s.chargeEtaMin
            else -> num(ch, "etaMin")?.roundToInt() ?: NONE
        }
        val addedKwh = num(ch, "addedKwh")
        val cost = num(ch, "cost")
        val currency = str(ch, "currency")
        val startMin = if (chargeStartedAtMs > 0L) {
            val c = Calendar.getInstance().apply { timeInMillis = chargeStartedAtMs }
            c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
        } else NONE
        board.setCard(
            CardKeys.CHARGE,
            CardCharge(
                active = chargingNow,
                plugged = if (s != null) chState == VehicleSnapshot.CHARGE_PLUGGED || chState == VehicleSnapshot.CHARGE_CHARGING || chState == VehicleSnapshot.CHARGE_DISCHARGING else chargingNow,
                dc = dcFlag,
                socPct = if (soc.isNaN()) NONE else soc.roundToInt(),
                targetPct = chargeTarget,
                targets = intArrayOf(60, 80, 90, 100),
                kwDeci = kwNow?.let { (it * 10).roundToInt() } ?: NONE,
                peakKwDeci = if (chargePeakKw > 0f) (chargePeakKw * 10).roundToInt() else NONE,
                minutesLeft = eta,
                addedKwhDeci = addedKwh?.let { (it * 10).roundToInt() } ?: NONE,
                addedKm = NONE,
                costCents = cost?.let { (it * 100).roundToInt() } ?: NONE,
                currency = currency,
                pricePerKwhCents = NONE,
                startedMin = startMin,
                doneMin = NONE,
                batteryTempC = packTemp,
                site = str(env, "place"),
                keepCabinDeci = NONE,
                climateOn = if (s != null) flag(s.climateOn) else NONE,
                batteryWarming = NONE,
                sentryArmed = if (s != null) flag(s.sentryArmed) else NONE
            )
        )

        // Last / live trip
        if (trip != null && !trip.isNull("distanceKm") || (trip != null && trip.optString("phase").isNotEmpty())) {
            val live = str(trip, "phase") == "live"
            val km = num(trip, "distanceKm")
            val dur = num(trip, "durationMin")
            val wh = num(trip, "whPerKm")
            val kwh = num(trip, "kwh")
            val maxKmh = num(trip, "maxKmh")?.roundToInt()
            val avg = num(trip, "avgKmh")?.roundToInt()
            val costTrip = num(trip, "cost")
            val curTrip = str(trip, "currency")
            val socS = num(trip, "socStart")?.roundToInt()
            val socE = num(trip, "socEnd")?.roundToInt()
            board.setCard(
                CardKeys.TRIP,
                CardTrip(
                    live = live,
                    kmDeci = km?.let { (it * 10).roundToInt() } ?: NONE,
                    minutes = dur?.roundToInt() ?: NONE,
                    kwh100Deci = wh?.roundToInt() ?: NONE,
                    kwhDeci = kwh?.let { (it * 10).roundToInt() } ?: NONE,
                    regenKwhDeci = NONE,
                    endedAtMs = 0L,
                    endedMin = NONE,
                    endedDaysAgo = NONE,
                    avgKmh = avg ?: NONE,
                    topKmh = maxKmh?.takeIf { it > 0 } ?: NONE,
                    costCents = costTrip?.let { (it * 100).roundToInt() } ?: NONE,
                    currency = curTrip,
                    score = obj(trip, "dna")?.let { num(it, "overall")?.roundToInt() }?.takeIf { it > 0 } ?: NONE,
                    socStart = socS ?: NONE,
                    socEnd = socE ?: NONE,
                    spark = null
                )
            )
        } else {
            board.setCard(CardKeys.TRIP, CardTrip())
        }

        val bodyDriving = gear != VehicleSnapshot.GEAR_P && gear != VehicleSnapshot.UNKNOWN
        board.driving = bodyDriving || (gear == VehicleSnapshot.UNKNOWN && (runCatching { s?.speedKmh ?: 0f }.getOrDefault(0f) > 1f))
        val consumptionDeci = num(trip, "whPerKm")?.roundToInt() ?: NONE
        board.setCard(
            CardKeys.MOTION,
            CardMotion(
                gear = when (gear) {
                    VehicleSnapshot.GEAR_P, VehicleSnapshot.GEAR_R, VehicleSnapshot.GEAR_N, VehicleSnapshot.GEAR_D -> gear
                    else -> NONE
                },
                ready = if (s != null) flag(if (s.ready == VehicleSnapshot.YES || s.ready == 1) VehicleSnapshot.YES else s.ready) else NONE,
                accSetKmh = if (s != null && s.accSetKmh != VehicleSnapshot.UNKNOWN) s.accSetKmh else NONE,
                accActive = if (s != null) flag(s.accActive) else NONE,
                speedLimitKmh = if (s != null && s.speedLimitKmh != VehicleSnapshot.UNKNOWN) s.speedLimitKmh else NONE,
                consumptionDeci = consumptionDeci,
                miles = miles
            )
        )

        // Climate
        if (s != null) {
            board.setCard(
                CardKeys.CLIMATE,
                CardClimate(
                    on = flag(s.climateOn), auto = flag(s.climateAuto),
                    driverDeci = deci(s.driverTempC), passengerDeci = deci(s.passengerTempC),
                    cabinDeci = deci(s.cabinTempC), outsideDeci = deci(s.outsideTempC),
                    fan = if (s.fanLevel == VehicleSnapshot.UNKNOWN) NONE else s.fanLevel,
                    seatHeatDriver = seatLevel(s.seatHeat.getOrNull(0)), seatHeatPassenger = seatLevel(s.seatHeat.getOrNull(1)),
                    seatVentDriver = seatLevel(s.seatVent.getOrNull(0)), seatVentPassenger = seatLevel(s.seatVent.getOrNull(1)),
                    steering = flag(s.steeringHeat), defrostFront = flag(s.defrostFront), defrostRear = flag(s.defrostRear),
                    recirc = flag(s.recirc), sync = flag(s.sync),
                    powered = when {
                        s.powerLevel >= VehicleSnapshot.POWER_ON || s.ready == VehicleSnapshot.YES || s.acc == VehicleSnapshot.YES -> YES
                        s.powerLevel == VehicleSnapshot.POWER_OFF -> NO
                        else -> NONE
                    },
                    seatKey = seatKey(s)
                )
            )
        } else {
            board.setCard(CardKeys.CLIMATE, CardClimate(
                driverDeci = num(env, "tempC")?.let { (it * 10).roundToInt() } ?: NONE,
                outsideDeci = num(env, "tempC")?.let { (it * 10).roundToInt() } ?: NONE
            ))
        }

        // Body controls
        val doorsOpen = s?.doorsOpen ?: 0
        val doorsKnown = s?.doorsKnown ?: 0
        val winState = when {
            s == null -> NONE
            s.windowPct.all { it == VehicleSnapshot.UNKNOWN } -> NONE
            s.windowPct.any { it >= 30 } -> 2
            s.windowPct.any { it > 0 } -> 1
            else -> 0
        }
        val lockedState = when {
            s != null && s.locked == VehicleSnapshot.YES -> YES
            s != null && s.locked == VehicleSnapshot.NO -> NO
            bool(st, "locked") == true -> YES
            bool(st, "locked") == false -> NO
            else -> NONE
        }
        val driverLocked = when {
            s != null && s.lockScope == VehicleSnapshot.LOCK_SCOPE_DRIVER_DOOR && s.locked != VehicleSnapshot.UNKNOWN -> flag(s.locked)
            bool(st, "driverLocked") == true -> YES
            bool(st, "driverLocked") == false -> NO
            else -> NONE
        }
        val parkedState = when {
            s != null && s.gear != VehicleSnapshot.UNKNOWN -> if (s.gear == VehicleSnapshot.GEAR_P) YES else NO
            bool(st, "parked") == true -> YES
            bool(st, "parked") == false -> NO
            else -> NONE
        }
        board.setCard(
            CardKeys.BODY,
            CardBody(
                locked = lockedState,
                driverLocked = driverLocked,
                doorsOpen = doorsOpen,
                doorsKnown = doorsKnown,
                bootOpen = if (s != null) flag(s.bootOpen) else NONE,
                windows = winState,
                mirrorsFolded = if (s != null) flag(s.mirrorsFolded) else NONE,
                moving = bodyDriving,
                parked = parkedState,
                chargePortOpen = if (s != null) flag(s.chargePortOpen) else NONE
            )
        )

        // Sentry
        if (s != null) {
            val eventMin = if (s.sentryLastEventAtMs > 0L) {
                val c = Calendar.getInstance().apply { timeInMillis = s.sentryLastEventAtMs }
                c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
            } else NONE
            board.setCard(
                CardKeys.SENTRY,
                CardSentry(
                    armed = flag(s.sentryArmed),
                    eventsToday = if (s.sentryEventsToday == VehicleSnapshot.UNKNOWN) NONE else s.sentryEventsToday,
                    lastKind = if (s.sentryLastEventKind == VehicleSnapshot.UNKNOWN) NONE else s.sentryLastEventKind,
                    lastMin = eventMin,
                    lastCamera = null,
                    recording = if (s.recording == VehicleSnapshot.UNKNOWN) NONE else s.recording,
                    clipSaved = false,
                    eventId = s.sentryLastEventId,
                    still = null
                )
            )
        } else {
            board.setCard(CardKeys.SENTRY, CardSentry(armed = NONE))
        }

        // Departure (not yet wired to core's schedules: honest empty state)
        board.setCard(CardKeys.DEPART, CardDepart())

        // Tyres
        if (s != null) {
            val kpa = s.tyreKpa
            val temp = s.tyreTempC
            val stArr = s.tyreState
            val outKpa = IntArray(4) { i -> if (kpa[i] == VehicleSnapshot.UNKNOWN || kpa[i] <= 0) NONE else kpa[i] }
            val outTemp = IntArray(4) { i -> if (temp[i] == VehicleSnapshot.UNKNOWN) NONE else temp[i] }
            val outState = IntArray(4) { i ->
                when (stArr[i]) {
                    VehicleSnapshot.TYRE_CRITICAL -> CardTyres.ALERT
                    VehicleSnapshot.TYRE_LOW, VehicleSnapshot.TYRE_HIGH -> CardTyres.WARN
                    VehicleSnapshot.TYRE_OK -> CardTyres.OK
                    else -> NONE
                }
            }
            board.setCard(CardKeys.TYRES, CardTyres(outKpa, outTemp, outState, tyreUnitIndex()))
        } else if (ty != null) {
            val kpa = IntArray(4) { i ->
                val bar = num(ty, listOf("flBar", "frBar", "rlBar", "rrBar")[i])
                if (bar == null || bar <= 0f) NONE else (bar * 100f).roundToInt()
            }
            val states = IntArray(4) { i ->
                when (str(ty, listOf("flState", "frState", "rlState", "rrState")[i])) {
                    "critical" -> CardTyres.ALERT
                    "low", "high" -> CardTyres.WARN
                    "ok" -> CardTyres.OK
                    else -> NONE
                }
            }
            if (kpa.any { it != NONE }) board.setCard(CardKeys.TYRES, CardTyres(kpa, IntArray(4) { NONE }, states, tyreUnitIndex()))
        }

        // Media / phone / apps / weather have their own feeds; only snapshot fields go in the signature.
        board.publish()
        lastCardSig = cardSignature(s)
    }

    private fun cardSignature(s: VehicleSnapshot?): String = buildString {
        append(seatKeyMode).append('|').append(tyreUnit).append('|').append(miles)
        if (s == null) return@buildString
        append('|').append(s.gear).append(',').append(s.ready).append(',').append(s.acc).append(',')
        append(s.powerLevel).append(',').append(if (s.speedKmh > 1f) 1 else 0).append(',')
        append(s.socPct).append(',').append(s.rangeKm).append(',').append(s.elecRangeKm).append(',')
        append(s.fuelRangeKm).append(',').append(s.fuelPct).append(',').append(s.phev).append(',')
        append(s.chargeState).append(',').append(s.chargeKw).append(',').append(s.chargeTargetPct).append(',')
        append(s.chargeEtaMin).append(',').append(s.chargeDc).append(',').append(s.cellMinV).append(',')
        append(s.cellMaxV).append(',').append(s.packTempC).append(',').append(s.sohPct).append(',')
        append(s.aux12V).append('|').append(s.locked).append(',').append(s.lockScope).append(',')
        append(s.doorsOpen).append(',').append(s.doorsKnown).append(',').append(s.windowPct.contentToString()).append(',')
        append(s.bootOpen).append(',').append(s.chargePortOpen).append(',').append(s.mirrorsFolded).append('|')
        append(s.tyreKpa.contentToString()).append(',').append(s.tyreTempC.contentToString()).append(',')
        append(s.tyreState.contentToString()).append('|')
        append(s.climateOn).append(',').append(s.climateAuto).append(',').append(s.driverTempC).append(',')
        append(s.passengerTempC).append(',').append(s.cabinTempC).append(',').append(s.outsideTempC).append(',')
        append(s.fanLevel).append(',').append(s.seatHeat.contentToString()).append(',')
        append(s.seatVent.contentToString()).append(',').append(s.steeringHeat).append(',')
        append(s.defrostFront).append(',').append(s.defrostRear).append(',').append(s.recirc).append(',')
        append(s.sync).append(',').append(s.seatHeatFitted.contentToString()).append(',')
        append(s.seatVentFitted.contentToString()).append('|')
        append(s.accActive).append(',').append(s.accSetKmh).append(',').append(s.speedLimitKmh).append('|')
        append(s.sentryArmed).append(',').append(s.sentryEventsToday).append(',').append(s.sentryLastEventKind).append(',')
        append(s.sentryLastEventAtMs).append(',').append(s.recording).append(',').append(s.sentryLastEventId)
    }

    private fun rebuildAppsAndPlaces() {
        board.setCard(CardKeys.PLACES, CardPlaces(emptyList(), navAppName()))
        board.setCard(CardKeys.NAV, CardNav(active = false))
        board.setCard(CardKeys.APPS, apps)
    }

    private fun tyreUnitIndex(): Int = when (tyreUnit) {
        "psi" -> CardTyres.UNIT_PSI
        "kpa" -> CardTyres.UNIT_KPA
        else -> CardTyres.UNIT_BAR
    }

    private fun applyPhoneInternal(p: PhoneData) {
        board.setCard(
            CardKeys.PHONE,
            CardPhone(
                connected = if (p.permitted) p.connected else NO,
                device = p.device,
                favourites = p.favourites,
                recents = p.recents,
                permitted = p.permitted
            )
        )
    }

    private fun rebuildMedia() {
        val m = media
        board.setCard(
            CardKeys.MEDIA,
            CardMedia(
                title = m?.title, artist = m?.artist, album = m?.album,
                source = m?.appName, bluetooth = m?.isBluetooth == true,
                playing = m?.playing == true,
                positionMs = m?.positionMs ?: -1L,
                positionAtMs = m?.positionAtMs ?: 0L,
                speed = m?.speed ?: 1f,
                durationMs = m?.durationMs ?: -1L,
                art = m?.art,
                canPrev = m?.canPrev ?: true,
                canNext = m?.canNext ?: true,
                pkg = m?.pkg
            )
        )
    }

    private fun rebuildWeather() {
        val w = weather
        if (w == null) {
            board.setCard(CardKeys.WEATHER, CardWeather(version = weatherVersion, status = NONE))
            return
        }
        val f = obj(w, "forecast")
        val air = obj(w, "air")
        val status = if (f != null) CardWeather.READY else when (num(w, "status")?.roundToInt() ?: 4) {
            2 -> CardWeather.NO_LOCATION
            3 -> CardWeather.LOADING
            else -> CardWeather.UNAVAILABLE
        }
        val fetched = dbl(f, "at")?.toLong() ?: 0L
        val placeNow = envPlace
        if (status != weatherStatus || fetched != weatherFetchedAt || placeNow != weatherPlace) {
            weatherStatus = status
            weatherFetchedAt = fetched
            weatherPlace = placeNow
            weatherVersion++
        }
        if (f == null) {
            board.setCard(CardKeys.WEATHER, CardWeather(version = weatherVersion, status = status, clock24 = weatherClock24))
            return
        }
        val hAt = longs(f.optJSONArray("hAt"))
        val n = hAt.size
        val hT = floats(f.optJSONArray("hT"), n)
        val hC = ints(f.optJSONArray("hC"), n)
        val hP = ints(f.optJSONArray("hP"), n)
        val hD = ints(f.optJSONArray("hD"), n)
        val dAt = longs(f.optJSONArray("dAt"))
        val dn = dAt.size
        val dH = floats(f.optJSONArray("dH"), dn)
        val dL = floats(f.optJSONArray("dL"), dn)
        val dU = floats(f.optJSONArray("dU"), dn)
        val dR = longs(f.optJSONArray("dR"))
        val dS = longs(f.optJSONArray("dS"))
        val dC = ints(f.optJSONArray("dC"), dn)
        val dP = ints(f.optJSONArray("dP"), dn)
        val dayAt = LongArray(dn) { i -> dAt.getOrElse(i) { 0L } }
        val high = IntArray(dn) { i ->
            val v = dH.getOrElse(i) { Float.NaN }
            if (v.isNaN()) NONE else (v * 10).roundToInt()
        }
        val low = IntArray(dn) { i ->
            val v = dL.getOrElse(i) { Float.NaN }
            if (v.isNaN()) NONE else (v * 10).roundToInt()
        }
        val uvMax = IntArray(dn) { i ->
            val v = dU.getOrElse(i) { Float.NaN }
            if (v.isNaN()) NONE else (v * 10).roundToInt()
        }
        val rise = LongArray(dn) { i -> dR.getOrElse(i) { 0L } }
        val set = LongArray(dn) { i -> dS.getOrElse(i) { 0L } }
        val dayCode = IntArray(dn) { i -> dC.getOrElse(i) { NONE } }
        val dayPrecip = IntArray(dn) { i -> dP.getOrElse(i) { NONE } }
        val hourTemp = IntArray(n) { i ->
            val v = hT.getOrElse(i) { Float.NaN }
            if (v.isNaN()) NONE else (v * 10).roundToInt()
        }
        val hourCode = IntArray(n) { i -> hC.getOrElse(i) { NONE } }
        val hourPrecip = IntArray(n) { i -> hP.getOrElse(i) { NONE } }
        val hourDay = IntArray(n) { i -> hD.getOrElse(i) { NONE } }
        val t = dbl(f, "t")
        val feels = dbl(f, "f")
        val code = num(f, "code")?.roundToInt() ?: NONE
        val isDay = num(f, "day")?.roundToInt() ?: NONE
        val wind = dbl(f, "w")
        val windDeg = num(f, "wd")?.roundToInt() ?: NONE
        val hum = num(f, "hum")?.roundToInt() ?: NONE
        val uv = dbl(f, "uv")
        val vis = dbl(f, "v")
        val precip = dbl(f, "p")
        val pm = dbl(air, "pm")
        val aqi = num(air, "us")?.roundToInt() ?: NONE
        board.setCard(
            CardKeys.WEATHER,
            CardWeather(
                version = weatherVersion, status = status, fetchedAtMs = fetched,
                tempDeci = t?.let { (it * 10).roundToInt() } ?: NONE,
                feelsDeci = feels?.let { (it * 10).roundToInt() } ?: NONE,
                code = code, isDay = isDay,
                windKmhDeci = wind?.let { (it * 10).roundToInt() } ?: NONE,
                windDeg = windDeg, humidityPct = hum,
                uvDeci = uv?.let { (it * 10).roundToInt() } ?: NONE,
                visibilityM = vis?.roundToInt() ?: NONE,
                precipMmDeci = precip?.let { (it * 10).roundToInt() } ?: NONE,
                dayAtMs = dayAt, highDeci = high, lowDeci = low, uvMaxDeci = uvMax,
                sunriseMs = rise, sunsetMs = set, dayPrecipPct = dayPrecip,
                hourAtMs = hAt.toLongArray(), hourTempDeci = hourTemp, hourCode = hourCode,
                hourPrecipPct = hourPrecip, hourDay = hourDay,
                aqi = aqi, pm25Deci = pm?.let { (it * 10).roundToInt() } ?: NONE,
                place = envPlace, clock24 = weatherClock24
            )
        )
    }
    private var weatherFetchedAt: Long = 0L
    private var weatherClock24: Boolean = true

    fun setWeatherClock24(clock24: Boolean) {
        if (weatherClock24 == clock24) return
        weatherClock24 = clock24
        weatherVersion++
        rebuildWeather()
        board.publish()
    }

    private fun longs(a: JSONArray?): List<Long> {
        if (a == null) return emptyList()
        return List(a.length()) { i -> a.optLong(i, 0L) }
    }
    private fun ints(a: JSONArray?, n: Int): List<Int> {
        if (a == null) return List(n) { NONE }
        return List(n) { i -> a.optInt(i, NONE) }
    }
    private fun floats(a: JSONArray?, n: Int): List<Float> {
        if (a == null) return List(n) { Float.NaN }
        return List(n) { i -> if (a.isNull(i)) Float.NaN else a.optDouble(i, Double.NaN).toFloat() }
    }

    private fun chargingNow(s: VehicleSnapshot?, ch: JSONObject?): Boolean {
        bool(ch, "active")?.let { if (it) return true }
        if (s != null && s.chargeState == VehicleSnapshot.CHARGE_CHARGING) return true
        return false
    }

    private fun chargingKw(s: VehicleSnapshot?, ch: JSONObject?): Float? {
        if (s != null && !s.chargeKw.isNaN() && s.chargeKw > 0f) return s.chargeKw
        val c = num(ch, "kw")
        if (c != null && c > 0f && bool(ch, "kwEstimated") != true) return c
        return null
    }

    private fun noneOrRangeAtDriving(): Int = NONE

    private fun updateMode() {
        val s = lastSnapshot
        val ch = obj(summary, "charging")
        val isCharging = chargingNow(s, ch)
        val gear = when {
            s != null && s.gear != VehicleSnapshot.UNKNOWN -> s.gear
            else -> when (summaryGear) {
                "P" -> VehicleSnapshot.GEAR_P; "R" -> VehicleSnapshot.GEAR_R; "N" -> VehicleSnapshot.GEAR_N
                "D" -> VehicleSnapshot.GEAR_D; else -> VehicleSnapshot.UNKNOWN
            }
        }
        val speed = s?.speedKmh?.takeIf { !it.isNaN() } ?: 0f
        val next = when {
            isCharging -> DriveMode.CHARGING
            gear == VehicleSnapshot.GEAR_P || (gear == VehicleSnapshot.UNKNOWN && (bool(obj(summary, "state"), "parked") != false)) -> DriveMode.PARK
            gear == VehicleSnapshot.GEAR_R || gear == VehicleSnapshot.GEAR_N || gear == VehicleSnapshot.GEAR_D ||
                gear == VehicleSnapshot.GEAR_M || gear == VehicleSnapshot.GEAR_S || speed > 1f || summaryGear in listOf("R", "N", "D") -> DriveMode.DRIVE
            else -> DriveMode.PARK
        }
        if (next != mode) {
            mode = next
            onModeChanged?.invoke(next)
        }
    }

    private fun flag(v: Int): Int = when (v) {
        VehicleSnapshot.YES -> YES
        VehicleSnapshot.NO -> NO
        else -> NONE
    }
    private fun deci(c: Float): Int = if (c.isNaN()) NONE else (c * 10).roundToInt()
    private fun seatLevel(v: Int?): Int =
        if (v == null || v == VehicleSnapshot.UNKNOWN) NONE else v

    private fun seatKey(s: VehicleSnapshot): Int {
        val prefsSeat = seatKeyMode
        return when (prefsSeat) {
            "heat", "heating" -> CardClimate.SEAT_KEY_HEAT
            "vent", "ventilation" -> CardClimate.SEAT_KEY_VENT
            "both" -> CardClimate.SEAT_KEY_HEAT
            "none", "off" -> CardClimate.SEAT_KEY_NONE
            else -> {
                val heatFitted = s.seatHeatFitted.getOrNull(0) ?: VehicleSnapshot.UNKNOWN
                val ventFitted = s.seatVentFitted.getOrNull(0) ?: VehicleSnapshot.UNKNOWN
                when {
                    heatFitted != VehicleSnapshot.NO -> CardClimate.SEAT_KEY_HEAT
                    ventFitted != VehicleSnapshot.NO -> CardClimate.SEAT_KEY_VENT
                    else -> CardClimate.SEAT_KEY_NONE
                }
            }
        }
    }

    var seatKeyMode: String = "auto"
    var miles: Boolean = false
        private set
    var tyreUnit: String = "bar"
        private set

    fun setUnits(miles: Boolean, tyreUnit: String) {
        if (this.miles == miles && this.tyreUnit == tyreUnit) return
        this.miles = miles
        this.tyreUnit = tyreUnit
        rebuildCards()
        board.publish()
    }

    fun applySignals(signals: Map<String, Any?>) {
        board.signals = signals
        board.publish()
    }

    /** `/api/widgets/values`: custom-widget signals plus OverDrive's learned range (`calibrated_range_km`). */
    fun applyValues(values: Map<String, Any?>) {
        if (board.signals != values) board.signals = values
        // Keep the last good learned range through a transient null.
        val cal = (values["calibrated_range_km"] as? Number)?.toDouble()?.let {
            if (it.isFinite() && it > 0.0) it.roundToInt() else null
        } ?: calibratedRangeKm
        if (cal != calibratedRangeKm) {
            calibratedRangeKm = cal
            rebuildCards()
            onValuesChanged?.invoke()
        } else {
            board.publish()
        }
    }

    fun applyShortcuts(slots: List<GlassShortcutsView.Slot>) {
        if (board.shortcuts == slots) return
        board.shortcuts = slots
        board.publish()
    }

    fun applySeats(state: GlassSeatsView.State) {
        if (board.seats == state) return
        board.seats = state
        board.publish()
    }

    private fun navAppName(): String? = when {
        appLabel("com.waze") != null || appLabel("com.waze") == null && appInstalled("com.waze") -> "Waze"
        appInstalled("com.google.android.apps.maps") -> "Google Maps"
        else -> null
    }

    private var installedChecker: ((String) -> Boolean)? = null
    fun setInstalledChecker(check: (String) -> Boolean) { installedChecker = check }
    private fun appInstalled(pkg: String): Boolean = installedChecker?.invoke(pkg) ?: false

    init {
        rebuildWeather()
        rebuildMedia()
        applyPhoneInternal(phoneData)
        rebuildAppsAndPlaces()
    }
}
