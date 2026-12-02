package com.nutra.app.domain.micronutrient

import androidx.compose.runtime.Immutable
import com.nutra.app.domain.model.BiologicalSex
import com.nutra.app.domain.model.MicronutrientType
import com.nutra.app.domain.model.UserProfile
import javax.inject.Inject
import javax.inject.Singleton

@Immutable
data class ResolvedMicronutrientTarget(
    val type: MicronutrientType,
    val effectiveTarget: Float,
    val defaultTarget: Float,
    val isCustomized: Boolean,
    val isUpperLimit: Boolean,
    val guardrailActive: Boolean,
)

/**
 * Single source of truth for daily dietary micronutrient reference targets (TÜBER / EFSA / NIH RDA, AI & Sodium UL),
 * shared across Analytics Micronutrient tracking and Nutra Intelligence.
 */
@Singleton
class MicronutrientReferencePolicy @Inject constructor() {

    fun defaultTargetFor(
        type: MicronutrientType,
        profile: UserProfile,
    ): Float = defaultTargetFor(
        type = type,
        sex = profile.sex,
        age = profile.age,
        dailyCaloriesGoal = profile.goals.calories,
    )

    fun defaultTargetFor(
        type: MicronutrientType,
        sex: BiologicalSex,
        age: Int,
        dailyCaloriesGoal: Int,
    ): Float = when (type) {
        MicronutrientType.FIBER ->
            ((dailyCaloriesGoal / 1000f) * 14f).coerceIn(22f, 38f)

        MicronutrientType.SODIUM ->
            2300f

        MicronutrientType.POTASSIUM -> when {
            age < 19 -> if (sex == BiologicalSex.MALE) 3000f else 2300f
            else -> if (sex == BiologicalSex.MALE) 3400f else 2600f
        }

        MicronutrientType.CALCIUM -> when {
            age < 19 -> 1300f
            age > 70 || (sex == BiologicalSex.FEMALE && age > 50) -> 1200f
            else -> 1000f
        }

        MicronutrientType.IRON -> when {
            sex == BiologicalSex.FEMALE && age < 19 -> 15f
            sex == BiologicalSex.FEMALE && age <= 50 -> 18f
            sex == BiologicalSex.MALE && age < 19 -> 11f
            else -> 8f
        }

        MicronutrientType.VITAMIN_C -> when {
            age < 19 -> if (sex == BiologicalSex.MALE) 75f else 65f
            else -> if (sex == BiologicalSex.MALE) 90f else 75f
        }

        MicronutrientType.MAGNESIUM -> when {
            age < 19 -> if (sex == BiologicalSex.MALE) 410f else 360f
            age <= 30 -> if (sex == BiologicalSex.MALE) 400f else 310f
            else -> if (sex == BiologicalSex.MALE) 420f else 320f
        }

        MicronutrientType.ZINC -> when {
            age < 19 -> if (sex == BiologicalSex.MALE) 11f else 9f
            else -> if (sex == BiologicalSex.MALE) 11f else 8f
        }

        MicronutrientType.VITAMIN_B12 -> 2.4f

        MicronutrientType.VITAMIN_D -> if (age > 70) 800f else 600f

        MicronutrientType.SELENIUM -> 55f
    }

    fun resolveTarget(
        type: MicronutrientType,
        profile: UserProfile,
    ): ResolvedMicronutrientTarget {
        val defaultVal = defaultTargetFor(type, profile)
        val rawOverride = profile.micronutrientGoalOverrides[type]
        val validOverride = rawOverride
            ?.takeIf { it.isFinite() && it > 0f }
            ?.coerceIn(type.minCustomGoal, type.maxCustomGoal)
        val guardrailActive = profile.dietaryProfile.specialHealthGuardrail || profile.isAdolescentObservationMode
        return ResolvedMicronutrientTarget(
            type = type,
            effectiveTarget = validOverride ?: defaultVal,
            defaultTarget = defaultVal,
            isCustomized = validOverride != null,
            isUpperLimit = type.isUpperLimit,
            guardrailActive = guardrailActive,
        )
    }

    fun resolveAllTargets(profile: UserProfile): Map<MicronutrientType, ResolvedMicronutrientTarget> =
        MicronutrientType.entries.associateWith { resolveTarget(it, profile) }
}
