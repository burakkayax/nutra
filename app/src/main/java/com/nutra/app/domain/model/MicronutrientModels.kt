package com.nutra.app.domain.model

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

/**
 * Canonical micronutrient & diet-quality enum shared across Analytics, Supplements,
 * Blood Lab soft-focus linking, and Nutra Intelligence.
 *
 * Kept in `com.nutra.app.domain.model` so ProGuard serialization rules preserve all entries.
 */
@Serializable
enum class MicronutrientType(
    val title: String,
    val shortTitle: String,
    val unit: String,
    val isUpperLimit: Boolean = false,
    val trackInDiet: Boolean = true,
    val trackInSupplements: Boolean = true,
    val minCustomGoal: Float,
    val maxCustomGoal: Float,
    val maxSupplementDose: Float = maxCustomGoal * 2f,
) {
    FIBER(
        title = "Lif",
        shortTitle = "Lif",
        unit = "g",
        isUpperLimit = false,
        trackInDiet = true,
        trackInSupplements = false,
        minCustomGoal = 10f,
        maxCustomGoal = 80f,
        maxSupplementDose = 80f,
    ),
    SODIUM(
        title = "Sodyum",
        shortTitle = "Sodyum",
        unit = "mg",
        isUpperLimit = true,
        trackInDiet = true,
        trackInSupplements = false,
        minCustomGoal = 800f,
        maxCustomGoal = 5000f,
        maxSupplementDose = 5000f,
    ),
    POTASSIUM(
        title = "Potasyum",
        shortTitle = "Potasyum",
        unit = "mg",
        isUpperLimit = false,
        trackInDiet = true,
        trackInSupplements = true,
        minCustomGoal = 1000f,
        maxCustomGoal = 7000f,
        maxSupplementDose = 4000f,
    ),
    CALCIUM(
        title = "Kalsiyum",
        shortTitle = "Kalsiyum",
        unit = "mg",
        isUpperLimit = false,
        trackInDiet = true,
        trackInSupplements = true,
        minCustomGoal = 400f,
        maxCustomGoal = 2500f,
        maxSupplementDose = 3000f,
    ),
    IRON(
        title = "Demir",
        shortTitle = "Demir",
        unit = "mg",
        isUpperLimit = false,
        trackInDiet = true,
        trackInSupplements = true,
        minCustomGoal = 4f,
        maxCustomGoal = 45f,
        maxSupplementDose = 200f,
    ),
    VITAMIN_C(
        title = "C Vitamini",
        shortTitle = "C Vit.",
        unit = "mg",
        isUpperLimit = false,
        trackInDiet = true,
        trackInSupplements = true,
        minCustomGoal = 30f,
        maxCustomGoal = 2000f,
        maxSupplementDose = 3000f,
    ),
    MAGNESIUM(
        title = "Magnezyum",
        shortTitle = "Magnezyum",
        unit = "mg",
        isUpperLimit = false,
        trackInDiet = true,
        trackInSupplements = true,
        minCustomGoal = 150f,
        maxCustomGoal = 900f,
        maxSupplementDose = 1500f,
    ),
    ZINC(
        title = "Çinko",
        shortTitle = "Çinko",
        unit = "mg",
        isUpperLimit = false,
        trackInDiet = true,
        trackInSupplements = true,
        minCustomGoal = 4f,
        maxCustomGoal = 40f,
        maxSupplementDose = 100f,
    ),
    VITAMIN_B12(
        title = "B12 Vitamini",
        shortTitle = "B12",
        unit = "mcg",
        isUpperLimit = false,
        trackInDiet = true,
        trackInSupplements = true,
        minCustomGoal = 1f,
        maxCustomGoal = 50f,
        maxSupplementDose = 5000f,
    ),
    VITAMIN_D(
        title = "D Vitamini",
        shortTitle = "D Vit.",
        unit = "IU",
        isUpperLimit = false,
        trackInDiet = false,
        trackInSupplements = true,
        minCustomGoal = 200f,
        maxCustomGoal = 4000f,
        maxSupplementDose = 50000f,
    ),
    SELENIUM(
        title = "Selenyum",
        shortTitle = "Selenyum",
        unit = "mcg",
        isUpperLimit = false,
        trackInDiet = false,
        trackInSupplements = true,
        minCustomGoal = 20f,
        maxCustomGoal = 400f,
        maxSupplementDose = 600f,
    ),
    FOLATE(
        title = "Folat (B9)",
        shortTitle = "Folat",
        unit = "mcg",
        isUpperLimit = false,
        trackInDiet = false,
        trackInSupplements = true,
        minCustomGoal = 100f,
        maxCustomGoal = 1000f,
        maxSupplementDose = 1000f,
    );

    companion object {
        val DIETARY_METRICS: List<MicronutrientType> = entries.filter { it.trackInDiet }
        val SUPPLEMENT_METRICS: List<MicronutrientType> = entries.filter { it.trackInSupplements }
        val BY_NAME: Map<String, MicronutrientType> = entries.associateBy { it.name }
    }
}

@Immutable
@Serializable
data class SupplementNutrientAmount(
    val type: MicronutrientType,
    val amount: Float,
)

@Immutable
@Serializable
data class SupplementDefinition(
    val id: Long = 0L,
    val uid: String = "",
    val name: String,
    val nutrients: List<SupplementNutrientAmount>,
    val isActive: Boolean = true,
    val sortOrder: Int = 0,
    val createdAtMillis: Long = 0L,
)

@Immutable
@Serializable
data class SupplementLogEntry(
    val id: Long = 0L,
    val dateIso: String,
    val definitionId: Long,
    val definitionUid: String = "",
    val supplementName: String,
    val nutrients: List<SupplementNutrientAmount>,
    val timestampMillis: Long = 0L,
    val doseCount: Float = 1f,
)

@Immutable
data class DailySupplementChecklistItem(
    val definition: SupplementDefinition,
    val isTakenToday: Boolean,
    val logId: Long? = null,
    val doseCount: Float = 1f,
)
