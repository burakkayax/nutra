package com.nutra.app.domain.intelligence

import com.nutra.app.core.common.NutraFormatters
import com.nutra.app.domain.model.DailyNutritionSummary
import com.nutra.app.domain.model.DietStyle
import com.nutra.app.domain.model.GoalType
import com.nutra.app.domain.model.MealSummary
import com.nutra.app.domain.model.MealType
import com.nutra.app.domain.model.UserProfile
import java.time.LocalTime
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Computes active meal inference and per-meal calorie/macronutrient budget allocation
 * respecting remaining daily allowances and learned meal-share habits.
 */
internal object MealBudgetPlanner {

    fun inferDefaultMealType(
        dailySummary: DailyNutritionSummary,
        profile: UserProfile,
        nowTime: LocalTime? = null,
    ): MealType {
        val isWeightGainGoal = profile.goalType == GoalType.GAIN_MUSCLE ||
            profile.targetWeightKg > profile.currentWeightKg
        val isCalorieGoalNotReached = dailySummary.consumedCalories < dailySummary.goals.calories

        if (!isWeightGainGoal && !isCalorieGoalNotReached) {
            return MealType.BREAKFAST
        }

        val loggedMeals = dailySummary.meals.filter { it.items.isNotEmpty() }
        if (loggedMeals.isEmpty()) {
            return if (nowTime != null) {
                when (nowTime.hour) {
                    in 0..10 -> MealType.BREAKFAST
                    in 11..15 -> MealType.LUNCH
                    in 16..20 -> MealType.DINNER
                    else -> MealType.SNACK
                }
            } else {
                MealType.BREAKFAST
            }
        }
        val loggedTypes = loggedMeals.map { it.mealType }.toSet()
        if (loggedTypes.size >= MealType.entries.size) {
            return MealType.SNACK
        }

        val lastAddedMeal = loggedMeals.maxWithOrNull(
            compareBy<MealSummary> { summary -> summary.items.maxOfOrNull { it.timestampMillis } ?: 0L }
                .thenBy { summary -> summary.mealType.sortOrder },
        )?.mealType ?: MealType.BREAKFAST

        val allMeals = MealType.entries
        val nextIndex = lastAddedMeal.ordinal + 1
        return if (nextIndex < allMeals.size) allMeals[nextIndex] else MealType.SNACK
    }

    fun calculateMealBudget(
        dailySummary: DailyNutritionSummary,
        mealType: MealType,
        eatingProfile: UserEatingProfile,
        dietStyle: DietStyle = DietStyle.STANDARD,
    ): MealBudget {
        val goalCal = dailySummary.goals.calories.coerceAtLeast(1000)
        val goalP = dailySummary.goals.proteinGrams.coerceAtLeast(30).toFloat()
        val goalC = dailySummary.goals.carbsGrams.coerceAtLeast(20).toFloat()
        val goalF = dailySummary.goals.fatGrams.coerceAtLeast(20).toFloat()

        val consumedP = finiteNonNeg(dailySummary.consumedProtein)
        val consumedC = finiteNonNeg(dailySummary.consumedCarbs)
        val consumedF = finiteNonNeg(dailySummary.consumedFat)
        val remCal = goalCal - dailySummary.consumedCalories.coerceAtLeast(0)
        val remP = (goalP - consumedP).coerceAtLeast(0f)
        val remC = (goalC - consumedC).coerceAtLeast(0f)
        val remF = (goalF - consumedF).coerceAtLeast(0f)

        if (remCal < 140) {
            val lightCal = when {
                mealType == MealType.SNACK -> 150
                remCal <= 0 -> 220
                else -> min(220, max(160, remCal + 40))
            }
            val maxLightP = min(if (mealType == MealType.SNACK) 22f else 30f, (lightCal * 0.50f) / 4f)
            val lightP = max(min(14f, maxLightP), min(remP, maxLightP))
            val carbShare = if (dietStyle == DietStyle.LOW_CARB) 0.18f else 0.35f
            val fatShare = if (dietStyle == DietStyle.LOW_CARB) 0.40f else 0.25f
            val lightC = ((lightCal * carbShare) / 4f).coerceAtLeast(8f)
            val lightF = ((lightCal * fatShare) / 9f).coerceAtLeast(4f)
            return MealBudget(
                mealType = mealType,
                targetCalories = lightCal,
                targetProteinGrams = round1(lightP),
                targetCarbsGrams = round1(lightC),
                targetFatGrams = round1(lightF),
                dailyRemainingCalories = remCal,
                dailyRemainingProtein = round1(remP),
                dailyRemainingCarbs = round1(remC),
                dailyRemainingFat = round1(remF),
                mode = MealBudgetMode.LIGHT_OVER_BUDGET,
                budgetSummaryText = if (remCal <= 0) {
                    "Günlük kalori hedefin doldu (${NutraFormatters.formatInt(abs(remCal))} kcal fazla). Hafif ve doyurucu seçenekler listelendi."
                } else {
                    "Günlük hedefine çok yakınsın (${NutraFormatters.formatInt(remCal)} kcal kaldı). Hafif seçenekler listelendi."
                },
            )
        }

        val loggedMeals = dailySummary.meals.filter { it.items.isNotEmpty() }.map { it.mealType }.toSet()
        val expectedRemainingMeals = when (mealType) {
            MealType.BREAKFAST -> listOf(MealType.BREAKFAST, MealType.LUNCH, MealType.DINNER, MealType.SNACK)
                .filter { it == mealType || it !in loggedMeals }
            MealType.LUNCH -> listOf(MealType.LUNCH, MealType.DINNER, MealType.SNACK)
                .filter { it == mealType || it !in loggedMeals }
            MealType.DINNER -> {
                val earlierUnloggedMains = listOf(MealType.BREAKFAST, MealType.LUNCH).filter { it !in loggedMeals }
                if (earlierUnloggedMains.isNotEmpty() && dailySummary.consumedCalories < goalCal * 0.35f) {
                    (earlierUnloggedMains + MealType.DINNER).distinct()
                } else {
                    listOf(MealType.DINNER)
                }
            }
            MealType.SNACK -> {
                val unloggedMains = listOf(MealType.BREAKFAST, MealType.LUNCH, MealType.DINNER).filter { it !in loggedMeals }
                if (unloggedMains.isNotEmpty()) {
                    (unloggedMains + MealType.SNACK).distinct()
                } else {
                    listOf(MealType.SNACK)
                }
            }
        }

        val shareOfThisMeal = if (expectedRemainingMeals.size <= 1) {
            1.0f
        } else {
            val defaultThisWeight = if (mealType == MealType.SNACK) 0.12f else 0.30f
            val thisWeight = eatingProfile.mealCalorieShares[mealType]
                ?.takeIf { it.isFinite() && it > 0f }
                ?: defaultThisWeight
            val remWeightSum = expectedRemainingMeals
                .sumOf {
                    val w = eatingProfile.mealCalorieShares[it]?.takeIf { v -> v.isFinite() && v > 0f } ?: 0.25f
                    w.toDouble()
                }
                .toFloat()
                .coerceAtLeast(thisWeight)
            val minShare = if (mealType == MealType.SNACK) 0.10f else 0.20f
            val maxShare = if (mealType == MealType.SNACK) 0.28f else 0.80f
            val ratio = thisWeight / remWeightSum
            (if (ratio.isFinite()) ratio else defaultThisWeight).coerceIn(minShare, maxShare)
        }

        val maxSingleMealCap = when (mealType) {
            MealType.SNACK -> min(remCal, (goalCal * 0.24f).roundToInt().coerceIn(220, 480))
            else -> min(remCal, (goalCal * 0.55f).roundToInt().coerceIn(500, 1250))
        }
        val minSingleMealFloor = if (mealType == MealType.SNACK) 120 else 260

        val allocatedCal = (remCal * shareOfThisMeal).roundToInt()
            .coerceIn(min(remCal, minSingleMealFloor), maxSingleMealCap)
        val calRatio = (allocatedCal.toFloat() / remCal.toFloat()).coerceIn(0.15f, 1f)

        val maxFeasibleP = ((allocatedCal * 0.42f) / 4f).coerceAtLeast(if (mealType == MealType.SNACK) 8f else 18f)
        val minP = min(if (mealType == MealType.SNACK) 6f else 18f, maxFeasibleP)
        val upperP = max(minP, min(maxFeasibleP, max(remP, if (mealType == MealType.SNACK) 25f else 65f)))
        val targetP = (remP * calRatio).coerceIn(minP, upperP)

        val isLowCarb = dietStyle == DietStyle.LOW_CARB
        val maxFeasibleC = if (isLowCarb) {
            ((allocatedCal * 0.22f) / 4f).coerceAtLeast(10f)
        } else {
            ((allocatedCal * 0.75f) / 4f).coerceAtLeast(12f)
        }
        val minC = min(if (isLowCarb) 6f else 10f, maxFeasibleC)
        val upperC = max(minC, min(maxFeasibleC, max(remC, if (isLowCarb) 25f else 120f)))
        val targetC = if (isLowCarb) {
            min(remC * calRatio, maxFeasibleC).coerceIn(minC, upperC)
        } else {
            (remC * calRatio).coerceIn(minC, upperC)
        }

        val maxFeasibleF = ((allocatedCal * (if (isLowCarb) 0.65f else 0.55f)) / 9f).coerceAtLeast(5f)
        val minF = min(4f, maxFeasibleF)
        val upperF = max(minF, min(maxFeasibleF, max(remF, 45f)))
        val targetF = (remF * calRatio).coerceIn(minF, upperF)

        val isFullRemaining = shareOfThisMeal >= 0.95f && allocatedCal >= remCal - 20
        val mode = if (isFullRemaining) MealBudgetMode.REMAINING_FOR_DAY else MealBudgetMode.PROPORTIONAL_MEAL_SHARE
        val summaryText = if (isFullRemaining) {
            "${mealType.title} için kalan ${NutraFormatters.formatInt(allocatedCal)} kcal ve ${NutraFormatters.formatInt(targetP.roundToInt())} g protein hedefleniyor."
        } else {
            "${mealType.title} için önerilen öğün bütçesi ~${NutraFormatters.formatInt(allocatedCal)} kcal · ${NutraFormatters.formatInt(targetP.roundToInt())} g protein (günlük kalan: ${NutraFormatters.formatInt(remCal)} kcal)."
        }

        return MealBudget(
            mealType = mealType,
            targetCalories = allocatedCal,
            targetProteinGrams = round1(targetP),
            targetCarbsGrams = round1(targetC),
            targetFatGrams = round1(targetF),
            dailyRemainingCalories = remCal,
            dailyRemainingProtein = round1(remP),
            dailyRemainingCarbs = round1(remC),
            dailyRemainingFat = round1(remF),
            mode = mode,
            budgetSummaryText = summaryText,
        )
    }

    private fun finiteNonNeg(v: Float): Float = if (v.isFinite() && v > 0f) v else 0f
    private fun round1(v: Float): Float = if (v.isFinite()) (v * 10f).roundToInt() / 10f else 0f
}
