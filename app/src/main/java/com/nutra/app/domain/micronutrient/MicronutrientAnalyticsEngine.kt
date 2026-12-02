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
    }

    fun analyze(
        mealRows: List<MealLogFoodMicroRow>,
        supplementLogs: List<SupplementLogEntry>,
        profile: UserProfile,
        rangeDays: Int,
        focusHintsByNutrient: Map<MicronutrientType, MicronutrientFocusHint> = emptyMap(),
    ): MicronutrientRangeAnalysis {
        val targets = referencePolicy.resolveAllTargets(profile)
        val guardrailActive = profile.dietaryProfile.specialHealthGuardrail || profile.isAdolescentObservationMode

        val mealDates = HashSet<String>(rangeDays.coerceAtLeast(8))
        var totalMealKcal = 0.0
        for (row in mealRows) {
            mealDates.add(row.dateIso)
            totalMealKcal += row.calories.coerceAtLeast(0)
        }
        val loggedMealDays = mealDates.size

        val supplementDates = HashSet<String>(rangeDays.coerceAtLeast(8))
        val supplementTotalsByType = HashMap<MicronutrientType, Double>()
        for (log in supplementLogs) {
            supplementDates.add(log.dateIso)
            for (item in log.nutrients) {
                if (item.amount.isFinite() && item.amount > 0f) {
                    supplementTotalsByType[item.type] = (supplementTotalsByType[item.type] ?: 0.0) + item.amount
                }
            }
        }
        val supplementDays = supplementDates.size
        val activeTrackedDates = HashSet<String>(mealDates.size + supplementDates.size).apply {
            addAll(mealDates)
            addAll(supplementDates)
        }
        val effectiveDenominatorDays = activeTrackedDates.size.coerceAtLeast(1)

        val dietaryItems = MicronutrientType.DIETARY_METRICS.map { type ->
            val target = targets.getValue(type)
            var knownSum = 0.0
            var knownKcal = 0.0
            val contributorTotals = HashMap<String, Double>()

            for (row in mealRows) {
                val per100 = extractPer100(row, type)
                if (per100 != null && per100.isFinite() && per100 >= 0f && row.totalGrams.isFinite() && row.totalGrams > 0f) {
                    val amount = (per100.toDouble() * row.totalGrams.toDouble()) / 100.0
                    knownSum += amount
                    knownKcal += row.calories.coerceAtLeast(0)
                    if (amount > 0.0) {
                        val keyName = row.foodName.trim().ifBlank { "Besin" }
                        contributorTotals[keyName] = (contributorTotals[keyName] ?: 0.0) + amount
                    }
                }
            }

            val coverage = when {
                loggedMealDays == 0 -> 0f
                totalMealKcal > 0.0 -> (knownKcal / totalMealKcal).toFloat().coerceIn(0f, 1f)
                else -> 0f
            }
            val suppTotal = supplementTotalsByType[type] ?: 0.0
            val foodDailyAvg = if (loggedMealDays > 0) (knownSum / loggedMealDays.toDouble()).toFloat() else 0f
            val suppDailyAvg = if (suppTotal > 0.0) (suppTotal / effectiveDenominatorDays.toDouble()).toFloat() else 0f
            val totalDailyAvg = foodDailyAvg + suppDailyAvg
            val pct = if (target.effectiveTarget > 0f) {
                ((totalDailyAvg / target.effectiveTarget) * 100f).let { if (it.isFinite()) it.roundToInt().coerceAtLeast(0) else 0 }
            } else {
                0
            }

            val isLowConfidence = loggedMealDays > 0 && coverage < LOW_CONFIDENCE_THRESHOLD
            val status = resolveStatus(
                type = type,
                hasAnyData = loggedMealDays > 0 || suppTotal > 0.0,
                isLowConfidence = isLowConfidence && suppDailyAvg <= 0f,
                totalDailyAvg = totalDailyAvg,
                effectiveTarget = target.effectiveTarget,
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
            )
        }

        // Supplement-only metrics (e.g. Vitamin D, Selenium) shown when logged or softly focused by blood lab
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
                MicronutrientSummaryItem(
                    type = type,
                    dailyAvgFromFood = 0f,
                    dailyAvgFromSupplements = suppDailyAvg,
                    dailyAvgTotal = suppDailyAvg,
                    target = target,
                    percentOfTarget = pct,
                    coverageRatio = if (suppTotal > 0.0) 1f else 0f,
                    isLowConfidence = false,
                    status = if (suppTotal <= 0.0) {
                        MicronutrientIntakeStatus.NO_DATA
                    } else if (suppDailyAvg < target.effectiveTarget * 0.70f) {
                        MicronutrientIntakeStatus.LOW
                    } else {
                        MicronutrientIntakeStatus.ON_TRACK
                    },
                    focusHint = focus,
                    topContributors = persistentListOf(),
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
        MicronutrientType.VITAMIN_D, MicronutrientType.SELENIUM -> null
    }

    private fun resolveStatus(
        type: MicronutrientType,
        hasAnyData: Boolean,
        isLowConfidence: Boolean,
        totalDailyAvg: Float,
        effectiveTarget: Float,
    ): MicronutrientIntakeStatus {
        if (!hasAnyData) return MicronutrientIntakeStatus.NO_DATA
        if (isLowConfidence) return MicronutrientIntakeStatus.LOW_CONFIDENCE
        return if (type.isUpperLimit) {
            if (totalDailyAvg > effectiveTarget) {
                MicronutrientIntakeStatus.ELEVATED_UPPER_LIMIT
            } else {
                MicronutrientIntakeStatus.ON_TRACK
            }
        } else {
            val lowThreshold = if (type == MicronutrientType.FIBER) 0.78f else 0.70f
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
