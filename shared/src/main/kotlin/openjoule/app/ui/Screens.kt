package openjoule.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import openjoule.app.CookerHub
import openjoule.app.FoundCooker
import openjoule.app.store.WizardInput
import openjoule.planner.CookSession
import openjoule.planner.Plan
import openjoule.thermal.Foods

private val WaterColor = Color(0xFF1E88E5)
private val CoreColor = Color(0xFFD81B60)
private val SurfaceColor = Color(0xFFFB8C00)
private val SetpointColor = Color(0xFF757575)

private fun minutes(seconds: Double?): String =
    seconds?.let { "%d:%02d".format((it / 3600).toInt(), ((it % 3600) / 60).toInt()) } ?: "—"

@Composable
fun OpenJouleScreen(hub: CookerHub) {
    val driver by hub.driver.collectAsState()
    val session by hub.session.collectAsState()
    val error by hub.error.collectAsState()
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding()) {
            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(12.dp))
            }
            when {
                driver == null -> ConnectScreen(hub)
                session != null -> CookScreen(hub)
                else -> ConnectedScreen(hub)
            }
        }
    }
}

@Composable
private fun ConnectScreen(hub: CookerHub) {
    val scope = rememberCoroutineScope()
    val found = remember { mutableStateListOf<FoundCooker>() }
    var scanning by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("OpenJoule", style = MaterialTheme.typography.headlineMedium)
        Text("Offline Bluetooth control for Anova cookers. Nothing leaves this device.", style = MaterialTheme.typography.bodyMedium)
        Button(
            enabled = !scanning,
            onClick = {
                found.clear()
                scanning = true
                status = null
                scope.launch {
                    try {
                        withTimeoutOrNull(10_000) {
                            hub.platform.scan().collect { c -> if (found.none { it.address == c.address }) found += c }
                        }
                    } catch (e: Exception) {
                        status = e.message
                    }
                    scanning = false
                    if (found.isEmpty() && status == null) status = "No cookers found. Is the Mini powered and nearby?"
                }
            },
        ) { Text(if (scanning) "Scanning…" else "Scan for cookers") }
        status?.let { Text(it) }
        for (c in found) {
            Card(
                Modifier.fillMaxWidth().clickable {
                    status = "Connecting… ${hub.platform.pairingHint}"
                    scope.launch {
                        runCatching { withContext(Dispatchers.Default) { hub.connect(c) } }
                            .onFailure { status = "Connection failed: ${it.message}" }
                    }
                },
            ) {
                Column(Modifier.padding(12.dp)) {
                    Text(c.name, style = MaterialTheme.typography.titleMedium)
                    Text("${c.model} · ${c.address}" + (c.rssi?.let { " · $it dBm" } ?: ""), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        HorizontalDivider()
        Text("No cooker handy?", style = MaterialTheme.typography.titleSmall)
        OutlinedButton(onClick = { scope.launch { hub.connectDemo() } }) { Text("Demo cooker (simulated, 30× speed)") }
    }
}

@Composable
private fun ConnectedScreen(hub: CookerHub) {
    var tab by remember { mutableStateOf(0) }
    Column {
        TabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Cooker") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Turbo cook") })
        }
        when (tab) {
            0 -> ManualScreen(hub)
            else -> WizardScreen(hub)
        }
    }
}

@Composable
private fun ManualScreen(hub: CookerHub) {
    val state by hub.cooker.collectAsState()
    val history by hub.history.collectAsState()
    val scope = rememberCoroutineScope()
    var setpoint by remember { mutableStateOf("") }

    Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(state.waterTempC?.let { "%.1f °C".format(it) } ?: "—", style = MaterialTheme.typography.displayMedium)
            Spacer(Modifier.width(12.dp))
            Text(
                (if (state.cooking) "heating to " else "idle · set ") + (state.setpointC?.let { "%.1f °C".format(it) } ?: "—"),
                style = MaterialTheme.typography.titleMedium,
            )
        }
        if (state.timerRunning) Text("Timer: ${minutes(state.timerRemainingSeconds?.toDouble())} left")
        if (!state.connected) Text("Not connected. Retrying…", color = MaterialTheme.colorScheme.error)
        val t0 = history.firstOrNull()?.first ?: 0L
        LineChart(listOf(Series("Water", WaterColor, history.map { (t, w) -> (t - t0) / 60000.0 to w })))
        OutlinedTextField(
            value = setpoint,
            onValueChange = { setpoint = it },
            label = { Text("Setpoint °C") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { setpoint.toDoubleOrNull()?.let { scope.launch { hub.start(it) } } }) { Text("Start") }
            OutlinedButton(onClick = { setpoint.toDoubleOrNull()?.let { scope.launch { hub.setSetpoint(it) } } }) { Text("Set") }
            OutlinedButton(onClick = { scope.launch { hub.stop() } }) { Text("Stop") }
        }
        TextButton(onClick = { scope.launch { hub.disconnect() } }) { Text("Disconnect") }
        if (state.raw.isNotEmpty()) {
            HorizontalDivider()
            Text("Raw device data (for protocol notes)", style = MaterialTheme.typography.labelMedium)
            for ((k, v) in state.raw) Text("$k: $v", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun NumberField(label: String, value: Double, onChange: (Double) -> Unit, modifier: Modifier = Modifier) {
    var text by remember(label) { mutableStateOf(if (value % 1.0 == 0.0) value.toInt().toString() else value.toString()) }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it; it.toDoubleOrNull()?.let(onChange) },
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        singleLine = true,
        modifier = modifier,
    )
}

@Composable
private fun <T> Chips(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((v, label) in options) FilterChip(selected = v == selected, onClick = { onSelect(v) }, label = { Text(label) })
    }
}

@Composable
private fun WizardScreen(hub: CookerHub) {
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf(hub.prefs.wizard) }
    var bath by remember { mutableStateOf(hub.prefs.bath) }
    var plan by remember { mutableStateOf<Plan?>(null) }
    var planning by remember { mutableStateOf(false) }

    Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Food", style = MaterialTheme.typography.titleMedium)
        Chips(Foods.ALL.map { it.id to it.displayName }, input.foodId) { input = input.copy(foodId = it); plan = null }
        Chips(listOf("steak" to "Steak/chop", "slab" to "Wide slab", "cylinder" to "Log/roll", "sphere" to "Ball"), input.shape) {
            input = input.copy(shape = it); plan = null
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField("Thickness mm", input.thicknessMm, { input = input.copy(thicknessMm = it); plan = null }, Modifier.weight(1f))
            NumberField("Weight g", input.weightG, { input = input.copy(weightG = it); plan = null }, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField("Core target °C", input.targetC, { input = input.copy(targetC = it); plan = null }, Modifier.weight(1f))
            NumberField("Food starts at °C", input.startC, { input = input.copy(startC = it); plan = null }, Modifier.weight(1f))
        }
        Text("How hard to push", style = MaterialTheme.typography.titleMedium)
        Chips(listOf("gentle" to "Gentle", "normal" to "Normal", "fast" to "Fast"), input.mode) { input = input.copy(mode = it); plan = null }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(input.pasteurize, { input = input.copy(pasteurize = it); plan = null })
            Text("Pasteurize (6-log Listeria at the core)")
        }
        HorizontalDivider()
        Text("Your pot", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField("Water L", bath.litres, { bath = bath.copy(litres = it, learnedCapacity = null, learnedLoss = null); plan = null }, Modifier.weight(1f))
            NumberField("Heater W", bath.heaterW, { bath = bath.copy(heaterW = it); plan = null }, Modifier.weight(1f))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(bath.covered, { bath = bath.copy(covered = it, learnedLoss = null); plan = null })
            Text("Covered (lid or cling film)")
        }
        if (bath.learnedCapacity != null) Text("Using what previous cooks learned about this pot.", style = MaterialTheme.typography.bodySmall)

        Button(
            enabled = !planning,
            onClick = {
                hub.prefs.bath = bath
                planning = true
                scope.launch {
                    plan = runCatching { withContext(Dispatchers.Default) { hub.plan(input) } }.getOrNull()
                    planning = false
                }
            },
        ) { Text(if (planning) "Planning…" else "Plan cook") }

        plan?.let { p ->
            PlanCard(p)
            Button(onClick = { scope.launch { hub.startCook(input, p) } }, modifier = Modifier.fillMaxWidth()) {
                Text(if (p.isTurbo) "Start: preheat to ${p.highC} °C" else "Start: preheat to ${p.request.targetCoreC} °C")
            }
        }
    }
}

@Composable
private fun PlanCard(p: Plan) {
    val req = p.request
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Standard: bath at ${req.targetCoreC} °C, done in ${minutes(p.standard.doneAt)}" +
                (p.standard.safeAt?.let { ", safe in ${minutes(it)}" } ?: ""))
            if (p.isTurbo) {
                val saved = 1 - p.readyAfter!! / p.standard.readyAt(req)!!
                Text("Turbo: ${p.highC} °C bath, drop to ${req.targetCoreC} °C after ${minutes(p.switchAfter)}", style = MaterialTheme.typography.titleSmall)
                Text("Done in ${minutes(p.outcome.doneAt)}" + (p.outcome.safeAt?.let { ", safe in ${minutes(it)}" } ?: "") +
                    " · ${"%.0f".format(saved * 100)} % faster")
                Text(
                    "Edges: ≤ ${"%.1f".format(p.outcome.bandMm)} mm above ${req.targetCoreC + req.aggressiveness.overTargetC} °C " +
                        "(fast-heating meat: ${"%.1f".format(p.outcome.guardBandMm)} mm, core ≤ ${"%.1f".format(p.outcome.guardCorePeak)} °C)",
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                Text("No faster program fits your limits for this food and pot; this will be a standard cook.")
            }
            val traj = p.outcome.trajectory
            LineChart(
                listOf(
                    Series("Water", WaterColor, traj.map { it.time / 60 to it.water }),
                    Series("Core", CoreColor, traj.map { it.time / 60 to it.coreNominal }),
                    Series("Surface", SurfaceColor, traj.map { it.time / 60 to it.surfaceNominal }),
                    Series("Setpoint", SetpointColor, traj.map { it.time / 60 to it.setpoint }, dashed = true),
                ),
            )
            Text("Predicted from published heat-transfer data (Baldwin 2012); no probe is used.", style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun CookScreen(hub: CookerHub) {
    val status by hub.sessionStatus.collectAsState()
    val session by hub.session.collectAsState()
    val history by hub.history.collectAsState()
    val scope = rememberCoroutineScope()
    val st = status ?: return
    val plan = session?.plan ?: return
    var confirmStop by remember { mutableStateOf(false) }

    Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        st.alarm?.let {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Text(it, Modifier.padding(12.dp), style = MaterialTheme.typography.titleMedium)
            }
        }
        Text(phaseText(st.phase, plan), style = MaterialTheme.typography.headlineSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column {
                Text("Water", style = MaterialTheme.typography.labelMedium)
                Text(st.waterC?.let { "%.1f °C".format(it) } ?: "—", style = MaterialTheme.typography.headlineMedium)
            }
            Column {
                Text("Core (estimated)", style = MaterialTheme.typography.labelMedium)
                Text(st.coreC?.let { "%.1f °C".format(it) } ?: "—", style = MaterialTheme.typography.headlineMedium)
                if (st.coreLowC != null && st.coreHighC != null) {
                    Text("range %.1f–%.1f".format(st.coreLowC, st.coreHighC), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (st.phase == CookSession.Phase.READY_FOR_FOOD || st.phase == CookSession.Phase.PREHEATING) {
            Button(onClick = { hub.foodAdded() }, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("Food is in") }
        }
        st.elapsed?.let { e ->
            Text("Cooking for ${minutes(e)}")
            st.switchAt?.takeIf { st.phase == CookSession.Phase.HOT }?.let { Text("Dropping to ${plan.request.targetCoreC} °C in ${minutes(maxOf(0.0, it - e))}") }
            st.doneAt?.let { Text("Done at about ${minutes(it)}") }
            st.safeAt?.let { Text("Safe at about ${minutes(it)}") }
            st.logReduction?.let { Text("Pasteurization: %.1f of %.0f log".format(it, plan.request.pasteurize!!.targetLogReduction)) }
        }
        val t0 = history.firstOrNull()?.first ?: 0L
        LineChart(listOf(Series("Water", WaterColor, history.map { (t, w) -> (t - t0) / 60000.0 to w })))
        Text(
            "Bath model: ${"%.1f".format(st.water.heatCapacity / 4186)} L-equivalent, loses ${"%.1f".format(st.water.lossCoefficient)} W/K" +
                if (st.waterWindows == 0) " (initial guess)" else " (learned from ${st.waterWindows} windows)",
            style = MaterialTheme.typography.bodySmall,
        )
        HorizontalDivider()
        if (st.phase == CookSession.Phase.DONE) {
            Button(onClick = { scope.launch { hub.endCook(stopHeating = true) } }) { Text("Finish and stop heating") }
            OutlinedButton(onClick = { scope.launch { hub.endCook(stopHeating = false) } }) { Text("Finish, keep holding temperature") }
        } else if (confirmStop) {
            Text("Stop the cooker and abandon this cook?")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { scope.launch { hub.endCook(stopHeating = true) } }) { Text("Stop") }
                OutlinedButton(onClick = { confirmStop = false }) { Text("Keep cooking") }
            }
        } else {
            OutlinedButton(onClick = { confirmStop = true }) { Text("Stop cook") }
        }
    }
    LaunchedEffect(st.phase) { if (st.phase == CookSession.Phase.STOPPED) hub.endCook(stopHeating = false) }
}

private fun phaseText(phase: CookSession.Phase, plan: Plan) = when (phase) {
    CookSession.Phase.PREHEATING -> "Preheating to ${if (plan.isTurbo) plan.highC else plan.request.targetCoreC} °C"
    CookSession.Phase.READY_FOR_FOOD -> "Water ready. Add the food"
    CookSession.Phase.HOT -> "Turbo phase"
    CookSession.Phase.COASTING -> "Cooling to ${plan.request.targetCoreC} °C"
    CookSession.Phase.HOLDING -> "Holding ${plan.request.targetCoreC} °C"
    CookSession.Phase.DONE -> "Done"
    CookSession.Phase.STOPPED -> "Stopped"
}
