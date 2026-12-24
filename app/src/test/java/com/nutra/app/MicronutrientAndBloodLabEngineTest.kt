package com.nutra.app

import com.nutra.app.core.database.MealLogFoodMicroRow
import com.nutra.app.domain.bloodlab.BloodLabAnalyticsEngine
import com.nutra.app.domain.bloodlab.BloodLabReferencePolicy
import com.nutra.app.domain.intelligence.FoodCulinaryClassifier
import com.nutra.app.domain.intelligence.MealRecommendationEngine
import com.nutra.app.domain.intelligence.NutrientSignalStatus
import com.nutra.app.domain.intelligence.PortionOptimizer
import com.nutra.app.domain.intelligence.UserEatingProfileLearner
import com.nutra.app.domain.micronutrient.MicronutrientAnalyticsEngine
import com.nutra.app.domain.micronutrient.MicronutrientIntakeStatus
import com.nutra.app.domain.micronutrient.MicronutrientReferencePolicy
import com.nutra.app.domain.model.BiologicalSex
import com.nutra.app.domain.model.BiomarkerType
import com.nutra.app.domain.model.BiomarkerUnit
import com.nutra.app.domain.model.BloodLabMeasurement
import com.nutra.app.domain.model.BloodLabRangeOption
import com.nutra.app.domain.model.BloodLabSession
import com.nutra.app.domain.model.BloodLabSessionWithMeasurements
import com.nutra.app.domain.model.BloodLabStatus
import com.nutra.app.domain.model.DailyNutritionSummary
import com.nutra.app.domain.model.DietaryProfile
import com.nutra.app.domain.model.FoodCategory
import com.nutra.app.domain.model.FoodItem
import com.nutra.app.domain.model.MacroGoals
import com.nutra.app.domain.model.MealLogItem
import com.nutra.app.domain.model.MealSummary
import com.nutra.app.domain.model.MealType
import com.nutra.app.domain.model.MicronutrientType
import com.nutra.app.domain.model.SupplementLogEntry
import com.nutra.app.domain.model.SupplementNutrientAmount
import com.nutra.app.domain.model.UserProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class MicronutrientAndBloodLabEngineTest {

    private val refPolicy = MicronutrientReferencePolicy()
    private val microEngine = MicronutrientAnalyticsEngine(refPolicy)
    private val labRefPolicy = BloodLabReferencePolicy()
    private val labEngine = BloodLabAnalyticsEngine(labRefPolicy)

    @Test
    fun referencePolicy_computesSexAgeDefaultsAndAppliesCustomOverrides() {
        val femaleAdult = UserProfile(sex = BiologicalSex.FEMALE, age = 28, goals = MacroGoals(calories = 2000))
        val maleAdult = UserProfile(sex = BiologicalSex.MALE, age = 35, goals = MacroGoals(calories = 2500))

        assertEquals(18f, refPolicy.defaultTargetFor(MicronutrientType.IRON, femaleAdult), 0.01f)
        assertEquals(8f, refPolicy.defaultTargetFor(MicronutrientType.IRON, maleAdult), 0.01f)
        assertEquals(310f, refPolicy.defaultTargetFor(MicronutrientType.MAGNESIUM, femaleAdult), 0.01f)
        assertEquals(420f, refPolicy.defaultTargetFor(MicronutrientType.MAGNESIUM, maleAdult), 0.01f)
        assertEquals(8f, refPolicy.defaultTargetFor(MicronutrientType.ZINC, femaleAdult), 0.01f)
        assertEquals(11f, refPolicy.defaultTargetFor(MicronutrientType.ZINC, maleAdult), 0.01f)
        assertEquals(2.4f, refPolicy.defaultTargetFor(MicronutrientType.VITAMIN_B12, maleAdult), 0.01f)

        val customized = maleAdult.copy(
            micronutrientGoalOverrides = mapOf(MicronutrientType.SODIUM to 1500f),
        )
        val resolvedSodium = refPolicy.resolveTarget(MicronutrientType.SODIUM, customized)
        assertEquals(1500f, resolvedSodium.effectiveTarget, 0.01f)
        assertEquals(2300f, resolvedSodium.defaultTarget, 0.01f)
        assertTrue(resolvedSodium.isCustomized)
        assertTrue(resolvedSodium.isUpperLimit)
    }

    @Test
    fun micronutrientEngine_neverTreatsMissingAsZeroAndSeparatesFoodAndSupplements() {
        val profile = UserProfile(sex = BiologicalSex.MALE, age = 32, goals = MacroGoals(calories = 2200))

        // Day 1: 800 kcal branded food with NO micro data (except salt) + 200 kcal generic food -> 20% micro coverage (< 60%)
        val lowCoverageRows = listOf(
            MealLogFoodMicroRow(
                dateIso = "2026-12-01",
                foodId = 1L,
                foodName = "Paketli Atıştırmalık",
                calories = 800,
                totalGrams = 200f,
                fiberPer100g = null,
                saltPer100g = 1.5f,
                sodiumMgPer100g = null,
                potassiumMgPer100g = null,
                calciumMgPer100g = null,
                ironMgPer100g = null,
                vitaminCMgPer100g = null,
                magnesiumMgPer100g = null,
                zincMgPer100g = null,
                vitaminB12McgPer100g = null,
            ),
            MealLogFoodMicroRow(
                dateIso = "2026-12-01",
                foodId = 2L,
                foodName = "Ispanak Yemeği",
                calories = 200,
                totalGrams = 200f,
                fiberPer100g = 2.4f,
                saltPer100g = null,
                sodiumMgPer100g = 168f,
                potassiumMgPer100g = 524f,
                calciumMgPer100g = 99f,
                ironMgPer100g = 3.17f,
                vitaminCMgPer100g = 41.4f,
                magnesiumMgPer100g = 65f,
                zincMgPer100g = 0.55f,
                vitaminB12McgPer100g = 0f,
            ),
        )
        val suppLogs = listOf(
            SupplementLogEntry(
                id = 1L,
                dateIso = "2026-12-01",
                definitionId = 10L,
                definitionUid = "SUPP_ZMA",
                supplementName = "ZMA + D3",
                nutrients = listOf(
                    SupplementNutrientAmount(MicronutrientType.MAGNESIUM, 200f),
                    SupplementNutrientAmount(MicronutrientType.ZINC, 15f),
                    SupplementNutrientAmount(MicronutrientType.VITAMIN_D, 2000f),
                ),
            ),
        )

        val result = microEngine.analyze(
            mealRows = lowCoverageRows,
            supplementLogs = suppLogs,
            profile = profile,
            rangeDays = 7,
        )

        assertTrue("Overall coverage should be < 60%", result.isOverallLowConfidence)
        assertEquals(0.20f, result.overallCoverageRatio, 0.01f)

        // Sodium derived from salt (1.5g * 393.4 * 2 = 1180.2) + 336 = 1516.2 -> 100% coverage!
        val sodium = result.dietaryItems.first { it.type == MicronutrientType.SODIUM }
        assertEquals(1.0f, sodium.coverageRatio, 0.01f)
        assertFalse(sodium.isLowConfidence)
        assertEquals(1516.2f, sodium.dailyAvgFromFood, 1.0f)

        // Magnesium: 130 mg from food + 200 mg from supplement = 330 mg total
        val mg = result.dietaryItems.first { it.type == MicronutrientType.MAGNESIUM }
        assertEquals(130f, mg.dailyAvgFromFood, 0.5f)
        assertEquals(200f, mg.dailyAvgFromSupplements, 0.5f)
        assertEquals(330f, mg.dailyAvgTotal, 0.5f)
        assertEquals("Ispanak Yemeği", mg.topContributors.first().foodName)

        // Vitamin C has 20% coverage and no supplement -> LOW_CONFIDENCE (not false LOW!)
        val vitC = result.dietaryItems.first { it.type == MicronutrientType.VITAMIN_C }
        assertEquals(MicronutrientIntakeStatus.LOW_CONFIDENCE, vitC.status)

        // Vitamin D appears cleanly in supplementOnlyItems
        val vitD = result.supplementOnlyItems.firstOrNull { it.type == MicronutrientType.VITAMIN_D }
        assertNotNull(vitD)
        assertEquals(2000f, vitD!!.dailyAvgFromSupplements, 0.1f)
    }

    @Test
    fun bloodLabEngine_unitConversionsCustomReferenceAnd6MonthSoftFocusWindow() {
        val today = LocalDate.of(2026, 12, 2)
        val female = UserProfile(sex = BiologicalSex.FEMALE, age = 28)

        // Unit round-trip precision
        val dCanon = labRefPolicy.toCanonical(BiomarkerType.VITAMIN_D_25OH, 74.88f, BiomarkerUnit.NMOL_L)
        assertEquals(30f, dCanon, 0.1f)
        assertEquals(74.88f, labRefPolicy.fromCanonical(BiomarkerType.VITAMIN_D_25OH, dCanon, BiomarkerUnit.NMOL_L), 0.1f)

        val b12Canon = labRefPolicy.toCanonical(BiomarkerType.VITAMIN_B12, 221.34f, BiomarkerUnit.PMOL_L)
        assertEquals(300f, b12Canon, 0.2f)

        // Session 1: 30 days ago, Ferritin = 11 ng/mL (below female default 15-150) -> triggers IRON & VITAMIN_C soft focus
        // Session 2: 250 days ago (> 180d), B12 = 150 pg/mL (below 200-900) -> expired, must NOT trigger soft focus!
        val sessions = listOf(
            BloodLabSessionWithMeasurements(
                session = BloodLabSession(id = 1L, uid = "s1", dateIso = today.minusDays(30).toString()),
                measurements = listOf(
                    BloodLabMeasurement(
                        id = 11L,
                        sessionId = 1L,
                        dateIso = today.minusDays(30).toString(),
                        biomarkerType = BiomarkerType.FERRITIN,
                        canonicalValue = 11f,
                        displayUnit = BiomarkerUnit.NG_ML,
                    ),
                ),
            ),
            BloodLabSessionWithMeasurements(
                session = BloodLabSession(id = 2L, uid = "s2", dateIso = today.minusDays(250).toString()),
                measurements = listOf(
                    BloodLabMeasurement(
                        id = 21L,
                        sessionId = 2L,
                        dateIso = today.minusDays(250).toString(),
                        biomarkerType = BiomarkerType.VITAMIN_B12,
                        canonicalValue = 150f,
                        displayUnit = BiomarkerUnit.PG_ML,
                        customRefMinCanonical = 180f,
                        customRefMaxCanonical = 900f,
                    ),
                ),
            ),
        )

        val analysis = labEngine.analyze(sessions, female, BloodLabRangeOption.YEAR_1, today)
        assertEquals(BloodLabStatus.BELOW_REF, analysis.summariesByType.getValue(BiomarkerType.FERRITIN).latestPoint!!.status)
        assertTrue(analysis.summariesByType.getValue(BiomarkerType.VITAMIN_B12).activeReferenceRangeCanonical.isCustomLabRange)
        assertEquals(180f, analysis.summariesByType.getValue(BiomarkerType.VITAMIN_B12).activeReferenceRangeCanonical.minCanonical, 0.1f)

        // Soft focus: Ferritin (30d ago) activates IRON + VITAMIN_C; stale B12 (250d ago) does NOT
        assertEquals(BiomarkerType.FERRITIN, analysis.softFocusHints[MicronutrientType.IRON]?.sourceBiomarker)
        assertEquals(BiomarkerType.FERRITIN, analysis.softFocusHints[MicronutrientType.VITAMIN_C]?.sourceBiomarker)
        assertNull(analysis.softFocusHints[MicronutrientType.VITAMIN_B12])
    }

    @Test
    fun intelligenceLearnerAndEngine_respectSupplementsAndClinicalGuardrailForNewMicros() {
        val today = LocalDate.of(2026, 12, 2)
        val lowMicroFood = FoodItem(
            id = 9001L,
            name = "Sade Pilav",
            subtitle = "Test",
            category = FoodCategory.GRAINS_BAKERY,
            caloriesPer100g = 350,
            proteinPer100g = 7f,
            carbsPer100g = 76f,
            fatPer100g = 1f,
            defaultUnitLabel = "1 Porsiyon",
            defaultUnitGrams = 150f,
            fiberPer100g = 1f,
            sodiumMgPer100g = 100f,
            calciumMgPer100g = 10f,
            potassiumMgPer100g = 80f,
            ironMgPer100g = 0.5f,
            vitaminCMgPer100g = 0f,
            magnesiumMgPer100g = 10f,
            zincMgPer100g = 0.4f,
            vitaminB12McgPer100g = 0f,
        )
        val classifier = FoodCulinaryClassifier()
        val learner = UserEatingProfileLearner(refPolicy)
        val classified = classifier.classifyCatalog(listOf(lowMicroFood))

        val logs = (1..3).map { d ->
            MealLogItem(
                id = d.toLong(),
                dateIso = today.minusDays(d.toLong()).toString(),
                mealType = MealType.LUNCH,
                foodId = lowMicroFood.id,
                foodName = lowMicroFood.name,
                unitLabel = "1 Porsiyon",
                multiplier = 1f,
                totalGrams = 300f,
                calories = 1050,
                proteinGrams = 21f,
                carbsGrams = 228f,
                fatGrams = 3f,
                timestampMillis = d * 1000L,
            )
        }

        // Without supplements: Magnesium & B12 are LOW_RECORDED
        val profileNoSupp = learner.learn(UserProfile(), classified, logs, emptyList(), today)
        assertEquals(
            NutrientSignalStatus.LOW_RECORDED,
            profileNoSupp.micronutrientSignals.first { it.type == MicronutrientType.MAGNESIUM }.status,
        )
        assertEquals(
            NutrientSignalStatus.LOW_RECORDED,
            profileNoSupp.micronutrientSignals.first { it.type == MicronutrientType.VITAMIN_B12 }.status,
        )

        // With daily Magnesium 400mg supplement: Magnesium becomes ADEQUATE
        val suppLogs = (1..3).map { d ->
            SupplementLogEntry(
                id = d.toLong(),
                dateIso = today.minusDays(d.toLong()).toString(),
                definitionId = 1L,
                supplementName = "Magnezyum",
                nutrients = listOf(SupplementNutrientAmount(MicronutrientType.MAGNESIUM, 400f)),
            )
        }
        val profileWithSupp = learner.learn(UserProfile(), classified, logs, emptyList(), today, suppLogs)
        assertEquals(
            NutrientSignalStatus.ADEQUATE,
            profileWithSupp.micronutrientSignals.first { it.type == MicronutrientType.MAGNESIUM }.status,
        )

        // With specialHealthGuardrail active: micronutrient prioritization stays enabled (only calorie deficit is blocked)
        val engine = MealRecommendationEngine(classifier, learner, PortionOptimizer())
        val guardrailProfile = UserProfile(dietaryProfile = DietaryProfile(specialHealthGuardrail = true))
        val summary = DailyNutritionSummary(
            dateIso = today.toString(),
            goals = guardrailProfile.goals,
            meals = MealType.entries.map { MealSummary(it, emptyList()) },
            waterMl = 0,
        )
        val report = engine.generateRecommendations(
            profile = guardrailProfile,
            dailySummary = summary,
            mealType = MealType.LUNCH,
            catalogFoods = TestCatalogFixtures.indexedFoods + lowMicroFood,
            historicalLogs = logs,
            today = today,
        )
        assertNotNull("Micronutrient priority note must stay active under specialHealthGuardrail", report.prioritizedMicronutrientNote)
    }
}
