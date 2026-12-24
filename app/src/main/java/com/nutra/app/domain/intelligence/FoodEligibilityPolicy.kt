package com.nutra.app.domain.intelligence

import com.nutra.app.domain.model.DietStyle
import com.nutra.app.domain.model.DietaryProfile
import com.nutra.app.domain.model.FoodFeedbackRecord
import com.nutra.app.domain.model.FoodFeedbackStatus
import com.nutra.app.domain.usecase.TurkishTextNormalizer
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Single centralized eligibility policy enforcing allergen exclusions, diet styles,
 * user-excluded keywords, disliked feedback, and unverified custom-food guardrails
 * across both Intelligence Studio and Dashboard combo/recommendation surfaces.
 */
@Singleton
class FoodEligibilityPolicy @Inject constructor() {

    class PreparedMatcher internal constructor(
        private val dietaryProfile: DietaryProfile,
        private val feedbackByKey: Map<String, FoodFeedbackRecord>,
        private val hasStrictDietaryGuardrail: Boolean,
        private val normalizedExcludedKeywords: List<String>,
    ) {
        fun isEligible(
            classified: ClassifiedFood,
            requireReadyToEat: Boolean = true,
            forAutomaticRecommendation: Boolean = true,
        ): Boolean {
            if (requireReadyToEat && classified.edibility != EdibilityStatus.READY_TO_EAT) return false

            val fb = feedbackByKey[classified.feedbackKey]
            if (fb?.status == FoodFeedbackStatus.DISLIKED) return false

            // Safety gate for unverified custom foods when the user has strict allergen/diet rules
            if (forAutomaticRecommendation &&
                classified.food.isCustom &&
                !classified.food.allergenVerified &&
                hasStrictDietaryGuardrail
            ) {
                return false
            }

            // Hard allergen exclusions
            for (excluded in dietaryProfile.excludedAllergens) {
                if (excluded in classified.allergens) return false
            }

            // Pork & alcohol exclusion
            if (dietaryProfile.porkAndAlcoholFree && classified.containsPorkOrAlcohol) {
                return false
            }

            // Diet style hard rules
            when (dietaryProfile.dietStyle) {
                DietStyle.STANDARD, DietStyle.MEDITERRANEAN, DietStyle.LOW_CARB -> Unit
                DietStyle.VEGETARIAN -> {
                    if (classified.containsRedMeat || classified.containsPoultry || classified.containsFish) return false
                }
                DietStyle.VEGAN -> {
                    if (classified.containsAnimalProduct) return false
                }
                DietStyle.PESCATARIAN -> {
                    if (classified.containsRedMeat || classified.containsPoultry) return false
                }
            }

            // User-excluded custom keywords (word-bounded to avoid false substring hits like "et" -> "omlet")
            if (normalizedExcludedKeywords.isNotEmpty()) {
                val paddedTarget = buildString(98) {
                    append(' ')
                    append(classified.food.normalizedName.ifBlank { TurkishTextNormalizer.normalize(classified.food.name) })
                    if (classified.food.normalizedSearchText.isNotBlank()) {
                        append(' ')
                        append(classified.food.normalizedSearchText)
                    }
                    append(' ')
                }
                for (i in normalizedExcludedKeywords.indices) {
                    val kw = normalizedExcludedKeywords[i]
                    val matches = if (kw.length <= 3 && !kw.contains(' ')) {
                        paddedTarget.contains(" $kw ")
                    } else {
                        paddedTarget.contains(" $kw")
                    }
                    if (matches) {
                        return false
                    }
                }
            }

            return true
        }
    }

    fun prepare(
        dietaryProfile: DietaryProfile,
        feedbackByKey: Map<String, FoodFeedbackRecord>,
    ): PreparedMatcher {
        val keywords = if (dietaryProfile.excludedKeywords.isEmpty()) {
            emptyList()
        } else {
            val out = ArrayList<String>(dietaryProfile.excludedKeywords.size)
            for (rawKw in dietaryProfile.excludedKeywords) {
                for (part in rawKw.split(',', ';')) {
                    val normKw = TurkishTextNormalizer.normalize(part)
                    if (normKw.length >= 2) {
                        out.add(normKw)
                    }
                }
            }
            out
        }
        return PreparedMatcher(
            dietaryProfile = dietaryProfile,
            feedbackByKey = feedbackByKey,
            hasStrictDietaryGuardrail = hasStrictAllergenOrDietRules(dietaryProfile),
            normalizedExcludedKeywords = keywords,
        )
    }

    fun isEligible(
        classified: ClassifiedFood,
        dietaryProfile: DietaryProfile,
        feedbackByKey: Map<String, FoodFeedbackRecord>,
        requireReadyToEat: Boolean = true,
        forAutomaticRecommendation: Boolean = true,
    ): Boolean = prepare(dietaryProfile, feedbackByKey).isEligible(
        classified = classified,
        requireReadyToEat = requireReadyToEat,
        forAutomaticRecommendation = forAutomaticRecommendation,
    )

    fun hasStrictAllergenOrDietRules(dietaryProfile: DietaryProfile): Boolean =
        dietaryProfile.excludedAllergens.isNotEmpty() ||
            dietaryProfile.porkAndAlcoholFree ||
            dietaryProfile.dietStyle == DietStyle.VEGAN ||
            dietaryProfile.dietStyle == DietStyle.VEGETARIAN ||
            dietaryProfile.dietStyle == DietStyle.PESCATARIAN
}
