package com.nutra.app.domain.usecase

import com.nutra.app.domain.model.MacroGoals

/**
 * Shared stateful baseline manager for interactive calorie / macro / water goal editing
 * across DailyGoalsScreen and OnboardingViewModel.
 *
 * Preserves the baseline macro energy split across repeated calorie +/- adjustments
 * so rounding drift never accumulates, while resetting the baseline whenever an individual
 * macro is edited directly.
 */
class MacroGoalScaler(
    private val calculator: NutritionCalculatorUseCase = NutritionCalculatorUseCase(),
    private val bounds: MacroGoalBounds = MacroGoalBounds(),
) {
    private var calorieScalingBaseline: MacroGoals? = null
    private var lastCalorieScaledGoals: MacroGoals? = null

    fun scaleForCalories(currentGoals: MacroGoals, targetCalories: Int): MacroGoals {
        if (lastCalorieScaledGoals != currentGoals) {
            calorieScalingBaseline = currentGoals
        }
        val baseline = calorieScalingBaseline ?: currentGoals.also { calorieScalingBaseline = it }
        val scaled = calculator.scaleMacrosForCalorieGoal(
            baselineGoals = baseline,
            targetCalories = targetCalories,
            bounds = bounds,
        ).copy(waterMl = currentGoals.waterMl)
        lastCalorieScaledGoals = scaled
        return scaled
    }

    fun recalculateFromMacros(updatedMacroGoals: MacroGoals): MacroGoals {
        resetBaseline()
        return calculator.recalculateCaloriesFromMacros(
            goals = updatedMacroGoals,
            bounds = bounds,
        )
    }

    fun updateWater(currentGoals: MacroGoals, nextWaterMl: Int): MacroGoals {
        val clamped = nextWaterMl.coerceIn(bounds.minWaterMl, bounds.maxWaterMl)
        calorieScalingBaseline = calorieScalingBaseline?.copy(waterMl = clamped)
        lastCalorieScaledGoals = lastCalorieScaledGoals?.copy(waterMl = clamped)
        return currentGoals.copy(waterMl = clamped)
    }

    fun resetBaseline() {
        calorieScalingBaseline = null
        lastCalorieScaledGoals = null
    }
}
