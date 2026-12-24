package com.nutra.app

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import com.nutra.app.core.database.NutraDatabase
import com.nutra.app.core.database.TurkishFoodSeedCatalog
import com.nutra.app.core.datastore.UserPreferencesDataStore
import com.nutra.app.domain.intelligence.FoodCulinaryClassifier
import com.nutra.app.domain.intelligence.FoodEligibilityPolicy
import com.nutra.app.domain.intelligence.IntelligenceReport
import com.nutra.app.domain.intelligence.MealRecommendationEngine
import com.nutra.app.domain.intelligence.PortionOptimizer
import com.nutra.app.domain.intelligence.UserEatingProfile
import com.nutra.app.domain.intelligence.UserEatingProfileLearner
import com.nutra.app.domain.model.DailyNutritionSummary
import com.nutra.app.domain.model.DietaryProfile
import com.nutra.app.domain.model.FoodFeedbackRecord
import com.nutra.app.domain.model.FoodItem
import com.nutra.app.domain.model.MealLogItem
import com.nutra.app.domain.model.MealType
import com.nutra.app.domain.model.UserProfile
import com.nutra.app.domain.repository.NutritionRepository
import com.nutra.app.domain.repository.isBlankUtf8
import com.nutra.app.domain.repository.verifyJsonNestingDepth
import com.nutra.app.domain.usecase.WeightTrendCalculator
import com.nutra.app.feature.intelligence.IntelligenceViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class Phase3PerformanceRegressionTest {

    private lateinit var app: Application
    private lateinit var database: NutraDatabase
    private lateinit var preferences: UserPreferencesDataStore
    private lateinit var repository: NutritionRepository

    @OptIn(ExperimentalCoroutinesApi::class)
    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Default)
        app = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(app, NutraDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        preferences = UserPreferencesDataStore(app)
        repository = NutritionRepository(app, database, database.nutraDao(), preferences)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @After
    fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    fun streamingCatalogEntities_matchExpectedCountAndMetadataWithoutRetainingCache() {
        TurkishFoodSeedCatalog.releaseCache()
        val entities = TurkishFoodSeedCatalog.toEntities(app)
        assertEquals(TurkishFoodSeedCatalog.EXPECTED_CATALOG_SIZE, entities.size)
        assertTrue(entities.all { !it.catalogCode.isNullOrBlank() && it.allergenVerified })
        assertTrue(entities.all { it.catalogVersion >= TurkishFoodSeedCatalog.CURRENT_CATALOG_VERSION })
        assertTrue(entities.any { it.alternateUnitsJson != "[]" })
    }

    @Test
    fun byteArrayBackupValidators_handleBomWhitespaceAndDeepNestingWithoutStringCopy() {
        val bomBlank = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte(), ' '.code.toByte(), '\n'.code.toByte())
        assertTrue(isBlankUtf8(bomBlank))

        val validUtf8 = "\uFEFF{\"name\":\"Çiğ köfte\",\"items\":[{\"v\":1}]}".toByteArray(Charsets.UTF_8)
        assertFalse(isBlankUtf8(validUtf8))
        assertTrue(verifyJsonNestingDepth(validUtf8, maxDepth = 16))

        val tooDeep = ("{\"a\":".repeat(17) + "1" + "}".repeat(17)).toByteArray(Charsets.UTF_8)
        assertFalse(verifyJsonNestingDepth(tooDeep, maxDepth = 16))

        val unclosedString = "{\"a\":\"unclosed}".toByteArray(Charsets.UTF_8)
        assertFalse(verifyJsonNestingDepth(unclosedString, maxDepth = 16))
    }

    @Test
    fun foodCulinaryClassifier_reusesClassificationWhenFavoriteToggles() {
        val classifier = FoodCulinaryClassifier(FoodEligibilityPolicy())
        val foods = TurkishFoodSeedCatalog.initialFoods.take(40).mapIndexed { i, f -> f.copy(id = (i + 1).toLong()) }
        val first = classifier.classifyCatalog(foods)

        val toggled = foods.mapIndexed { idx, f -> if (idx == 0) f.copy(isFavorite = !f.isFavorite) else f }
        val second = classifier.classifyCatalog(toggled)

        assertEquals(first.size, second.size)
        assertEquals(!first[0].food.isFavorite, second[0].food.isFavorite)
        assertEquals(first[0].role, second[0].role)
        assertEquals(first[0].portionConstraint, second[0].portionConstraint)
        // Unchanged items should keep exact object identity from cache
        assertTrue(first[1] === second[1])
    }

    @Test
    fun preparedEligibilityMatcher_matchesSingleCheckSemantics() {
        val policy = FoodEligibilityPolicy()
        val classifier = FoodCulinaryClassifier(policy)
        val foods = TurkishFoodSeedCatalog.initialFoods.take(80)
        val classified = classifier.classifyCatalog(foods)
        val profile = DietaryProfile(excludedKeywords = listOf("muz, elma; peynir"))
        val matcher = policy.prepare(profile, emptyMap())

        for (cf in classified) {
            assertEquals(
                policy.isEligible(cf, profile, emptyMap()),
                matcher.isEligible(cf),
            )
        }
    }

    @Test
    fun intelligenceViewModel_studioMealSwitchAndRefreshRunOnceAndDecoupleDashboardCard() = runBlocking {
        preferences.saveOnboardingProfile(UserProfile(onboardingCompleted = true))
        repository.ensureCatalogSeeded()

        val invokeCounter = AtomicInteger(0)
        val countingEngine = object : MealRecommendationEngine(
            FoodCulinaryClassifier(),
            UserEatingProfileLearner(),
            PortionOptimizer(),
        ) {
            override fun generateRecommendations(
                profile: UserProfile,
                dailySummary: DailyNutritionSummary,
                mealType: MealType,
                catalogFoods: List<FoodItem>,
                historicalLogs: List<MealLogItem>,
                feedbackRecords: List<FoodFeedbackRecord>,
                today: LocalDate,
                variationSeed: Int,
                maxResults: Int,
                precomputedEatingProfile: UserEatingProfile?,
                recentSupplementLogs: List<com.nutra.app.domain.model.SupplementLogEntry>,
                bloodLabFocusHints: Map<com.nutra.app.domain.model.MicronutrientType, com.nutra.app.domain.micronutrient.MicronutrientFocusHint>,
                bloodLabAboveRefNutrients: Set<com.nutra.app.domain.model.MicronutrientType>,
            ): IntelligenceReport {
                invokeCounter.incrementAndGet()
                return super.generateRecommendations(
                    profile, dailySummary, mealType, catalogFoods, historicalLogs,
                    feedbackRecords, today, variationSeed, maxResults, precomputedEatingProfile,
                    recentSupplementLogs, bloodLabFocusHints, bloodLabAboveRefNutrients,
                )
            }
        }

        val vm = IntelligenceViewModel(
            nutritionRepository = repository,
            preferencesDataStore = preferences,
            recommendationEngine = countingEngine,
        )

        vm.uiState.test {
            var loaded = awaitItem()
            while (loaded.isLoading) loaded = awaitItem()
            delay(150L)
            val afterInit = invokeCounter.get()
            // Initial studio load for default mealType reuses baseContext defaultReport -> 1 invocation!
            assertEquals("Expected 1 engine invocation on initial Studio load", 1, afterInit)

            // Switching meal tab in Studio should run exactly 1x (not 4x!)
            val nextMeal = if (loaded.selectedMealType == MealType.DINNER) MealType.LUNCH else MealType.DINNER
            vm.selectMealType(nextMeal)
            var switched = awaitItem()
            while (switched.selectedMealType != nextMeal) switched = awaitItem()
            delay(150L)
            val afterSwitch = invokeCounter.get()
            assertEquals("Meal switch must trigger exactly 1 recommendation pass, not 4", afterInit + 1, afterSwitch)

            // Refreshing alternatives should run exactly 1x (not 4x!)
            vm.refreshAlternatives()
            awaitItem()
            delay(150L)
            val afterRefresh = invokeCounter.get()
            assertEquals("Refreshing alternatives must trigger exactly 1 recommendation pass", afterSwitch + 1, afterRefresh)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun weightTrendCalculator_precomputesEpochDayForCanvasRendering() {
        val calc = WeightTrendCalculator()
        val entries = listOf(
            com.nutra.app.domain.model.WeightEntry(1, "2026-11-20", 78.0f, 1000L),
            com.nutra.app.domain.model.WeightEntry(2, "2026-11-27", 77.2f, 2000L),
        )
        val trend = calc.calculateTrend(entries)
        assertEquals(2, trend.size)
        assertEquals(LocalDate.parse("2026-11-20").toEpochDay(), trend[0].epochDay)
        assertEquals(LocalDate.parse("2026-11-27").toEpochDay(), trend[1].epochDay)
        assertNotNull(trend.lastOrNull())
    }
}
