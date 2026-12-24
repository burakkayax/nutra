package com.nutra.app

import android.app.Application
import androidx.compose.ui.graphics.Color
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nutra.app.core.database.NutraDatabase
import com.nutra.app.core.datastore.UserPreferencesDataStore
import com.nutra.app.core.designsystem.LightNutraColors
import com.nutra.app.domain.intelligence.FoodCulinaryClassifier
import com.nutra.app.domain.intelligence.FoodEligibilityPolicy
import com.nutra.app.domain.intelligence.MealRecommendationEngine
import com.nutra.app.domain.intelligence.PortionOptimizer
import com.nutra.app.domain.intelligence.UserEatingProfileLearner
import com.nutra.app.domain.metabolism.AdaptiveMetabolismEngine
import com.nutra.app.domain.micronutrient.MicronutrientReferencePolicy
import com.nutra.app.domain.model.ActivityLevel
import com.nutra.app.domain.model.AllergenTag
import com.nutra.app.domain.model.BiologicalSex
import com.nutra.app.domain.model.DailyNutritionSummary
import com.nutra.app.domain.model.DietaryProfile
import com.nutra.app.domain.model.FoodCategory
import com.nutra.app.domain.model.FoodFeedbackStatus
import com.nutra.app.domain.model.FoodItem
import com.nutra.app.domain.model.GoalType
import com.nutra.app.domain.model.MacroGoals
import com.nutra.app.domain.model.MealSummary
import com.nutra.app.domain.model.MealType
import com.nutra.app.domain.model.UserProfile
import com.nutra.app.domain.repository.NutritionRepository
import com.nutra.app.domain.usecase.NutritionCalculatorUseCase
import com.nutra.app.domain.usecase.WeightTrendCalculator
import com.nutra.app.feature.analytics.AnalyticsViewModel
import com.nutra.app.feature.intelligence.IntelligenceViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import kotlin.math.pow

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
class Phase4IntelligenceChartsAndA11yTest {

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
        val prefsFile = File(tempFolder.newFolder("p4b_ds_${UUID.randomUUID()}"), "nutra_p4b.preferences_pb")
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
    fun setFoodPinned_togglesPinnedAndNeutralStatus() = runBlocking {
        repository.setFoodPinned(
            foodKey = "TR0100",
            foodId = 10L,
            foodName = "Izgara Tavuk Göğsü",
            pinned = true,
        )
        val pinnedRecord = database.nutraDao().findFoodFeedbackByKey("TR0100")
        assertNotNull(pinnedRecord)
        assertEquals(FoodFeedbackStatus.PINNED.name, pinnedRecord!!.status)

        repository.setFoodPinned(
            foodKey = "TR0100",
            foodId = 10L,
            foodName = "Izgara Tavuk Göğsü",
            pinned = false,
        )
        val unpinnedRecord = database.nutraDao().findFoodFeedbackByKey("TR0100")
        assertNotNull(unpinnedRecord)
        assertEquals(FoodFeedbackStatus.NEUTRAL.name, unpinnedRecord!!.status)
    }

    @Test
    fun swapRecommendationItem_swapsForEligibleFoodRespectingAllergensAndSkipIds() {
        val classifier = FoodCulinaryClassifier(FoodEligibilityPolicy())
        val learner = UserEatingProfileLearner(MicronutrientReferencePolicy())
        val optimizer = PortionOptimizer()
        val engine = MealRecommendationEngine(classifier, learner, optimizer)

        val catalog = listOf(
            FoodItem(
                id = 1L, name = "Izgara Tavuk Göğsü", subtitle = "Tavuk", category = FoodCategory.MEAT_POULTRY,
                caloriesPer100g = 165, proteinPer100g = 31f, carbsPer100g = 0f, fatPer100g = 3.6f,
                defaultUnitLabel = "1 Porsiyon", defaultUnitGrams = 150f, preferredMealTypes = setOf(MealType.LUNCH, MealType.DINNER),
                catalogCode = "T1", allergenVerified = true,
            ),
            FoodItem(
                id = 2L, name = "Izgara Hindi Göğsü", subtitle = "Hindi", category = FoodCategory.MEAT_POULTRY,
                caloriesPer100g = 155, proteinPer100g = 29f, carbsPer100g = 0f, fatPer100g = 3f,
                defaultUnitLabel = "1 Porsiyon", defaultUnitGrams = 150f, preferredMealTypes = setOf(MealType.LUNCH, MealType.DINNER),
                catalogCode = "T2", allergenVerified = true,
            ),
            FoodItem(
                id = 3L, name = "Fıstıklı Tavuk Sote", subtitle = "Tavuk", category = FoodCategory.MEAT_POULTRY,
                caloriesPer100g = 230, proteinPer100g = 24f, carbsPer100g = 6f, fatPer100g = 12f,
                defaultUnitLabel = "1 Porsiyon", defaultUnitGrams = 160f, preferredMealTypes = setOf(MealType.LUNCH, MealType.DINNER),
                allergens = setOf(AllergenTag.PEANUT), catalogCode = "T3", allergenVerified = true,
            ),
            FoodItem(
                id = 4L, name = "Bulgur Pilavı", subtitle = "Tahıl", category = FoodCategory.HOME_COOKED,
                caloriesPer100g = 120, proteinPer100g = 3.5f, carbsPer100g = 24f, fatPer100g = 1f,
                defaultUnitLabel = "1 Kase", defaultUnitGrams = 150f, preferredMealTypes = setOf(MealType.LUNCH, MealType.DINNER),
                catalogCode = "T4", allergenVerified = true,
            ),
            FoodItem(
                id = 5L, name = "Çoban Salata", subtitle = "Salata", category = FoodCategory.SALAD_MEZE,
                caloriesPer100g = 45, proteinPer100g = 1.2f, carbsPer100g = 6f, fatPer100g = 1.8f,
                defaultUnitLabel = "1 Kase", defaultUnitGrams = 150f, preferredMealTypes = setOf(MealType.LUNCH, MealType.DINNER),
                catalogCode = "T5", allergenVerified = true,
            ),
        )
        val profile = UserProfile(
            goals = MacroGoals(calories = 2000, proteinGrams = 140, carbsGrams = 210, fatGrams = 65),
            dietaryProfile = DietaryProfile(excludedAllergens = setOf(AllergenTag.PEANUT)),
            onboardingCompleted = true,
        )
        val summary = DailyNutritionSummary(
            dateIso = LocalDate.now().toString(),
            goals = profile.goals,
            meals = MealType.entries.map { MealSummary(it, emptyList()) },
            waterMl = 0,
        )
        val report = engine.generateRecommendations(
            profile = profile,
            dailySummary = summary,
            mealType = MealType.LUNCH,
            catalogFoods = catalog,
            historicalLogs = emptyList(),
        )
        val baseRec = report.recommendations.first()
        val targetPortion = baseRec.items.firstOrNull { it.food.id == 1L || it.food.id == 2L }
        assertNotNull("Expected a protein main in recommendation", targetPortion)

        val swapped = engine.swapRecommendationItem(
            recommendation = baseRec,
            replaceFoodId = targetPortion!!.food.id,
            profile = profile,
            dailySummary = summary,
            catalogFoods = catalog,
            eatingProfile = report.eatingProfile,
            budget = report.budget,
        )
        assertNotNull(swapped)
        assertEquals(baseRec.id, swapped!!.id)
        assertFalse("Swapped recommendation must not contain the replaced food", swapped.items.any { it.food.id == targetPortion.food.id })
        assertFalse("Allergen food must never be selected", swapped.items.any { it.food.id == 3L })
        assertEquals(swapped.items.sumOf { it.calories }, swapped.totalCalories)

        val otherId = swapped.items.firstOrNull { it.food.id == 1L || it.food.id == 2L }!!.food.id
        val exhausted = engine.swapRecommendationItem(
            recommendation = swapped,
            replaceFoodId = otherId,
            profile = profile,
            dailySummary = summary,
            catalogFoods = catalog,
            eatingProfile = report.eatingProfile,
            budget = report.budget,
            skipFoodIds = setOf(targetPortion.food.id),
        )
        assertTrue("Allergen food must still be excluded when pool narrows", exhausted == null || exhausted.items.none { it.food.id == 3L })
    }

    @Test
    fun intelligenceViewModel_pinSwapAndQuietQuickLog() = runBlocking {
        preferences.saveOnboardingProfile(
            UserProfile(
                goals = MacroGoals(calories = 2000, proteinGrams = 140, carbsGrams = 210, fatGrams = 65),
                onboardingCompleted = true,
            ),
        )
        val classifier = FoodCulinaryClassifier(FoodEligibilityPolicy())
        val engine = MealRecommendationEngine(classifier, UserEatingProfileLearner(MicronutrientReferencePolicy()), PortionOptimizer())
        val vm = IntelligenceViewModel(repository, preferences, engine)
        val collectJob = launch { vm.uiState.collect {} }
        try {
            waitUntil { !vm.uiState.value.isLoading && !vm.uiState.value.report?.recommendations.isNullOrEmpty() }
            val initialRec = vm.uiState.value.report!!.recommendations.first()
            val firstPortion = initialRec.items.first()

            vm.togglePinFood(firstPortion)
            waitUntil { firstPortion.feedbackKey in vm.uiState.value.pinnedFoodKeys }

            val prevIds = initialRec.items.map { it.food.id }.toSet()
            vm.swapRecommendationItem(initialRec, firstPortion)
            waitUntil {
                val updated = vm.uiState.value.report?.recommendations?.firstOrNull { it.id == initialRec.id }
                updated != null && updated.items.map { it.food.id }.toSet() != prevIds
            }
            val swappedRec = vm.uiState.value.report!!.recommendations.first { it.id == initialRec.id }
            assertNotEquals(prevIds, swappedRec.items.map { it.food.id }.toSet())

            vm.clearFeedback()
            var loggedMealType: MealType? = null
            vm.logRecommendation(swappedRec, emitStudioFeedback = false) { meal, _ ->
                loggedMealType = meal
            }
            waitUntil { loggedMealType != null }
            assertEquals(swappedRec.mealType, loggedMealType)
            assertNull("Quiet quick-log must not emit duplicate Studio snackbar", vm.uiState.value.feedbackMessage)
        } finally {
            collectJob.cancel()
        }
    }

    @Test
    fun analyticsViewModel_simulateWhatIfProjection_scalesMonotonicallyWithCalories() = runBlocking {
        preferences.saveOnboardingProfile(
            UserProfile(
                sex = BiologicalSex.MALE,
                age = 30,
                heightCm = 178,
                currentWeightKg = 82f,
                targetWeightKg = 74f,
                activityLevel = ActivityLevel.MODERATE,
                goalType = GoalType.LOSE_WEIGHT,
                goals = MacroGoals(calories = 2100, proteinGrams = 150, carbsGrams = 220, fatGrams = 68),
                onboardingCompleted = true,
            ),
        )
        val vm = AnalyticsViewModel(
            savedStateHandle = SavedStateHandle(),
            nutritionRepository = repository,
            preferencesDataStore = preferences,
            weightTrendCalculator = WeightTrendCalculator(),
            adaptiveMetabolismEngine = AdaptiveMetabolismEngine(NutritionCalculatorUseCase()),
        )
        val collectJob = launch { vm.metabolismAnalysis.collect {} }
        try {
            waitUntil { vm.metabolismAnalysis.value != null }
            val lowSim = vm.simulateWhatIfProjection(1600)
            val highSim = vm.simulateWhatIfProjection(2600)
            assertNotNull(lowSim)
            assertNotNull(highSim)
            assertEquals(17, lowSim!!.first.size)
            assertEquals(17, highSim!!.first.size)
            assertTrue(
                "Lower intake (${lowSim.first.last().expectedKg}) must project lower weight than higher intake (${highSim.first.last().expectedKg})",
                lowSim.first.last().expectedKg < highSim.first.last().expectedKg,
            )
        } finally {
            collectJob.cancel()
        }
    }

    @Test
    fun lightPalette_meetsWcagAaContrastForWaterAndAccentSoft() {
        val waterContrast = contrastRatio(LightNutraColors.water, LightNutraColors.surface)
        val accentSoftContrast = contrastRatio(LightNutraColors.onAccentSoft, LightNutraColors.accentSoft)
        assertTrue("Light water on white must be >= 4.5:1, got $waterContrast", waterContrast >= 4.5)
        assertTrue("Light onAccentSoft on accentSoft must be >= 4.5:1, got $accentSoftContrast", accentSoftContrast >= 4.5)
    }

    private fun contrastRatio(foreground: Color, background: Color): Double {
        val l1 = relativeLuminance(foreground)
        val l2 = relativeLuminance(background)
        return (maxOf(l1, l2) + 0.05) / (minOf(l1, l2) + 0.05)
    }

    private fun relativeLuminance(color: Color): Double {
        fun channel(c: Float): Double {
            val d = c.toDouble()
            return if (d <= 0.03928) d / 12.92 else ((d + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
    }
}
