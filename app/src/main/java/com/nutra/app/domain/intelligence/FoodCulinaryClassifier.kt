package com.nutra.app.domain.intelligence

import com.nutra.app.domain.intelligence.CulinaryLexicon.containsAnyToken
import com.nutra.app.domain.model.AllergenTag
import com.nutra.app.domain.model.DietaryProfile
import com.nutra.app.domain.model.FoodCategory
import com.nutra.app.domain.model.FoodFeedbackRecord
import com.nutra.app.domain.model.FoodItem
import com.nutra.app.domain.usecase.TurkishTextNormalizer
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Classifies catalog and custom [FoodItem]s into culinary roles, edibility states,
 * allergen/dietary tags, and realistic portion constraints using [CulinaryLexicon]
 * and [PortionConstraintResolver].
 */
@Singleton
class FoodCulinaryClassifier @Inject constructor(
    private val eligibilityPolicy: FoodEligibilityPolicy,
) {
    constructor() : this(FoodEligibilityPolicy())

    private data class CatalogCacheSnapshot(
        val signature: Int,
        val byKey: Map<String, ClassifiedFood>,
    )

    @Volatile
    private var cacheSnapshot: CatalogCacheSnapshot = CatalogCacheSnapshot(0, emptyMap())

    fun foodFeedbackKey(food: FoodItem): String =
        food.catalogCode?.takeIf { it.isNotBlank() }
            ?: food.customUid?.takeIf { it.isNotBlank() }
            ?: "custom:${food.id}:${TurkishTextNormalizer.normalize(food.name)}"

    fun classifyCatalog(foods: List<FoodItem>): List<ClassifiedFood> {
        val signature = computeSignature(foods)
        val snapshot = cacheSnapshot
        if (signature == snapshot.signature && snapshot.byKey.size == foods.size) {
            val out = ArrayList<ClassifiedFood>(foods.size)
            var allExact = true
            var allReused = true
            for (food in foods) {
                val c = snapshot.byKey[foodFeedbackKey(food)]
                if (c != null && c.food == food) {
                    out.add(c)
                } else if (c != null && c.food.copy(isFavorite = food.isFavorite) == food) {
                    out.add(c.copy(food = food))
                    allExact = false
                } else {
                    allReused = false
                    break
                }
            }
            if (allReused) {
                if (!allExact) {
                    val refreshedMap = HashMap<String, ClassifiedFood>(out.size.coerceAtLeast(16))
                    for (item in out) refreshedMap[item.feedbackKey] = item
                    cacheSnapshot = CatalogCacheSnapshot(signature = signature, byKey = refreshedMap)
                }
                return out
            }
        }

        val prevByKey = snapshot.byKey
        val classified = ArrayList<ClassifiedFood>(foods.size)
        val nextMap = HashMap<String, ClassifiedFood>(foods.size.coerceAtLeast(16))
        for (food in foods) {
            val key = foodFeedbackKey(food)
            val prev = prevByKey[key]
            val item = when {
                prev != null && prev.food == food -> prev
                prev != null && prev.food.copy(isFavorite = food.isFavorite) == food -> prev.copy(food = food)
                else -> classifySingle(food)
            }
            classified.add(item)
            nextMap[item.feedbackKey] = item
        }
        cacheSnapshot = CatalogCacheSnapshot(signature = signature, byKey = nextMap)
        return classified
    }

    fun classifySingle(food: FoodItem): ClassifiedFood {
        val normName = food.normalizedName.ifBlank { TurkishTextNormalizer.normalize(food.name) }
        val paddedName = " $normName "
        val prep = TurkishTextNormalizer.normalize(food.preparationState.orEmpty())

        val edibility = resolveEdibility(food, normName, paddedName, prep)
        val role = if (edibility == EdibilityStatus.COOKING_INGREDIENT_ONLY) {
            MealRole.INGREDIENT_ONLY
        } else {
            resolveMealRole(food, normName, paddedName)
        }

        val containsFish: Boolean
        val containsPoultry: Boolean
        val containsRedMeat: Boolean
        val allergens: Set<AllergenTag>
        val containsAnimalProduct: Boolean

        if (food.allergenVerified) {
            val df = food.dietFlags
            val inferredFish = containsAnyToken(normName, CulinaryLexicon.FISH_TOKENS) ||
                containsAnyToken(paddedName, CulinaryLexicon.FISH_WORD_TOKENS)
            containsFish = df.containsFish || inferredFish
            containsPoultry = df.containsPoultry
            containsRedMeat = df.containsRedMeat
            // Union catalog-verified tags with lexicon safety net so omitted labels never leak allergens
            allergens = food.allergens + detectAllergensFromNameOnly(normName, paddedName, containsFish)
            containsAnimalProduct = df.containsAnimalProduct ||
                containsRedMeat || containsPoultry || containsFish ||
                AllergenTag.DAIRY in allergens || AllergenTag.EGG in allergens || df.containsHoney
        } else {
            val hasExplicitRedMeatWord = containsAnyToken(normName, CulinaryLexicon.EXPLICIT_RED_MEAT_TOKENS) ||
                containsAnyToken(paddedName, CulinaryLexicon.EXPLICIT_RED_MEAT_WORD_TOKENS)
            val isExplicitlyMeatFree = containsAnyToken(normName, CulinaryLexicon.PLANT_PROTEIN_TOKENS) ||
                normName.contains("mercimek kofte") ||
                (normName.contains("cig kofte") && !hasExplicitRedMeatWord) ||
                normName.contains("patates kofte") ||
                normName.contains("ispanakli kofte") ||
                normName.contains("koftelik")

            containsFish = containsAnyToken(normName, CulinaryLexicon.FISH_TOKENS) ||
                containsAnyToken(paddedName, CulinaryLexicon.FISH_WORD_TOKENS)
            containsPoultry = !isExplicitlyMeatFree && containsAnyToken(normName, CulinaryLexicon.POULTRY_TOKENS)
            val hasGenericMeatDishWord = containsAnyToken(normName, CulinaryLexicon.GENERIC_MEAT_DISH_TOKENS)
            containsRedMeat = !isExplicitlyMeatFree && (
                hasExplicitRedMeatWord ||
                    (!containsPoultry && !containsFish && hasGenericMeatDishWord) ||
                    (food.category == FoodCategory.MEAT_POULTRY && !containsFish && !containsPoultry)
                )

            allergens = detectAllergensFromNameOnly(normName, paddedName, containsFish)
            val containsHoney = (
                containsAnyToken(paddedName, CulinaryLexicon.HONEY_WORD_TOKENS) ||
                    containsAnyToken(normName, CulinaryLexicon.HONEY_SUBSTRING_TOKENS)
                ) && !normName.contains("balkabagi")
            containsAnimalProduct = containsRedMeat || containsPoultry || containsFish ||
                AllergenTag.DAIRY in allergens || AllergenTag.EGG in allergens || containsHoney
        }

        val isFastFood = containsAnyToken(normName, CulinaryLexicon.FAST_FOOD_TOKENS)
        val isPackagedSnack = containsAnyToken(normName, CulinaryLexicon.PACKAGED_SNACK_TOKENS) ||
            containsAnyToken(paddedName, CulinaryLexicon.PACKAGED_SNACK_WORD_TOKENS)
        val isTurkishHomeCooked = food.brand == null && !isFastFood && (
            food.category == FoodCategory.HOME_COOKED ||
                food.category == FoodCategory.SOUP ||
                food.category == FoodCategory.SALAD_MEZE ||
                (food.category == FoodCategory.MEAT_POULTRY && edibility == EdibilityStatus.READY_TO_EAT) ||
                (food.category == FoodCategory.BREAKFAST && role != MealRole.SNACK_SWEET && !isPackagedSnack)
            )

        val isWholeFood = food.brand == null &&
            food.category != FoodCategory.SNACKS_SWEETS &&
            food.category != FoodCategory.OILS_SAUCES &&
            role != MealRole.SNACK_SWEET &&
            !containsAnyToken(normName, CulinaryLexicon.PROCESSED_MEAT_TOKENS)

        val effectiveSodium = food.sodiumMgPer100g ?: food.saltPer100g?.let { it * 393.4f }
        val portionConstraint = PortionConstraintResolver.computePortionConstraint(food, role, normName, paddedName)
        val subRole = PortionConstraintResolver.resolveCulinarySubRole(food, role, normName, paddedName)
        val containsPorkOrAlcohol = containsAnyToken(paddedName, CulinaryLexicon.ALCOHOL_WORD_TOKENS) ||
            containsAnyToken(normName, CulinaryLexicon.PORK_TOKENS)

        return ClassifiedFood(
            food = food,
            feedbackKey = foodFeedbackKey(food),
            edibility = edibility,
            role = role,
            allergens = allergens,
            containsRedMeat = containsRedMeat,
            containsPoultry = containsPoultry,
            containsFish = containsFish,
            containsAnimalProduct = containsAnimalProduct,
            isTurkishHomeCooked = isTurkishHomeCooked,
            isWholeFood = isWholeFood,
            portionConstraint = portionConstraint,
            effectiveSodiumMgPer100g = effectiveSodium,
            subRole = subRole,
            containsPorkOrAlcohol = containsPorkOrAlcohol,
        )
    }

    fun prepareEligibilityMatcher(
        dietaryProfile: DietaryProfile,
        feedbackByKey: Map<String, FoodFeedbackRecord>,
    ): FoodEligibilityPolicy.PreparedMatcher = eligibilityPolicy.prepare(
        dietaryProfile = dietaryProfile,
        feedbackByKey = feedbackByKey,
    )

    fun isAllowedByPreferences(
        classified: ClassifiedFood,
        dietaryProfile: DietaryProfile,
        feedbackByKey: Map<String, FoodFeedbackRecord>,
        requireReadyToEat: Boolean = true,
        forAutomaticRecommendation: Boolean = true,
    ): Boolean = eligibilityPolicy.isEligible(
        classified = classified,
        dietaryProfile = dietaryProfile,
        feedbackByKey = feedbackByKey,
        requireReadyToEat = requireReadyToEat,
        forAutomaticRecommendation = forAutomaticRecommendation,
    )

    private fun resolveEdibility(food: FoodItem, normName: String, paddedName: String, prep: String): EdibilityStatus {
        if (food.caloriesPer100g <= 2 && food.proteinPer100g < 0.5f && food.carbsPer100g < 0.5f && food.fatPer100g < 0.5f) {
            return EdibilityStatus.COOKING_INGREDIENT_ONLY
        }
        if (food.category == FoodCategory.OILS_SAUCES) {
            return EdibilityStatus.COOKING_INGREDIENT_ONLY
        }
        if (food.category == FoodCategory.FRUIT_NUTS && containsAnyToken(paddedName, CulinaryLexicon.RAW_LEMON_WORD_TOKENS)) {
            return EdibilityStatus.COOKING_INGREDIENT_ONLY
        }
        if (containsAnyToken(paddedName, CulinaryLexicon.ALCOHOL_WORD_TOKENS) ||
            (food.category == FoodCategory.DRINKS && containsAnyToken(normName, CulinaryLexicon.DRY_OR_EXCLUDED_DRINK_TOKENS))
        ) {
            return EdibilityStatus.COOKING_INGREDIENT_ONLY
        }
        if (containsAnyToken(normName, CulinaryLexicon.INGREDIENT_ONLY_SUBSTRING_TOKENS) ||
            containsAnyToken(paddedName, CulinaryLexicon.INGREDIENT_ONLY_WORD_TOKENS)
        ) {
            val isPreparedDishWithOilOrButter = normName.contains("zeytinyagli") ||
                normName.contains("tereyagli") ||
                normName.contains("aycicek yagli")
            if (!isPreparedDishWithOilOrButter) {
                return EdibilityStatus.COOKING_INGREDIENT_ONLY
            }
        }
        if (food.category == FoodCategory.MEAT_POULTRY) {
            val isRawMincedMeat = paddedName.contains(" kiyma ") && !containsAnyToken(normName, CulinaryLexicon.COOKED_MEAT_HINT_TOKENS)
            if (prep.contains("cig") || prep.contains("dondurulmus") || paddedName.contains(" cig ") || isRawMincedMeat) {
                return EdibilityStatus.COOKING_INGREDIENT_ONLY
            }
        }
        if (food.category == FoodCategory.HOME_COOKED && (prep.contains("dondurulmus") || prep.contains("cig"))) {
            return EdibilityStatus.COOKING_INGREDIENT_ONLY
        }
        if (food.category == FoodCategory.BREAKFAST && prep.contains("cig")) {
            return EdibilityStatus.COOKING_INGREDIENT_ONLY
        }
        if (food.category == FoodCategory.GRAINS_BAKERY) {
            if (prep.contains("kuru") || prep.contains("cig") || normName.contains("pismemis") || paddedName.contains(" kuru ")) {
                if (!normName.contains("yulaf") && !normName.contains("musli") && !normName.contains("gevrek") && !normName.contains("ekmek")) {
                    return EdibilityStatus.COOKING_INGREDIENT_ONLY
                }
            }
        }
        if (food.category == FoodCategory.VEGETABLES) {
            if (containsAnyToken(normName, CulinaryLexicon.HERB_OR_CHILI_VEG_TOKENS)) {
                return EdibilityStatus.COOKING_INGREDIENT_ONLY
            }
            if (prep.contains("cig") || prep.contains("kuru") || prep.contains("dondurulmus")) {
                if (!PortionConstraintResolver.isRawEdibleSaladVegetable(normName)) {
                    return EdibilityStatus.COOKING_INGREDIENT_ONLY
                }
            }
        }
        if (food.category == FoodCategory.SALAD_MEZE && normName.contains("cig kofte")) {
            return EdibilityStatus.READY_TO_EAT
        }
        return EdibilityStatus.READY_TO_EAT
    }

    private fun resolveMealRole(food: FoodItem, normName: String, paddedName: String): MealRole {
        if (food.category == FoodCategory.SOUP || normName.contains("corba")) return MealRole.SOUP

        // Composite pastries & baked dishes (e.g. "Peynirli Börek", "Kaşarlı Tost") must stay MAIN_COMPOSITE_DISH, not DAIRY_PROBIOTIC
        if (food.category == FoodCategory.HOME_COOKED && containsAnyToken(normName, CulinaryLexicon.PASTRY_MAIN_TOKENS)) {
            return MealRole.MAIN_COMPOSITE_DISH
        }
        if (food.category == FoodCategory.GRAINS_BAKERY && containsAnyToken(normName, CulinaryLexicon.PASTRY_MAIN_TOKENS)) {
            return MealRole.MAIN_COMPOSITE_DISH
        }

        if (containsAnyToken(normName, CulinaryLexicon.DAIRY_ROLE_TOKENS) ||
            containsAnyToken(paddedName, CulinaryLexicon.DAIRY_ROLE_WORD_TOKENS)
        ) {
            return MealRole.DAIRY_PROBIOTIC
        }

        if (food.category == FoodCategory.DRINKS) {
            return if (containsAnyToken(normName, CulinaryLexicon.PROTEIN_DRINK_TOKENS)) {
                MealRole.DAIRY_PROBIOTIC
            } else {
                MealRole.BEVERAGE
            }
        }

        if (food.category == FoodCategory.MEAT_POULTRY) return MealRole.MAIN_PROTEIN

        if (food.category == FoodCategory.HOME_COOKED) {
            return when {
                containsAnyToken(normName, CulinaryLexicon.PASTRY_MAIN_TOKENS) -> MealRole.MAIN_COMPOSITE_DISH
                containsAnyToken(normName, CulinaryLexicon.CARB_SIDE_DISH_TOKENS) -> MealRole.CARB_BASE
                containsAnyToken(normName, CulinaryLexicon.LIGHT_VEG_DISH_TOKENS) -> MealRole.VEG_SALAD_SIDE
                food.proteinPer100g >= 11f && food.carbsPer100g <= 12f -> MealRole.MAIN_PROTEIN
                else -> MealRole.MAIN_COMPOSITE_DISH
            }
        }

        if (food.category == FoodCategory.SALAD_MEZE) {
            return when {
                normName.contains("cacik") || normName.contains("haydari") -> MealRole.DAIRY_PROBIOTIC
                normName.contains("kisir") || normName.contains("cig kofte") || normName.contains("mercimek kofte") -> MealRole.CARB_BASE
                else -> MealRole.VEG_SALAD_SIDE
            }
        }

        if (food.category == FoodCategory.VEGETABLES) return MealRole.VEG_SALAD_SIDE

        if (food.category == FoodCategory.BREAKFAST) {
            return when {
                containsAnyToken(normName, CulinaryLexicon.EGG_MAIN_TOKENS) -> MealRole.MAIN_PROTEIN
                containsAnyToken(normName, CulinaryLexicon.OAT_CEREAL_TOKENS) -> MealRole.CARB_BASE
                containsAnyToken(normName, CulinaryLexicon.SWEET_SPREAD_BREAKFAST_TOKENS) ||
                    containsAnyToken(paddedName, CulinaryLexicon.HONEY_WORD_TOKENS) -> MealRole.SNACK_SWEET
                (normName.contains("kaymak") && !normName.contains("kaymaksiz")) ||
                    containsAnyToken(normName, CulinaryLexicon.OLIVE_FAT_TOKENS) -> MealRole.HEALTHY_FAT_NUT
                else -> MealRole.DAIRY_PROBIOTIC
            }
        }

        if (food.category == FoodCategory.GRAINS_BAKERY) {
            return if (containsAnyToken(normName, CulinaryLexicon.PASTRY_MAIN_TOKENS)) {
                MealRole.MAIN_COMPOSITE_DISH
            } else {
                MealRole.CARB_BASE
            }
        }

        if (food.category == FoodCategory.FRUIT_NUTS) {
            return if (food.fatPer100g >= 20f || containsAnyToken(normName, CulinaryLexicon.NUT_SEED_TOKENS)) {
                MealRole.HEALTHY_FAT_NUT
            } else {
                MealRole.FRUIT
            }
        }

        if (food.category == FoodCategory.SNACKS_SWEETS) return MealRole.SNACK_SWEET

        return when {
            food.proteinPer100g >= 14f -> MealRole.MAIN_PROTEIN
            food.carbsPer100g >= 25f -> MealRole.CARB_BASE
            food.fatPer100g >= 30f -> MealRole.HEALTHY_FAT_NUT
            else -> MealRole.MAIN_COMPOSITE_DISH
        }
    }

    private fun detectAllergensFromNameOnly(
        normName: String,
        paddedName: String,
        containsFish: Boolean,
    ): Set<AllergenTag> {
        val set = HashSet<AllergenTag>(4)
        var dairySearchText = normName.replace("kaymaksiz", "")
        for (pm in CulinaryLexicon.PLANT_MILK_TOKENS) {
            dairySearchText = dairySearchText.replace(pm, "")
        }
        val paddedDairySearch = " $dairySearchText "
        if (containsAnyToken(dairySearchText, CulinaryLexicon.DAIRY_ALLERGEN_TOKENS) ||
            containsAnyToken(paddedDairySearch, CulinaryLexicon.DAIRY_ALLERGEN_WORD_TOKENS)
        ) {
            set.add(AllergenTag.DAIRY)
        }
        val isGlutenFree = normName.contains("glutensiz")
        if (!isGlutenFree && (
                containsAnyToken(normName, CulinaryLexicon.GLUTEN_ALLERGEN_TOKENS) ||
                    containsAnyToken(paddedName, CulinaryLexicon.GLUTEN_ALLERGEN_WORD_TOKENS)
                )
        ) {
            set.add(AllergenTag.GLUTEN)
        }
        if ((containsAnyToken(normName, CulinaryLexicon.EGG_ALLERGEN_TOKENS) || containsAnyToken(paddedName, CulinaryLexicon.EGG_ALLERGEN_WORD_TOKENS)) &&
            !normName.contains("yumurtasiz")
        ) {
            set.add(AllergenTag.EGG)
        }
        if (containsFish) set.add(AllergenTag.FISH_SEAFOOD)
        if (containsAnyToken(normName, CulinaryLexicon.PEANUT_ALLERGEN_TOKENS)) set.add(AllergenTag.PEANUT)
        val treeNutSearch = normName
            .replace("hindistan cevizi", "")
            .replace("yer fistikli", "")
            .replace("yer fistigi", "")
            .replace("fistik ezmesi", "")
            .replace("fistik ezmeli", "")
        if (containsAnyToken(treeNutSearch, CulinaryLexicon.TREE_NUT_ALLERGEN_TOKENS)) set.add(AllergenTag.TREE_NUTS)
        if (containsAnyToken(normName, CulinaryLexicon.SOY_ALLERGEN_TOKENS)) set.add(AllergenTag.SOY)
        if (containsAnyToken(normName, CulinaryLexicon.SESAME_ALLERGEN_TOKENS) || containsAnyToken(paddedName, CulinaryLexicon.SESAME_WORD_TOKENS)) {
            set.add(AllergenTag.SESAME)
        }
        if (containsAnyToken(normName, CulinaryLexicon.LEGUME_ALLERGEN_TOKENS)) set.add(AllergenTag.LEGUMES)
        return set
    }

    private fun computeSignature(foods: List<FoodItem>): Int {
        var h = foods.size
        if (foods.isNotEmpty()) {
            val first = foods.first()
            val last = foods.last()
            val mid = foods[foods.size / 2]
            h = 31 * h + first.id.hashCode() + first.name.hashCode()
            h = 31 * h + last.id.hashCode() + last.name.hashCode()
            h = 31 * h + mid.id.hashCode() + mid.name.hashCode()
        }
        return h
    }
}
