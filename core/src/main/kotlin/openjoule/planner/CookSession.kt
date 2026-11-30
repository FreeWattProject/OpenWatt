package openjoule.planner

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import openjoule.protocol.CookerDriver
import openjoule.protocol.CookerState
import openjoule.protocol.PowerMeter
import openjoule.thermal.BathCalorimeter
import openjoule.thermal.CalorimetryConfig
import openjoule.thermal.CalorimetryEstimate
import openjoule.thermal.HeaterState
import openjoule.thermal.WaterEstimator
import openjoule.thermal.WaterParams
import kotlin.math.abs

/**
 * Runs a [Plan] on a real (or simulated) cooker: the closed-loop part of US12144454B2.
 *
 * The cooker only measures water. The session keeps the plan's three food models running as an
 * observer driven by the *measured* water temperature, keeps refining the bath model from the same
 * readings ([WaterEstimator]), and periodically re-solves the switch time from the current state
 * (receding horizon). The setpoint drop is the only control action; everything after it is the
 * cooker holding the target, which is ordinary sous vide and safe to leave alone.
 *
 * With [calorimetry] set, the bath is also used as a calorimeter ([BathCalorimeter]) and the food
 * models are narrowed by what it measures ([calibrated]). In simulation this only pins the food down
 * with an energy meter on the cooker ([powerMeter]) and food that is a large share of the bath; see
 * docs/thermal-model.md, "Bath calorimetry".
 *
 * Call [tick] every few seconds (see [run]). All timing comes from [nowMillis], which must be a
 * wall clock if sessions are persisted and restored.
 */
class CookSession(
    private val driver: CookerDriver,
    val plan: Plan,
    private val nowMillis: () -> Long,
    private val planner: TurboPlanner = TurboPlanner(),
    private val replanEverySeconds: Double = 60.0,
    /** Raise an alarm if the setpoint drop is this late, s. */
    private val switchGraceSeconds: Double = 60.0,
    /** Bath calorimetry; null (the default) leaves the literature food models untouched. */
    private val calorimetry: CalorimetryOptions? = null,
    /** Optional energy meter on the cooker's plug; makes calorimetry continuous. */
    private val powerMeter: PowerMeter? = null,
) {
    enum class Phase {
        /** Heating the empty bath to the starting setpoint. */
        PREHEATING,

        /** Bath is ready; waiting for the user to add the food. */
        READY_FOR_FOOD,

        /** Turbo: food in, bath held above the target. */
        HOT,

        /** Setpoint dropped to target; bath coasting down. */
        COASTING,

        /** Bath at target. */
        HOLDING,

        /** Core predicted done (and safe, if requested). The cooker keeps holding. */
        DONE,

        STOPPED,
    }

    data class Status(
        val phase: Phase,
        val waterC: Double?,
        val setpointC: Double?,
        val connected: Boolean,
        /** Seconds since the food went in; null before. */
        val elapsed: Double?,
        /** Predicted core, °C: nominal model, with the slow..fast bracket. */
        val coreC: Double?,
        val coreLowC: Double?,
        val coreHighC: Double?,
        /** Planned setpoint drop, s since food-in (Turbo only). */
        val switchAt: Double?,
        /** Latest prediction of done/safe, s since food-in. */
        val doneAt: Double?,
        val safeAt: Double?,
        val logReduction: Double?,
        val water: WaterParams,
        /** How many regression windows the water estimate is based on (0 = still the prior). */
        val waterWindows: Int,
        /** Something needs the user's attention right now. */
        val alarm: String? = null,
        /** Latest bath-calorimetry estimate, if calorimetry is on and has data. */
        val calibration: CalorimetryEstimate? = null,
    )

    /** Enough to resume after the app process is killed. */
    data class Snapshot(
        val phase: Phase,
        val foodInAtMillis: Long?,
        val switchAt: Double?,
        /** (wall millis, water °C) since food-in; replayed through the observer on restore. */
        val waterLog: List<Pair<Long, Double>>,
    )

    private val request = plan.request
    private val target = request.targetCoreC
    private val startSetpoint = if (plan.isTurbo) plan.highC else target
    private val estimator = WaterEstimator(plan.water)
    private val baseModels = FoodModels.of(request)
    private var models = baseModels
    private val calorimeter = calorimetry?.let {
        BathCalorimeter(
            baseModels.nominal, request.food.heatCapacity(request.massKg), request.initialFoodC, plan.water, it.config,
            // Keep the loss model local to the temperatures that matter.
            minWindowC = target - 2.0,
        )
    }
    private var calibration: CalorimetryEstimate? = null
    private var lastCalibratedAt = Double.NEGATIVE_INFINITY

    private var phase = Phase.PREHEATING
    private var foodInAt: Long? = null
    private var observer: CookState? = null
    private var lastWater: Double? = null
    private var lastObservedAt: Long? = null
    private var switchAt: Double? = if (plan.isTurbo) plan.switchAfter else null
    private var lastReplanAt = Double.NEGATIVE_INFINITY
    private var prediction: Outcome? = null
    private val waterLog = ArrayList<Pair<Long, Double>>()
    private val sessionStart = nowMillis()

    private val _status = MutableStateFlow(status(null, null, false, null))
    val status: StateFlow<Status> = _status.asStateFlow()

    /** Start heating the empty bath. */
    suspend fun begin() {
        driver.start(startSetpoint)
        phase = Phase.PREHEATING
        tick()
    }

    /** The user confirms the food is in the bath. */
    fun foodAdded() {
        check(phase == Phase.READY_FOR_FOOD || phase == Phase.PREHEATING) { "food already added" }
        val now = nowMillis()
        foodInAt = now
        val water = driver.state.value.waterTempC ?: startSetpoint
        observer = CookState.start(request, estimator.estimate, water, models)
        lastWater = water
        lastObservedAt = now
        waterLog += now to water
        calorimeter?.foodAdded((now - sessionStart) / 1000.0, water)
        phase = if (plan.isTurbo) Phase.HOT else Phase.HOLDING
        publish(alarm = null)
    }

    suspend fun abort() {
        phase = Phase.STOPPED
        runCatching { driver.stop() }
        publish(alarm = null)
    }

    /** Poll the cooker until the session is stopped. Never returns normally while cooking. */
    suspend fun run(pollMillis: Long = 2000) {
        while (phase != Phase.STOPPED) {
            tick()
            delay(pollMillis)
        }
    }

    suspend fun tick() {
        if (phase == Phase.STOPPED) return
        val now = nowMillis()
        val reading = runCatching { driver.refresh() }.getOrNull()
        val water = reading?.waterTempC
        if (reading == null || water == null) {
            runCatching { driver.connect() }
            publish(alarm = disconnectedAlarm())
            return
        }

        val sinceStart = (now - sessionStart) / 1000.0
        estimator.add(sinceStart, water, reading.setpointC ?: startSetpoint, observer?.foodHeatFlow ?: 0.0)
        calorimeter?.add(
            sinceStart, water, heaterState(reading, water),
            powerMeter?.let { m -> runCatching { m.energyJoules() }.getOrNull() } ?: Double.NaN,
        )
        observe(now, water)
        recalibrate(now)

        when (phase) {
            Phase.PREHEATING -> if (water >= startSetpoint - 0.3) phase = Phase.READY_FOR_FOOD
            Phase.READY_FOR_FOOD -> Unit
            Phase.HOT -> {
                val elapsed = elapsed(now)!!
                val sp = reading.setpointC
                if (sp != null && sp <= target + SETPOINT_TOLERANCE_C) {
                    // The setpoint was already dropped on the cooker (e.g. after the "unreachable"
                    // alarm). The hot phase is over; never raise it again.
                    phase = Phase.COASTING
                } else if (elapsed - lastReplanAt >= replanEverySeconds) {
                    lastReplanAt = elapsed
                    val live = observer!!.withWater(estimator.estimate, water)
                    switchAt = planner.replanSwitch(request, live, plan.highC, horizon = plan.standard.readyAt(request) ?: elapsed)
                }
                if (phase == Phase.HOT && elapsed >= (switchAt ?: 0.0)) {
                    if (runCatching { driver.setSetpoint(target) }.isSuccess) phase = Phase.COASTING
                }
            }
            Phase.COASTING -> if (water <= target + 0.3) phase = Phase.HOLDING
            Phase.HOLDING, Phase.DONE, Phase.STOPPED -> Unit
        }
        if (phase == Phase.COASTING || phase == Phase.HOLDING) {
            val o = observer!!
            val coreDone = o.nominal.core >= target - request.coreTolerance
            val safe = request.pasteurize == null || o.lethality?.done == true
            if (coreDone && safe) phase = Phase.DONE
        }
        updatePrediction(now, water)
        publish(alarm = if (!reading.cooking && phase != Phase.DONE) "Cooker is not heating. Was it stopped on the device?" else null)
    }

    private fun heaterState(reading: CookerState, water: Double): HeaterState {
        val sp = reading.setpointC
        val o = calorimetry!!
        return when {
            !reading.cooking -> HeaterState.OFF
            sp == null -> HeaterState.UNKNOWN
            water > sp + o.offMarginC -> HeaterState.OFF
            water < sp - o.onBandC -> HeaterState.ON
            else -> HeaterState.UNKNOWN
        }
    }

    /** Refit the calorimeter and, if the food models move, replay the cook through the new ones. */
    private fun recalibrate(now: Long) {
        val cal = calorimeter ?: return
        val elapsed = elapsed(now) ?: return
        if (elapsed - lastCalibratedAt < replanEverySeconds) return
        lastCalibratedAt = elapsed
        val estimate = cal.estimate() ?: return
        calibration = estimate
        val next = baseModels.calibrated(estimate)
        if (differs(next, models)) {
            models = next
            replayObserver()
        }
    }

    private fun differs(a: FoodModels, b: FoodModels): Boolean {
        fun d(x: Double, y: Double) = abs(x - y) > 0.01 * y
        return d(a.slow.alpha, b.slow.alpha) || d(a.nominal.alpha, b.nominal.alpha) || d(a.fast.alpha, b.fast.alpha)
    }

    /** Rebuild the observer from the water log with the current [models]. */
    private fun replayObserver() {
        val log = waterLog
        if (log.isEmpty()) return
        val o = CookState.start(request, estimator.estimate, log.first().second, models)
        for (i in 1 until log.size) {
            val dt = (log[i].first - log[i - 1].first) / 1000.0
            if (dt <= 0) continue
            o.advanceFood(dt, log[i - 1].second, log[i].second)
            o.water.temperature = log[i].second
        }
        observer = o
    }

    fun snapshot() = Snapshot(phase, foodInAt, switchAt, waterLog.toList())

    private fun observe(now: Long, water: Double) {
        val o = observer ?: return
        val prevAt = lastObservedAt!!
        val dt = (now - prevAt) / 1000.0
        if (dt <= 0) return
        o.advanceFood(dt, lastWater!!, water)
        o.water.temperature = water
        lastWater = water
        lastObservedAt = now
        waterLog += now to water
    }

    private fun updatePrediction(now: Long, water: Double) {
        val o = observer ?: return
        val elapsed = elapsed(now)!!
        if (prediction != null && elapsed - lastPredictionAt < replanEverySeconds) return
        lastPredictionAt = elapsed
        val sw = if (phase == Phase.HOT) switchAt ?: elapsed else elapsed
        prediction = simulate(request, o.withWater(estimator.estimate, water), plan.highC, sw)
    }

    private var lastPredictionAt = Double.NEGATIVE_INFINITY

    private fun elapsed(now: Long) = foodInAt?.let { (now - it) / 1000.0 }

    private fun disconnectedAlarm(): String? {
        val e = elapsed(nowMillis()) ?: return null
        val sw = switchAt ?: return null
        return if (phase == Phase.HOT && e > sw - switchGraceSeconds) {
            "Cooker unreachable. Set it to ${"%.1f".format(target)} °C on the device now."
        } else {
            null
        }
    }

    private fun publish(alarm: String?) {
        val s = driver.state.value
        _status.value = status(s.waterTempC, s.setpointC, s.connected, alarm)
    }

    private fun status(water: Double?, setpoint: Double?, connected: Boolean, alarm: String?): Status {
        val o = observer
        val now = nowMillis()
        val lateAlarm = if (phase == Phase.HOT && switchAt != null && (elapsed(now) ?: 0.0) > switchAt!! + switchGraceSeconds) {
            "Setpoint drop is overdue. Set the cooker to ${"%.1f".format(target)} °C."
        } else {
            null
        }
        return Status(
            phase = phase,
            waterC = water,
            setpointC = setpoint,
            connected = connected,
            elapsed = elapsed(now),
            coreC = o?.nominal?.core,
            coreLowC = o?.slow?.core,
            coreHighC = o?.fast?.core,
            switchAt = if (plan.isTurbo) switchAt else null,
            doneAt = prediction?.doneAt ?: if (o == null) plan.outcome.doneAt else null,
            safeAt = prediction?.safeAt ?: if (o == null) plan.outcome.safeAt else null,
            logReduction = o?.lethality?.logReduction,
            water = estimator.estimate,
            waterWindows = estimator.windowsUsed,
            alarm = alarm ?: lateAlarm,
            calibration = calibration,
        )
    }

    companion object {
        /** Device setpoints round to 0.1 °C and may come back converted from °F. */
        const val SETPOINT_TOLERANCE_C = 0.15

        /**
         * Rebuild a session after process death: replays the water log through the observer so
         * the food models pick up where they left off.
         */
        fun restore(
            driver: CookerDriver,
            plan: Plan,
            snapshot: Snapshot,
            nowMillis: () -> Long,
            planner: TurboPlanner = TurboPlanner(),
            calorimetry: CalorimetryOptions? = null,
            powerMeter: PowerMeter? = null,
        ): CookSession {
            // The calorimeter starts afresh: until it has new data the literature models apply.
            val s = CookSession(driver, plan, nowMillis, planner, calorimetry = calorimetry, powerMeter = powerMeter)
            s.phase = snapshot.phase
            s.switchAt = snapshot.switchAt
            val foodIn = snapshot.foodInAtMillis ?: return s
            val log = snapshot.waterLog
            s.foodInAt = foodIn
            s.observer = CookState.start(plan.request, plan.water, log.firstOrNull()?.second ?: plan.highC, s.models)
            s.lastWater = log.firstOrNull()?.second
            s.lastObservedAt = foodIn
            s.waterLog += log.firstOrNull() ?: (foodIn to plan.highC)
            for ((t, w) in log.drop(1)) s.observe(t, w)
            s.calorimeter?.let { cal ->
                // Heater state was not logged, so the history only drives the food model.
                cal.foodAdded((foodIn - s.sessionStart) / 1000.0, log.firstOrNull()?.second ?: plan.highC)
                for ((t, w) in log.drop(1)) cal.add((t - s.sessionStart) / 1000.0, w, HeaterState.UNKNOWN)
            }
            return s
        }
    }
}

/** Settings for bath calorimetry in a [CookSession]. */
data class CalorimetryOptions(
    val config: CalorimetryConfig = CalorimetryConfig(),
    /**
     * Without a power meter, the heater counts as surely off when the water is this far above the
     * setpoint (after [CalorimetryConfig.settleSeconds]), °C. True for a PI controller once its
     * integral has unwound; verify on hardware (docs/protocols/mini.md, Phase 0).
     */
    val offMarginC: Double = 0.3,
    /** ... and surely on (full power) when the water is this far below it, °C. */
    val onBandC: Double = 2.0,
)
