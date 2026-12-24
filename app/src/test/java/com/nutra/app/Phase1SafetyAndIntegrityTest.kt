package com.nutra.app

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nutra.app.core.common.NutraFormatters
import com.nutra.app.core.database.NutraDatabase
import com.nutra.app.core.datastore.UserPreferencesDataStore
import com.nutra.app.domain.intelligence.FoodCulinaryClassifier
import com.nutra.app.domain.intelligence.FoodEligibilityPolicy
import com.nutra.app.domain.intelligence.MealRecommendationEngine
import com.nutra.app.domain.intelligence.PortionOptimizer
import com.nutra.app.domain.intelligence.UserEatingProfileLearner
import com.nutra.app.domain.model.ActivityLevel
import com.nutra.app.domain.model.AllergenTag
import com.nutra.app.domain.model.AppResult
import com.nutra.app.domain.model.BiologicalSex
import com.nutra.app.domain.model.BiomarkerType
import com.nutra.app.domain.model.BiomarkerUnit
import com.nutra.app.domain.model.BloodLabEntryDraft
import com.nutra.app.domain.model.DietaryProfile
import com.nutra.app.domain.model.FoodCategory
import com.nutra.app.domain.model.FoodItem
import com.nutra.app.domain.model.GoalType
import com.nutra.app.domain.model.MacroGoals
import com.nutra.app.domain.model.MealType
import com.nutra.app.domain.model.MicronutrientType
import com.nutra.app.domain.model.SupplementNutrientAmount
import com.nutra.app.domain.model.UserProfile
import com.nutra.app.domain.repository.NutritionRepository
import com.nutra.app.domain.usecase.NutritionCalculatorUseCase
import com.nutra.app.feature.intelligence.IntelligenceViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import java.time.LocalDate
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
class Phase1SafetyAndIntegrityTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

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
        val prefsFile = File(tempFolder.newFolder("p1_ds_${UUID.randomUUID()}"), "nutra_p1.preferences_pb")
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
    fun formatEditableNumber_roundTripsLargeAndDecimalValuesWithout1000xCorruption() {
        val values = listOf(2000f, 2300f, 3400f, 1000f, 1200f, 0.74f, 12.5f)
        for (expected in values) {
            val formatted = NutraFormatters.formatEditableNumber(expected, maxDecimals = 2)
            assertFalse("Editable text must never contain thousands dot: $formatted", formatted.contains('.'))
            val parsed = NutraFormatters.parseLocalizedFloat(formatted)!!
            assertEquals("Round-trip mismatch for $expected -> '$formatted'", expected, parsed, 0.001f)
        }
    }

    @Test
    fun formatBiomarkerValue_andInputSanitizer_preserveSiPrecisionAndRejectNonAsciiDigits() {
        val lowMg = NutraFormatters.formatBiomarkerValue(0.66f, BiomarkerUnit.MMOL_L.label)
        val normalMg = NutraFormatters.formatBiomarkerValue(0.74f, BiomarkerUnit.MMOL_L.label)
        assertNotEquals("SI mmol/L Mg values 0.66 and 0.74 must render distinctly", lowMg, normalMg)
        assertEquals("0,66", lowMg)
        assertEquals("0,74", normalMg)

        assertEquals("123,4", NutraFormatters.sanitizeNumericInput("١٢٣123,4٥", allowDecimal = true))
        val hugeWhole = 2_000_000f
        assertTrue(NutraFormatters.formatMultiplier(hugeWhole).isNotBlank())
    }

    @Test
    fun vitaminB12Supplement1000Mcg_preservedOnSaveAndBackupRoundTrip() = runBlocking {
        preferences.saveOnboardingProfile(UserProfile(onboardingCompleted = true))
        val id = repository.saveSupplementDefinition(
            name = "B12 Vitamini",
            nutrients = listOf(SupplementNutrientAmount(MicronutrientType.VITAMIN_B12, 1000f)),
        )
        val saved = database.nutraDao().findSupplementDefinitionById(id)!!.toDomain()
        assertEquals(1000f, saved.nutrients.first().amount, 0.01f)

        val baos = ByteArrayOutputStream()
        assertTrue(repository.exportBackupToStream(baos, includeBloodLabs = false) is AppResult.Success)
        val inspected = repository.inspectBackupStream(ByteArrayInputStream(baos.toByteArray()))
        assertTrue(inspected is AppResult.Success)
        val report = (inspected as AppResult.Success).data
        assertTrue(repository.importBackupPayload(report.payload) is AppResult.Success)

        val restored = database.nutraDao().getAllSupplementDefinitionsSnapshot().first().toDomain()
        assertEquals("B12 1000 mcg must survive backup restore without clamping to 500 mcg", 1000f, restored.nutrients.first().amount, 0.01f)
    }

    @Test
    fun calculator_specialHealthGuardrailDisablesAutomaticDeficit() {
        val calc = NutritionCalculatorUseCase()
        val maintain = calc.calculateGoals(
            sex = BiologicalSex.FEMALE,
            age = 30,
            heightCm = 165,
            weightKg = 68f,
            activityLevel = ActivityLevel.MODERATE,
            goalType = GoalType.MAINTAIN,
            specialHealthGuardrail = false,
        )
        val guardedLose = calc.calculateGoals(
            sex = BiologicalSex.FEMALE,
            age = 30,
            heightCm = 165,
            weightKg = 68f,
            activityLevel = ActivityLevel.MODERATE,
            goalType = GoalType.LOSE_WEIGHT,
            specialHealthGuardrail = true,
        )
        assertEquals("specialHealthGuardrail must block -400 kcal deficit", maintain.calories, guardedLose.calories)
    }

    @Test
    fun allergenUnionAndTurkishSoftening_catchCatalogOmissionsAndCustomFoods() {
        val classifier = FoodCulinaryClassifier()
        val catalog = TestCatalogFixtures.indexedFoods

        val unoToast = catalog.first { it.catalogCode == "TR0884" }
        assertTrue("Uno Büyük Tost Ekmeği must be tagged GLUTEN", AllergenTag.GLUTEN in classifier.classifySingle(unoToast).allergens)

        val ezogelin = catalog.first { it.catalogCode == "TR0673" }
        val ezogelinTags = classifier.classifySingle(ezogelin).allergens
        assertTrue("Ezogelin Çorbası must include GLUTEN", AllergenTag.GLUTEN in ezogelinTags)
        assertTrue("Ezogelin Çorbası must include LEGUMES", AllergenTag.LEGUMES in ezogelinTags)

        val customPeanut = FoodItem(
            id = 9001L,
            name = "Kavrulmuş Yer Fıstığı",
            subtitle = "Özel",
            category = FoodCategory.CUSTOM,
            caloriesPer100g = 580,
            proteinPer100g = 24f,
            carbsPer100g = 20f,
            fatPer100g = 49f,
            defaultUnitLabel = "1 Avuç",
            defaultUnitGrams = 30f,
            isCustom = true,
            allergenVerified = false,
        )
        assertTrue("Softened 'yer fistigi' must detect PEANUT", AllergenTag.PEANUT in classifier.classifySingle(customPeanut).allergens)

        val customFish = customPeanut.copy(id = 9002L, name = "Kılıç Balığı")
        assertTrue("Softened 'baligi' must detect FISH_SEAFOOD", AllergenTag.FISH_SEAFOOD in classifier.classifySingle(customFish).allergens)
    }

    @Test
    fun excludedKeywords_usesWordBoundariesWithoutCollateralDrops() {
        val classifier = FoodCulinaryClassifier()
        val eligibility = FoodEligibilityPolicy()

        fun food(id: Long, name: String) = classifier.classifySingle(
            FoodItem(
                id = id,
                name = name,
                subtitle = "Test",
                category = FoodCategory.HOME_COOKED,
                caloriesPer100g = 150,
                proteinPer100g = 10f,
                carbsPer100g = 10f,
                fatPer100g = 7f,
                defaultUnitLabel = "1 Porsiyon",
                defaultUnitGrams = 100f,
            ),
        )

        val etMatcher = eligibility.prepare(DietaryProfile(excludedKeywords = listOf("et")), emptyMap())
        assertTrue(etMatcher.isEligible(food(1, "Peynirli Omlet")))
        assertTrue(etMatcher.isEligible(food(2, "Eti Lifalif Yulaf")))
        assertTrue(etMatcher.isEligible(food(3, "Izgara Fileto Tavuk")))
        assertFalse(etMatcher.isEligible(food(4, "Et Sote")))
        assertFalse(etMatcher.isEligible(food(5, "Kuşbaşı Et")))

        val balMatcher = eligibility.prepare(DietaryProfile(excludedKeywords = listOf("bal")), emptyMap())
        assertTrue(balMatcher.isEligible(food(6, "Somon Balık")))
        assertTrue(balMatcher.isEligible(food(7, "Balkabağı Çorbası")))
        assertFalse(balMatcher.isEligible(food(8, "Süzme Bal")))
    }

    @Test
    fun backupRestore_preservesExcludedBloodLabs_avoidsOrphanSupplementCollision_andKeepsSameNameCustomFoods() = runBlocking {
        preferences.saveOnboardingProfile(UserProfile(onboardingCompleted = true))

        // Seed two supplements; log both; delete the first so its historical log is orphaned
        val suppA = repository.saveSupplementDefinition("Demir", listOf(SupplementNutrientAmount(MicronutrientType.IRON, 40f)))
        val suppB = repository.saveSupplementDefinition("Magnezyum", listOf(SupplementNutrientAmount(MicronutrientType.MAGNESIUM, 200f)))
        val defA = database.nutraDao().findSupplementDefinitionById(suppA)!!.toDomain()
        val defB = database.nutraDao().findSupplementDefinitionById(suppB)!!.toDomain()
        repository.toggleSupplementTaken("2026-12-01", defA)
        repository.toggleSupplementTaken("2026-12-01", defB)
        repository.deleteSupplementDefinition(suppA)

        // Seed two custom foods with identical normalized names and different customUids
        val customA = FoodItem(
            name = "Protein Bar",
            subtitle = "Marka A",
            category = FoodCategory.CUSTOM,
            caloriesPer100g = 360,
            proteinPer100g = 30f,
            carbsPer100g = 32f,
            fatPer100g = 12f,
            defaultUnitLabel = "1 Bar",
            defaultUnitGrams = 50f,
            isCustom = true,
            customUid = "CUSTOM_BAR_A",
        )
        val customB = customA.copy(
            subtitle = "Marka B",
            caloriesPer100g = 410,
            customUid = "CUSTOM_BAR_B",
        )
        repository.createCustomFoodAndLog("2026-12-01", MealType.SNACK, customA)
        repository.createCustomFoodAndLog("2026-12-01", MealType.SNACK, customB)

        // Export WITHOUT blood labs BEFORE adding a local blood lab session
        val baosNoLabs = ByteArrayOutputStream()
        assertTrue(repository.exportBackupToStream(baosNoLabs, includeBloodLabs = false) is AppResult.Success)

        repository.saveBloodLabSession(
            dateIso = "2026-12-05",
            labName = "e-Nabız",
            note = null,
            entries = listOf(BloodLabEntryDraft(BiomarkerType.FERRITIN, 45f, BiomarkerUnit.NG_ML)),
        )

        val inspected = (repository.inspectBackupStream(ByteArrayInputStream(baosNoLabs.toByteArray())) as AppResult.Success).data
        assertFalse(inspected.payload.includesBloodLabs)
        assertTrue(repository.importBackupPayload(inspected.payload) is AppResult.Success)

        // 1. Existing local blood lab must survive restore of backup without labs
        val labs = database.nutraDao().getAllBloodLabSessionsSnapshot()
        assertEquals("Restoring backup without blood labs must preserve local labs", 1, labs.size)

        // 2. Both same-name custom foods must survive
        val restoredCustomBars = database.nutraDao().getAllFoodsSnapshot().filter { it.isCustom && it.name == "Protein Bar" }
        assertEquals("Distinct customUids sharing a name must not clobber each other", 2, restoredCustomBars.size)

        // 3. Orphaned supplement log must NOT collide with surviving supplement B's new positive ID
        val restoredDefs = database.nutraDao().getAllSupplementDefinitionsSnapshot()
        assertEquals(1, restoredDefs.size)
        val activeBId = restoredDefs.first().id
        val restoredLogs = database.nutraDao().getAllSupplementLogsSnapshot()
        assertEquals("Both historical logs (active B + orphan A) must be preserved", 2, restoredLogs.size)
        val orphanLog = restoredLogs.first { it.supplementName == "Demir" }
        assertNotEquals("Orphan log must not collide with active supplement B id", activeBId, orphanLog.definitionId)
        assertTrue("Orphan log should receive synthetic negative definitionId", orphanLog.definitionId < 0L)
    }

    @Test
    fun repository_fixesBackdatedWeight_preservesSortOrderAndLabOrder_custom1ml_andWaterGoalOnProposal() = runBlocking {
        preferences.saveOnboardingProfile(UserProfile(onboardingCompleted = true, currentWeightKg = 80f, goals = MacroGoals(waterMl = 3200)))

        // 1. Backdated weight must not clobber latest currentWeightKg
        repository.logWeight("2026-12-10", 80f, syncProfileWeight = true)
        repository.logWeight("2026-11-01", 86f, syncProfileWeight = true)
        assertEquals(80f, preferences.getSnapshot().currentWeightKg, 0.01f)

        // 2. Editing supplement preserves sortOrder & createdAtMillis
        repository.saveSupplementDefinition("Birinci", listOf(SupplementNutrientAmount(MicronutrientType.ZINC, 15f)))
        val secondId = repository.saveSupplementDefinition("İkinci", listOf(SupplementNutrientAmount(MicronutrientType.MAGNESIUM, 200f)))
        val beforeEdit = database.nutraDao().findSupplementDefinitionById(secondId)!!
        repository.saveSupplementDefinition(
            name = "İkinci Güncel",
            nutrients = listOf(SupplementNutrientAmount(MicronutrientType.MAGNESIUM, 250f)),
            existingId = secondId,
            existingUid = beforeEdit.uid,
        )
        val afterEdit = database.nutraDao().findSupplementDefinitionById(secondId)!!
        assertEquals(beforeEdit.sortOrder, afterEdit.sortOrder)
        assertEquals(beforeEdit.createdAtMillis, afterEdit.createdAtMillis)

        // 3. Editing earlier same-day blood lab preserves createdAtMillis
        val firstLabId = repository.saveBloodLabSession(
            dateIso = "2026-12-01",
            labName = "Sabah",
            note = null,
            entries = listOf(BloodLabEntryDraft(BiomarkerType.VITAMIN_D_25OH, 25f, BiomarkerUnit.NG_ML)),
        )
        val firstLabBefore = database.nutraDao().findBloodLabSessionById(firstLabId)!!
        repository.saveBloodLabSession(
            dateIso = "2026-12-01",
            labName = "Sabah Güncel",
            note = "revize",
            entries = listOf(BloodLabEntryDraft(BiomarkerType.VITAMIN_D_25OH, 26f, BiomarkerUnit.NG_ML)),
            existingSessionId = firstLabId,
            existingSessionUid = firstLabBefore.uid,
        )
        val firstLabAfter = database.nutraDao().findBloodLabSessionById(firstLabId)!!
        assertEquals(firstLabBefore.createdAtMillis, firstLabAfter.createdAtMillis)

        // 4. Custom food with unitLabel "1 ml" and unitGrams 200f logs 200f grams, not 1f
        val liquidCustom = FoodItem(
            name = "Ev Yapımı Ayran",
            subtitle = "Özel",
            category = FoodCategory.CUSTOM,
            baseUnit = "ml",
            caloriesPer100g = 40,
            proteinPer100g = 2f,
            carbsPer100g = 3f,
            fatPer100g = 2f,
            defaultUnitLabel = "1 ml",
            defaultUnitGrams = 200f,
            isCustom = true,
        )
        repository.createCustomFoodAndLog("2026-12-10", MealType.LUNCH, liquidCustom)
        val logged = database.nutraDao().getAllMealLogsSnapshot().first { it.foodName == "Ev Yapımı Ayran" }
        assertEquals(200f, logged.totalGrams, 0.01f)

        // 5. Adaptive proposal approval preserves personal waterMl when caller copies it
        val snapshot = preferences.getSnapshot()
        repository.approveAdaptiveCalorieProposal(
            proposedGoals = MacroGoals(calories = 1950, proteinGrams = 150, carbsGrams = 190, fatGrams = 65, waterMl = snapshot.goals.waterMl),
            profile = snapshot,
            todayIso = "2026-12-10",
        )
        assertEquals(3200, preferences.getSnapshot().goals.waterMl)
    }

    @Test
    fun intelligenceViewModel_refreshToday_preservesSelectedPastDate() = runBlocking {
        preferences.saveOnboardingProfile(UserProfile(onboardingCompleted = true))
        val vm = IntelligenceViewModel(
            nutritionRepository = repository,
            preferencesDataStore = preferences,
            recommendationEngine = MealRecommendationEngine(
                classifier = FoodCulinaryClassifier(),
                profileLearner = UserEatingProfileLearner(),
                portionOptimizer = PortionOptimizer(),
            ),
        )
        val pastDate = LocalDate.now().minusDays(3)
        vm.syncDate(pastDate)
        vm.refreshToday()
        val state = vm.uiState.first { !it.isLoading }
        assertEquals("ON_RESUME refreshToday must not snap back from user-selected past date", pastDate.toString(), state.selectedDateIso)
    }
}
