package openjoule.app.store

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import openjoule.app.KeyValueStore
import openjoule.planner.Aggressiveness
import openjoule.planner.CookRequest
import openjoule.planner.CookSession
import openjoule.thermal.FoodShape
import openjoule.thermal.Foods
import openjoule.thermal.Pathogen
import openjoule.thermal.WaterParams

/** The user's pot: entered once, then refined by what the estimator learns during cooks. */
data class BathProfile(
    val litres: Double = 5.0,
    val covered: Boolean = false,
    val heaterW: Double = 800.0,
    val learnedCapacity: Double? = null,
    val learnedLoss: Double? = null,
) {
    fun water(): WaterParams {
        val guess = WaterParams.guess(litres, heaterW, covered)
        return guess.copy(
            heatCapacity = learnedCapacity ?: guess.heatCapacity,
            lossCoefficient = learnedLoss ?: guess.lossCoefficient,
        )
    }
}

/** What the wizard collects; also what is persisted to rebuild an interrupted cook. */
data class WizardInput(
    val foodId: String = "beef",
    val thicknessMm: Double = 30.0,
    val weightG: Double = 350.0,
    val shape: String = "steak",
    val targetC: Double = 55.0,
    val startC: Double = 5.0,
    val mode: String = "normal",
    val pasteurize: Boolean = false,
) {
    fun toRequest(): CookRequest {
        val food = Foods.byId(foodId)
        val t = thicknessMm / 1000
        val m = weightG / 1000
        val shape = when (shape) {
            "slab" -> FoodShape.Slab(t)
            "cylinder" -> FoodShape.Cylinder(t)
            "sphere" -> FoodShape.Sphere(t)
            else -> FoodShape.fromWeight(t, m, food)
        }
        return CookRequest(
            food = food,
            shape = shape,
            massKg = m,
            targetCoreC = targetC,
            initialFoodC = startC,
            aggressiveness = Aggressiveness.ALL.first { it.id == mode },
            pasteurize = if (pasteurize) Pathogen.LISTERIA_6D else null,
        )
    }
}

/** Settings and the interrupted cook, stored as JSON strings in the platform's [KeyValueStore]. */
class Prefs(private val kv: KeyValueStore) {
    var bath: BathProfile
        get() = read("bath") { o ->
            BathProfile(
                litres = o.d("litres"),
                covered = o.b("covered"),
                heaterW = o.d("heaterW"),
                learnedCapacity = o.dOrNull("C"),
                learnedLoss = o.dOrNull("UA"),
            )
        } ?: BathProfile()
        set(v) = kv.put(
            "bath",
            buildJsonObject {
                put("litres", v.litres); put("covered", v.covered); put("heaterW", v.heaterW)
                v.learnedCapacity?.let { put("C", it) }
                v.learnedLoss?.let { put("UA", it) }
            }.toString(),
        )

    var lastDeviceAddress: String?
        get() = kv.get("device")
        set(v) = kv.put("device", v)

    var wizard: WizardInput
        get() = read("wizard", ::wizardFromJson) ?: WizardInput()
        set(v) = kv.put("wizard", wizardToJson(v).toString())

    /** An interrupted cook: inputs, the bath used for planning, and the session snapshot. */
    data class ActiveCook(val input: WizardInput, val water: WaterParams, val snapshot: CookSession.Snapshot)

    var activeCook: ActiveCook?
        get() = read("active") { o ->
            val w = o.obj("water")
            val snap = o.obj("snapshot")
            ActiveCook(
                input = wizardFromJson(o.obj("input")),
                water = WaterParams(w.d("C"), w.d("UA"), w.d("P"), w.d("amb")),
                snapshot = CookSession.Snapshot(
                    phase = CookSession.Phase.valueOf(snap.s("phase")),
                    foodInAtMillis = snap["foodIn"]?.jsonPrimitive?.long,
                    switchAt = snap.dOrNull("switchAt"),
                    waterLog = snap.getValue("log").jsonArray.map { e -> e.jsonArray.let { it[0].jsonPrimitive.long to it[1].jsonPrimitive.double } },
                ),
            )
        }
        set(v) {
            if (v == null) return kv.put("active", null)
            val snap = buildJsonObject {
                put("phase", v.snapshot.phase.name)
                put("log", buildJsonArray { v.snapshot.waterLog.forEach { (t, w) -> add(buildJsonArray { add(JsonPrimitive(t)); add(JsonPrimitive(w)) }) } })
                v.snapshot.foodInAtMillis?.let { put("foodIn", it) }
                v.snapshot.switchAt?.let { put("switchAt", it) }
            }
            val o = buildJsonObject {
                put("input", wizardToJson(v.input))
                put("water", buildJsonObject { put("C", v.water.heatCapacity); put("UA", v.water.lossCoefficient); put("P", v.water.heaterPower); put("amb", v.water.ambient) })
                put("snapshot", snap)
            }
            kv.put("active", o.toString())
        }

    /** A missing or unreadable value reads as absent, never crashes the app. */
    private fun <T> read(key: String, parse: (JsonObject) -> T): T? =
        kv.get(key)?.let { runCatching { parse(Json.parseToJsonElement(it).jsonObject) }.getOrNull() }

    private fun wizardToJson(w: WizardInput) = buildJsonObject {
        put("food", w.foodId); put("thickness", w.thicknessMm); put("weight", w.weightG); put("shape", w.shape)
        put("target", w.targetC); put("start", w.startC); put("mode", w.mode); put("pasteurize", w.pasteurize)
    }

    private fun wizardFromJson(o: JsonObject) = WizardInput(
        foodId = o.s("food"),
        thicknessMm = o.d("thickness"),
        weightG = o.d("weight"),
        shape = o.s("shape"),
        targetC = o.d("target"),
        startC = o.d("start"),
        mode = o.s("mode"),
        pasteurize = o.b("pasteurize"),
    )
}

private fun JsonObject.obj(k: String) = getValue(k).jsonObject
private fun JsonObject.s(k: String) = getValue(k).jsonPrimitive.content
private fun JsonObject.d(k: String) = getValue(k).jsonPrimitive.double
private fun JsonObject.dOrNull(k: String) = get(k)?.jsonPrimitive?.double
private fun JsonObject.b(k: String) = getValue(k).jsonPrimitive.content.toBooleanStrict()
