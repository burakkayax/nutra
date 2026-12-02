package com.nutra.app.domain.intelligence

import com.nutra.app.core.common.NutraFormatters
import com.nutra.app.domain.model.DailyNutritionSummary
import com.nutra.app.domain.model.FoodFeedbackRecord
import com.nutra.app.domain.model.FoodItem
import com.nutra.app.domain.model.MealLogItem
import com.nutra.app.domain.model.MealType
import com.nutra.app.domain.model.SupplementLogEntry
import com.nutra.app.domain.model.UserProfile
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import java.time.LocalDate
import javax.inject.Inject
import kotlin.math.roundToInt

/**
 * Offline, explainable Nutra Intelligence meal recommendation facade.
 *
 * Delegates focused stages to cohesive collaborators:
 * - [MealBudgetPlanner]: active meal inference & remaining calorie/macro budgeting.
 * - [MealArchetypeAssembler]: role scoring & Turkish meal archetype + habit assembly.
 * - [PortionOptimizer]: box-constrained quadratic portion optimization.
 * - [RecommendationEnricher]: micronutrient breakdown, verified tags, rationales & MMR diversity selection.
 */
open class MealRecommendationEngine @Inject constructor(
    private val classifier: FoodCulinaryClassifier,
    private val profileLearner: UserEatingProfileLearner,
    private val portionOptimizer: PortionOptimizer,
) {

    fun inferDefaultMealType(
        dailySummary: DailyNutritionSummary,
        profile: UserProfile,
    ): MealType = MealBudgetPlanner.inferDefaultMealType(dailySummary, profile)

    fun calculateMealBudget(
        dailySummary: DailyNutritionSummary,
        mealType: MealType,
        eatingProfile: UserEatingProfile,
    ): MealBudget = MealBudgetPlanner.calculateMealBudget(dailySummary, mealType, eatingProfile)

    open fun generateRecommendations(
        profile: UserProfile,
        dailySummary: DailyNutritionSummary,
        mealType: MealType,
        catalogFoods: List<FoodItem>,
        historicalLogs: List<MealLogItem>,
        feedbackRecords: List<FoodFeedbackRecord> = emptyList(),
        today: LocalDate = LocalDate.now(),
        variationSeed: Int = 0,
        maxResults: Int = 4,
        precomputedEatingProfile: UserEatingProfile? = null,
        recentSupplementLogs: List<SupplementLogEntry> = emptyList(),
    ): IntelligenceReport {
        val classifiedAll = classifier.classifyCatalog(catalogFoods)
        val eatingProfile = precomputedEatingProfile ?: profileLearner.learn(
            profile = profile,
            classifiedCatalog = classifiedAll,
            historicalLogs = historicalLogs,
            feedbackRecords = feedbackRecords,
            today = today,
            recentSupplementLogs = recentSupplementLogs,
        )
        val budget = calculateMealBudget(
            dailySummary = dailySummary,
            mealType = mealType,
            eatingProfile = eatingProfile,
        )

        val feedbackByKey = feedbackRecords.associateBy { it.foodKey }
        val eligibilityMatcher = classifier.prepareEligibilityMatcher(profile.dietaryProfile, feedbackByKey)
        val allowed = classifiedAll.filter { cf -> eligibilityMatcher.isEligible(cf) }

        val allowMicronutrientBonus = !profile.dietaryProfile.specialHealthGuardrail && !profile.isAdolescentObservationMode
        val lowFiberActive = allowMicronutrientBonus && eatingProfile.micronutrientSignals.any {
            it.type == MicronutrientType.FIBER && it.status == NutrientSignalStatus.LOW_RECORDED
        }
        val highSodiumActive = allowMicronutrientBonus && eatingProfile.micronutrientSignals.any {
            it.type == MicronutrientType.SODIUM && it.status == NutrientSignalStatus.ELEVATED_RECORDED
        }
        val lowMicronutrients = if (allowMicronutrientBonus) {
            eatingProfile.micronutrientSignals
                .filter { it.status == NutrientSignalStatus.LOW_RECORDED }
                .map { it.type }
                .toSet()
        } else {
            emptySet()
        }

        val prioritizedMicroNote = when {
            lowFiberActive ->
                "Son günlerde kayıtlı lif alımın referansın altında görünüyor — lif katkısı yüksek öğünlere öncelik verildi."
            highSodiumActive ->
                "Son günlerde kayıtlı sodyum alımın yüksek seyrediyor — daha taze ve düşük sodyumlu seçenekler öne çıkarıldı."
            lowMicronutrients.isNotEmpty() -> {
                val names = lowMicronutrients.take(2).joinToString(" ve ") { NutraFormatters.lowercaseTr(it.title) }
                "Son günlerde kayıtlı $names alımın düşük görünüyor — bu besinleri içeren dengeli seçenekler desteklendi."
            }
            else -> null
        }

        val coldStartNote = when (eatingProfile.maturity) {
            HabitMaturity.NONE ->
                "Henüz yeterli öğün geçmişin olmadığı için kişisel alışkanlık varsayımı yapılmadı; hedeflerine ve beslenme tercihlerine göre dengeli Türk mutfağı seçenekleri oluşturuldu."
            HabitMaturity.EARLY ->
                "İlk ${eatingProfile.loggedDaysCount} günlük kayıtlarından öğrenmeye başlandı; düzenli kayıt yaptıkça öneriler daha fazla kişiselleşir."
            HabitMaturity.ESTABLISHED -> null
        }

        if (allowed.size < 2) {
            return IntelligenceReport(
                mealType = mealType,
                budget = budget,
                eatingProfile = eatingProfile,
                recommendations = persistentListOf(),
                prioritizedMicronutrientNote = prioritizedMicroNote,
                coldStartNote = "Seçili alerjen/diyet filtreleriyle uyumlu yeterli besin bulunamadı. Profil → Beslenme tercihlerinden filtrelerini gözden geçirebilirsin.",
            )
        }

        val mealPreferred = allowed.filter { mealType in it.food.preferredMealTypes || it.food.preferredMealTypes.isEmpty() }
        val pool = if (mealPreferred.size >= 18) mealPreferred else allowed

        val scoredByRole = MealArchetypeAssembler.buildRoleCandidatePools(
            pool = pool,
            allAllowed = allowed,
            mealType = mealType,
            dietStyle = profile.dietaryProfile.dietStyle,
            eatingProfile = eatingProfile,
            lowMicronutrients = lowMicronutrients,
            highSodiumActive = highSodiumActive,
            variationSeed = variationSeed,
        )

        val rawCandidates = MealArchetypeAssembler.assembleArchetypeCandidates(
            mealType = mealType,
            budget = budget,
            dietStyle = profile.dietaryProfile.dietStyle,
            scoredByRole = scoredByRole,
            allowed = allowed,
            allowedById = allowed.filter { it.food.id > 0L }.associateBy { it.food.id },
            eatingProfile = eatingProfile,
            lowFiberActive = lowFiberActive,
            variationSeed = variationSeed,
        )

        val evaluated = ArrayList<ScoredRecommendationCandidate>(rawCandidates.size)
        val seenSignatures = HashSet<String>(rawCandidates.size)

        for ((idx, raw) in rawCandidates.withIndex()) {
            val distinctFoods = raw.foods.distinctBy { it.feedbackKey }
            if (distinctFoods.size < 2) continue
            val sig = distinctFoods.map { it.feedbackKey }.sorted().joinToString("|")
            if (!seenSignatures.add(sig)) continue

            val opt = portionOptimizer.optimizePortions(
                foods = distinctFoods,
                budget = budget,
                usualGramsByFoodId = eatingProfile.usualGramsByFoodId,
            )
            if (opt.items.isEmpty() || opt.totalCalories <= 0) continue

            val classifiedMap = distinctFoods.associateBy { it.feedbackKey }
            val (allMicros, highlights, missingNote) = RecommendationEnricher.computeMicronutrientBreakdown(
                items = opt.items,
                classifiedMap = classifiedMap,
                lowMicronutrients = lowMicronutrients,
                highSodiumActive = highSodiumActive,
            )
            val rec = RecommendationEnricher.buildRecommendationModel(
                id = "intel_${mealType.name}_${variationSeed}_$idx",
                mealType = mealType,
                raw = raw,
                opt = opt,
                budget = budget,
                dailySummary = dailySummary,
                eatingProfile = eatingProfile,
                lowMicronutrients = lowMicronutrients,
                highSodiumActive = highSodiumActive,
                classifiedMap = classifiedMap,
                allMicros = allMicros,
                microHighlights = highlights,
                missingNote = missingNote,
            )
            val totalScore = RecommendationEnricher.computeCompositeCandidateScore(
                rec = rec,
                foods = distinctFoods,
                eatingProfile = eatingProfile,
                dietStyle = profile.dietaryProfile.dietStyle,
                lowMicronutrients = lowMicronutrients,
                highSodiumActive = highSodiumActive,
                allMicros = allMicros,
                isHabitAdapted = raw.isHabitAdapted,
            )
            val keySet = HashSet<String>(distinctFoods.size)
            for (cf in distinctFoods) keySet.add(cf.feedbackKey)
            evaluated.add(
                ScoredRecommendationCandidate(
                    rec = rec,
                    foods = distinctFoods,
                    foodKeys = keySet,
                    primaryKey = distinctFoods.firstOrNull()?.feedbackKey,
                    totalScore = totalScore,
                ),
            )
        }

        val selected = RecommendationEnricher.selectDiverseTopRecommendations(evaluated, maxResults)

        return IntelligenceReport(
            mealType = mealType,
            budget = budget,
            eatingProfile = eatingProfile,
            recommendations = selected.toImmutableList(),
            prioritizedMicronutrientNote = prioritizedMicroNote,
            coldStartNote = coldStartNote,
        )
    }

    /**
     * Re-evaluates a recommendation cleanly after manual user gram adjustments so totals,
     * fit score, micronutrient highlights, and daily goal impact summary stay 100% consistent.
     */
    fun recomputeRecommendationWithPortions(
        recommendation: MealRecommendation,
        gramOverridesByFoodId: Map<Long, Float>,
        budget: MealBudget,
        lowMicronutrients: Set<MicronutrientType> = emptySet(),
        highSodiumActive: Boolean = false,
    ): MealRecommendation {
        if (gramOverridesByFoodId.isEmpty()) return recommendation
        val classifiedMap = HashMap<String, ClassifiedFood>(recommendation.items.size)
        val adjustedItems = recommendation.items.map { item ->
            val cf = classifier.classifySingle(item.food)
            classifiedMap[cf.feedbackKey] = cf
            val overrideG = gramOverridesByFoodId[item.food.id]
            if (overrideG != null && overrideG.isFinite()) {
                portionOptimizer.buildPortionWithGrams(
                    classified = cf,
                    grams = overrideG,
                    preferHouseholdSnap = false,
                )
            } else {
                item
            }
        }
        var cal = 0
        var pSum = 0.0
        var cSum = 0.0
        var fSum = 0.0
        for (item in adjustedItems) {
            cal += item.calories
            pSum += item.proteinGrams
            cSum += item.carbsGrams
            fSum += item.fatGrams
        }
        val p = round1(pSum.toFloat())
        val c = round1(cSum.toFloat())
        val f = round1(fSum.toFloat())
        val newFit = portionOptimizer.computeFitScore(cal, p, c, f, budget)
        val (allMicros, microHighlights, missingNote) = RecommendationEnricher.computeMicronutrientBreakdown(
            items = adjustedItems,
            classifiedMap = classifiedMap,
            lowMicronutrients = lowMicronutrients,
            highSodiumActive = highSodiumActive,
        )

        val calAfter = (recommendation.goalImpact.caloriesBefore.coerceAtLeast(0) + cal.coerceAtLeast(0))
        val pBefore = finiteNonNeg(recommendation.goalImpact.proteinBefore)
        val cBefore = finiteNonNeg(recommendation.goalImpact.carbsBefore)
        val fBefore = finiteNonNeg(recommendation.goalImpact.fatBefore)
        val pAfter = round1(pBefore + p)
        val cAfter = round1(cBefore + c)
        val fAfter = round1(fBefore + f)
        val calPct = ((calAfter.toFloat() / recommendation.goalImpact.calorieGoal.coerceAtLeast(1)) * 100f).let { if (it.isFinite()) it.roundToInt() else 0 }
        val pPct = ((pAfter / recommendation.goalImpact.proteinGoal.coerceAtLeast(1)) * 100f).let { if (it.isFinite()) it.roundToInt() else 0 }
        val impact = recommendation.goalImpact.copy(
            caloriesAfter = calAfter,
            proteinAfter = pAfter,
            carbsAfter = cAfter,
            fatAfter = fAfter,
            impactSummary = "Eklendiğinde günlük kalori %$calPct, protein hedefin %$pPct düzeyine ulaşır.",
        )

        val resolvedTag = RecommendationEnricher.resolveVerifiedStyleTag(
            preferredTag = recommendation.styleTag,
            mealType = recommendation.mealType,
            totalCalories = cal,
            totalProtein = p,
            fiberGrams = allMicros[MicronutrientType.FIBER]?.amount ?: 0f,
            budget = budget,
            isHabitAdapted = recommendation.styleTag == RecommendationStyleTag.HABIT_ADAPTED,
        )
        val calText = NutraFormatters.formatInt(cal)
        val protText = NutraFormatters.formatMacroGrams(p)
        val updatedFirstReason = if (budget.mode == MealBudgetMode.LIGHT_OVER_BUDGET) {
            "Günlük hedefine çok yaklaştığın için hafif ve dengeli bir seçenek ($calText kcal · $protText g protein)."
        } else {
            "${budget.mealType.title} bütçene (%$newFit uyum) göre $calText kcal ve $protText g protein sağlayacak şekilde ayarlandı."
        }
        val updatedReasons = buildList {
            add(updatedFirstReason)
            addAll(recommendation.reasons.drop(1))
        }

        return recommendation.copy(
            styleTag = resolvedTag,
            items = adjustedItems.toImmutableList(),
            totalCalories = cal,
            totalProtein = p,
            totalCarbs = c,
            totalFat = f,
            micronutrientHighlights = microHighlights.toImmutableList(),
            missingMicronutrientNote = missingNote,
            reasons = updatedReasons.toImmutableList(),
            goalImpact = impact,
            fitScore = newFit,
        )
    }

    private fun finiteNonNeg(v: Float): Float = if (v.isFinite() && v > 0f) v else 0f
    private fun round1(v: Float): Float = if (v.isFinite()) (v * 10f).roundToInt() / 10f else 0f
}
