package com.nutra.app

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nutra.app.core.database.NutraDatabase
import com.nutra.app.core.datastore.UserPreferencesDataStore
import com.nutra.app.domain.intelligence.FoodCulinaryClassifier
import com.nutra.app.domain.intelligence.FoodEligibilityPolicy
import com.nutra.app.domain.intelligence.PortionOptimizer
import com.nutra.app.domain.metabolism.AdaptiveMetabolismEngine
import com.nutra.app.domain.model.FastingState
import com.nutra.app.domain.model.FoodCategory
import com.nutra.app.domain.model.FoodItem
import com.nutra.app.domain.model.MacroGoals
import com.nutra.app.domain.model.MealType
import com.nutra.app.domain.model.MicronutrientType
import com.nutra.app.domain.model.SavedMealTemplate
import com.nutra.app.domain.model.SavedMealTemplateItem
import com.nutra.app.domain.model.ServingUnit
import com.nutra.app.domain.model.ServingUnitLabels
import com.nutra.app.domain.model.SupplementNutrientAmount
import com.nutra.app.domain.model.UserProfile
import com.nutra.app.domain.repository.NutritionRepository
import com.nutra.app.domain.usecase.ContextualMealRankerAndComboEngine
import com.nutra.app.domain.usecase.NutritionCalculatorUseCase
import com.nutra.app.domain.usecase.WeightTrendCalculator
import com.nutra.app.feature.analytics.AnalyticsViewModel
import com.nutra.app.feature.dashboard.CustomFoodValidationResult
import com.nutra.app.feature.dashboard.CustomFoodValidator
import com.nutra.app.feature.dashboard.DashboardViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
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
import java.io.File
import java.time.LocalDate
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
class Phase4DailyLoggingUxTest {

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
        val prefsFile = File(tempFolder.newFolder("p4a_ds_${UUID.randomUUID()}"), "nutra_p4a.preferences_pb")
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

    private suspend fun waitUntil(timeoutMs: Long = 5_000L, predicate: suspend () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            delay(25L)
        }
        assertTrue("Timed out after ${timeoutMs}ms waiting for expected state", predicate())
    }

    @Test
    fun customFoodValidator_scalesOptionalMicronutrientsPerServingToPer100g() {
        val result = CustomFoodValidator.validateAndBuild(
            name = "Ev Yapımı Granola",
            unitLabel = "1 Porsiyon",
            unitGrams = 50f,
            caloriesPerServing = 220,
            proteinPerServing = 6f,
            carbsPerServing = 28f,
            fatPerServing = 9f,
            fiberPerServing = 4f,
            sodiumMgPerServing = 60f,
            calciumMgPerServing = 40f,
            potassiumMgPerServing = 180f,
            ironMgPerServing = 1.5f,
            vitaminCMgPerServing = 0f,
            magnesiumMgPerServing = 55f,
            zincMgPerServing = 1.2f,
            vitaminB12McgPerServing = null,
        )
        assertTrue(result is CustomFoodValidationResult.Valid)
        val food = (result as CustomFoodValidationResult.Valid).food
        assertEquals(8f, food.fiberPer100g!!, 0.01f)
        assertEquals(120f, food.sodiumMgPer100g!!, 0.01f)
        assertEquals(80f, food.calciumMgPer100g!!, 0.01f)
        assertEquals(360f, food.potassiumMgPer100g!!, 0.01f)
        assertEquals(3f, food.ironMgPer100g!!, 0.01f)
        assertEquals(0f, food.vitaminCMgPer100g!!, 0.01f)
        assertEquals(110f, food.magnesiumMgPer100g!!, 0.01f)
        assertEquals(2.4f, food.zincMgPer100g!!, 0.01f)
        assertNull(food.vitaminB12McgPer100g)
    }

    @Test
    fun updateMealLogUnitAndMeal_movesMealAndRecomputesMacros() = runBlocking {
        val today = LocalDate.now().toString()
        val food = repository.createCustomFoodAndLog(
            dateIso = today,
            mealType = MealType.BREAKFAST,
            food = FoodItem(
                name = "Yulaf Karışımı",
                subtitle = "Özel",
                category = FoodCategory.CUSTOM,
                caloriesPer100g = 400,
                proteinPer100g = 15f,
                carbsPer100g = 60f,
                fatPer100g = 10f,
                defaultUnitLabel = "1 Kase",
                defaultUnitGrams = 50f,
                alternateUnits = listOf(ServingUnit("1 Yemek Kaşığı", 10f)),
                isCustom = true,
            ),
        )
        val initialLog = database.nutraDao().getMealLogsForDateSnapshot(today).single().toDomain()
        val updated = repository.updateMealLogUnitAndMeal(
            logItem = initialLog,
            newUnitLabel = ServingUnitLabels.RAW_GRAM,
            newUnitGrams = 1f,
            newMultiplier = 75f,
            newMealType = MealType.DINNER,
        )
        assertEquals(MealType.DINNER, updated.mealType)
        assertEquals(75f, updated.totalGrams, 0.01f)
        assertEquals(300, updated.calories)
        assertEquals(food.proteinForGrams(75f), updated.proteinGrams, 0.1f)

        val stored = database.nutraDao().getMealLogsForDateSnapshot(today).single().toDomain()
        assertEquals(MealType.DINNER, stored.mealType)
        assertEquals(300, stored.calories)
    }

    @Test
    fun copyMealsFromDate_copiesWholeDayAndFilteredMeal() = runBlocking {
        val yesterday = LocalDate.now().minusDays(1).toString()
        val today = LocalDate.now().toString()
        repository.logQuickCalories(yesterday, MealType.BREAKFAST, "Simit", 280, 9f, 52f, 4f)
        repository.logQuickCalories(yesterday, MealType.LUNCH, "Çorba", 180, 6f, 24f, 6f)

        val copiedLunchOnly = repository.copyMealsFromDate(yesterday, today, mealTypeFilter = MealType.LUNCH)
        assertEquals(1, copiedLunchOnly)
        assertEquals(1, database.nutraDao().getMealLogsForDateSnapshot(today).size)

        val copiedAll = repository.copyMealsFromDate(yesterday, today)
        assertEquals(2, copiedAll)
        assertEquals(3, database.nutraDao().getMealLogsForDateSnapshot(today).size)

        val selfCopy = repository.copyMealsFromDate(today, today)
        assertEquals(0, selfCopy)
    }

    @Test
    fun updateAndDeleteCustomFood_preservesHistoricalMealLogCaloriesAndNullsFoodId() = runBlocking {
        val today = LocalDate.now().toString()
        val created = repository.createCustomFoodAndLog(
            dateIso = today,
            mealType = MealType.LUNCH,
            food = FoodItem(
                name = "Ev Köftesi",
                subtitle = "Özel",
                category = FoodCategory.CUSTOM,
                caloriesPer100g = 220,
                proteinPer100g = 18f,
                carbsPer100g = 8f,
                fatPer100g = 13f,
                defaultUnitLabel = "1 Porsiyon",
                defaultUnitGrams = 100f,
                isCustom = true,
            ),
        )
        val updated = repository.updateCustomFood(
            created.copy(name = "Anne Köftesi", caloriesPer100g = 250),
        )
        assertNotNull(updated)
        assertEquals("Anne Köftesi", database.nutraDao().findFoodById(created.id)?.name)

        val deleted = repository.deleteCustomFood(created.id)
        assertTrue(deleted)
        assertNull(database.nutraDao().findFoodById(created.id))

        val preservedLog = database.nutraDao().getMealLogsForDateSnapshot(today).single()
        assertNull(preservedLog.foodId)
        assertEquals(220, preservedLog.calories)
        assertEquals("Ev Köftesi", preservedLog.foodName)
    }

    @Test
    fun logSupplementWithDose_persistsDoseCountAndDeletesOnZero() = runBlocking {
        val today = LocalDate.now().toString()
        val id = repository.saveSupplementDefinition(
            name = "Magnezyum Glisinat",
            nutrients = listOf(SupplementNutrientAmount(MicronutrientType.MAGNESIUM, 150f)),
        )
        val def = repository.observeActiveSupplementDefinitions().first().single { it.id == id }

        val saved2x = repository.logSupplementWithDose(today, def, doseCount = 2f)
        assertTrue(saved2x)
        val logs = repository.observeSupplementLogsForDate(today).first()
        assertEquals(1, logs.size)
        assertEquals(2f, logs.single().doseCount, 0.01f)

        repository.logSupplementWithDose(today, def, doseCount = 0f)
        val afterClear = repository.observeSupplementLogsForDate(today).first()
        assertTrue(afterClear.isEmpty())
    }

    @Test
    fun dashboardViewModel_previewAndLogBalancedTemplate_scalesPortionsToRemainingMacros() = runBlocking {
        val today = LocalDate.now().toString()
        preferences.saveOnboardingProfile(
            UserProfile(
                goals = MacroGoals(calories = 2000, proteinGrams = 150, carbsGrams = 200, fatGrams = 65),
                onboardingCompleted = true,
            ),
        )
        val chicken = repository.createCustomFoodAndLog(
            dateIso = today,
            mealType = MealType.LUNCH,
            food = FoodItem(
                name = "Izgara Tavuk Göğsü",
                subtitle = "Protein",
                category = FoodCategory.MEAT_POULTRY,
                caloriesPer100g = 165,
                proteinPer100g = 31f,
                carbsPer100g = 0f,
                fatPer100g = 3.6f,
                defaultUnitLabel = "1 Porsiyon",
                defaultUnitGrams = 120f,
                isCustom = true,
            ),
        )
        val bulgur = repository.createCustomFoodAndLog(
            dateIso = today,
            mealType = MealType.LUNCH,
            food = FoodItem(
                name = "Bulgur Pilavı",
                subtitle = "Tahıl",
                category = FoodCategory.HOME_COOKED,
                caloriesPer100g = 120,
                proteinPer100g = 3.5f,
                carbsPer100g = 24f,
                fatPer100g = 1f,
                defaultUnitLabel = "1 Kase",
                defaultUnitGrams = 150f,
                isCustom = true,
            ),
        )
        // Clear initial logs so full dinner-like budget or remaining budget is cleanly tested
        database.nutraDao().deleteAllMealLogs()
        repository.logQuickCalories(today, MealType.BREAKFAST, "Kahvaltı", 1350, 95f, 130f, 45f)

        val vm = DashboardViewModel(
            savedStateHandle = SavedStateHandle(),
            nutritionRepository = repository,
            preferencesDataStore = preferences,
            rankerAndComboEngine = ContextualMealRankerAndComboEngine(),
            eligibilityPolicy = FoodEligibilityPolicy(),
            culinaryClassifier = FoodCulinaryClassifier(),
            portionOptimizer = PortionOptimizer(),
        )
        waitUntil {
            val s = vm.uiState.value
            !s.isLoading && s.dailySummary.consumedCalories == 1350 && vm.findFoodById(chicken.id) != null
        }

        val template = SavedMealTemplate(
            id = 1L,
            uid = "tpl_1",
            name = "Tavuk Bulgur",
            defaultMealType = MealType.DINNER,
            items = listOf(
                SavedMealTemplateItem(
                    foodId = chicken.id,
                    foodName = chicken.name,
                    unitLabel = chicken.defaultUnitLabel,
                    multiplier = 1f,
                    totalGrams = 100f,
                    calories = 165,
                    proteinGrams = 31f,
                    carbsGrams = 0f,
                    fatGrams = 3.6f,
                ),
                SavedMealTemplateItem(
                    foodId = bulgur.id,
                    foodName = bulgur.name,
                    unitLabel = bulgur.defaultUnitLabel,
                    multiplier = 1f,
                    totalGrams = 100f,
                    calories = 120,
                    proteinGrams = 3.5f,
                    carbsGrams = 24f,
                    fatGrams = 1f,
                ),
            ),
        )

        val preview = vm.previewBalancedTemplate(template, MealType.DINNER)
        assertEquals(2, preview.items.size)
        assertTrue("Expected balanced calories near remaining 650 kcal, got ${preview.totalCalories}", preview.totalCalories in 400..800)

        vm.logSavedMealTemplate(template, MealType.DINNER, balanceToRemainingMacros = true)
        waitUntil {
            database.nutraDao().getMealLogsForDateSnapshot(today).any { it.mealType == MealType.DINNER.name }
        }
        val dinnerLogs = database.nutraDao().getMealLogsForDateSnapshot(today).filter { it.mealType == MealType.DINNER.name }
        assertEquals(2, dinnerLogs.size)
        assertEquals(preview.totalCalories, dinnerLogs.sumOf { it.calories })
    }

    @Test
    fun analyticsViewModel_logNewWeight_supportsPastDateAndRejectsFutureDate() = runBlocking {
        val today = LocalDate.now()
        val pastDate = today.minusDays(3).toString()
        val futureDate = today.plusDays(2).toString()
        val vm = AnalyticsViewModel(
            savedStateHandle = SavedStateHandle(),
            nutritionRepository = repository,
            preferencesDataStore = preferences,
            weightTrendCalculator = WeightTrendCalculator(),
            adaptiveMetabolismEngine = AdaptiveMetabolismEngine(NutritionCalculatorUseCase()),
        )

        vm.logNewWeight(weightKg = 74.2f, dateIso = pastDate)
        waitUntil {
            database.nutraDao().getAllWeightLogsSnapshot().any { it.dateIso == pastDate }
        }
        val savedPast = database.nutraDao().getAllWeightLogsSnapshot().single { it.dateIso == pastDate }
        assertEquals(74.2f, savedPast.weightKg, 0.01f)

        vm.logNewWeight(weightKg = 73.0f, dateIso = futureDate)
        delay(100L)
        assertTrue(database.nutraDao().getAllWeightLogsSnapshot().none { it.dateIso == futureDate })

        // Verify BloodLab FastingState round-trips through repository
        val sessionId = repository.saveBloodLabSession(
            dateIso = today.toString(),
            labName = "Test Lab",
            note = null,
            entries = listOf(
                com.nutra.app.domain.model.BloodLabEntryDraft(
                    biomarkerType = com.nutra.app.domain.model.BiomarkerType.FERRITIN,
                    rawValue = 45f,
                    unit = com.nutra.app.domain.model.BiomarkerUnit.NG_ML,
                ),
            ),
            fastingState = FastingState.FASTING,
        )
        assertEquals(FastingState.FASTING.name, database.nutraDao().findBloodLabSessionById(sessionId)?.fastingState)
    }
}
