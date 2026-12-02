package com.nutra.app.domain.bloodlab

import androidx.compose.runtime.Immutable
import com.nutra.app.domain.model.BiologicalSex
import com.nutra.app.domain.model.BiomarkerType
import com.nutra.app.domain.model.BiomarkerUnit
import com.nutra.app.domain.model.BloodLabStatus
import com.nutra.app.domain.model.UserProfile
import javax.inject.Inject
import javax.inject.Singleton

@Immutable
data class BiomarkerReferenceRange(
    val minCanonical: Float,
    val maxCanonical: Float,
    val isCustomLabRange: Boolean,
)

/**
 * Standard Turkish / e-Nabız biomarker reference bands (sex/age-aware) and exact unit conversions.
 * All measurements are stored internally in [BiomarkerType.canonicalUnit] so multi-date trend charts
 * remain comparable even when labs report different units.
 */
@Singleton
class BloodLabReferencePolicy @Inject constructor() {

    fun defaultRangeCanonical(
        type: BiomarkerType,
        sex: BiologicalSex,
        age: Int,
    ): BiomarkerReferenceRange = when (type) {
        BiomarkerType.FERRITIN -> when {
            sex == BiologicalSex.MALE -> BiomarkerReferenceRange(30f, 400f, false)
            age > 50 -> BiomarkerReferenceRange(15f, 200f, false)
            else -> BiomarkerReferenceRange(15f, 150f, false)
        }

        BiomarkerType.VITAMIN_B12 -> BiomarkerReferenceRange(200f, 900f, false)

        BiomarkerType.VITAMIN_D_25OH -> BiomarkerReferenceRange(30f, 100f, false)

        BiomarkerType.MAGNESIUM -> BiomarkerReferenceRange(1.7f, 2.2f, false)

        BiomarkerType.ZINC -> BiomarkerReferenceRange(70f, 120f, false)

        BiomarkerType.SELENIUM -> BiomarkerReferenceRange(70f, 150f, false)

        BiomarkerType.SERUM_IRON -> if (sex == BiologicalSex.MALE) {
            BiomarkerReferenceRange(65f, 175f, false)
        } else {
            BiomarkerReferenceRange(50f, 170f, false)
        }

        BiomarkerType.CALCIUM -> BiomarkerReferenceRange(8.6f, 10.2f, false)

        BiomarkerType.POTASSIUM -> BiomarkerReferenceRange(3.5f, 5.1f, false)

        BiomarkerType.SODIUM -> BiomarkerReferenceRange(136f, 145f, false)

        BiomarkerType.FOLATE -> BiomarkerReferenceRange(4.0f, 20.0f, false)

        BiomarkerType.HEMOGLOBIN -> if (sex == BiologicalSex.MALE) {
            BiomarkerReferenceRange(13.5f, 17.5f, false)
        } else {
            BiomarkerReferenceRange(12.0f, 15.5f, false)
        }
    }

    fun resolveRangeCanonical(
        type: BiomarkerType,
        profile: UserProfile,
        customMinCanonical: Float?,
        customMaxCanonical: Float?,
    ): BiomarkerReferenceRange {
        val defaultRange = defaultRangeCanonical(type, profile.sex, profile.age)
        val hasCustom = customMinCanonical != null &&
            customMaxCanonical != null &&
            customMinCanonical.isFinite() &&
            customMaxCanonical.isFinite() &&
            customMinCanonical >= 0f &&
            customMaxCanonical > customMinCanonical
        return if (hasCustom) {
            BiomarkerReferenceRange(
                minCanonical = customMinCanonical,
                maxCanonical = customMaxCanonical,
                isCustomLabRange = true,
            )
        } else {
            defaultRange
        }
    }

    fun classifyStatus(
        canonicalValue: Float,
        range: BiomarkerReferenceRange,
    ): BloodLabStatus = when {
        canonicalValue < range.minCanonical -> BloodLabStatus.BELOW_REF
        canonicalValue > range.maxCanonical -> BloodLabStatus.ABOVE_REF
        else -> BloodLabStatus.IN_REF
    }

    /**
     * Converts a user-entered value in [fromUnit] into [type.canonicalUnit].
     */
    fun toCanonical(
        type: BiomarkerType,
        value: Float,
        fromUnit: BiomarkerUnit,
    ): Float {
        if (!value.isFinite()) return 0f
        if (fromUnit == type.canonicalUnit) return value
        return when (type) {
            // ng/mL == µg/L (1:1)
            BiomarkerType.FERRITIN -> when (fromUnit) {
                BiomarkerUnit.UG_L -> value
                else -> value
            }
            // pg/mL * 0.7378 = pmol/L  => pmol/L / 0.7378 = pg/mL
            BiomarkerType.VITAMIN_B12 -> when (fromUnit) {
                BiomarkerUnit.PMOL_L -> value / 0.7378f
                else -> value
            }
            // ng/mL * 2.496 = nmol/L  => nmol/L / 2.496 = ng/mL
            BiomarkerType.VITAMIN_D_25OH -> when (fromUnit) {
                BiomarkerUnit.NMOL_L -> value / 2.496f
                else -> value
            }
            // Mg: mg/dL * 0.4114 = mmol/L  => mmol/L / 0.4114 = mg/dL
            BiomarkerType.MAGNESIUM -> when (fromUnit) {
                BiomarkerUnit.MMOL_L -> value / 0.4114f
                else -> value
            }
            // Zn: µg/dL * 0.153 = µmol/L  => µmol/L / 0.153 = µg/dL
            BiomarkerType.ZINC -> when (fromUnit) {
                BiomarkerUnit.UMOL_L -> value / 0.153f
                else -> value
            }
            // Se: µg/L * 0.01266 = µmol/L => µmol/L / 0.01266 = µg/L
            BiomarkerType.SELENIUM -> when (fromUnit) {
                BiomarkerUnit.UMOL_L -> value / 0.01266f
                else -> value
            }
            // Fe: µg/dL * 0.1791 = µmol/L => µmol/L / 0.1791 = µg/dL
            BiomarkerType.SERUM_IRON -> when (fromUnit) {
                BiomarkerUnit.UMOL_L -> value / 0.1791f
                else -> value
            }
            // Ca: mg/dL * 0.2495 = mmol/L => mmol/L / 0.2495 = mg/dL
            BiomarkerType.CALCIUM -> when (fromUnit) {
                BiomarkerUnit.MMOL_L -> value / 0.2495f
                else -> value
            }
            // K & Na: mmol/L == mEq/L (1:1 for monovalent ions)
            BiomarkerType.POTASSIUM, BiomarkerType.SODIUM -> value
            // Folate: ng/mL * 2.266 = nmol/L => nmol/L / 2.266 = ng/mL
            BiomarkerType.FOLATE -> when (fromUnit) {
                BiomarkerUnit.NMOL_L -> value / 2.266f
                else -> value
            }
            // Hb: g/dL * 10 = g/L => g/L / 10 = g/dL
            BiomarkerType.HEMOGLOBIN -> when (fromUnit) {
                BiomarkerUnit.G_L -> value / 10f
                else -> value
            }
        }
    }

    /**
     * Converts a canonical value in [type.canonicalUnit] to [targetUnit] for display.
     */
    fun fromCanonical(
        type: BiomarkerType,
        canonicalValue: Float,
        targetUnit: BiomarkerUnit,
    ): Float {
        if (!canonicalValue.isFinite()) return 0f
        if (targetUnit == type.canonicalUnit) return canonicalValue
        return when (type) {
            BiomarkerType.FERRITIN -> canonicalValue
            BiomarkerType.VITAMIN_B12 -> if (targetUnit == BiomarkerUnit.PMOL_L) canonicalValue * 0.7378f else canonicalValue
            BiomarkerType.VITAMIN_D_25OH -> if (targetUnit == BiomarkerUnit.NMOL_L) canonicalValue * 2.496f else canonicalValue
            BiomarkerType.MAGNESIUM -> if (targetUnit == BiomarkerUnit.MMOL_L) canonicalValue * 0.4114f else canonicalValue
            BiomarkerType.ZINC -> if (targetUnit == BiomarkerUnit.UMOL_L) canonicalValue * 0.153f else canonicalValue
            BiomarkerType.SELENIUM -> if (targetUnit == BiomarkerUnit.UMOL_L) canonicalValue * 0.01266f else canonicalValue
            BiomarkerType.SERUM_IRON -> if (targetUnit == BiomarkerUnit.UMOL_L) canonicalValue * 0.1791f else canonicalValue
            BiomarkerType.CALCIUM -> if (targetUnit == BiomarkerUnit.MMOL_L) canonicalValue * 0.2495f else canonicalValue
            BiomarkerType.POTASSIUM, BiomarkerType.SODIUM -> canonicalValue
            BiomarkerType.FOLATE -> if (targetUnit == BiomarkerUnit.NMOL_L) canonicalValue * 2.266f else canonicalValue
            BiomarkerType.HEMOGLOBIN -> if (targetUnit == BiomarkerUnit.G_L) canonicalValue * 10f else canonicalValue
        }
    }
}
