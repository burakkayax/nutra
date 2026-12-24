package com.nutra.app.domain.micronutrient

import androidx.compose.runtime.Immutable
import com.nutra.app.core.database.MealLogFoodMicroRow
import com.nutra.app.domain.model.BiomarkerType
import com.nutra.app.domain.model.MicronutrientType
import com.nutra.app.domain.model.SupplementLogEntry
import com.nutra.app.domain.model.UserProfile
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

enum class MicronutrientIntakeStatus {
    NO_DATA,
    LOW_CONFIDENCE,
    LOW,
    ON_TRACK,
    ELEVATED_UPPER_LIMIT,
}

@Immutable
data class NutrientFoodContributor(
    val foodName: String,
    val totalAmount: Float,
    val sharePercent: Int,
)

@Immutable
data class MicronutrientFocusHint(
    val nutrient: MicronutrientType,
    val sourceBiomarker: BiomarkerType,
    val measuredDateIso: String,
    val reasonLabel: String,
)

@Immutable
data class MicronutrientSummaryItem(
    val type: MicronutrientType,
    val dailyAvgFromFood: Float,
    val dailyAvgFromSupplements: Float,
    val dailyAvgTotal: Float,
    val target: ResolvedMicronutrientTarget,
    val percentOfTarget: Int,
    val coverageRatio: Float, // 0f..1f (calorie-weighted across logged meals)
    val isLowConfidence: Boolean,
    val status: MicronutrientIntakeStatus,
    val focusHint: MicronutrientFocusHint? = null,
    val topContributors: ImmutableList<NutrientFoodContributor> = persistentListOf(),
    val isAboveUpperLimit: Boolean = false,
    val upperLimitWarningText: String? = null,
) {
    val hasSupplementContribution: Boolean
        get() = dailyAvgFromSupplements > 0.01f
}

@Immutable
data class MicronutrientRangeAnalysis(
    val rangeDays: Int,
    val loggedMealDaysCount: Int,
    val supplementLoggedDaysCount: Int,
    val overallCoverageRatio: Float,
    val isOverallLowConfidence: Boolean,
    val hasGuardrailNotice: Boolean,
    val dietaryItems: ImmutableList<MicronutrientSummaryItem>,
    val supplementOnlyItems: ImmutableList<MicronutrientSummaryItem>,
    val summaryHighlights: ImmutableList<MicronutrientSummaryItem>,
    val activeFocusHints: ImmutableList<MicronutrientFocusHint>,
) {
    val hasAnyData: Boolean
        get() = loggedMealDaysCount > 0 || supplementLoggedDaysCount > 0
}

/**
 * Missing-data-safe micronutrient aggregation engine.
 *
 * Rules:
 * - Null catalog/custom-food values are NEVER treated as zero.
 * - Calorie-weighted coverage ratio is computed per nutrient and overall.
 * - Coverage below [LOW_CONFIDENCE_THRESHOLD] (60%) is flagged transparently.
 * - Food intake and supplement intake are tracked as distinct layers.
 */
@Singleton
class MicronutrientAnalyticsEngine @Inject constructor(
    private val referencePolicy: MicronutrientReferencePolicy,
) {
    companion object {
        const val LOW_CONFIDENCE_THRESHOLD: Float = 0.60f
        private const val SODIUM_PER_GRAM_SALT_MG = 393.4f
        private const val ADEQUATE_DAY_MIN_KCAL = 1000
        private const val ZERO_KCAL_MINERAL_DRINK_WEIGHT = 15.0
    }

    fun analyze(
        mealRows: List<MealLogFoodMicroRow>,
        supplementLogs: List<SupplementLogEntry>,
        profile: UserProfile,
        rangeDays: Int,
        focusHintsByNutrient: Map<MicronutrientType, MicronutrientFocusHint> = emptyMap(),
        todayIso: String? = null,
    ): MicronutrientRangeAnalysis {
        val targets = referencePolicy.resolveAllTargets(profile)
        val guardrailActive = profile.dietaryProfile.specialHealthGuardrail || profile.isAdolescentObservationMode

        val kcalByDate = HashMap<String, Int>(rangeDays.coerceAtLeast(8))
        for (row in mealRows) {
            kcalByDate[row.dateIso] = (kcalByDate[row.dateIso] ?: 0) + row.calories.coerceAtLeast(0)
        }
        val incompleteTodayThreshold = maxOf(
            ADEQUATE_DAY_MIN_KCAL,
            (profile.goals.calories * 0.55f).roundToInt(),
        )
        val candidateDates = if (rangeDays > 1 && todayIso != null && kcalByDate.size > 1) {
            val todayKcal = kcalByDate[todayIso] ?: 0
            if (todayKcal < incompleteTodayThreshold) {
                kcalByDate.keys.filterTo(HashSet()) { it != todayIso }
            } else {
                kcalByDate.keys.toHashSet()
            }
        } else {
            kcalByDate.keys.toHashSet()
        }
        val adequateDates = candidateDates.filterTo(HashSet()) { (kcalByDate[it] ?: 0) >= ADEQUATE_DAY_MIN_KCAL }
        val selectedMealDates = when {
            rangeDays > 1 && adequateDates.size >= 2 -> adequateDates
            else -> candidateDates
        }
        val filteredMealRows = if (selectedMealDates.size == kcalByDate.size) {
            mealRows
        } else {
            mealRows.filter { it.dateIso in selectedMealDates }
        }
        var totalMealKcal = 0.0
        for (row in filteredMealRows) {
            totalMealKcal += row.calories.coerceAtLeast(0)
        }
        val loggedMealDays = selectedMealDates.size

        val supplementDates = HashSet<String>(rangeDays.coerceAtLeast(8))
        val supplementTotalsByType = HashMap<MicronutrientType, Double>()
        for (log in supplementLogs) {
            // Keep food and supplements on the exact same date denominator when meal days exist
            if (loggedMealDays > 0 && log.dateIso !in selectedMealDates) continue
            supplementDates.add(log.dateIso)
            val doseMultiplier = if (log.doseCount.isFinite()) log.doseCount.coerceIn(0.25f, 10f).toDouble() else 1.0
            for (item in log.nutrients) {
                if (item.amount.isFinite() && item.amount > 0f) {
                    supplementTotalsByType[item.type] = (supplementTotalsByType[item.type] ?: 0.0) + item.amount * doseMultiplier
                }
            }
        }
        val supplementDays = supplementDates.size
        val effectiveDenominatorDays = if (loggedMealDays > 0) {
            loggedMealDays
        } else {
            supplementDays.coerceAtLeast(1)
        }

        val dietaryItems = MicronutrientType.DIETARY_METRICS.map { type ->
            val target = targets.getValue(type)
            var knownSum = 0.0
            var knownKcal = 0.0
            var effectiveTotalKcal = totalMealKcal
            val contributorTotals = HashMap<String, Double>()

            for (row in filteredMealRows) {
                val per100 = extractPer100(row, type)
                if (per100 != null && per100.isFinite() && per100 >= 0f && row.totalGrams.isFinite() && row.totalGrams > 0f) {
                    val amount = (per100.toDouble() * row.totalGrams.toDouble()) / 100.0
                    knownSum += amount
                    val rowKcal = row.calories.coerceAtLeast(0).toDouble()
                    if (rowKcal == 0.0 && amount > 0.0) {
                        knownKcal += ZERO_KCAL_MINERAL_DRINK_WEIGHT
                        effectiveTotalKcal += ZERO_KCAL_MINERAL_DRINK_WEIGHT
                    } else {
                        knownKcal += rowKcal
                    }
                    if (amount > 0.0) {
                        val keyName = row.foodName.trim().ifBlank { "Besin" }
                        contributorTotals[keyName] = (contributorTotals[keyName] ?: 0.0) + amount
                    }
                }
            }

            val coverage = when {
                loggedMealDays == 0 -> 0f
                effectiveTotalKcal > 0.0 -> (knownKcal / effectiveTotalKcal).toFloat().coerceIn(0f, 1f)
                else -> 0f
            }
            val suppTotal = supplementTotalsByType[type] ?: 0.0
            val foodDailyAvg = if (loggedMealDays > 0) (knownSum / effectiveDenominatorDays.toDouble()).toFloat() else 0f
            val suppDailyAvg = if (suppTotal > 0.0) (suppTotal / effectiveDenominatorDays.toDouble()).toFloat() else 0f
            val totalDailyAvg = foodDailyAvg + suppDailyAvg
            val pct = if (target.effectiveTarget > 0f) {
                ((totalDailyAvg / target.effectiveTarget) * 100f).let { if (it.isFinite()) it.roundToInt().coerceAtLeast(0) else 0 }
            } else {
                0
            }

            val lowThreshold = if (type == MicronutrientType.FIBER) {
                MicronutrientReferencePolicy.LOW_THRESHOLD_FIBER
            } else {
                MicronutrientReferencePolicy.LOW_THRESHOLD_DEFAULT
            }
            val ulWarning = resolveUpperLimitWarning(target, totalDailyAvg, suppDailyAvg)
            val exceedsUl = ulWarning != null
            val isLowConfidence = loggedMealDays > 0 && coverage < LOW_CONFIDENCE_THRESHOLD
            val clearLowConfidenceViaSupplement = suppDailyAvg >= target.effectiveTarget * lowThreshold || exceedsUl
            val status = resolveStatus(
                type = type,
                hasAnyData = loggedMealDays > 0 || suppTotal > 0.0,
                isLowConfidence = isLowConfidence && !clearLowConfidenceViaSupplement,
                totalDailyAvg = totalDailyAvg,
                effectiveTarget = target.effectiveTarget,
                exceedsUl = exceedsUl,
                lowThreshold = lowThreshold,
            )

            val topContributors = if (knownSum > 0.0) {
                contributorTotals.entries
                    .sortedByDescending { it.value }
                    .take(3)
                    .map { (name, amt) ->
                        NutrientFoodContributor(
                            foodName = name,
                            totalAmount = amt.toFloat(),
                            sharePercent = ((amt / knownSum) * 100.0).roundToInt().coerceIn(1, 100),
                        )
                    }
                    .toImmutableList()
            } else {
                persistentListOf()
            }

            MicronutrientSummaryItem(
                type = type,
                dailyAvgFromFood = foodDailyAvg,
                dailyAvgFromSupplements = suppDailyAvg,
                dailyAvgTotal = totalDailyAvg,
                target = target,
                percentOfTarget = pct,
                coverageRatio = coverage,
                isLowConfidence = isLowConfidence,
                status = status,
                focusHint = focusHintsByNutrient[type],
                topContributors = topContributors,
                isAboveUpperLimit = exceedsUl,
                upperLimitWarningText = ulWarning,
            )
        }

        // Supplement-only metrics (e.g. Vitamin D, Selenium, Folate) shown when logged or softly focused by blood lab
        val supplementOnlyItems = MicronutrientType.entries
            .filter { !it.trackInDiet && it.trackInSupplements }
            .mapNotNull { type ->
                val suppTotal = supplementTotalsByType[type] ?: 0.0
                val focus = focusHintsByNutrient[type]
                if (suppTotal <= 0.0 && focus == null) return@mapNotNull null
                val target = targets.getValue(type)
                val suppDailyAvg = if (suppTotal > 0.0) (suppTotal / effectiveDenominatorDays.toDouble()).toFloat() else 0f
                val pct = if (target.effectiveTarget > 0f) {
                    ((suppDailyAvg / target.effectiveTarget) * 100f).let { if (it.isFinite()) it.roundToInt().coerceAtLeast(0) else 0 }
                } else {
                    0
                }
                val ulWarning = resolveUpperLimitWarning(target, suppDailyAvg, suppDailyAvg)
                val exceedsUl = ulWarning != null
                MicronutrientSummaryItem(
                    type = type,
                    dailyAvgFromFood = 0f,
                    dailyAvgFromSupplements = suppDailyAvg,
                    dailyAvgTotal = suppDailyAvg,
                    target = target,
                    percentOfTarget = pct,
                    coverageRatio = if (suppTotal > 0.0) 1f else 0f,
                    isLowConfidence = false,
                    status = when {
                        exceedsUl -> MicronutrientIntakeStatus.ELEVATED_UPPER_LIMIT
                        suppTotal <= 0.0 -> MicronutrientIntakeStatus.NO_DATA
                        suppDailyAvg < target.effectiveTarget * MicronutrientReferencePolicy.LOW_THRESHOLD_DEFAULT ->
                            MicronutrientIntakeStatus.LOW
                        else -> MicronutrientIntakeStatus.ON_TRACK
                    },
                    focusHint = focus,
                    topContributors = persistentListOf(),
                    isAboveUpperLimit = exceedsUl,
                    upperLimitWarningText = ulWarning,
                )
            }

        // Overall coverage excludes Sodium (which is ~100% from salt) so branded-food blind spots aren't hidden!
        val coreMicroCoverages = dietaryItems
            .filter { it.type != MicronutrientType.SODIUM }
            .map { it.coverageRatio }
        val overallCoverage = if (loggedMealDays == 0 || coreMicroCoverages.isEmpty()) {
            0f
        } else {
            coreMicroCoverages.average().toFloat().coerceIn(0f, 1f)
        }

        val highlights = selectSummaryHighlights(dietaryItems)
        val activeFocusList = focusHintsByNutrient.values
            .distinctBy { it.nutrient }
            .toImmutableList()

        return MicronutrientRangeAnalysis(
            rangeDays = rangeDays,
            loggedMealDaysCount = loggedMealDays,
            supplementLoggedDaysCount = supplementDays,
            overallCoverageRatio = overallCoverage,
            isOverallLowConfidence = loggedMealDays > 0 && overallCoverage < LOW_CONFIDENCE_THRESHOLD,
            hasGuardrailNotice = guardrailActive,
            dietaryItems = dietaryItems.toImmutableList(),
            supplementOnlyItems = supplementOnlyItems.toImmutableList(),
            summaryHighlights = highlights.toImmutableList(),
            activeFocusHints = activeFocusList,
        )
    }

    private fun extractPer100(row: MealLogFoodMicroRow, type: MicronutrientType): Float? = when (type) {
        MicronutrientType.FIBER -> row.fiberPer100g
        MicronutrientType.SODIUM -> row.sodiumMgPer100g ?: row.saltPer100g?.takeIf { it.isFinite() && it >= 0f }?.let { it * SODIUM_PER_GRAM_SALT_MG }
        MicronutrientType.POTASSIUM -> row.potassiumMgPer100g
        MicronutrientType.CALCIUM -> row.calciumMgPer100g
        MicronutrientType.IRON -> row.ironMgPer100g
        MicronutrientType.VITAMIN_C -> row.vitaminCMgPer100g
        MicronutrientType.MAGNESIUM -> row.magnesiumMgPer100g
        MicronutrientType.ZINC -> row.zincMgPer100g
        MicronutrientType.VITAMIN_B12 -> row.vitaminB12McgPer100g
        MicronutrientType.VITAMIN_D, MicronutrientType.SELENIUM, MicronutrientType.FOLATE -> null
    }

    private fun resolveUpperLimitWarning(
        target: ResolvedMicronutrientTarget,
        totalDailyAvg: Float,
        suppDailyAvg: Float,
    ): String? {
        val suppUl = target.supplementUpperLimit
        if (suppUl != null && suppDailyAvg > suppUl) {
            return "Takviyeden gelen ${target.type.shortTitle} ortalaması güvenli üst sınırı (${suppUl.roundToInt()} ${target.type.unit}) aşıyor."
        }
        val totalUl = target.upperLimit
        if (totalUl != null && totalDailyAvg > totalUl && !target.type.isUpperLimit) {
            return "Toplam ${target.type.shortTitle} ortalaması günlük üst sınırı (${totalUl.roundToInt()} ${target.type.unit}) aşıyor."
        }
        return null
    }

    private fun resolveStatus(
        type: MicronutrientType,
        hasAnyData: Boolean,
        isLowConfidence: Boolean,
        totalDailyAvg: Float,
        effectiveTarget: Float,
        exceedsUl: Boolean,
        lowThreshold: Float,
    ): MicronutrientIntakeStatus {
        if (!hasAnyData) return MicronutrientIntakeStatus.NO_DATA
        if (exceedsUl) return MicronutrientIntakeStatus.ELEVATED_UPPER_LIMIT
        if (isLowConfidence) return MicronutrientIntakeStatus.LOW_CONFIDENCE
        return if (type.isUpperLimit) {
            if (totalDailyAvg > effectiveTarget * MicronutrientReferencePolicy.SODIUM_ELEVATED_RATIO) {
                MicronutrientIntakeStatus.ELEVATED_UPPER_LIMIT
            } else {
                MicronutrientIntakeStatus.ON_TRACK
            }
        } else {
            if (totalDailyAvg < effectiveTarget * lowThreshold) {
                MicronutrientIntakeStatus.LOW
            } else {
                MicronutrientIntakeStatus.ON_TRACK
            }
        }
    }

    private fun selectSummaryHighlights(items: List<MicronutrientSummaryItem>): List<MicronutrientSummaryItem> {
        val ranked = items.sortedWith(
            compareByDescending<MicronutrientSummaryItem> { it.focusHint != null }
                .thenByDescending { it.status == MicronutrientIntakeStatus.ELEVATED_UPPER_LIMIT }
                .thenByDescending { it.status == MicronutrientIntakeStatus.LOW && !it.isLowConfidence }
                .thenBy { item ->
                    when (item.type) {
                        MicronutrientType.IRON -> 0
                        MicronutrientType.MAGNESIUM -> 1
                        MicronutrientType.VITAMIN_B12 -> 2
                        MicronutrientType.FIBER -> 3
                        MicronutrientType.POTASSIUM -> 4
                        MicronutrientType.CALCIUM -> 5
                        MicronutrientType.ZINC -> 6
                        MicronutrientType.VITAMIN_C -> 7
                        MicronutrientType.SODIUM -> 8
                        else -> 9
                    }
                },
        )
        return ranked.take(4)
    }
}
