package com.nutra.app

import com.nutra.app.core.common.NutraFormatters
import com.nutra.app.domain.metabolism.WeightSignalProcessor
import com.nutra.app.domain.model.BiologicalSex
import com.nutra.app.domain.model.MacroGoals
import com.nutra.app.domain.usecase.MacroGoalScaler
import com.nutra.app.domain.usecase.NutritionCalculatorUseCase
import com.nutra.app.feature.dashboard.CustomFoodValidationResult
import com.nutra.app.feature.dashboard.CustomFoodValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase4ArchitectureRegressionTest {

    @Test
    fun nutritionCalculator_canonicalMifflinBmrMatchesSexOffsets() {
        val calc = NutritionCalculatorUseCase()
        val maleBmr = calc.computeMifflinBmr(
            sex = BiologicalSex.MALE,
            age = 30,
            heightCm = 180,
            weightKg = 80f,
        )
        val femaleBmr = calc.computeMifflinBmr(
            sex = BiologicalSex.FEMALE,
            age = 30,
            heightCm = 180,
            weightKg = 80f,
        )
        // 10*80 + 6.25*180 - 5*30 = 800 + 1125 - 150 = 1775 (+5 male, -161 female)
        assertEquals(1780f, maleBmr, 0.01f)
        assertEquals(1614f, femaleBmr, 0.01f)
    }

    @Test
    fun macroGoalScaler_preservesBaselineWithoutDriftAndRecalculatesOnMacroEdit() {
        val scaler = MacroGoalScaler()
        // Exact 2000 kcal macro sum: 150*4 + 215*4 + 60*9 = 600 + 860 + 540 = 2000
        val base = MacroGoals(calories = 2000, proteinGrams = 150, carbsGrams = 215, fatGrams = 60, waterMl = 2500)

        val scaledUp = scaler.scaleForCalories(base, 2400)
        assertEquals(2400, scaledUp.calories)
        assertTrue(scaledUp.proteinGrams > base.proteinGrams)
        assertEquals(2500, scaledUp.waterMl)

        // Scaling back to 2000 should recover baseline macros without rounding drift
        val scaledBack = scaler.scaleForCalories(scaledUp, 2000)
        assertEquals(base.proteinGrams, scaledBack.proteinGrams)
        assertEquals(base.carbsGrams, scaledBack.carbsGrams)
        assertEquals(base.fatGrams, scaledBack.fatGrams)

        // Direct macro edit recalculates total calories and resets baseline
        val manual = scaler.recalculateFromMacros(base.copy(proteinGrams = 180))
        assertEquals(180, manual.proteinGrams)
        assertEquals(180 * 4 + 215 * 4 + 60 * 9, manual.calories)

        val waterUpdated = scaler.updateWater(manual, 3100)
        assertEquals(3100, waterUpdated.waterMl)
    }

    @Test
    fun customFoodValidator_rejectsBlankNegativeAndMacroOverflowInputs() {
        val blank = CustomFoodValidator.validateAndBuild(
            name = "   ",
            unitLabel = "1 Porsiyon",
            unitGrams = 100f,
            caloriesPerServing = 200,
            proteinPerServing = 10f,
            carbsPerServing = 20f,
            fatPerServing = 5f,
        )
        assertTrue(blank is CustomFoodValidationResult.Invalid)

        val overflow = CustomFoodValidator.validateAndBuild(
            name = "Test",
            unitLabel = "1 Porsiyon",
            unitGrams = 100f,
            caloriesPerServing = 200,
            proteinPerServing = 60f,
            carbsPerServing = 60f,
            fatPerServing = 10f,
        )
        assertTrue(overflow is CustomFoodValidationResult.Invalid)

        val valid = CustomFoodValidator.validateAndBuild(
            name = "Ev Yapımı Köfte",
            unitLabel = "1 Porsiyon",
            unitGrams = 120f,
            caloriesPerServing = 264,
            proteinPerServing = 22.2f,
            carbsPerServing = 9.6f,
            fatPerServing = 15f,
        )
        assertTrue(valid is CustomFoodValidationResult.Valid)
        val item = (valid as CustomFoodValidationResult.Valid).food
        assertEquals("Ev Yapımı Köfte", item.name)
        assertEquals(220, item.caloriesPer100g)
        assertEquals(18.5f, item.proteinPer100g, 0.05f)
        assertEquals(120f, item.defaultUnitGrams, 0.01f)
        assertTrue(item.isCustom)
    }

    @Test
    fun weightSignalProcessor_timeAwareAlphaIsMonotonicWithGapDays() {
        val day1 = WeightSignalProcessor.timeAwareAlpha(1.0)
        val day3 = WeightSignalProcessor.timeAwareAlpha(3.0)
        val day7 = WeightSignalProcessor.timeAwareAlpha(7.0)
        assertTrue(day1 in 0.14..0.30)
        assertTrue(day3 > day1)
        assertTrue(day7 > day3)
        assertTrue(day7 <= 0.72)
    }

    @Test
    fun formatMacroSummary_formatsIntAndFloatConsistently() {
        assertEquals("P 150g · K 200g · Y 65g", NutraFormatters.formatMacroSummary(150, 200, 65))
        assertEquals("P 12,5g · K 30g · Y 8,4g", NutraFormatters.formatMacroSummary(12.5f, 30f, 8.4f))
    }
}
