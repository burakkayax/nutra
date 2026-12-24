package com.nutra.app.domain.intelligence

import com.nutra.app.core.common.NutraFormatters
import com.nutra.app.domain.micronutrient.MicronutrientFocusHint
import com.nutra.app.domain.model.DailyNutritionSummary
import com.nutra.app.domain.model.DietStyle
import com.nutra.app.domain.model.MealType
import com.nutra.app.domain.usecase.TurkishTextNormalizer
import kotlinx.collections.immutable.toImmutableList
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal data class MicronutrientBreakdown(
    val allContributions: Map<MicronutrientType, MicronutrientContribution>,
    val highlights: List<MicronutrientContribution>,
    val missingNote: String?,
)

internal data class ScoredRecommendationCandidate(
    val rec: MealRecommendation,
    val foods: List<ClassifiedFood>,
    val foodKeys: Set<String>,
    val primaryKey: String?,
    val totalScore: Double,
)

/**
 * Enriches portion-optimized meal candidates with micronutrient breakdowns, verified style tags,
 * daily goal impact previews, explainable Turkish rationales, composite scoring, and MMR selection.
 */
internal object RecommendationEnricher {

    fun computeMicronutrientBreakdown(
        items: List<RecommendedFoodPortion>,
        classifiedMap: Map<String, ClassifiedFood>,
        lowMicronutrients: Set<MicronutrientType>,
        highSodiumActive: Boolean,
    ): MicronutrientBreakdown {
        val totalCount = items.size
        val allContribs = LinkedHashMap<MicronutrientType, MicronutrientContribution>(6)
        val displayCandidates = ArrayList<MicronutrientContribution>(6)
        var anyMissingData = false

        fun collect(
            type: MicronutrientType,
            minMeaningful: Float,
            extractor: (ClassifiedFood) -> Float?,
        ) {
            var sum = 0.0
            var known = 0
            for (item in items) {
                val cf = classifiedMap[item.feedbackKey] ?: continue
                val per100 = extractor(cf)
                if (per100 != null && per100.isFinite() && per100 >= 0f) {
                    sum += (per100 * item.totalGrams) / 100.0
                    known++
                }
            }
            if (known < totalCount) anyMissingData = true
            if (known > 0) {
                val value = round1(sum.toFloat())
                val formatted = NutraFormatters.formatNutrientAmount(value, type.unit)
                val contrib = MicronutrientContribution(
                    type = type,
                    amount = value,
                    formattedValue = formatted,
                    knownItemCount = known,
                    totalItemCount = totalCount,
                )
                allContribs[type] = contrib
                if (sum >= minMeaningful || (type == MicronutrientType.SODIUM && highSodiumActive)) {
                    displayCandidates.add(contrib)
                }
            }
        }

        collect(MicronutrientType.FIBER, 2.5f) { it.food.fiberPer100g }
        collect(MicronutrientType.CALCIUM, 100f) { it.food.calciumMgPer100g }
        collect(MicronutrientType.POTASSIUM, 350f) { it.food.potassiumMgPer100g }
        collect(MicronutrientType.IRON, 1.5f) { it.food.ironMgPer100g }
        collect(MicronutrientType.VITAMIN_C, 15f) { it.food.vitaminCMgPer100g }
        collect(MicronutrientType.MAGNESIUM, 45f) { it.food.magnesiumMgPer100g }
        collect(MicronutrientType.ZINC, 1.5f) { it.food.zincMgPer100g }
        collect(MicronutrientType.VITAMIN_B12, 0.5f) { it.food.vitaminB12McgPer100g }
        collect(MicronutrientType.SODIUM, 100f) { it.effectiveSodiumMgPer100g }

        displayCandidates.sortByDescending { contrib ->
            when {
                contrib.type in lowMicronutrients -> 2
                contrib.type == MicronutrientType.SODIUM && highSodiumActive -> 2
                contrib.type == MicronutrientType.FIBER -> 1
                else -> 0
            }
        }
        val highlights = displayCandidates.take(4)
        val missingNote = if (anyMissingData && highlights.isNotEmpty()) {
            "Mikro besin toplamları yalnızca verisi bulunan besinlerden hesaplandı; eksik veriler sıfır sayılmadı."
        } else {
            null
        }
        return MicronutrientBreakdown(allContribs, highlights, missingNote)
    }

    fun buildRecommendationModel(
        id: String,
        mealType: MealType,
        raw: RawMealCandidate,
        opt: CustomPortionOptimizationResult,
        budget: MealBudget,
        dailySummary: DailyNutritionSummary,
        eatingProfile: UserEatingProfile,
        lowMicronutrients: Set<MicronutrientType>,
        highSodiumActive: Boolean,
        classifiedMap: Map<String, ClassifiedFood>,
        allMicros: Map<MicronutrientType, MicronutrientContribution>,
        microHighlights: List<MicronutrientContribution>,
        missingNote: String?,
        bloodLabFocusHints: Map<MicronutrientType, MicronutrientFocusHint> = emptyMap(),
    ): MealRecommendation {
        val title = opt.items.take(3).joinToString(" · ") { shortDisplayName(it.food.name) }
        val impact = buildGoalImpactPreview(dailySummary, opt)
        val reasons = buildReasons(
            raw = raw,
            opt = opt,
            budget = budget,
            eatingProfile = eatingProfile,
            allMicros = allMicros,
            lowMicronutrients = lowMicronutrients,
            highSodiumActive = highSodiumActive,
            classifiedMap = classifiedMap,
            bloodLabFocusHints = bloodLabFocusHints,
        )
        val resolvedStyleTag = resolveVerifiedStyleTag(
            preferredTag = raw.styleTag,
            mealType = mealType,
            totalCalories = opt.totalCalories,
            totalProtein = opt.totalProtein,
            fiberGrams = allMicros[MicronutrientType.FIBER]?.amount ?: 0f,
            budget = budget,
            isHabitAdapted = raw.isHabitAdapted,
        )

        return MealRecommendation(
            id = id,
            mealType = mealType,
            title = title,
            styleTag = resolvedStyleTag,
            items = opt.items,
            totalCalories = opt.totalCalories,
            totalProtein = opt.totalProtein,
            totalCarbs = opt.totalCarbs,
            totalFat = opt.totalFat,
            micronutrientHighlights = microHighlights.toImmutableList(),
            missingMicronutrientNote = missingNote,
            reasons = reasons.toImmutableList(),
            goalImpact = impact,
            fitScore = opt.fitScore,
            isPersonalized = eatingProfile.maturity != HabitMaturity.NONE && (
                raw.isHabitAdapted || opt.items.any { (eatingProfile.foodAffinityById[it.food.id] ?: 0f) > 0.25f }
                ),
        )
    }

    fun resolveVerifiedStyleTag(
        preferredTag: RecommendationStyleTag,
        mealType: MealType,
        totalCalories: Int,
        totalProtein: Float,
        fiberGrams: Float,
        budget: MealBudget,
        isHabitAdapted: Boolean,
    ): RecommendationStyleTag {
        if (isHabitAdapted) return RecommendationStyleTag.HABIT_ADAPTED
        val proteinEnergyShare = if (totalCalories > 0) (totalProtein * 4f) / totalCalories.toFloat() else 0f
        val isTrulyHighProtein = if (mealType == MealType.SNACK) {
            totalProtein >= 15f || proteinEnergyShare >= 0.28f
        } else {
            totalProtein >= 25f || proteinEnergyShare >= 0.28f
        }
        val isTrulyFiberRich = if (mealType == MealType.SNACK) fiberGrams >= 4f else fiberGrams >= 6f
        val isTrulyLight = budget.mode == MealBudgetMode.LIGHT_OVER_BUDGET ||
            (budget.targetCalories > 0 && totalCalories <= (budget.targetCalories * 0.80f).roundToInt())

        return when (preferredTag) {
            RecommendationStyleTag.HIGH_PROTEIN -> when {
                isTrulyHighProtein -> RecommendationStyleTag.HIGH_PROTEIN
                isTrulyFiberRich -> RecommendationStyleTag.FIBER_RICH
                isTrulyLight -> RecommendationStyleTag.LIGHT_OPTION
                else -> RecommendationStyleTag.BALANCED_TURKISH
            }
            RecommendationStyleTag.FIBER_RICH -> when {
                isTrulyFiberRich -> RecommendationStyleTag.FIBER_RICH
                isTrulyHighProtein -> RecommendationStyleTag.HIGH_PROTEIN
                isTrulyLight -> RecommendationStyleTag.LIGHT_OPTION
                else -> RecommendationStyleTag.BALANCED_TURKISH
            }
            RecommendationStyleTag.LIGHT_OPTION -> when {
                isTrulyLight -> RecommendationStyleTag.LIGHT_OPTION
                isTrulyHighProtein -> RecommendationStyleTag.HIGH_PROTEIN
                isTrulyFiberRich -> RecommendationStyleTag.FIBER_RICH
                else -> RecommendationStyleTag.BALANCED_TURKISH
            }
            else -> when {
                isTrulyHighProtein && preferredTag == RecommendationStyleTag.BALANCED_TURKISH && totalProtein >= 32f ->
                    RecommendationStyleTag.HIGH_PROTEIN
                else -> preferredTag
            }
        }
    }

    fun computeCompositeCandidateScore(
        rec: MealRecommendation,
        foods: List<ClassifiedFood>,
        eatingProfile: UserEatingProfile,
        dietStyle: DietStyle,
        lowMicronutrients: Set<MicronutrientType>,
        highSodiumActive: Boolean,
        allMicros: Map<MicronutrientType, MicronutrientContribution>,
        isHabitAdapted: Boolean,
        bloodLabFocusNutrients: Set<MicronutrientType> = emptySet(),
        aboveRefNutrients: Set<MicronutrientType> = emptySet(),
    ): Double {
        var score = rec.fitScore * 1.15
        val count = foods.size.coerceAtLeast(1)

        val habitWeight = when (eatingProfile.maturity) {
            HabitMaturity.NONE -> 0.0
            HabitMaturity.EARLY -> 0.5
            HabitMaturity.ESTABLISHED -> 1.0
        }
        if (habitWeight > 0.0) {
            var affSum = 0.0
            var homeCount = 0
            for (f in foods) {
                affSum += (eatingProfile.foodAffinityById[f.food.id] ?: 0f)
                if (f.isTurkishHomeCooked) homeCount++
            }
            val avgAff = affSum / count
            score += avgAff * 14.0 * habitWeight
            if (isHabitAdapted) score += 5.0 * habitWeight
            val homeRatio = homeCount.toDouble() / count
            score += (eatingProfile.homeCookedAffinity - 0.5) * homeRatio * 18.0 * habitWeight
        }

        var microBonusTotal = 0.0
        fun addMicroBonus(type: MicronutrientType, rawBonus: Double) {
            if (type in lowMicronutrients && rawBonus > 0.0) {
                val multiplier = if (type in bloodLabFocusNutrients) 1.25 else 1.0
                microBonusTotal += rawBonus * multiplier
            }
        }
        addMicroBonus(MicronutrientType.FIBER, min(14.0, (allMicros[MicronutrientType.FIBER]?.amount ?: 0f) * 1.6))
        addMicroBonus(MicronutrientType.IRON, min(10.0, (allMicros[MicronutrientType.IRON]?.amount ?: 0f) * 2.2))
        addMicroBonus(MicronutrientType.CALCIUM, min(9.0, (allMicros[MicronutrientType.CALCIUM]?.amount ?: 0f) / 45.0))
        addMicroBonus(MicronutrientType.POTASSIUM, min(8.0, (allMicros[MicronutrientType.POTASSIUM]?.amount ?: 0f) / 140.0))
        addMicroBonus(MicronutrientType.VITAMIN_C, min(8.0, (allMicros[MicronutrientType.VITAMIN_C]?.amount ?: 0f) / 6.0))
        addMicroBonus(MicronutrientType.MAGNESIUM, min(8.0, (allMicros[MicronutrientType.MAGNESIUM]?.amount ?: 0f) / 16.0))
        addMicroBonus(MicronutrientType.ZINC, min(8.0, (allMicros[MicronutrientType.ZINC]?.amount ?: 0f) * 2.2))
        addMicroBonus(MicronutrientType.VITAMIN_B12, min(10.0, (allMicros[MicronutrientType.VITAMIN_B12]?.amount ?: 0f) * 5.0))
        score += min(18.0, microBonusTotal)

        if (MicronutrientType.IRON in aboveRefNutrients && (allMicros[MicronutrientType.IRON]?.amount ?: 0f) >= 4.0f) score -= 12.0
        if (MicronutrientType.VITAMIN_B12 in aboveRefNutrients && (allMicros[MicronutrientType.VITAMIN_B12]?.amount ?: 0f) >= 2.5f) score -= 12.0
        if (MicronutrientType.CALCIUM in aboveRefNutrients && (allMicros[MicronutrientType.CALCIUM]?.amount ?: 0f) >= 350f) score -= 10.0
        if (MicronutrientType.POTASSIUM in aboveRefNutrients && (allMicros[MicronutrientType.POTASSIUM]?.amount ?: 0f) >= 900f) score -= 10.0
        if (MicronutrientType.ZINC in aboveRefNutrients && (allMicros[MicronutrientType.ZINC]?.amount ?: 0f) >= 4.0f) score -= 10.0
        if (highSodiumActive) {
            val na = allMicros[MicronutrientType.SODIUM]?.amount
            if (na != null) {
                if (na > 1000f) score -= 14.0 else if (na < 550f) score += 7.0
            }
        }

        var recentOverlap = 0
        var wholeCount = 0
        var hasMedHighlight = false
        for (f in foods) {
            if (f.food.id in eatingProfile.recentlyEatenFoodIds24h) recentOverlap++
            if (f.isWholeFood) wholeCount++
            if (f.role == MealRole.VEG_SALAD_SIDE || f.containsFish) hasMedHighlight = true
        }
        score -= recentOverlap * 6.5
        score += (wholeCount.toDouble() / count) * 8.0

        if (dietStyle == DietStyle.MEDITERRANEAN && hasMedHighlight) {
            score += 6.0
        }

        return score
    }

    /**
     * Maximal Marginal Relevance (MMR): balances quality score against overlap with
     * already-selected recommendations so the user receives genuinely distinct meal ideas.
     */
    fun selectDiverseTopRecommendations(
        candidates: List<ScoredRecommendationCandidate>,
        maxResults: Int,
    ): List<MealRecommendation> {
        if (candidates.isEmpty() || maxResults <= 0) return emptyList()
        val remaining = candidates.toMutableList()
        val selected = ArrayList<ScoredRecommendationCandidate>(maxResults)

        remaining.sortByDescending { it.totalScore }
        selected.add(remaining.removeAt(0))

        while (selected.size < maxResults && remaining.isNotEmpty()) {
            var bestIdx = 0
            var bestMmr = Double.NEGATIVE_INFINITY
            for (i in remaining.indices) {
                val cand = remaining[i]
                val candKeys = cand.foodKeys
                val candPrimaryKey = cand.primaryKey
                var maxSim = 0.0
                for (chosen in selected) {
                    val chosenKeys = chosen.foodKeys
                    var interCount = 0
                    for (k in candKeys) {
                        if (k in chosenKeys) interCount++
                    }
                    val inter = interCount.toDouble()
                    val union = (candKeys.size + chosenKeys.size - inter).coerceAtLeast(1.0)
                    var sim = inter / union
                    if (candPrimaryKey != null && candPrimaryKey == chosen.primaryKey) {
                        sim = max(sim, 0.72)
                    } else {
                        val candFamily = extractDishFamily(cand.foods.firstOrNull()?.food?.name)
                        val chosenFamily = extractDishFamily(chosen.foods.firstOrNull()?.food?.name)
                        if (candFamily != null && candFamily == chosenFamily) {
                            sim = max(sim, 0.45)
                        }
                    }
                    if (sim > maxSim) maxSim = sim
                }
                val mmr = 0.72 * cand.totalScore - 0.28 * (maxSim * 100.0)
                if (mmr > bestMmr) {
                    bestMmr = mmr
                    bestIdx = i
                }
            }
            selected.add(remaining.removeAt(bestIdx))
        }

        return selected.map { it.rec }
    }

    private fun buildGoalImpactPreview(
        dailySummary: DailyNutritionSummary,
        opt: CustomPortionOptimizationResult,
    ): DailyGoalImpactPreview {
        val calBefore = dailySummary.consumedCalories.coerceAtLeast(0)
        val calAfter = calBefore + opt.totalCalories.coerceAtLeast(0)
        val pBefore = finiteNonNeg(dailySummary.consumedProtein)
        val pAfter = round1(pBefore + finiteNonNeg(opt.totalProtein))
        val cBefore = finiteNonNeg(dailySummary.consumedCarbs)
        val cAfter = round1(cBefore + finiteNonNeg(opt.totalCarbs))
        val fBefore = finiteNonNeg(dailySummary.consumedFat)
        val fAfter = round1(fBefore + finiteNonNeg(opt.totalFat))

        val calPct = ((calAfter.toFloat() / dailySummary.goals.calories.coerceAtLeast(1)) * 100f).let { if (it.isFinite()) it.roundToInt() else 0 }
        val pPct = ((pAfter / dailySummary.goals.proteinGrams.coerceAtLeast(1)) * 100f).let { if (it.isFinite()) it.roundToInt() else 0 }
        val summary = "Eklendiğinde günlük kalori %$calPct, protein hedefin %$pPct düzeyine ulaşır."

        return DailyGoalImpactPreview(
            caloriesBefore = calBefore,
            caloriesAfter = calAfter,
            calorieGoal = dailySummary.goals.calories,
            proteinBefore = pBefore,
            proteinAfter = pAfter,
            proteinGoal = dailySummary.goals.proteinGrams,
            carbsBefore = cBefore,
            carbsAfter = cAfter,
            carbsGoal = dailySummary.goals.carbsGrams,
            fatBefore = fBefore,
            fatAfter = fAfter,
            fatGoal = dailySummary.goals.fatGrams,
            impactSummary = summary,
        )
    }

    private fun buildReasons(
        raw: RawMealCandidate,
        opt: CustomPortionOptimizationResult,
        budget: MealBudget,
        eatingProfile: UserEatingProfile,
        allMicros: Map<MicronutrientType, MicronutrientContribution>,
        lowMicronutrients: Set<MicronutrientType>,
        highSodiumActive: Boolean,
        classifiedMap: Map<String, ClassifiedFood>,
        bloodLabFocusHints: Map<MicronutrientType, MicronutrientFocusHint> = emptyMap(),
    ): List<String> {
        val reasons = ArrayList<String>(3)
        val calText = NutraFormatters.formatInt(opt.totalCalories)
        val protText = NutraFormatters.formatMacroGrams(opt.totalProtein)
        if (budget.mode == MealBudgetMode.LIGHT_OVER_BUDGET) {
            reasons.add("Günlük hedefine çok yaklaştığın için hafif ve dengeli bir seçenek ($calText kcal · $protText g protein).")
        } else {
            reasons.add(
                "${budget.mealType.title} bütçene (%${opt.fitScore} uyum) göre $calText kcal ve $protText g protein sağlayacak şekilde porsiyonlandı.",
            )
        }

        val fiberContrib = allMicros[MicronutrientType.FIBER]
        val sodiumContrib = allMicros[MicronutrientType.SODIUM]
        val bestLabMatch = bloodLabFocusHints.entries.firstOrNull { (type, _) ->
            val amt = allMicros[type]?.amount ?: 0f
            amt >= meaningfulThresholdFor(type)
        }
        val bestDietaryLowMatch = lowMicronutrients.firstOrNull { type ->
            type != MicronutrientType.FIBER &&
                type !in bloodLabFocusHints &&
                (allMicros[type]?.amount ?: 0f) >= meaningfulThresholdFor(type)
        }
        when {
            bestLabMatch != null -> {
                val contrib = allMicros.getValue(bestLabMatch.key)
                reasons.add(
                    "Son ${bestLabMatch.value.sourceBiomarker.shortTitle} tahlilinle uyumlu olarak +${contrib.formattedValue} ${NutraFormatters.lowercaseTr(bestLabMatch.key.shortTitle)} sağlar.",
                )
            }
            fiberContrib != null && fiberContrib.amount >= 2.5f && MicronutrientType.FIBER in lowMicronutrients ->
                reasons.add("Son günlerde düşük seyreden lif alımına +${fiberContrib.formattedValue} katkı sağlar.")
            bestDietaryLowMatch != null -> {
                val contrib = allMicros.getValue(bestDietaryLowMatch)
                reasons.add(
                    "Düşük seyreden ${NutraFormatters.lowercaseTr(bestDietaryLowMatch.shortTitle)} alımını +${contrib.formattedValue} ile destekler.",
                )
            }
            highSodiumActive && sodiumContrib != null && sodiumContrib.amount <= 650f ->
                reasons.add("Sodyum dengesini korumak için daha kontrollü tuz içeriğine (${sodiumContrib.formattedValue}) sahip.")
            fiberContrib != null && fiberContrib.amount >= 5f ->
                reasons.add("Yüksek tokluk için +${fiberContrib.formattedValue} lif içerir.")
        }

        if (eatingProfile.maturity != HabitMaturity.NONE) {
            val familiarCount = opt.items.count { (eatingProfile.foodAffinityById[it.food.id] ?: 0f) > 0.25f }
            val homeCount = opt.items.count { classifiedMap[it.feedbackKey]?.isTurkishHomeCooked == true }
            when {
                raw.isHabitAdapted ->
                    reasons.add("Geçmişte sevdiğin kombinasyonlardan uyarlanıp bugünkü kalan hedefine göre dengelendi.")
                homeCount >= 2 && eatingProfile.homeCookedAffinity >= 0.58f ->
                    reasons.add("Tercih ettiğin Türk mutfağı ev yemeği tarzıyla uyumlu.")
                familiarCount >= 1 && familiarCount < opt.items.size ->
                    reasons.add("Sık tükettiğin besinleri yeni bir eşlikçiyle çeşitlendirir.")
            }
        } else if (reasons.size < 2) {
            reasons.add("Günlük hayatta pratik ve dengeli Türk mutfağı eşleşmesi olarak oluşturuldu.")
        }

        return reasons.take(3)
    }

    private fun meaningfulThresholdFor(type: MicronutrientType): Float = when (type) {
        MicronutrientType.FIBER -> 2.5f
        MicronutrientType.IRON -> 1.5f
        MicronutrientType.CALCIUM -> 120f
        MicronutrientType.POTASSIUM -> 350f
        MicronutrientType.VITAMIN_C -> 15f
        MicronutrientType.MAGNESIUM -> 45f
        MicronutrientType.ZINC -> 1.5f
        MicronutrientType.VITAMIN_B12 -> 0.5f
        else -> Float.MAX_VALUE
    }

    private fun extractDishFamily(foodName: String?): String? {
        if (foodName.isNullOrBlank()) return null
        val norm = TurkishTextNormalizer.normalize(foodName)
        val families = arrayOf(
            "tavuk", "kofte", "somon", "yumurta", "yulaf", "mercimek",
            "ton", "nohut", "fasulye", "tofu", "dana", "hindi", "cipura", "levrek",
        )
        return families.firstOrNull { norm.contains(it) }
    }

    private fun shortDisplayName(name: String): String {
        val cleaned = name
            .replace(" (Derisiz, Izgara)", "")
            .replace(" (Derisiz, Haşlama)", "")
            .replace(" (Haşlama, Derisiz)", "")
            .replace(" (Pişmiş)", "")
            .replace(" (Orta)", "")
            .trim()
        return if (cleaned.length <= 24) cleaned else cleaned.take(22).trimEnd() + "…"
    }

    private fun finiteNonNeg(v: Float): Float = if (v.isFinite() && v > 0f) v else 0f
    private fun round1(v: Float): Float = if (v.isFinite()) (v * 10f).roundToInt() / 10f else 0f
}
