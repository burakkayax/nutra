package com.nutra.app.feature.dashboard

import com.nutra.app.domain.model.FoodCategory
import com.nutra.app.domain.model.FoodItem
import com.nutra.app.domain.model.ServingUnitLabels
import kotlin.math.roundToInt

internal sealed interface CustomFoodValidationResult {
    data class Valid(val food: FoodItem) : CustomFoodValidationResult
    data class Invalid(val errorMessage: String) : CustomFoodValidationResult
}

/**
 * Pure domain validator & builder for user-created custom foods, extracted from [DashboardViewModel].
 */
internal object CustomFoodValidator {

    fun validateAndBuild(
        name: String,
        unitLabel: String,
        unitGrams: Float,
        caloriesPerServing: Int,
        proteinPerServing: Float,
        carbsPerServing: Float,
        fatPerServing: Float,
        baseUnit: String = "g",
    ): CustomFoodValidationResult {
        val trimmedName = name.trim()
        if (trimmedName.isBlank()) {
            return CustomFoodValidationResult.Invalid("Besin adı boş bırakılamaz")
        }
        if (!unitGrams.isFinite() || unitGrams < 1f || unitGrams > 5000f) {
            return CustomFoodValidationResult.Invalid("Geçerli bir porsiyon miktarı gir (1 – 5000)")
        }
        if (!proteinPerServing.isFinite() || !carbsPerServing.isFinite() || !fatPerServing.isFinite() ||
            caloriesPerServing < 0 || proteinPerServing < 0f || carbsPerServing < 0f || fatPerServing < 0f
        ) {
            return CustomFoodValidationResult.Invalid("Kalori ve makro değerleri sıfır veya pozitif geçerli sayılar olmalıdır")
        }
        val safeGrams = unitGrams.coerceIn(1f, 5000f)
        val macroMassSum = proteinPerServing + carbsPerServing + fatPerServing
        if (macroMassSum > safeGrams * 1.05f) {
            return CustomFoodValidationResult.Invalid("Protein + karbonhidrat + yağ toplamı porsiyon miktarını aşamaz")
        }
        val factor = 100f / safeGrams
        val kcalPer100 = (caloriesPerServing * factor).roundToInt().coerceAtLeast(0)
        if (kcalPer100 > 950) {
            return CustomFoodValidationResult.Invalid("100 birim başına kalori 950 kcal değerini aşamaz; porsiyon miktarını kontrol et")
        }

        val normalizedBase = ServingUnitLabels.normalizedBaseUnit(baseUnit)
        val cleanUnitLabel = unitLabel.trim().ifBlank { "1 Porsiyon" }
        return CustomFoodValidationResult.Valid(
            FoodItem(
                name = trimmedName,
                subtitle = "Özel Besin · $cleanUnitLabel",
                category = FoodCategory.CUSTOM,
                caloriesPer100g = kcalPer100,
                proteinPer100g = (proteinPerServing * factor).coerceIn(0f, 100f),
                carbsPer100g = (carbsPerServing * factor).coerceIn(0f, 100f),
                fatPer100g = (fatPerServing * factor).coerceIn(0f, 100f),
                defaultUnitLabel = cleanUnitLabel,
                defaultUnitGrams = safeGrams,
                baseUnit = normalizedBase,
                isCustom = true,
                isFavorite = true,
                allergenVerified = false,
            ),
        )
    }
}
