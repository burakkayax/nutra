package com.nutra.app.domain.model

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

@Serializable
enum class BiomarkerUnit(val label: String) {
    NG_ML("ng/mL"),
    UG_L("µg/L"),
    PG_ML("pg/mL"),
    PMOL_L("pmol/L"),
    NMOL_L("nmol/L"),
    MG_DL("mg/dL"),
    MMOL_L("mmol/L"),
    UG_DL("µg/dL"),
    UMOL_L("µmol/L"),
    MEQ_L("mEq/L"),
    G_DL("g/dL"),
    G_L("g/L");

    companion object {
        val BY_NAME: Map<String, BiomarkerUnit> = entries.associateBy { it.name }
    }
}

/**
 * Curated blood biomarker catalog aligned with standard Turkish / e-Nabız lab panels.
 */
@Serializable
enum class BiomarkerType(
    val title: String,
    val shortTitle: String,
    val isCore: Boolean,
    val canonicalUnit: BiomarkerUnit,
    val supportedUnits: List<BiomarkerUnit>,
    val relatedDietaryNutrients: List<MicronutrientType>,
    val minPlausibleCanonical: Float,
    val maxPlausibleCanonical: Float,
) {
    FERRITIN(
        title = "Ferritin",
        shortTitle = "Ferritin",
        isCore = true,
        canonicalUnit = BiomarkerUnit.NG_ML,
        supportedUnits = listOf(BiomarkerUnit.NG_ML, BiomarkerUnit.UG_L),
        relatedDietaryNutrients = listOf(MicronutrientType.IRON, MicronutrientType.VITAMIN_C),
        minPlausibleCanonical = 0.5f,
        maxPlausibleCanonical = 3000f,
    ),
    VITAMIN_B12(
        title = "B12 Vitamini",
        shortTitle = "B12",
        isCore = true,
        canonicalUnit = BiomarkerUnit.PG_ML,
        supportedUnits = listOf(BiomarkerUnit.PG_ML, BiomarkerUnit.PMOL_L),
        relatedDietaryNutrients = listOf(MicronutrientType.VITAMIN_B12),
        minPlausibleCanonical = 20f,
        maxPlausibleCanonical = 5000f,
    ),
    VITAMIN_D_25OH(
        title = "25-OH D Vitamini",
        shortTitle = "D Vitamini",
        isCore = true,
        canonicalUnit = BiomarkerUnit.NG_ML,
        supportedUnits = listOf(BiomarkerUnit.NG_ML, BiomarkerUnit.NMOL_L),
        relatedDietaryNutrients = listOf(MicronutrientType.VITAMIN_D),
        minPlausibleCanonical = 1f,
        maxPlausibleCanonical = 300f,
    ),
    MAGNESIUM(
        title = "Magnezyum",
        shortTitle = "Magnezyum",
        isCore = false,
        canonicalUnit = BiomarkerUnit.MG_DL,
        supportedUnits = listOf(BiomarkerUnit.MG_DL, BiomarkerUnit.MMOL_L),
        relatedDietaryNutrients = listOf(MicronutrientType.MAGNESIUM),
        minPlausibleCanonical = 0.3f,
        maxPlausibleCanonical = 10f,
    ),
    ZINC(
        title = "Çinko",
        shortTitle = "Çinko",
        isCore = false,
        canonicalUnit = BiomarkerUnit.UG_DL,
        supportedUnits = listOf(BiomarkerUnit.UG_DL, BiomarkerUnit.UMOL_L),
        relatedDietaryNutrients = listOf(MicronutrientType.ZINC),
        minPlausibleCanonical = 10f,
        maxPlausibleCanonical = 500f,
    ),
    SELENIUM(
        title = "Selenyum",
        shortTitle = "Selenyum",
        isCore = false,
        canonicalUnit = BiomarkerUnit.UG_L,
        supportedUnits = listOf(BiomarkerUnit.UG_L, BiomarkerUnit.UMOL_L),
        relatedDietaryNutrients = listOf(MicronutrientType.SELENIUM),
        minPlausibleCanonical = 10f,
        maxPlausibleCanonical = 500f,
    ),
    SERUM_IRON(
        title = "Demir (Serum)",
        shortTitle = "Demir",
        isCore = false,
        canonicalUnit = BiomarkerUnit.UG_DL,
        supportedUnits = listOf(BiomarkerUnit.UG_DL, BiomarkerUnit.UMOL_L),
        relatedDietaryNutrients = listOf(MicronutrientType.IRON, MicronutrientType.VITAMIN_C),
        minPlausibleCanonical = 5f,
        maxPlausibleCanonical = 600f,
    ),
    CALCIUM(
        title = "Kalsiyum",
        shortTitle = "Kalsiyum",
        isCore = false,
        canonicalUnit = BiomarkerUnit.MG_DL,
        supportedUnits = listOf(BiomarkerUnit.MG_DL, BiomarkerUnit.MMOL_L),
        relatedDietaryNutrients = listOf(MicronutrientType.CALCIUM),
        minPlausibleCanonical = 4f,
        maxPlausibleCanonical = 20f,
    ),
    POTASSIUM(
        title = "Potasyum",
        shortTitle = "Potasyum",
        isCore = false,
        canonicalUnit = BiomarkerUnit.MMOL_L,
        supportedUnits = listOf(BiomarkerUnit.MMOL_L, BiomarkerUnit.MEQ_L),
        relatedDietaryNutrients = listOf(MicronutrientType.POTASSIUM),
        minPlausibleCanonical = 1.5f,
        maxPlausibleCanonical = 9f,
    ),
    SODIUM(
        title = "Sodyum",
        shortTitle = "Sodyum",
        isCore = false,
        canonicalUnit = BiomarkerUnit.MMOL_L,
        supportedUnits = listOf(BiomarkerUnit.MMOL_L, BiomarkerUnit.MEQ_L),
        relatedDietaryNutrients = emptyList(),
        minPlausibleCanonical = 100f,
        maxPlausibleCanonical = 180f,
    ),
    FOLATE(
        title = "Folat (B9)",
        shortTitle = "Folat",
        isCore = false,
        canonicalUnit = BiomarkerUnit.NG_ML,
        supportedUnits = listOf(BiomarkerUnit.NG_ML, BiomarkerUnit.NMOL_L),
        relatedDietaryNutrients = listOf(MicronutrientType.FOLATE),
        minPlausibleCanonical = 0.5f,
        maxPlausibleCanonical = 100f,
    ),
    HEMOGLOBIN(
        title = "Hemoglobin",
        shortTitle = "Hemoglobin",
        isCore = false,
        canonicalUnit = BiomarkerUnit.G_DL,
        supportedUnits = listOf(BiomarkerUnit.G_DL, BiomarkerUnit.G_L),
        relatedDietaryNutrients = listOf(MicronutrientType.IRON, MicronutrientType.VITAMIN_B12, MicronutrientType.FOLATE),
        minPlausibleCanonical = 4f,
        maxPlausibleCanonical = 25f,
    );

    companion object {
        val CORE_TYPES: List<BiomarkerType> = entries.filter { it.isCore }
        val EXTENDED_TYPES: List<BiomarkerType> = entries.filter { !it.isCore }
        val BY_NAME: Map<String, BiomarkerType> = entries.associateBy { it.name }
    }
}

enum class BloodLabStatus(val label: String) {
    BELOW_REF("Referans altı"),
    IN_REF("Referans içinde"),
    ABOVE_REF("Referans üstü"),
}

enum class BloodLabRangeOption(val title: String, val months: Long?) {
    MONTHS_6("6 Ay", 6L),
    YEAR_1("1 Yıl", 12L),
    ALL("Tümü", null),
}

@Immutable
@Serializable
data class BloodLabMeasurement(
    val id: Long = 0L,
    val sessionId: Long = 0L,
    val dateIso: String,
    val biomarkerType: BiomarkerType,
    val canonicalValue: Float,
    val displayUnit: BiomarkerUnit,
    val customRefMinCanonical: Float? = null,
    val customRefMaxCanonical: Float? = null,
    val timestampMillis: Long = 0L,
)

@Serializable
enum class FastingState(val title: String) {
    UNSPECIFIED("Belirtilmedi"),
    FASTING("Açlık (8-12 sa)"),
    NON_FASTING("Tokluk");

    companion object {
        val BY_NAME: Map<String, FastingState> = entries.associateBy { it.name }
    }
}

@Immutable
@Serializable
data class BloodLabSession(
    val id: Long = 0L,
    val uid: String = "",
    val dateIso: String,
    val labName: String? = null,
    val note: String? = null,
    val createdAtMillis: Long = 0L,
    val fastingState: FastingState = FastingState.UNSPECIFIED,
)

@Immutable
@Serializable
data class BloodLabSessionWithMeasurements(
    val session: BloodLabSession,
    val measurements: List<BloodLabMeasurement>,
)

@Immutable
data class BloodLabEntryDraft(
    val biomarkerType: BiomarkerType,
    val rawValue: Float,
    val unit: BiomarkerUnit,
    val customRefMinInUnit: Float? = null,
    val customRefMaxInUnit: Float? = null,
)
