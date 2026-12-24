package com.nutra.app.domain.intelligence

import com.nutra.app.domain.intelligence.CulinaryLexicon.containsAnyToken
import com.nutra.app.domain.model.FoodCategory
import com.nutra.app.domain.model.FoodItem

/**
 * Resolves realistic household [PortionConstraint] bounds and fine-grained [CulinarySubRole]
 * tags for Turkish cuisine foods so optimizers never emit unrealistic gram amounts.
 */
internal object PortionConstraintResolver {

    fun isRawEdibleSaladVegetable(normName: String): Boolean {
        if (containsAnyToken(normName, CulinaryLexicon.RAW_EDIBLE_VEG_TOKENS)) return true
        // Support catalog comma-reversed titles like "Lahana, kırmızı, baş", "Biber, sivri", "Biber, kırmızı"
        if (normName.contains("lahana") && normName.contains("kirmizi")) return true
        if (normName.contains("biber") && !normName.contains("aci") &&
            (normName.contains("sivri") || normName.contains("kirmizi") || normName.contains("yesil") || normName.contains("kapya") || normName.contains("carliston"))
        ) {
            return true
        }
        return false
    }

    fun resolveCulinarySubRole(
        food: FoodItem,
        role: MealRole,
        normName: String,
        paddedName: String,
    ): CulinarySubRole = when (role) {
        MealRole.VEG_SALAD_SIDE -> when {
            food.category == FoodCategory.HOME_COOKED ||
                containsAnyToken(normName, CulinaryLexicon.COOKED_VEG_DISH_HINT_TOKENS) -> CulinarySubRole.COOKED_VEG_DISH
            food.category == FoodCategory.SALAD_MEZE &&
                containsAnyToken(normName, CulinaryLexicon.NON_BREAKFAST_SALAD_MEZE_TOKENS) -> CulinarySubRole.MEZE_DIP
            food.category == FoodCategory.VEGETABLES &&
                !isRawEdibleSaladVegetable(normName) -> CulinarySubRole.COOKED_VEG_DISH
            else -> CulinarySubRole.FRESH_SALAD_VEG
        }
        MealRole.DAIRY_PROBIOTIC -> when {
            normName.contains("peynir") || normName.contains("kasar") || normName.contains("ezine") ||
                paddedName.contains(" lor ") || normName.contains("labne") ||
                normName.contains("tulum") || normName.contains("hellim") -> CulinarySubRole.CHEESE
            normName.contains("ayran") || normName.contains("cacik") || normName.contains("haydari") ->
                CulinarySubRole.SAVORY_DAIRY
            normName.contains("yogurt") || normName.contains("kefir") ->
                CulinarySubRole.YOGURT_MILK
            normName.contains("sut") ->
                CulinarySubRole.MILK_DRINK
            else -> CulinarySubRole.GENERAL
        }
        MealRole.CARB_BASE -> when {
            containsAnyToken(normName, CulinaryLexicon.OAT_CEREAL_TOKENS) -> CulinarySubRole.OAT_CEREAL
            normName.contains("ekmek") || normName.contains("simit") || normName.contains("lavas") ->
                CulinarySubRole.BREAD
            else -> CulinarySubRole.GENERAL
        }
        MealRole.MAIN_PROTEIN -> when {
            containsAnyToken(normName, CulinaryLexicon.EGG_MAIN_TOKENS) -> CulinarySubRole.EGG_MAIN
            else -> CulinarySubRole.GENERAL
        }
        else -> CulinarySubRole.GENERAL
    }

    fun computePortionConstraint(
        food: FoodItem,
        role: MealRole,
        normName: String,
        paddedName: String,
    ): PortionConstraint {
        val defaultG = (if (food.defaultUnitGrams.isFinite()) food.defaultUnitGrams else 100f).coerceAtLeast(10f)
        val isProteinPowder = food.proteinPer100g >= 55f && !food.isLiquid
        val isPuddingOrCup = normName.contains("puding") || normName.contains("sutlac") || normName.contains("muhallebi") || normName.contains("kazandibi")
        val isCheese = normName.contains("peynir") || normName.contains("kasar") || normName.contains("ezine") || paddedName.contains(" lor ")
        val isBread = normName.contains("ekmek") || normName.contains("lavas") || normName.contains("simit")
        val isOat = normName.contains("yulaf") || normName.contains("musli") || normName.contains("granola")
        val isEgg = normName.contains("yumurta") && !normName.contains("menemen")
        val isOlive = normName.contains("zeytin") && !normName.contains("zeytinyagli")
        val isAvocado = normName.contains("avokado")
        val isSweetSpread = containsAnyToken(normName, CulinaryLexicon.SWEET_SPREAD_BREAKFAST_TOKENS) ||
            containsAnyToken(paddedName, CulinaryLexicon.HONEY_WORD_TOKENS)
        val isKaymak = normName.contains("kaymak") && !normName.contains("kaymaksiz")
        val isPickleOrSpicyMeze = normName.contains("tursu") || normName.contains("acili ezme")
        val isHumusOrDip = normName.contains("humus") || normName.contains("haydari")
        val isDriedFruit = normName.contains("kuru kayisi") || normName.contains("kuru uzum") ||
            normName.contains("kuru incir") || normName.contains("hurma") ||
            normName.contains("kuru erik") || normName.contains("kuru dut")
        val isProcessedMeat = normName.contains("sucuk") || normName.contains("pastirma") ||
            normName.contains("salam") || normName.contains("sosis") ||
            normName.contains("kavurma") || normName.contains("jambon")
        val isPastry = normName.contains("borek") || normName.contains("pogaca") ||
            normName.contains("acma") || normName.contains("simit") ||
            normName.contains("gozleme") || normName.contains("lahmacun") || normName.contains("pide")

        return when {
            isProteinPowder -> PortionConstraint(minGrams = 20f, maxGrams = 45f, typicalGrams = 30f, gramStep = 5f)
            isPuddingOrCup -> PortionConstraint(
                minGrams = (defaultG * 0.5f).coerceIn(50f, 120f),
                maxGrams = (defaultG * 1.5f).coerceIn(100f, 220f),
                typicalGrams = defaultG.coerceIn(80f, 180f),
                gramStep = 10f,
            )
            isDriedFruit -> PortionConstraint(minGrams = 15f, maxGrams = 50f, typicalGrams = 30f, gramStep = 5f)
            isProcessedMeat -> PortionConstraint(minGrams = 25f, maxGrams = 80f, typicalGrams = 45f, gramStep = 5f)
            isPastry -> PortionConstraint(minGrams = 60f, maxGrams = 200f, typicalGrams = 110f, gramStep = 10f)
            isEgg -> PortionConstraint(minGrams = 50f, maxGrams = 200f, typicalGrams = 100f, gramStep = 50f)
            isCheese -> PortionConstraint(minGrams = 25f, maxGrams = 120f, typicalGrams = 45f, gramStep = 10f)
            isBread -> PortionConstraint(minGrams = 25f, maxGrams = 120f, typicalGrams = 50f, gramStep = 10f)
            isOat -> PortionConstraint(minGrams = 30f, maxGrams = 100f, typicalGrams = 50f, gramStep = 10f)
            isOlive -> PortionConstraint(minGrams = 15f, maxGrams = 50f, typicalGrams = 25f, gramStep = 5f)
            isAvocado -> PortionConstraint(minGrams = 40f, maxGrams = 150f, typicalGrams = 75f, gramStep = 15f)
            isSweetSpread || isKaymak -> PortionConstraint(minGrams = 15f, maxGrams = 45f, typicalGrams = 25f, gramStep = 5f)
            isPickleOrSpicyMeze -> PortionConstraint(minGrams = 30f, maxGrams = 90f, typicalGrams = 50f, gramStep = 10f)
            isHumusOrDip -> PortionConstraint(minGrams = 45f, maxGrams = 130f, typicalGrams = 75f, gramStep = 15f)
            role == MealRole.MAIN_PROTEIN -> PortionConstraint(
                minGrams = 80f,
                maxGrams = 260f,
                typicalGrams = defaultG.coerceIn(100f, 180f),
                gramStep = 10f,
            )
            role == MealRole.MAIN_COMPOSITE_DISH -> PortionConstraint(
                minGrams = 120f,
                maxGrams = 360f,
                typicalGrams = defaultG.coerceIn(160f, 280f),
                gramStep = 20f,
            )
            role == MealRole.CARB_BASE -> PortionConstraint(
                minGrams = 60f,
                maxGrams = 300f,
                typicalGrams = defaultG.coerceIn(100f, 180f),
                gramStep = 10f,
            )
            role == MealRole.SOUP -> PortionConstraint(
                minGrams = 150f,
                maxGrams = 350f,
                typicalGrams = defaultG.coerceIn(200f, 260f),
                gramStep = 25f,
            )
            role == MealRole.DAIRY_PROBIOTIC -> {
                if (food.isLiquid || normName.contains("ayran") || normName.contains("kefir") || normName.contains("sut")) {
                    PortionConstraint(minGrams = 150f, maxGrams = 350f, typicalGrams = 200f, gramStep = 25f)
                } else {
                    PortionConstraint(minGrams = 80f, maxGrams = 260f, typicalGrams = 150f, gramStep = 10f)
                }
            }
            role == MealRole.VEG_SALAD_SIDE -> PortionConstraint(
                minGrams = 80f,
                maxGrams = 300f,
                typicalGrams = defaultG.coerceIn(120f, 220f),
                gramStep = 20f,
            )
            role == MealRole.FRUIT -> PortionConstraint(
                minGrams = 80f,
                maxGrams = 250f,
                typicalGrams = defaultG.coerceIn(110f, 180f),
                gramStep = 15f,
            )
            role == MealRole.HEALTHY_FAT_NUT -> PortionConstraint(
                minGrams = 10f,
                maxGrams = 45f,
                typicalGrams = 25f,
                gramStep = 5f,
            )
            role == MealRole.SNACK_SWEET -> PortionConstraint(
                minGrams = 20f,
                maxGrams = 70f,
                typicalGrams = defaultG.coerceIn(25f, 50f),
                gramStep = 5f,
            )
            else -> PortionConstraint(
                minGrams = 100f,
                maxGrams = 300f,
                typicalGrams = defaultG.coerceIn(150f, 250f),
                gramStep = 25f,
            )
        }
    }
}
