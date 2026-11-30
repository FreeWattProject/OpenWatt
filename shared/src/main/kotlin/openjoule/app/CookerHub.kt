package openjoule.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import openjoule.app.store.Prefs
import openjoule.app.store.WizardInput
import openjoule.planner.CookSession
import openjoule.planner.Plan
import openjoule.planner.TurboPlanner
import openjoule.protocol.CookerDriver
import openjoule.protocol.CookerState
import openjoule.protocol.mini.MiniDriver
import openjoule.protocol.sim.SimulatedMini
import openjoule.thermal.FoodSolver
import openjoule.thermal.ShapeFit
import openjoule.thermal.WaterParams

/**
 * App-wide state: the connected cooker, its live readings, and the running cook. Lives as long as
 * the process; the UI and the platform's cook runner (Android: CookService) both observe it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CookerHub(val platform: Platform) {
    val prefs = Prefs(platform.store)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** CookSession is not thread-safe: every call into it goes through this one-at-a-time dispatcher. */
    val sessionDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val planner = TurboPlanner()

    private val _driver = MutableStateFlow<CookerDriver?>(null)
    val driver: StateFlow<CookerDriver?> = _driver.asStateFlow()

    val cooker: StateFlow<CookerState> = _driver
        .flatMapLatest { it?.state ?: flowOf(CookerState()) }
        .stateIn(scope, SharingStarted.Eagerly, CookerState())

    /** Water readings for the chart: (wall millis, °C), last few hours. */
    private val _history = MutableStateFlow<List<Pair<Long, Double>>>(emptyList())
    val history: StateFlow<List<Pair<Long, Double>>> = _history.asStateFlow()

    private val _session = MutableStateFlow<CookSession?>(null)
    val session: StateFlow<CookSession?> = _session.asStateFlow()

    val sessionStatus: StateFlow<CookSession.Status?> = _session
        .flatMapLatest { it?.status ?: flowOf(null) }
        .stateIn(scope, SharingStarted.Eagerly, null)

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /** Demo mode runs a simulated cooker at this speed-up. */
    var demo: SimulatedMini? = null
        private set
    private var clock: () -> Long = System::currentTimeMillis
    private var pollJob: Job? = null

    fun now() = clock()

    suspend fun connect(found: FoundCooker) = connectDriver(MiniDriver(platform.link(found.address)), found.address)

    suspend fun reconnectLast(): Boolean {
        val address = prefs.lastDeviceAddress ?: return false
        return runCatching { connectDriver(MiniDriver(platform.link(address)), address) }.isSuccess
    }

    suspend fun connectDemo(speedup: Double = 30.0) {
        val t0 = System.currentTimeMillis()
        val e0 = platform.elapsedMillis()
        clock = { t0 + ((platform.elapsedMillis() - e0) * speedup).toLong() }
        val sim = SimulatedMini(WaterParams.guess(5.0, 800.0), startTemp = 20.0, nowMillis = clock)
        demo = sim
        connectDriver(MiniDriver(sim, monotonicMillis = clock), null)
    }

    private suspend fun connectDriver(d: CookerDriver, address: String?) {
        _error.value = null
        try {
            d.connect()
        } catch (e: Exception) {
            _error.value = "Could not connect: ${e.message}"
            throw e
        }
        if (address != null) {
            prefs.lastDeviceAddress = address
            clock = System::currentTimeMillis
        }
        _driver.value = d
        startPolling()
    }

    suspend fun disconnect() {
        pollJob?.cancel()
        _driver.value?.disconnect()
        _driver.value = null
        demo = null
    }

    /** Keep readings fresh while no cook is running (the session polls on its own). */
    private fun startPolling() {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (isActive) {
                val d = _driver.value ?: break
                if (_session.value == null) runCatching { d.refresh() }.onFailure { runCatching { d.connect() } }
                d.state.value.waterTempC?.let { w ->
                    val cutoff = now() - 6 * 3600_000L
                    _history.value = (_history.value + (now() to w)).dropWhile { it.first < cutoff }
                }
                delay(2000)
            }
        }
    }

    suspend fun setSetpoint(c: Double) = guarded { requireDriver().setSetpoint(c) }
    suspend fun start(c: Double) = guarded { requireDriver().start(c) }
    suspend fun stop() = guarded { requireDriver().stop() }

    fun plan(input: WizardInput): Plan {
        prefs.wizard = input
        val d = _driver.value
        return planner.plan(input.toRequest(), prefs.bath.water(), deviceMaxC = d?.capabilities?.maxSetpointC ?: 90.0)
    }

    /** Begin a planned cook and hand it to the foreground service. */
    suspend fun startCook(input: WizardInput, plan: Plan) = withContext(sessionDispatcher) {
        val d = requireDriver()
        val s = CookSession(d, plan, ::now)
        _session.value = s
        s.begin()
        persist(input, plan)
        platform.keepCookAlive(this@CookerHub)
    }

    fun foodAdded() = scope.launch(sessionDispatcher) {
        val s = _session.value ?: return@launch
        if (runCatching { s.foodAdded() }.isFailure) return@launch
        // In demo mode, actually put a steak in the simulated bath.
        demo?.let { sim ->
            val req = s.plan.request
            sim.addFood(
                FoodSolver(ShapeFit.modelFor(req.shape, req.food, req.food.alphaNominal, 120.0), req.initialFoodC),
                req.food.heatCapacity(req.massKg),
            )
        }
    }

    suspend fun endCook(stopHeating: Boolean) = withContext(sessionDispatcher) {
        val s = _session.value ?: return@withContext
        val status = s.status.value
        // Keep what the estimator learned about this pot for the next plan.
        if (status.waterWindows >= 10) {
            prefs.bath = prefs.bath.copy(learnedCapacity = status.water.heatCapacity, learnedLoss = status.water.lossCoefficient)
        }
        if (stopHeating) s.abort()
        _session.value = null
        prefs.activeCook = null
    }

    /** Drive the active session until it is ended. Called via [Platform.keepCookAlive]. */
    suspend fun runSession() = withContext(sessionDispatcher) {
        while (isActive) {
            val s = _session.value ?: break
            s.tick()
            persistActive()
            delay(2000)
        }
    }

    /** Called by the service on every tick so a killed process can resume. */
    fun persistActive() {
        val s = _session.value ?: return
        val active = prefs.activeCook ?: return
        prefs.activeCook = active.copy(snapshot = s.snapshot())
    }

    private fun persist(input: WizardInput, plan: Plan) {
        prefs.activeCook = Prefs.ActiveCook(input, plan.water, _session.value!!.snapshot())
    }

    /** After process death: reconnect and rebuild the session from the stored snapshot. */
    suspend fun resumeIfInterrupted(): Boolean {
        val active = prefs.activeCook ?: return false
        if (_session.value != null) return true
        if (_driver.value == null && !reconnectLast()) return false
        val plan = planner.plan(active.input.toRequest(), active.water, deviceMaxC = requireDriver().capabilities.maxSetpointC)
        _session.value = CookSession.restore(requireDriver(), plan, active.snapshot, ::now)
        platform.keepCookAlive(this)
        return true
    }

    private fun requireDriver() = _driver.value ?: error("No cooker connected")

    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
            _error.value = null
        } catch (e: Exception) {
            _error.value = e.message
        }
    }
}
