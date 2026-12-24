package com.nutra.app.domain.intelligence

import com.nutra.app.domain.model.AllergenTag
import com.nutra.app.domain.model.DietStyle
import com.nutra.app.domain.model.MealType
import kotlin.math.min

internal data class RawMealCandidate(
    val foods: List<ClassifiedFood>,
    val styleTag: RecommendationStyleTag,
    val isHabitAdapted: Boolean,
)

/**
 * Scores eligible foods per culinary [MealRole] and assembles culturally authentic Turkish
 * meal archetype candidates plus habit-adapted co-occurrence pairings.
 */
internal object MealArchetypeAssembler {

    fun buildRoleCandidatePools(
        pool: List<ClassifiedFood>,
        allAllowed: List<ClassifiedFood>,
        mealType: MealType,
        dietStyle: DietStyle,
        eatingProfile: UserEatingProfile,
        lowMicronutrients: Set<MicronutrientType>,
        highSodiumActive: Boolean,
        variationSeed: Int,
        aboveRefNutrients: Set<MicronutrientType> = emptySet(),
    ): Map<MealRole, List<ClassifiedFood>> {
        val grouped = HashMap<MealRole, MutableList<ClassifiedFood>>()
        for (cf in pool) {
            grouped.getOrPut(cf.role) { ArrayList() }.add(cf)
        }
        for (role in MealRole.entries) {
            if (role == MealRole.INGREDIENT_ONLY) continue
            val current = grouped[role]
            if (current == null || current.size < 4) {
                val extras = allAllowed.filter { it.role == role }
                if (extras.isNotEmpty()) {
                    grouped[role] = extras.toMutableList()
                }
            }
        }

        val mealAffinityMap = eatingProfile.mealFoodAffinity[mealType].orEmpty()
        val result = HashMap<MealRole, List<ClassifiedFood>>(grouped.size)
        for ((role, list) in grouped) {
            val effectiveList = if (mealType == MealType.BREAKFAST && role == MealRole.VEG_SALAD_SIDE) {
                list.filter { it.subRole == CulinarySubRole.FRESH_SALAD_VEG }
                    .ifEmpty {
                        allAllowed.filter {
                            it.role == MealRole.VEG_SALAD_SIDE && it.subRole == CulinarySubRole.FRESH_SALAD_VEG
                        }
                    }
            } else {
                list
            }
            val ranked = effectiveList.sortedByDescending { cf ->
                scoreIndividualFood(
                    cf = cf,
                    mealType = mealType,
                    mealAffinityMap = mealAffinityMap,
                    eatingProfile = eatingProfile,
                    dietStyle = dietStyle,
                    lowMicronutrients = lowMicronutrients,
                    highSodiumActive = highSodiumActive,
                    variationSeed = variationSeed,
                    aboveRefNutrients = aboveRefNutrients,
                )
            }
            result[role] = ranked.take(14)
        }
        return result
    }

    private fun scoreIndividualFood(
        cf: ClassifiedFood,
        mealType: MealType,
        mealAffinityMap: Map<Long, Float>,
        eatingProfile: UserEatingProfile,
        dietStyle: DietStyle,
        lowMicronutrients: Set<MicronutrientType>,
        highSodiumActive: Boolean,
        variationSeed: Int,
        aboveRefNutrients: Set<MicronutrientType> = emptySet(),
    ): Double {
        val food = cf.food
        var s = 0.0

        if (mealType in food.preferredMealTypes) s += 16.0
        if (cf.isWholeFood) s += 10.0
        if (food.isFavorite) s += 14.0

        val habitScale = when (eatingProfile.maturity) {
            HabitMaturity.NONE -> 0.0
            HabitMaturity.EARLY -> 0.55
            HabitMaturity.ESTABLISHED -> 1.0
        }
        if (habitScale > 0.0) {
            val mealAff = (mealAffinityMap[food.id] ?: 0f).toDouble()
            val globalAff = (eatingProfile.foodAffinityById[food.id] ?: 0f).toDouble()
            s += (mealAff * 22.0 + globalAff * 10.0) * habitScale
            if (cf.isTurkishHomeCooked) {
                s += (eatingProfile.homeCookedAffinity - 0.5) * 28.0 * habitScale
            }
        } else if (cf.isTurkishHomeCooked) {
            s += 8.0
        }

        when (dietStyle) {
            DietStyle.MEDITERRANEAN -> {
                if (cf.isTurkishHomeCooked || cf.containsFish || cf.role == MealRole.VEG_SALAD_SIDE || AllergenTag.LEGUMES in cf.allergens) {
                    s += 10.0
                }
            }
            DietStyle.LOW_CARB -> {
                if (food.carbsPer100g <= 12f) s += 12.0 else if (food.carbsPer100g >= 35f) s -= 10.0
            }
            else -> Unit
        }

        if (MicronutrientType.FIBER in lowMicronutrients) {
            val fib = food.fiberPer100g
            if (fib != null && fib >= 2.0f) s += min(16.0, fib * 2.2)
        }
        var microBonus = 0.0
        if (MicronutrientType.CALCIUM in lowMicronutrients) {
            val ca = food.calciumMgPer100g
            if (ca != null && ca >= 80f) microBonus += 8.0
        }
        if (MicronutrientType.IRON in lowMicronutrients) {
            val fe = food.ironMgPer100g
            if (fe != null && fe >= 1.5f) microBonus += 8.0
        }
        if (MicronutrientType.POTASSIUM in lowMicronutrients) {
            val k = food.potassiumMgPer100g
            if (k != null && k >= 250f) microBonus += 7.0
        }
        if (MicronutrientType.VITAMIN_C in lowMicronutrients) {
            val vc = food.vitaminCMgPer100g
            if (vc != null && vc >= 15f) microBonus += 7.0
        }
        if (MicronutrientType.MAGNESIUM in lowMicronutrients) {
            val mg = food.magnesiumMgPer100g
            if (mg != null && mg >= 45f) microBonus += 6.0
        }
        if (MicronutrientType.ZINC in lowMicronutrients) {
            val zn = food.zincMgPer100g
            if (zn != null && zn >= 1.5f) microBonus += 6.0
        }
        if (MicronutrientType.VITAMIN_B12 in lowMicronutrients) {
            val b12 = food.vitaminB12McgPer100g
            if (b12 != null && b12 >= 0.6f) microBonus += 6.0
        }
        s += min(14.0, microBonus)
        if (MicronutrientType.IRON in aboveRefNutrients && (food.ironMgPer100g ?: 0f) >= 2.5f) s -= 10.0
        if (MicronutrientType.CALCIUM in aboveRefNutrients && (food.calciumMgPer100g ?: 0f) >= 250f) s -= 8.0
        if (MicronutrientType.POTASSIUM in aboveRefNutrients && (food.potassiumMgPer100g ?: 0f) >= 500f) s -= 8.0
        if (MicronutrientType.VITAMIN_B12 in aboveRefNutrients && (food.vitaminB12McgPer100g ?: 0f) >= 2.0f) s -= 10.0
        if (MicronutrientType.ZINC in aboveRefNutrients && (food.zincMgPer100g ?: 0f) >= 2.5f) s -= 8.0
        if (MicronutrientType.MAGNESIUM in aboveRefNutrients && (food.magnesiumMgPer100g ?: 0f) >= 80f) s -= 6.0
        if (highSodiumActive) {
            val na = cf.effectiveSodiumMgPer100g
            if (na != null) {
                if (na > 500f) s -= 12.0 else if (na < 150f) s += 6.0
            }
        }

        if (food.id in eatingProfile.recentlyEatenFoodIds24h) s -= 15.0
        else if (food.id in eatingProfile.recentlyEatenFoodIds48h) s -= 6.0

        if (variationSeed > 0) {
            val hash = ((food.id * 2654435761L + variationSeed * 1013904223L) ushr 16).toInt() and 0xFF
            s += (hash / 255.0 - 0.5) * 18.0
        }

        return s
    }

    fun assembleArchetypeCandidates(
        mealType: MealType,
        budget: MealBudget,
        dietStyle: DietStyle,
        scoredByRole: Map<MealRole, List<ClassifiedFood>>,
        allowed: List<ClassifiedFood>,
        allowedById: Map<Long, ClassifiedFood>,
        eatingProfile: UserEatingProfile,
        lowFiberActive: Boolean,
        variationSeed: Int,
    ): List<RawMealCandidate> {
        val candidates = ArrayList<RawMealCandidate>(48)

        val proteins = scoredByRole[MealRole.MAIN_PROTEIN].orEmpty()
        val composites = scoredByRole[MealRole.MAIN_COMPOSITE_DISH].orEmpty()
        val carbs = scoredByRole[MealRole.CARB_BASE].orEmpty()
        val soups = scoredByRole[MealRole.SOUP].orEmpty()
        val dairies = scoredByRole[MealRole.DAIRY_PROBIOTIC].orEmpty()
        val vegSides = scoredByRole[MealRole.VEG_SALAD_SIDE].orEmpty()
        val fruits = scoredByRole[MealRole.FRUIT].orEmpty()
        val nuts = scoredByRole[MealRole.HEALTHY_FAT_NUT].orEmpty()
        val snacks = scoredByRole[MealRole.SNACK_SWEET].orEmpty()

        fun pickRotated(list: List<ClassifiedFood>, index: Int): ClassifiedFood? {
            if (list.isEmpty()) return null
            val shifted = Math.floorMod(index + variationSeed, list.size)
            return list[shifted]
        }

        when (mealType) {
            MealType.BREAKFAST -> {
                val cheeses = dairies.filter { it.subRole == CulinarySubRole.CHEESE }.ifEmpty { dairies }
                val yogurtsOrMilk = dairies.filter {
                    it.subRole == CulinarySubRole.YOGURT_MILK || it.subRole == CulinarySubRole.MILK_DRINK
                }.ifEmpty { dairies }
                val breads = carbs.filter { it.subRole == CulinarySubRole.BREAD }.ifEmpty { carbs }
                val oats = carbs.filter { it.subRole == CulinarySubRole.OAT_CEREAL }.ifEmpty { carbs }
                val eggMains = proteins.filter { it.subRole == CulinarySubRole.EGG_MAIN }.ifEmpty { proteins }
                val breakfastVegSides = vegSides.filter { it.subRole == CulinarySubRole.FRESH_SALAD_VEG }

                for (i in 0 until min(4, eggMains.size)) {
                    val main = eggMains[i]
                    val cheese = pickRotated(cheeses, i)
                    val bread = pickRotated(breads, i + 1)
                    val side = pickRotated(breakfastVegSides.ifEmpty { nuts }, i)
                    val items = listOfNotNull(main, cheese, bread, if (budget.targetCalories >= 480) side else null)
                    if (items.size >= 2) {
                        candidates.add(RawMealCandidate(items, RecommendationStyleTag.BALANCED_TURKISH, false))
                    }
                }
                for (i in 0 until min(3, oats.size)) {
                    val oat = oats[i]
                    val base = pickRotated(yogurtsOrMilk, i)
                    val fruit = pickRotated(fruits, i + 1)
                    val nut = pickRotated(nuts, i)
                    val items = listOfNotNull(oat, base, fruit, if (budget.targetCalories >= 450) nut else null)
                    if (items.size >= 2) {
                        candidates.add(
                            RawMealCandidate(
                                items,
                                if (lowFiberActive) RecommendationStyleTag.FIBER_RICH else RecommendationStyleTag.HIGH_PROTEIN,
                                false,
                            ),
                        )
                    }
                }
                for (i in 0 until min(2, breads.size)) {
                    val bread = breads[i]
                    val veg = pickRotated(breakfastVegSides, i)
                    val fat = pickRotated(nuts, i)
                    val items = listOfNotNull(bread, veg, fat)
                    if (items.size >= 2) {
                        candidates.add(RawMealCandidate(items, RecommendationStyleTag.DISCOVERY, false))
                    }
                }
            }

            MealType.LUNCH, MealType.DINNER -> {
                // Exclude plain MILK_DRINK from savory lunch/dinner mains so meat/stews are never paired with a glass of milk
                val savoryDairies = dairies.filter {
                    it.subRole == CulinarySubRole.SAVORY_DAIRY || it.subRole == CulinarySubRole.YOGURT_MILK
                }.ifEmpty { dairies.filter { it.subRole != CulinarySubRole.MILK_DRINK } }
                val effectiveComposites = if (dietStyle == DietStyle.LOW_CARB) {
                    composites.filter { it.food.carbsPer100g <= 22f }
                } else {
                    composites
                }
                val savoryCarbs = carbs.filter { it.subRole != CulinarySubRole.OAT_CEREAL }.ifEmpty { carbs }
                val fiberCarbs = savoryCarbs.sortedByDescending { it.food.fiberPer100g ?: -1f }
                val legumeOrFiberMains = (effectiveComposites + soups).filter {
                    (it.food.fiberPer100g ?: 0f) >= 1.5f || AllergenTag.LEGUMES in it.allergens
                }

                for (i in 0 until min(6, proteins.size)) {
                    val protein = proteins[i]
                    val carbPool = if (lowFiberActive) fiberCarbs else savoryCarbs
                    val dairy = pickRotated(savoryDairies, i)
                    val veg = pickRotated(vegSides, i)
                    if (dietStyle == DietStyle.LOW_CARB) {
                        val fatSide = pickRotated(nuts, i)
                        val side = dairy ?: fatSide
                        val combo = listOfNotNull(protein, veg, side).distinctBy { it.feedbackKey }
                        if (combo.size >= 2) {
                            candidates.add(RawMealCandidate(combo, RecommendationStyleTag.HIGH_PROTEIN, false))
                        }
                        if (dairy != null && fatSide != null) {
                            val altCombo = listOfNotNull(protein, pickRotated(vegSides, i + 1), dairy).distinctBy { it.feedbackKey }
                            if (altCombo.size >= 2) {
                                candidates.add(RawMealCandidate(altCombo, RecommendationStyleTag.BALANCED_TURKISH, false))
                            }
                        }
                    } else {
                        val carb = pickRotated(carbPool, i)
                        val altCarb = pickRotated(carbPool, i + 1)
                        val combo = listOfNotNull(protein, carb, dairy ?: veg).distinctBy { it.feedbackKey }
                        if (combo.size >= 2) {
                            candidates.add(
                                RawMealCandidate(
                                    combo,
                                    if (budget.targetProteinGrams >= 35f) RecommendationStyleTag.HIGH_PROTEIN else RecommendationStyleTag.BALANCED_TURKISH,
                                    false,
                                ),
                            )
                        }
                        if (veg != null && altCarb != null && veg.feedbackKey != altCarb.feedbackKey) {
                            candidates.add(
                                RawMealCandidate(
                                    listOf(protein, altCarb, veg),
                                    if (lowFiberActive) RecommendationStyleTag.FIBER_RICH else RecommendationStyleTag.BALANCED_TURKISH,
                                    false,
                                ),
                            )
                        }
                    }
                }

                for (i in 0 until min(5, effectiveComposites.size)) {
                    val dish = effectiveComposites[i]
                    val veg = pickRotated(vegSides, i)
                    val dairy = pickRotated(savoryDairies, i + 1)
                    val combo = listOfNotNull(dish, veg, dairy).distinctBy { it.feedbackKey }
                    if (combo.size >= 2) {
                        candidates.add(
                            RawMealCandidate(
                                combo,
                                if (dish in legumeOrFiberMains && lowFiberActive) RecommendationStyleTag.FIBER_RICH else RecommendationStyleTag.BALANCED_TURKISH,
                                false,
                            ),
                        )
                    }
                }

                for (i in 0 until min(4, soups.size)) {
                    val soup = soups[i]
                    val companion = pickRotated(proteins.ifEmpty { effectiveComposites }, i)
                    val side = pickRotated(vegSides.ifEmpty { savoryDairies }, i + 1)
                    val combo = listOfNotNull(soup, companion, side).distinctBy { it.feedbackKey }
                    if (combo.size >= 2) {
                        candidates.add(
                            RawMealCandidate(
                                combo,
                                if (budget.mode == MealBudgetMode.LIGHT_OVER_BUDGET) RecommendationStyleTag.LIGHT_OPTION else RecommendationStyleTag.FIBER_RICH,
                                false,
                            ),
                        )
                    }
                }

                for (i in 0 until min(4, legumeOrFiberMains.size)) {
                    val main = legumeOrFiberMains[i]
                    val veg = pickRotated(vegSides, i + 1)
                    val third = if (dietStyle == DietStyle.LOW_CARB) {
                        pickRotated(savoryDairies.ifEmpty { nuts }, i)
                    } else {
                        pickRotated(savoryDairies.ifEmpty { fiberCarbs }, i)
                    }
                    val combo = listOfNotNull(main, veg, third).distinctBy { it.feedbackKey }
                    if (combo.size >= 2) {
                        candidates.add(RawMealCandidate(combo, RecommendationStyleTag.FIBER_RICH, false))
                    }
                }
            }

            MealType.SNACK -> {
                val snackDairies = dairies.filter {
                    it.subRole == CulinarySubRole.YOGURT_MILK ||
                        it.subRole == CulinarySubRole.CHEESE ||
                        it.subRole == CulinarySubRole.MILK_DRINK
                }.ifEmpty { dairies }

                for (i in 0 until min(4, fruits.size)) {
                    val fruit = fruits[i]
                    val nut = pickRotated(nuts, i)
                    if (nut != null) {
                        candidates.add(
                            RawMealCandidate(
                                listOf(fruit, nut),
                                if (lowFiberActive) RecommendationStyleTag.FIBER_RICH else RecommendationStyleTag.LIGHT_OPTION,
                                false,
                            ),
                        )
                    }
                }
                for (i in 0 until min(4, snackDairies.size)) {
                    val dairy = snackDairies[i]
                    val fruit = pickRotated(fruits, i)
                    val nut = pickRotated(nuts, i)
                    val items = listOfNotNull(dairy, fruit, if (budget.targetCalories >= 260) nut else null)
                    if (items.size >= 2) {
                        candidates.add(RawMealCandidate(items, RecommendationStyleTag.HIGH_PROTEIN, false))
                    }
                }
                if (candidates.size < 4) {
                    val secondaryPool = (carbs + vegSides + snacks).ifEmpty { fruits }
                    for (i in 0 until min(4, fruits.size)) {
                        val fruit = fruits[i]
                        val companion = pickRotated(secondaryPool.filter { it.feedbackKey != fruit.feedbackKey }, i)
                        if (companion != null) {
                            candidates.add(RawMealCandidate(listOf(fruit, companion), RecommendationStyleTag.LIGHT_OPTION, false))
                        }
                    }
                }
            }
        }

        // Habit-Adapted Personalization Archetype (ONLY when habit maturity is EARLY or ESTABLISHED)
        if (eatingProfile.maturity != HabitMaturity.NONE) {
            val mealTopIds = eatingProfile.mealFoodAffinity[mealType]
                .orEmpty()
                .entries
                .sortedByDescending { it.value }
                .map { it.key }
                .take(5)

            for (anchorId in mealTopIds) {
                val anchor = allowedById[anchorId] ?: continue
                val rankedPartnerIds = eatingProfile.mealCoOccurrencePairs[mealType]?.get(anchorId)
                    ?: eatingProfile.coOccurrencePairs[anchorId].orEmpty().toList()
                val partners = rankedPartnerIds
                    .mapNotNull { allowedById[it] }
                    .filter { it.role != anchor.role }
                    .take(2)

                if (partners.isNotEmpty()) {
                    val combo = buildList {
                        add(anchor)
                        addAll(partners)
                        if (size == 2 && lowFiberActive && none { it.role == MealRole.VEG_SALAD_SIDE }) {
                            vegSides.firstOrNull()?.let { add(it) }
                        }
                    }
                    candidates.add(RawMealCandidate(combo, RecommendationStyleTag.HABIT_ADAPTED, isHabitAdapted = true))
                }
            }
        }

        // Restrictive-diet graceful fallback
        if (candidates.size < 4 && allowed.size >= 2) {
            val nonMilkAllowed = if (mealType == MealType.LUNCH || mealType == MealType.DINNER) {
                allowed.filter { it.subRole != CulinarySubRole.MILK_DRINK }
            } else {
                allowed
            }
            val safeAllowed = nonMilkAllowed.ifEmpty { allowed }
            val safeDairies = if (mealType == MealType.LUNCH || mealType == MealType.DINNER) {
                dairies.filter { it.subRole != CulinarySubRole.MILK_DRINK }
            } else {
                dairies
            }
            val anchors = (proteins + composites + carbs + soups + fruits + vegSides + nuts + safeDairies)
                .filter { it in safeAllowed }
                .distinctBy { it.feedbackKey }
                .ifEmpty { safeAllowed.filter { it.role != MealRole.BEVERAGE }.ifEmpty { safeAllowed } }
            val companions = (vegSides + carbs + fruits + safeDairies + nuts + composites + soups)
                .filter { it in safeAllowed }
                .distinctBy { it.feedbackKey }
                .ifEmpty { anchors }
            for (i in 0 until min(6, anchors.size)) {
                val first = anchors[Math.floorMod(i + variationSeed, anchors.size)]
                val second = companions.firstOrNull { it.feedbackKey != first.feedbackKey && it.role != first.role }
                    ?: companions.firstOrNull { it.feedbackKey != first.feedbackKey }
                if (second != null) {
                    val third = if (mealType != MealType.SNACK) {
                        companions.firstOrNull {
                            it.feedbackKey != first.feedbackKey &&
                                it.feedbackKey != second.feedbackKey &&
                                it.role != first.role &&
                                it.role != second.role
                        }
                    } else {
                        null
                    }
                    candidates.add(
                        RawMealCandidate(
                            foods = listOfNotNull(first, second, third),
                            styleTag = RecommendationStyleTag.DISCOVERY,
                            isHabitAdapted = false,
                        ),
                    )
                }
            }
        }

        return candidates
    }
}
