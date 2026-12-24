package com.nutra.app

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nutra.app.core.database.NutraDatabase
import com.nutra.app.core.datastore.UserPreferencesDataStore
import com.nutra.app.domain.metabolism.AdaptiveMetabolismEngine
import com.nutra.app.domain.metabolism.DailyIntakeObservation
import com.nutra.app.domain.metabolism.KalmanTdeeEstimator
import com.nutra.app.domain.model.ActivityLevel
import com.nutra.app.domain.model.AppResult
import com.nutra.app.domain.model.BiologicalSex
import com.nutra.app.domain.model.BiomarkerType
import com.nutra.app.domain.model.BiomarkerUnit
import com.nutra.app.domain.model.BloodLabEntryDraft
import com.nutra.app.domain.model.FastingState
import com.nutra.app.domain.model.GoalType
import com.nutra.app.domain.model.MacroGoals
import com.nutra.app.domain.model.MealType
import com.nutra.app.domain.model.MetabolismSnapshotRecord
import com.nutra.app.domain.model.MicronutrientType
import com.nutra.app.domain.model.SavedMealTemplate
import com.nutra.app.domain.model.SavedMealTemplateItem
import com.nutra.app.domain.model.SupplementNutrientAmount
import com.nutra.app.domain.model.UserProfile
import com.nutra.app.domain.model.WeightEntry
import com.nutra.app.domain.repository.NutritionRepository
import com.nutra.app.domain.usecase.NutritionCalculatorUseCase
import com.nutra.app.domain.usecase.WeightTrendCalculator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.UUID
import kotlin.math.abs

/**
 * 8-scenario physiological backtest benchmark verifying the 2D Daily State-Space Kalman TDEE
 * estimator, smooth Forbes density, linear Huber gating, hydration covariates, OMAD handling,
 * warm-start continuity, normalized plateau diagnostics, unified WeightTrendCalculator,
 * What-If simulator, and Room v9 backup round-trips.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
class MetabolismBacktestBenchmarkTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val calculator = NutritionCalculatorUseCase()
    private val engine = AdaptiveMetabolismEngine(calculator)
    private val today = LocalDate.of(2026, 12, 20)

    private lateinit var app: Application
    private lateinit var database: NutraDatabase
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var preferences: UserPreferencesDataStore
    private lateinit var repository: NutritionRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        app = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(app, NutraDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dataStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val prefsFile = File(tempFolder.newFolder("bt_ds_${UUID.randomUUID()}"), "nutra_bt.preferences_pb")
        val backing = PreferenceDataStoreFactory.create(scope = dataStoreScope) { prefsFile }
        preferences = UserPreferencesDataStore(app, backing)
        repository = NutritionRepository(app, database, database.nutraDao(), preferences)
    }

    @After
    fun tearDown() {
        database.close()
        dataStoreScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun scenario1_steady500KcalDeficit_eliminatesOldEmaLagBias() {
        val profile = UserProfile(
            sex = BiologicalSex.MALE,
            age = 30,
            heightCm = 178,
            currentWeightKg = 80f,
            targetWeightKg = 74f,
            activityLevel = ActivityLevel.MODERATE,
            goalType = GoalType.LOSE_WEIGHT,
            goals = MacroGoals(calories = 2000, proteinGrams = 160, carbsGrams = 200, fatGrams = 62),
        )
        // True TDEE = 2500 kcal, intake = 2000 kcal => -500 kcal/day deficit
        val trueTdee = 2500.0
        val intake = 2000
        val startDate = today.minusDays(28)
        val weights = ArrayList<WeightEntry>()
        val intakes = ArrayList<DailyIntakeObservation>()
        var w = 82.0
        for (day in 0..28) {
            val d = startDate.plusDays(day.toLong())
            weights.add(WeightEntry(day + 1L, d.toString(), w.toFloat(), 1000L + day))
            if (day < 28) {
                intakes.add(DailyIntakeObservation(d.toString(), intake, 160f, 200f, 62f, 3, 7, sodiumMg = 2100f))
                val rho = KalmanTdeeEstimator.smoothTissueEnergyDensity(
                    profile.sex, profile.age, profile.heightCm, w.toFloat(), intake - trueTdee,
                )
                w += (intake - trueTdee) / rho
            }
        }
        val res = engine.analyze(profile, intakes, weights, today = today)
        val error = abs(res.estimatedTdeeKcal - trueTdee)
        assertTrue("2D Kalman steady-deficit error must be < 120 kcal (got $error, est=${res.estimatedTdeeKcal})", error < 120.0)
        assertTrue(res.isAdaptiveCalibrated)
    }

    @Test
    fun scenario2_cleanMuscleGainSurplus_convergesAccuratelyAndProjectsUpward() {
        val profile = UserProfile(
            sex = BiologicalSex.MALE,
            age = 26,
            heightCm = 180,
            currentWeightKg = 72f,
            targetWeightKg = 78f,
            activityLevel = ActivityLevel.MODERATE,
            goalType = GoalType.GAIN_MUSCLE,
            goals = MacroGoals(calories = 2900, proteinGrams = 165, carbsGrams = 370, fatGrams = 82),
        )
        val trueTdee = 2600.0
        val intake = 2900
        val startDate = today.minusDays(35)
        val weights = ArrayList<WeightEntry>()
        val intakes = ArrayList<DailyIntakeObservation>()
        var w = 70.6
        for (day in 0..35) {
            val d = startDate.plusDays(day.toLong())
            if (day % 2 == 0 || day == 35) {
                weights.add(WeightEntry(day + 1L, d.toString(), w.toFloat(), 1000L + day))
            }
            if (day < 35) {
                intakes.add(DailyIntakeObservation(d.toString(), intake, 165f, 370f, 82f, 3, 8, sodiumMg = 2300f))
                val rho = KalmanTdeeEstimator.smoothTissueEnergyDensity(
                    profile.sex, profile.age, profile.heightCm, w.toFloat(), intake - trueTdee,
                )
                w += (intake - trueTdee) / rho
            }
        }
        val res = engine.analyze(profile, intakes, weights, today = today)
        assertTrue("Surplus TDEE should stay close to 2600 (got ${res.estimatedTdeeKcal})", abs(res.estimatedTdeeKcal - trueTdee) < 160.0)
        assertTrue(res.projectionCurve.last().expectedKg > res.projectionCurve.first().expectedKg + 0.5f)
    }

    @Test
    fun scenario3_suddenPlus500KcalActivityShift_adaptsWithLinearHuber() {
        val profile = UserProfile(
            sex = BiologicalSex.MALE,
            age = 29,
            heightCm = 178,
            currentWeightKg = 78f,
            targetWeightKg = 74f,
            activityLevel = ActivityLevel.MODERATE,
            goalType = GoalType.LOSE_WEIGHT,
            goals = MacroGoals(calories = 2400, proteinGrams = 165, carbsGrams = 260, fatGrams = 75),
        )
        val startDate = today.minusDays(56)
        val weights = ArrayList<WeightEntry>()
        val intakes = ArrayList<DailyIntakeObservation>()
        var w = 79.5
        val intake = 2400
        for (day in 0..56) {
            val d = startDate.plusDays(day.toLong())
            val trueTdee = if (day < 28) 2500.0 else 3000.0
            weights.add(WeightEntry(day + 1L, d.toString(), w.toFloat(), 1000L + day))
            if (day < 56) {
                intakes.add(DailyIntakeObservation(d.toString(), intake, 165f, 260f, 75f, 3, 7, sodiumMg = 2200f))
                val rho = KalmanTdeeEstimator.smoothTissueEnergyDensity(
                    profile.sex, profile.age, profile.heightCm, w.toFloat(), intake - trueTdee,
                )
                w += (intake - trueTdee) / rho
            }
        }
        val res = engine.analyze(profile, intakes, weights, today = today)
        assertTrue(
            "Linear Huber gating must adapt upward toward 3000 kcal after +500 kcal shift (got ${res.estimatedTdeeKcal})",
            res.estimatedTdeeKcal >= 2780,
        )
    }

    @Test
    fun scenario4_omadUser_countsLargeSingleMealAsCompleteAndCalibrates() {
        val profile = UserProfile(
            sex = BiologicalSex.MALE,
            age = 31,
            heightCm = 178,
            currentWeightKg = 78f,
            targetWeightKg = 73f,
            activityLevel = ActivityLevel.MODERATE,
            goalType = GoalType.LOSE_WEIGHT,
            goals = MacroGoals(calories = 1900, proteinGrams = 150, carbsGrams = 180, fatGrams = 62),
        )
        val intakes = (1..28).map { daysAgo ->
            DailyIntakeObservation(
                dateIso = today.minusDays(daysAgo.toLong()).toString(),
                calories = 1850,
                proteinGrams = 150f,
                carbsGrams = 175f,
                fatGrams = 60f,
                mealTypeCount = 1,
                itemCount = 5,
            )
        }
        val weights = (28 downTo 0 step 2).mapIndexed { i, daysAgo ->
            WeightEntry(i + 1L, today.minusDays(daysAgo.toLong()).toString(), 80.0f - (28 - daysAgo) * (0.5f / 7f), 1000L + i)
        }
        val res = engine.analyze(profile, intakes, weights, today = today)
        assertTrue("OMAD days must be accepted as COMPLETE (>= 24), got ${res.dataQuality.completeIntakeDaysLast28}", res.dataQuality.completeIntakeDaysLast28 >= 24)
        assertEquals(0, res.dataQuality.suspectedIncompleteDaysLast28)
        assertTrue(res.isAdaptiveCalibrated)
    }

    @Test
    fun scenario5_weekendMnarUnloggedDays_doesNotCollapseTdee() {
        val profile = UserProfile(
            sex = BiologicalSex.MALE,
            age = 29,
            heightCm = 178,
            currentWeightKg = 80f,
            targetWeightKg = 74f,
            activityLevel = ActivityLevel.MODERATE,
            goalType = GoalType.LOSE_WEIGHT,
            goals = MacroGoals(calories = 2100, proteinGrams = 160, carbsGrams = 210, fatGrams = 65),
        )
        val startDate = today.minusDays(28)
        val intakes = ArrayList<DailyIntakeObservation>()
        val weights = ArrayList<WeightEntry>()
        for (day in 0..28) {
            val d = startDate.plusDays(day.toLong())
            weights.add(WeightEntry(day + 1L, d.toString(), 80.0f, 1000L + day))
            if (day < 28 && d.dayOfWeek != DayOfWeek.SATURDAY && d.dayOfWeek != DayOfWeek.SUNDAY) {
                intakes.add(DailyIntakeObservation(d.toString(), 1900, 150f, 190f, 60f, 3, 7))
            }
        }
        val res = engine.analyze(profile, intakes, weights, today = today)
        assertNotNull(res.weekdayAvgIntakeKcal)
        assertNull("Unlogged weekends should leave weekendAvgIntakeKcal null", res.weekendAvgIntakeKcal)
        assertTrue("MNAR weekend uncertainty should prevent TDEE collapsing to 1900 (got ${res.estimatedTdeeKcal})", res.estimatedTdeeKcal >= 2050)
    }

    @Test
    fun scenario6_highSodiumHighCarbWaterSpike_dampenedByCovariatesAndHuber() {
        val profile = UserProfile(
            sex = BiologicalSex.MALE,
            age = 30,
            heightCm = 178,
            currentWeightKg = 78f,
            targetWeightKg = 73f,
            activityLevel = ActivityLevel.MODERATE,
            goalType = GoalType.LOSE_WEIGHT,
            goals = MacroGoals(calories = 2200, proteinGrams = 160, carbsGrams = 220, fatGrams = 68),
        )
        val intakes = (1..28).map { daysAgo ->
            val isCheatSaltDay = daysAgo == 3
            DailyIntakeObservation(
                dateIso = today.minusDays(daysAgo.toLong()).toString(),
                calories = if (isCheatSaltDay) 2500 else 2200,
                proteinGrams = 160f,
                carbsGrams = if (isCheatSaltDay) 400f else 220f,
                fatGrams = 68f,
                mealTypeCount = 3,
                itemCount = 7,
                sodiumMg = if (isCheatSaltDay) 5400f else 2000f,
            )
        }
        val cleanWeights = (28 downTo 0 step 2).mapIndexed { i, daysAgo ->
            WeightEntry(i + 1L, today.minusDays(daysAgo.toLong()).toString(), 79.4f - (28 - daysAgo) * (0.35f / 7f), 1000L + i)
        }
        val spikedWeights = cleanWeights + WeightEntry(99L, today.minusDays(2).toString(), 79.4f - 26 * (0.35f / 7f) + 1.2f, 9999L)

        val cleanRes = engine.analyze(profile, intakes, cleanWeights, today = today)
        val spikedRes = engine.analyze(profile, intakes, spikedWeights, today = today)
        assertTrue(
            "Single high-Na/high-carb water spike must shift TDEE minimally (< 150 kcal), diff=${abs(spikedRes.estimatedTdeeKcal - cleanRes.estimatedTdeeKcal)}",
            abs(spikedRes.estimatedTdeeKcal - cleanRes.estimatedTdeeKcal) < 150,
        )
    }

    @Test
    fun scenario7_longGapAndWarmStartHandoff_preservesContinuity() {
        val profile = UserProfile(
            sex = BiologicalSex.MALE,
            age = 30,
            heightCm = 178,
            currentWeightKg = 78f,
            targetWeightKg = 72f,
            activityLevel = ActivityLevel.MODERATE,
            goalType = GoalType.LOSE_WEIGHT,
        )
        val intakes = (1..28).map { daysAgo ->
            DailyIntakeObservation(today.minusDays(daysAgo.toLong()).toString(), 2200, 160f, 220f, 68f, 3, 7)
        }
        val weights = (28 downTo 0 step 2).mapIndexed { i, daysAgo ->
            WeightEntry(i + 1L, today.minusDays(daysAgo.toLong()).toString(), 79.6f - (28 - daysAgo) * (0.4f / 7f), 1000L + i)
        }
        val firstRun = engine.analyze(profile, intakes, weights, today = today)
        assertNotNull("2D Kalman must emit serialized warmStartStateJson", firstRun.warmStartStateJson)

        val snapshot = MetabolismSnapshotRecord(
            dateIso = firstRun.analysisDateIso,
            estimatedTdeeKcal = firstRun.estimatedTdeeKcal,
            uncertaintyKcal = firstRun.uncertaintyKcal,
            priorTdeeKcal = firstRun.priorTdeeKcal,
            trendWeightKg = firstRun.currentTrendWeightKg,
            confidenceScore = firstRun.confidenceScore,
            qualityLevel = firstRun.dataQuality.level.name,
            updatedAtMillis = 1000L,
            kalmanStateJson = firstRun.warmStartStateJson,
        )
        val nextToday = today.plusDays(14)
        val nextWeights = listOf(
            WeightEntry(201L, nextToday.minusDays(10).toString(), 77.8f, 2000L),
            WeightEntry(202L, nextToday.minusDays(5).toString(), 77.5f, 3000L),
            WeightEntry(203L, nextToday.toString(), 77.2f, 4000L),
        )
        val nextIntakes = (1..14).map { daysAgo ->
            DailyIntakeObservation(nextToday.minusDays(daysAgo.toLong()).toString(), 2200, 160f, 220f, 68f, 3, 7)
        }
        val warmRes = engine.analyze(profile, nextIntakes, nextWeights, today = nextToday, warmStartSnapshot = snapshot)
        assertTrue(
            "Warm-start handoff must remain smooth (< 220 kcal jump from prior snapshot), got ${warmRes.estimatedTdeeKcal} vs ${firstRun.estimatedTdeeKcal}",
            abs(warmRes.estimatedTdeeKcal - firstRun.estimatedTdeeKcal) < 220,
        )
    }

    @Test
    fun scenario8_plateauNormalization_whatIf_unifiedTrend_alreadyAtTarget_andRoomV9Backup() = runBlocking {
        // 1. Plateau factor scores sum to 100% (1.0) & actionSuggestion populated
        val profile = UserProfile(
            sex = BiologicalSex.MALE,
            age = 30,
            heightCm = 178,
            currentWeightKg = 80f,
            targetWeightKg = 72f,
            activityLevel = ActivityLevel.MODERATE,
            goalType = GoalType.LOSE_WEIGHT,
            goals = MacroGoals(calories = 2100, proteinGrams = 160, carbsGrams = 210, fatGrams = 65),
        )
        val cleanIntakes = (1..28).map { d -> DailyIntakeObservation(today.minusDays(d.toLong()).toString(), 2100, 160f, 210f, 65f, 3, 8) }
        val flatWeights = (28 downTo 0 step 2).mapIndexed { i, d -> WeightEntry(i + 1L, today.minusDays(d.toLong()).toString(), 80.0f, 1000L + i) }
        val plateauRes = engine.analyze(profile, cleanIntakes, flatWeights, today = today)
        assertTrue(plateauRes.plateauAssessment.isStalled)
        val factorSum = plateauRes.plateauAssessment.factors.sumOf { it.likelihoodScore.toDouble() }
        assertEquals("Normalized plateau factor likelihoods must sum to 1.0", 1.0, factorSum, 0.02)
        assertNotNull(plateauRes.plateauAssessment.actionSuggestion)

        // 2. What-If simulation produces lower final weight at lower calories
        val (lowerCurve, _) = engine.simulateWhatIfProjection(profile, plateauRes, customDailyCalories = 1800, today = today)
        val (higherCurve, _) = engine.simulateWhatIfProjection(profile, plateauRes, customDailyCalories = 2300, today = today)
        assertTrue(lowerCurve.last().expectedKg < higherCurve.last().expectedKg - 1.0f)

        // 3. Smooth Forbes continuity at dE = 0 (no 723-1364 kcal/kg jump discontinuity)
        val rhoBelow = KalmanTdeeEstimator.smoothTissueEnergyDensity(BiologicalSex.MALE, 30, 178, 78f, -1.0)
        val rhoAbove = KalmanTdeeEstimator.smoothTissueEnergyDensity(BiologicalSex.MALE, 30, 178, 78f, +1.0)
        assertTrue("Smooth Forbes transition must eliminate dE=0 jump (diff=${abs(rhoAbove - rhoBelow)})", abs(rhoAbove - rhoBelow) < 30.0)

        // 4. Unified WeightTrendCalculator rejects future dates & typo outliers
        val trendCalc = WeightTrendCalculator()
        val trend = trendCalc.calculateTrend(
            entries = listOf(
                WeightEntry(1L, today.minusDays(4).toString(), 80.0f, 100L),
                WeightEntry(2L, today.minusDays(3).toString(), 95.0f, 200L), // Typo outlier
                WeightEntry(3L, today.minusDays(2).toString(), 79.8f, 300L),
                WeightEntry(4L, today.minusDays(1).toString(), 79.6f, 400L),
                WeightEntry(5L, today.plusDays(3).toString(), 75.0f, 500L), // Future date
            ),
            today = today,
        )
        assertEquals(3, trend.size)

        // 5. alreadyAtTarget proposes maintenance transition instead of further deficit
        val atTargetProfile = profile.copy(currentWeightKg = 72.0f, targetWeightKg = 72.0f, goals = MacroGoals(calories = 1800, proteinGrams = 150, carbsGrams = 180, fatGrams = 55))
        val atTargetWeights = (28 downTo 0 step 2).mapIndexed { i, d -> WeightEntry(i + 1L, today.minusDays(d.toLong()).toString(), 72.0f, 1000L + i) }
        val atTargetIntakes = (1..28).map { d -> DailyIntakeObservation(today.minusDays(d.toLong()).toString(), 2100, 150f, 210f, 65f, 3, 7) }
        val atTargetRes = engine.analyze(atTargetProfile, atTargetIntakes, atTargetWeights, today = today)
        assertNotNull("Reached target should propose maintenance transition", atTargetRes.calorieProposal)
        assertTrue(atTargetRes.calorieProposal!!.title.contains("koruma", ignoreCase = true))

        // 6. Room v9 entities + backup round-trip (metabolismSnapshots, savedMealTemplates, fastingState, doseCount)
        preferences.saveOnboardingProfile(UserProfile(onboardingCompleted = true))
        repository.saveMetabolismSnapshots(
            listOf(
                MetabolismSnapshotRecord(
                    dateIso = today.toString(),
                    estimatedTdeeKcal = 2450,
                    uncertaintyKcal = 120,
                    priorTdeeKcal = 2500,
                    trendWeightKg = 78.2f,
                    confidenceScore = 76,
                    qualityLevel = "HIGH",
                    updatedAtMillis = 1234L,
                    kalmanStateJson = plateauRes.warmStartStateJson,
                ),
            ),
        )
        repository.saveMealTemplate(
            SavedMealTemplate(
                name = "Sabah Klasik",
                defaultMealType = MealType.BREAKFAST,
                items = listOf(
                    SavedMealTemplateItem(
                        foodName = "Haşlanmış Yumurta",
                        unitLabel = "1 Adet",
                        multiplier = 2f,
                        totalGrams = 100f,
                        calories = 155,
                        proteinGrams = 12.6f,
                        carbsGrams = 1.1f,
                        fatGrams = 10.6f,
                    ),
                ),
            ),
        )
        repository.saveBloodLabSession(
            dateIso = today.toString(),
            labName = "e-Nabız",
            note = null,
            entries = listOf(BloodLabEntryDraft(BiomarkerType.FERRITIN, 42f, BiomarkerUnit.NG_ML)),
            fastingState = FastingState.FASTING,
        )
        val suppId = repository.saveSupplementDefinition("Çinko", listOf(SupplementNutrientAmount(MicronutrientType.ZINC, 15f)))
        val def = database.nutraDao().findSupplementDefinitionById(suppId)!!.toDomain()
        repository.toggleSupplementTaken(today.toString(), def)

        val baos = ByteArrayOutputStream()
        assertTrue(repository.exportBackupToStream(baos, includeBloodLabs = true) is AppResult.Success)
        val inspected = (repository.inspectBackupStream(ByteArrayInputStream(baos.toByteArray())) as AppResult.Success).data
        assertTrue(repository.importBackupPayload(inspected.payload) is AppResult.Success)

        assertEquals(1, database.nutraDao().getAllMetabolismSnapshotsSnapshot().size)
        assertNotNull(database.nutraDao().getAllMetabolismSnapshotsSnapshot().first().kalmanStateJson)
        assertEquals(1, database.nutraDao().getAllSavedMealTemplatesSnapshot().size)
        assertEquals("FASTING", database.nutraDao().getAllBloodLabSessionsSnapshot().first().fastingState)
        assertEquals(1f, database.nutraDao().getAllSupplementLogsSnapshot().first().doseCount, 0.01f)
    }
}
