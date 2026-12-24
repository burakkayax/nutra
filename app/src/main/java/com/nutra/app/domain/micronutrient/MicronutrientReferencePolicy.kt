package com.nutra.app.domain.micronutrient

import androidx.compose.runtime.Immutable
import com.nutra.app.domain.model.BiologicalSex
import com.nutra.app.domain.model.DietStyle
import com.nutra.app.domain.model.MicronutrientType
import com.nutra.app.domain.model.UserProfile
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.min

@Immutable
data class ResolvedMicronutrientTarget(
    val type: MicronutrientType,
    val effectiveTarget: Float,
    val defaultTarget: Float,
    val isCustomized: Boolean,
    val isUpperLimit: Boolean,
    val guardrailActive: Boolean,
    val upperLimit: Float? = null,
    val supplementUpperLimit: Float? = null,
)

/**
 * Single source of truth for daily dietary micronutrient reference targets (TÜBER / EFSA / NIH RDA, AI & UL),
 * shared across Analytics Micronutrient tracking and Nutra Intelligence.
 */
@Singleton
class MicronutrientReferencePolicy @Inject constructor() {

    companion object {
        const val LOW_THRESHOLD_FIBER: Float = 0.78f
        const val LOW_THRESHOLD_DEFAULT: Float = 0.70f
        const val SODIUM_ELEVATED_RATIO: Float = 1.0f
    }

    fun defaultTargetFor(
        type: MicronutrientType,
        profile: UserProfile,
    ): Float = defaultTargetFor(
        type = type,
        sex = profile.sex,
        age = profile.age,
        dailyCaloriesGoal = profile.goals.calories,
        dietStyle = profile.dietaryProfile.dietStyle,
    )

    fun defaultTargetFor(
        type: MicronutrientType,
        sex: BiologicalSex,
        age: Int,
        dailyCaloriesGoal: Int,
    ): Float = defaultTargetFor(
        type = type,
        sex = sex,
        age = age,
        dailyCaloriesGoal = dailyCaloriesGoal,
        dietStyle = DietStyle.STANDARD,
    )

    fun defaultTargetFor(
        type: MicronutrientType,
        sex: BiologicalSex,
        age: Int,
        dailyCaloriesGoal: Int,
        dietStyle: DietStyle,
    ): Float {
        val isPlantForward = dietStyle == DietStyle.VEGAN || dietStyle == DietStyle.VEGETARIAN
        return when (type) {
            MicronutrientType.FIBER -> {
                val floor = when {
                    age < 19 -> 22f
                    sex == BiologicalSex.MALE -> 28f
                    else -> 25f
                }
                max(floor, (dailyCaloriesGoal / 1000f) * 14f).coerceIn(22f, 38f)
            }

            MicronutrientType.SODIUM -> 2300f

            MicronutrientType.POTASSIUM -> when {
                age < 19 -> if (sex == BiologicalSex.MALE) 3000f else 2300f
                else -> if (sex == BiologicalSex.MALE) 3400f else 2600f
            }

            MicronutrientType.CALCIUM -> when {
                age < 19 -> 1300f
                age > 70 || (sex == BiologicalSex.FEMALE && age > 50) -> 1200f
                else -> 1000f
            }

            MicronutrientType.IRON -> {
                val base = when {
                    sex == BiologicalSex.FEMALE && age < 19 -> 15f
                    sex == BiologicalSex.FEMALE && age <= 50 -> 18f
                    sex == BiologicalSex.MALE && age < 19 -> 11f
                    else -> 8f
                }
                if (isPlantForward) min(base * 1.8f, 32.4f) else base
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

            MicronutrientType.ZINC -> {
                val base = when {
                    age < 19 -> if (sex == BiologicalSex.MALE) 11f else 9f
                    else -> if (sex == BiologicalSex.MALE) 11f else 8f
                }
                if (isPlantForward) base * 1.5f else base
            }

            MicronutrientType.VITAMIN_B12 -> 2.4f

            MicronutrientType.VITAMIN_D -> if (age > 70) 800f else 600f

            MicronutrientType.SELENIUM -> 55f

            MicronutrientType.FOLATE -> 400f
        }
    }

    fun upperLimitFor(
        type: MicronutrientType,
        age: Int,
        supplementsOnly: Boolean = false,
    ): Float? = when (type) {
        MicronutrientType.SODIUM -> if (supplementsOnly) null else 2300f
        MicronutrientType.IRON -> if (supplementsOnly) null else 45f
        MicronutrientType.ZINC -> if (supplementsOnly) null else if (age < 19) 34f else 40f
        MicronutrientType.CALCIUM -> if (supplementsOnly) null else when {
            age < 19 -> 3000f
            age > 50 -> 2000f
            else -> 2500f
        }
        MicronutrientType.VITAMIN_C -> if (supplementsOnly) null else if (age < 19) 1800f else 2000f
        MicronutrientType.MAGNESIUM -> if (supplementsOnly) 350f else null
        MicronutrientType.VITAMIN_D -> if (supplementsOnly) null else 4000f
        MicronutrientType.SELENIUM -> if (supplementsOnly) null else 400f
        MicronutrientType.FOLATE -> if (supplementsOnly) (if (age < 19) 800f else 1000f) else null
        MicronutrientType.FIBER,
        MicronutrientType.POTASSIUM,
        MicronutrientType.VITAMIN_B12,
        -> null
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
            upperLimit = upperLimitFor(type, profile.age, supplementsOnly = false),
            supplementUpperLimit = upperLimitFor(type, profile.age, supplementsOnly = true),
        )
    }

    fun resolveAllTargets(profile: UserProfile): Map<MicronutrientType, ResolvedMicronutrientTarget> =
        MicronutrientType.entries.associateWith { resolveTarget(it, profile) }
}
