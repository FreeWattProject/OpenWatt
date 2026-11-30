package openjoule.thermal

/**
 * Thermophysical properties of a food, all SI.
 *
 * Thermal diffusivity ranges come from Baldwin, "Sous Vide Cooking: A Review" (IJGFS 2012),
 * Table A.4, which collects literature values measured between 0 and 65 °C. The planner uses the
 * low end of the range when it must not overestimate heating (doneness, pasteurization) and the
 * high end when it must not underestimate it (overcooked edges).
 *
 * Conductivity/density/specific heat default to Sanz et al. (1987) beef values quoted in the same
 * appendix (k = 0.48 W/m·K, ρ ≈ 1070 kg/m³, cp = 3810 J/kg·K). Only k/ρ/cp matter through h/k and
 * the food's heat capacity, both of which are weakly sensitive (Baldwin, Appendix A).
 */
data class FoodType(
    val id: String,
    val displayName: String,
    /** m²/s */
    val alphaMin: Double,
    /** m²/s */
    val alphaNominal: Double,
    /** m²/s */
    val alphaMax: Double,
    /** W/m·K */
    val conductivity: Double = 0.48,
    /** kg/m³ */
    val density: Double = 1070.0,
    /** J/kg·K */
    val specificHeat: Double = 3810.0,
) {
    init {
        require(alphaMin <= alphaNominal && alphaNominal <= alphaMax) { "alpha range out of order for $id" }
    }

    /** Volumetric-average heat capacity of [massKg] of this food, J/K. */
    fun heatCapacity(massKg: Double) = massKg * specificHeat
}

object Foods {
    private const val E7 = 1e-7

    // Beef: 1.11 (Sanz, round) .. 1.52 (Markowski). Sheridan & Shilton's 1.82 upper bound is
    // treated as an outlier for the "fast" bound; 1.52 still brackets every other study.
    val BEEF = FoodType("beef", "Beef", 1.11 * E7, 1.25 * E7, 1.52 * E7)

    // Pork: 1.12 (Sosa-Morales) .. 1.66 (Kent); 1.83 single-study outlier excluded.
    val PORK = FoodType("pork", "Pork", 1.12 * E7, 1.25 * E7, 1.66 * E7, density = 1060.0, specificHeat = 3600.0)

    // Lamb is not in Table A.4; use the beef range.
    val LAMB = BEEF.copy(id = "lamb", displayName = "Lamb")

    // Chicken: 1.08 (Sanz) .. 1.48 (Vélez-Ruiz, white meat).
    val CHICKEN = FoodType("chicken", "Chicken", 1.08 * E7, 1.35 * E7, 1.48 * E7, density = 1050.0, specificHeat = 3600.0)

    // Fish: 0.996 .. 1.73 (Kent et al.). Very wide range; this makes fish plans conservative.
    val FISH = FoodType("fish", "Fish", 0.996 * E7, 1.35 * E7, 1.73 * E7, conductivity = 0.50, density = 1050.0, specificHeat = 3600.0)

    val ALL = listOf(BEEF, PORK, LAMB, CHICKEN, FISH)

    fun byId(id: String): FoodType = ALL.firstOrNull { it.id == id } ?: error("unknown food '$id'")
}

/**
 * Surface heat-transfer coefficient range for circulating water baths, W/m²·K.
 * Baldwin (Appendix A): "95–155 W/m²-K for most consumer and restaurant water baths".
 * h is large enough that core temperature is insensitive to it (Nicolaï & De Baerdemaeker 1996).
 */
object Convection {
    const val H_MIN = 95.0
    const val H_NOMINAL = 110.0
    const val H_MAX = 155.0
}
