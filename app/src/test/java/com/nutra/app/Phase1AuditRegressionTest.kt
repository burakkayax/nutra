package com.nutra.app

import android.app.Application
import android.content.Intent
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nutra.app.core.database.NutraDatabase
import com.nutra.app.core.database.TurkishFoodSeedCatalog
import com.nutra.app.core.datastore.ProfileStorageState
import com.nutra.app.core.datastore.UserPreferencesDataStore
import com.nutra.app.core.notification.WaterReminderScheduler
import com.nutra.app.domain.intelligence.CulinarySubRole
import com.nutra.app.domain.intelligence.DailyGoalImpactPreview
import com.nutra.app.domain.intelligence.EdibilityStatus
import com.nutra.app.domain.intelligence.FoodCulinaryClassifier
import com.nutra.app.domain.intelligence.MealBudget
import com.nutra.app.domain.intelligence.MealBudgetMode
import com.nutra.app.domain.intelligence.MealRecommendationEngine
import com.nutra.app.domain.intelligence.MealRole
import com.nutra.app.domain.intelligence.PortionOptimizer
import com.nutra.app.domain.intelligence.UserEatingProfileLearner
import com.nutra.app.domain.metabolism.AdaptiveMetabolismEngine
import com.nutra.app.domain.model.ActivityLevel
import com.nutra.app.domain.model.AllergenTag
import com.nutra.app.domain.model.AppResult
import com.nutra.app.domain.model.BiologicalSex
import com.nutra.app.domain.model.DailyNutritionSummary
import com.nutra.app.domain.model.FoodCategory
import com.nutra.app.domain.model.FoodItem
import com.nutra.app.domain.model.GoalChangeSource
import com.nutra.app.domain.model.GoalType
import com.nutra.app.domain.model.MacroGoals
import com.nutra.app.domain.model.MealLogItem
import com.nutra.app.domain.model.MealSummary
import com.nutra.app.domain.model.MealType
import com.nutra.app.domain.model.MetabolismSnapshotRecord
import com.nutra.app.domain.model.ServingUnit
import com.nutra.app.domain.model.SmartComboSuggestion
import com.nutra.app.domain.model.UserProfile
import com.nutra.app.domain.model.WaterReminderSettings
import com.nutra.app.domain.repository.NutraBackupPayload
import com.nutra.app.domain.repository.NutritionRepository
import com.nutra.app.domain.usecase.ContextualMealRankerAndComboEngine
import com.nutra.app.domain.usecase.NutritionCalculatorUseCase
import com.nutra.app.domain.usecase.WeightTrendCalculator
import com.nutra.app.feature.analytics.AnalyticsFeedbackScope
import com.nutra.app.feature.analytics.AnalyticsViewModel
import com.nutra.app.feature.onboarding.OnboardingViewModel
import com.nutra.app.feature.profile.ProfileFeedbackScope
import com.nutra.app.feature.profile.ProfileViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
class Phase1AuditRegressionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application
    private lateinit var database: NutraDatabase
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var preferences: UserPreferencesDataStore
    private lateinit var repository: NutritionRepository
    private val calculator = NutritionCalculatorUseCase()
    private val classifier = FoodCulinaryClassifier()
    private val testJson = Json { encodeDefaults = true }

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
        repository = NutritionRepository(
            appContext = app,
            database = database,
            nutraDao = database.nutraDao(),
            preferencesDataStore = preferences,
        )
    }

    @After
    fun tearDown() {
        database.close()
        dataStoreScope.cancel()
        Dispatchers.resetMain()
    }

    private suspend fun waitUntil(timeoutMs: Long = 4_000L, predicate: suspend () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            delay(20L)
        }
        assertTrue("Timed out waiting for predicate", predicate())
    }

    @Test
    fun dataStore_recoversFromTransientIOExceptionViaRetryReadProfile() = runBlocking {
        val shouldFail = AtomicBoolean(true)
        val backingState = MutableStateFlow(emptyPreferences())
        val flakyStore = object : DataStore<Preferences> {
            override val data: Flow<Preferences> = flow {
                if (shouldFail.get()) {
                    throw IOException("Simulated transient read failure")
                }
                backingState.collect { emit(it) }
            }

            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
                val next = transform(backingState.value)
                backingState.value = next
                return next
            }
        }

        val flakyPreferences = UserPreferencesDataStore(app, flakyStore)
        // After 3 retries of IOException with no cached profile, profileStorageState transitions to ReadError
        waitUntil(timeoutMs = 5_000L) { flakyPreferences.profileStorageState.value is ProfileStorageState.ReadError }

        // Now clear failure, save profile, and call retryReadProfile() to revive stream
        shouldFail.set(false)
        flakyPreferences.saveOnboardingProfile(
            UserProfile(
                sex = BiologicalSex.FEMALE,
                age = 34,
                heightCm = 166,
                currentWeightKg = 60f,
                targetWeightKg = 58f,
                activityLevel = ActivityLevel.ACTIVE,
                goalType = GoalType.MAINTAIN,
                onboardingCompleted = true,
            ),
        )
        assertTrue(flakyPreferences.retryReadProfile())

        waitUntil { flakyPreferences.profileStorageState.value is ProfileStorageState.Loaded }
        waitUntil { flakyPreferences.userProfileFlow.first().age == 34 }
        assertEquals(34, flakyPreferences.userProfileFlow.first().age)
        assertEquals(BiologicalSex.FEMALE, flakyPreferences.userProfileFlow.first().sex)
    }

    @Test
    fun backupValidation_sanitizesUpperBoundsMicronutrientsAndSeparatesFavoritesFromCustomFoods() = runBlocking {
        val customFood = FoodItem(
            id = 500L,
            name = "Aşırı Mikrolu Özel Besin",
            subtitle = "Özel besin",
            category = FoodCategory.CUSTOM,
            caloriesPer100g = 200,
            proteinPer100g = 10f,
            carbsPer100g = 20f,
            fatPer100g = 8f,
            defaultUnitLabel = "1 Porsiyon",
            defaultUnitGrams = 150f,
            alternateUnits = (1..20).map { ServingUnit("Birim $it", 50f * it) },
            isCustom = true,
            isFavorite = true,
            fiberPer100g = 500f,
            sodiumMgPer100g = 999_999f,
            vitaminCMgPer100g = -5f,
        )
        val favoriteCatalogFood = FoodItem(
            id = 501L,
            name = "Sütaş Ayran",
            subtitle = "Sütaş · İçecekler",
            category = FoodCategory.DRINKS,
            caloriesPer100g = 32,
            proteinPer100g = 2f,
            carbsPer100g = 2f,
            fatPer100g = 1.8f,
            defaultUnitLabel = "1 Su Bardağı",
            defaultUnitGrams = 200f,
            isCustom = false,
            isFavorite = true,
            catalogCode = "TR0030",
        )
        val absurdMeal = MealLogItem(
            id = 1L,
            dateIso = "2026-11-28",
            mealType = MealType.LUNCH,
            foodId = null,
            foodName = "Abartılı Kayıt",
            unitLabel = "1 Porsiyon",
            multiplier = 500f,
            totalGrams = 250_000f,
            calories = 999_999,
            proteinGrams = 99_999f,
            carbsGrams = 99_999f,
            fatGrams = 99_999f,
            timestampMillis = 1_795_800_000_000L,
        )
        val rawGramMeal = MealLogItem(
            id = 2L,
            dateIso = "2026-11-28",
            mealType = MealType.DINNER,
            foodId = null,
            foodName = "Serbest Gramaj Tavuk",
            unitLabel = "1 Gram",
            multiplier = 350f,
            totalGrams = 350f,
            calories = 580,
            proteinGrams = 108f,
            carbsGrams = 0f,
            fatGrams = 12f,
            timestampMillis = 1_795_810_000_000L,
        )

        val payload = NutraBackupPayload(
            version = 2,
            exportedAtDateIso = "2026-11-29",
            userProfile = UserProfile(age = 28),
            customFoods = listOf(customFood, favoriteCatalogFood),
            mealLogs = listOf(absurdMeal, rawGramMeal),
            waterLogs = mapOf("2026-11-28" to 2500),
            weightEntries = emptyList(),
        )

        val rawJson = testJson.encodeToString(payload)
        val result = repository.inspectBackupStream(ByteArrayInputStream(rawJson.toByteArray(Charsets.UTF_8)))
        assertTrue("Expected Success, got $result", result is AppResult.Success)
        val report = (result as AppResult.Success).data

        // Favorite catalog item should NOT inflate validCustomFoods or skippedCustomFoods
        assertEquals(1, report.validCustomFoods)
        assertEquals(1, report.validFavoriteFoods)
        assertEquals(0, report.skippedCustomFoods)

        // Import applies upper-bound & micronutrient sanitization when persisting to Room
        val importRes = repository.importBackupPayload(report.payload)
        assertTrue("Expected Success, got $importRes", importRes is AppResult.Success)

        val importedFoods = database.nutraDao().getAllFoodsSnapshot().map { it.toDomain() }
        val sanitizedCustom = importedFoods.first { it.isCustom && it.name == "Aşırı Mikrolu Özel Besin" }
        assertEquals(12, sanitizedCustom.alternateUnits.size)
        assertTrue((sanitizedCustom.fiberPer100g ?: 0f) <= 100f)
        assertTrue((sanitizedCustom.sodiumMgPer100g ?: 0f) <= 50_000f)
        assertEquals(0f, sanitizedCustom.vitaminCMgPer100g ?: -1f, 0.001f)

        val importedMeals = database.nutraDao().getAllMealLogsSnapshot().map { it.toDomain() }
        val sanitizedAbsurdMeal = importedMeals.first { it.foodName == "Abartılı Kayıt" }
        assertTrue(sanitizedAbsurdMeal.multiplier <= 50f)
        assertTrue(sanitizedAbsurdMeal.totalGrams <= 10_000f)
        assertTrue(sanitizedAbsurdMeal.calories <= 25_000)

        // Raw-gram meal with multiplier=350 must NOT be truncated down to 50!
        val sanitizedRawMeal = importedMeals.first { it.foodName == "Serbest Gramaj Tavuk" }
        assertEquals(350f, sanitizedRawMeal.multiplier, 0.01f)
        assertEquals(350f, sanitizedRawMeal.totalGrams, 0.01f)
    }

    @Test
    fun backupImport_clearsAndTracksMetabolismSnapshotsCleanly() = runBlocking {
        val snap = MetabolismSnapshotRecord(
            dateIso = "2026-11-28",
            estimatedTdeeKcal = 2480,
            uncertaintyKcal = 95,
            priorTdeeKcal = 2400,
            trendWeightKg = 77.5f,
            confidenceScore = 82,
            qualityLevel = "HIGH",
            updatedAtMillis = 1_795_800_000_000L,
        )
        repository.saveMetabolismSnapshots(listOf(snap))
        assertEquals(1, database.nutraDao().getAllMetabolismSnapshotsSnapshot().size)

        val payload = NutraBackupPayload(
            version = 2,
            exportedAtDateIso = "2026-11-29",
            userProfile = UserProfile(age = 29, onboardingCompleted = true),
            customFoods = emptyList(),
            mealLogs = emptyList(),
            waterLogs = mapOf("2026-11-29" to 1500),
            weightEntries = emptyList(),
        )
        val result = repository.importBackupPayload(payload)
        assertTrue("Expected Success, got $result", result is AppResult.Success)
        assertEquals(0, database.nutraDao().getAllMetabolismSnapshotsSnapshot().size)
    }

    @Test
    fun waterReminderScheduler_setsNewTaskFlagAndHandlesDstFallBackOverlapSafely() {
        val scheduler = WaterReminderScheduler(app)
        val intent = scheduler.buildNotificationSettingsIntent()
        assertTrue((intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)

        // America/New_York DST fall-back: 2026-11-01 01:30 occurs TWICE (EDT -04:00 then EST -05:00)
        val zone = ZoneId.of("America/New_York")
        val nowOverlap = ZonedDateTime.of(2026, 11, 1, 0, 45, 0, 0, zone)
        val settings = WaterReminderSettings(
            enabled = true,
            intervalMinutes = 60,
            startHour = 0,
            startMinute = 0,
            endHour = 23,
            endMinute = 0,
        )
        val triggerMillis = scheduler.computeNextTriggerEpochMillis(
            now = nowOverlap,
            settings = settings,
        )
        assertNotNull(triggerMillis)
        assertTrue(
            "Trigger must always be strictly in the future across DST overlap",
            triggerMillis!! >= nowOverlap.toInstant().toEpochMilli() + 5_000L,
        )
    }

    @Test
    fun turkishCulinaryClassifier_fixesAllTenSubstringCollisionsAndPortionSnapping() {
        fun customFood(
            name: String,
            category: FoodCategory,
            unitLabel: String = "1 Porsiyon",
            unitGrams: Float = 150f,
            kcal: Int = 180,
            p: Float = 12f,
            c: Float = 15f,
            f: Float = 6f,
        ) = FoodItem(
            id = name.hashCode().toLong().let { if (it == 0L) 1L else kotlin.math.abs(it) },
            name = name,
            subtitle = "Özel besin",
            category = category,
            caloriesPer100g = kcal,
            proteinPer100g = p,
            carbsPer100g = c,
            fatPer100g = f,
            defaultUnitLabel = unitLabel,
            defaultUnitGrams = unitGrams,
            isCustom = true,
            allergenVerified = false,
        )

        // 1. "kek" vs "Kekikli Tavuk" (must NOT trigger GLUTEN/EGG or COOKING_INGREDIENT_ONLY)
        val kekikliTavuk = classifier.classifySingle(customFood("Kekikli Izgara Tavuk", FoodCategory.MEAT_POULTRY))
        assertEquals(EdibilityStatus.READY_TO_EAT, kekikliTavuk.edibility)
        assertFalse(AllergenTag.GLUTEN in kekikliTavuk.allergens)
        assertFalse(AllergenTag.EGG in kekikliTavuk.allergens)

        // 2. "lor" vs "Kalorisiz İçecek" (must NOT trigger DAIRY)
        val kalorisiz = classifier.classifySingle(customFood("Kalorisiz Meyveli İçecek", FoodCategory.DRINKS, kcal = 5))
        assertFalse(AllergenTag.DAIRY in kalorisiz.allergens)
        assertEquals(MealRole.BEVERAGE, kalorisiz.role)

        // 3. "etli" vs "Şerbetli Tatlı" (must NOT trigger containsRedMeat)
        val serbetli = classifier.classifySingle(customFood("Şerbetli Cevizli Tatlı", FoodCategory.SNACKS_SWEETS))
        assertFalse(serbetli.containsRedMeat)

        // 4. "adana" / "urfa" vs "Adana Şalgamı" / "Urfa Biberi" (must NOT trigger containsRedMeat)
        val salgam = classifier.classifySingle(customFood("Adana Şalgam Suyu", FoodCategory.DRINKS, kcal = 10))
        assertFalse(salgam.containsRedMeat)
        val urfaBiber = classifier.classifySingle(customFood("Közlenmiş Urfa Biberi", FoodCategory.VEGETABLES, kcal = 30))
        assertFalse(urfaBiber.containsRedMeat)

        // 5. "cig" / "kiyma" vs "Kuzu Ciğeri Kavurma" & "Kıymalı Izgara Köfte" (must stay READY_TO_EAT)
        val ciger = classifier.classifySingle(customFood("Kuzu Ciğeri Kavurma", FoodCategory.MEAT_POULTRY))
        assertEquals(EdibilityStatus.READY_TO_EAT, ciger.edibility)
        val kiymali = classifier.classifySingle(customFood("Kıymalı Izgara Köfte", FoodCategory.MEAT_POULTRY))
        assertEquals(EdibilityStatus.READY_TO_EAT, kiymali.edibility)

        // 6. "arpa" vs "Arpacık Sebze Güveci" (must NOT trigger GLUTEN)
        val arpacik = classifier.classifySingle(customFood("Arpacık Sebze Güveci", FoodCategory.HOME_COOKED))
        assertFalse(AllergenTag.GLUTEN in arpacik.allergens)

        // 7. "unlu" vs "Kavunlu Yoğurt" / "Günlük Süt" (must NOT trigger GLUTEN)
        val kavunlu = classifier.classifySingle(customFood("Kavunlu Yoğurt", FoodCategory.BREAKFAST))
        assertFalse(AllergenTag.GLUTEN in kavunlu.allergens)
        val gunlukSut = classifier.classifySingle(customFood("Günlük Tam Yağlı Süt", FoodCategory.DRINKS, kcal = 60))
        assertFalse(AllergenTag.GLUTEN in gunlukSut.allergens)

        // 8. "Etli Çiğ Köfte" MUST trigger containsRedMeat (unlike meatless Çiğ Köfte)
        val etliCigKofte = classifier.classifySingle(customFood("Etli Çiğ Köfte", FoodCategory.SALAD_MEZE))
        assertTrue(etliCigKofte.containsRedMeat)

        // 9. "1 Su Bardağı" must NOT match "bar" as indivisible piece in PortionOptimizer
        val ayran = classifier.classifySingle(
            customFood("Ayran", FoodCategory.DRINKS, unitLabel = "1 Su Bardağı", unitGrams = 200f, kcal = 40, p = 2f, c = 2.5f, f = 2f),
        )
        val builtPortion = PortionOptimizer().buildPortionWithGrams(
            classified = ayran,
            grams = 300f,
            preferHouseholdSnap = true,
        )
        // 300g = 1.5 Su Bardağı (must NOT snap to integer 2.0x = 400g due to "bar" colliding with "bardağı")
        assertEquals(1.5f, builtPortion.multiplier, 0.01f)
        assertEquals(300f, builtPortion.totalGrams, 1f)

        // 10. Catalog TR0210 (Börek) is MAIN_COMPOSITE_DISH, TR0965 (Dondurulmuş Börek) is COOKING_INGREDIENT_ONLY
        val catalog = TurkishFoodSeedCatalog.initialFoods.mapIndexed { i, f -> f.copy(id = (i + 1).toLong()) }
        val byCode = classifier.classifyCatalog(catalog).associateBy { it.food.catalogCode }
        assertEquals(MealRole.MAIN_COMPOSITE_DISH, byCode.getValue("TR0210").role)
        assertEquals(EdibilityStatus.COOKING_INGREDIENT_ONLY, byCode.getValue("TR0965").edibility)

        // 11. Breakfast recommendations must NEVER include HOME_COOKED (like TR0630 Taze Fasulye Yemeği) as a side
        val engine = MealRecommendationEngine(classifier, UserEatingProfileLearner(), PortionOptimizer())
        val breakfastReport = engine.generateRecommendations(
            profile = UserProfile(onboardingCompleted = true),
            dailySummary = DailyNutritionSummary("2026-11-29", MacroGoals(), emptyList(), 0),
            mealType = MealType.BREAKFAST,
            catalogFoods = catalog,
            historicalLogs = emptyList(),
            feedbackRecords = emptyList(),
            today = LocalDate.of(2026, 11, 29),
            variationSeed = 0,
        )
        val breakfastFoods = breakfastReport.recommendations.flatMap { it.items }.map { it.food }
        assertTrue(breakfastFoods.isNotEmpty())
        assertTrue(
            "Breakfast recommendations must never include HOME_COOKED dishes",
            breakfastFoods.none { it.category == FoodCategory.HOME_COOKED },
        )
        val domates = byCode.getValue("TR0371")
        assertEquals(CulinarySubRole.FRESH_SALAD_VEG, domates.subRole)
        assertTrue(MealType.BREAKFAST in domates.food.preferredMealTypes)
    }

    @Test
    fun domainModelsAndBudget_guardAgainstNaNAndInfinityWithoutCrashing() {
        val nanItem = MealLogItem(
            id = 1L,
            dateIso = "2026-11-29",
            mealType = MealType.LUNCH,
            foodId = 1L,
            foodName = "Test",
            unitLabel = "100g",
            multiplier = 1f,
            totalGrams = 100f,
            calories = 100,
            proteinGrams = Float.NaN,
            carbsGrams = Float.POSITIVE_INFINITY,
            fatGrams = -5f,
            timestampMillis = 1_000L,
        )
        val mealSummary = MealSummary(MealType.LUNCH, listOf(nanItem))
        assertTrue(mealSummary.totalProtein.isFinite() && mealSummary.totalProtein == 0f)
        assertTrue(mealSummary.totalCarbs.isFinite() && mealSummary.totalCarbs == 0f)
        assertTrue(mealSummary.totalFat.isFinite() && mealSummary.totalFat == 0f)

        val daily = DailyNutritionSummary("2026-11-29", MacroGoals(), listOf(mealSummary), 0)
        assertTrue(daily.consumedProtein.isFinite())
        assertTrue(daily.consumedCarbs.isFinite())
        assertTrue(daily.consumedFat.isFinite())

        val preview = DailyGoalImpactPreview(
            caloriesBefore = 400,
            caloriesAfter = 1200,
            calorieGoal = 2000,
            proteinBefore = 20f,
            proteinAfter = Float.NaN,
            proteinGoal = 150,
            carbsBefore = 40f,
            carbsAfter = 100f,
            carbsGoal = 200,
            fatBefore = 15f,
            fatAfter = 40f,
            fatGoal = 65,
            impactSummary = "",
        )
        assertEquals(0, preview.proteinPercentAfter)

        val combo = SmartComboSuggestion(
            id = "test",
            title = "Test",
            subtitle = "Test alt başlık",
            items = emptyList(),
            coOccurrenceCount = 1,
        )
        assertEquals(0, combo.totalCalories)
    }

    @Test
    fun contextualRanker_uses14DayHalfLifeRecencyDecay() {
        val ranker = ContextualMealRankerAndComboEngine()
        val foodRecent = FoodItem(
            id = 1L, name = "Tavuk A", subtitle = "Test", category = FoodCategory.MEAT_POULTRY,
            caloriesPer100g = 165, proteinPer100g = 31f, carbsPer100g = 0f, fatPer100g = 3.6f,
            defaultUnitLabel = "1 Porsiyon", defaultUnitGrams = 150f,
            preferredMealTypes = setOf(MealType.LUNCH),
        )
        val foodOld = foodRecent.copy(id = 2L, name = "Tavuk B")
        val now = 1_795_850_000_000L
        val oneDayMs = 86_400_000L

        // foodRecent logged 1x in LUNCH 1 day ago (recency ≈ +57) vs foodOld logged 1x in LUNCH 60 days ago (recency ≈ +3)
        // plus 1 extra DINNER log (+35 global): 14-day half-life decay makes +54 recency beat +35 extra global count!
        val history = listOf(
            MealLogItem(1L, "2026-11-28", MealType.LUNCH, 1L, "Tavuk A", "1 Porsiyon", 1f, 150f, 248, 46f, 0f, 5f, now - oneDayMs),
            MealLogItem(2L, "2026-09-30", MealType.LUNCH, 2L, "Tavuk B", "1 Porsiyon", 1f, 150f, 248, 46f, 0f, 5f, now - 60 * oneDayMs),
            MealLogItem(3L, "2026-09-29", MealType.DINNER, 2L, "Tavuk B", "1 Porsiyon", 1f, 150f, 248, 46f, 0f, 5f, now - 61 * oneDayMs),
        )
        val stats = ranker.prepareMealUsageStats(history, MealType.LUNCH)
        val ranked = ranker.rankFoodsWithStats(
            allFoods = listOf(foodOld, foodRecent),
            stats = stats,
            mealType = MealType.LUNCH,
            query = "",
            selectedCategory = FoodCategory.ALL,
        )
        assertEquals(foodRecent.id, ranked[0].id)
    }

    @Test
    fun onboardingViewModel_persistsCustomGoalsInSavedStateAndLocksAdolescentCalories() {
        val savedState = SavedStateHandle()
        val vm1 = OnboardingViewModel(savedState, preferences, repository, calculator)
        vm1.setAge(26)
        vm1.setCustomCalories(2450)
        vm1.setCustomWater(3100)

        // Simulate process death & recreation with same SavedStateHandle
        val vm2 = OnboardingViewModel(savedState, preferences, repository, calculator)
        assertEquals(2450, vm2.uiState.value.customGoals.calories)
        assertEquals(3100, vm2.uiState.value.customGoals.waterMl)

        // Under-18 observation mode must block custom calorie/macro overrides while still allowing water adjustments
        vm2.setAge(16)
        assertTrue(vm2.uiState.value.isAdolescentObservationMode)
        val baseCal = vm2.uiState.value.customGoals.calories
        vm2.setCustomCalories(1200)
        assertEquals(baseCal, vm2.uiState.value.customGoals.calories)
        vm2.setCustomWater(2600)
        assertEquals(2600, vm2.uiState.value.customGoals.waterMl)
    }

    @Test
    fun profileAndAnalyticsViewModels_enforceAdolescentTransitionAndScopedFeedback() = runBlocking {
        val profileVm = ProfileViewModel(preferences, repository, calculator, WaterReminderScheduler(app))
        val collectJob = launch { profileVm.uiState.collect {} }

        val adultDeficitGoals = calculator.calculateGoals(
            sex = BiologicalSex.MALE, age = 28, heightCm = 178, weightKg = 80f,
            activityLevel = ActivityLevel.MODERATE, goalType = GoalType.LOSE_WEIGHT,
        )
        preferences.saveOnboardingProfile(
            UserProfile(
                sex = BiologicalSex.MALE, age = 28, heightCm = 178,
                currentWeightKg = 80f, targetWeightKg = 74f,
                activityLevel = ActivityLevel.MODERATE, goalType = GoalType.LOSE_WEIGHT,
                goals = adultDeficitGoals, onboardingCompleted = true,
            ),
        )
        waitUntil { !profileVm.uiState.value.isLoading && profileVm.uiState.value.profile.age == 28 }

        // Transition to age 16 with recalculateGoals=false -> MUST force MAINTAIN and recalculate maintenance calories!
        profileVm.updateBodyProfile(
            sex = BiologicalSex.MALE,
            age = 16,
            heightCm = 178,
            currentWeightKg = 80f,
            targetWeightKg = 74f,
            activityLevel = ActivityLevel.MODERATE,
            goalType = GoalType.LOSE_WEIGHT,
            recalculateGoals = false,
        )
        waitUntil { profileVm.uiState.value.profile.age == 16 }
        val updatedProfile = profileVm.uiState.value.profile
        assertEquals(GoalType.MAINTAIN, updatedProfile.goalType)
        assertTrue(
            "Adolescent maintenance calories must exceed prior adult weight-loss deficit",
            updatedProfile.goals.calories > adultDeficitGoals.calories,
        )

        // Adaptive approval routed through ProfileViewModel.updateDailyGoals must persist lastAdaptiveReviewDateIso & scope feedback to DAILY_GOALS
        val proposed = updatedProfile.goals.copy(calories = updatedProfile.goals.calories + 100)
        profileVm.updateDailyGoals(proposed, GoalChangeSource.ADAPTIVE_APPROVED)
        waitUntil {
            preferences.getSnapshot().lastAdaptiveReviewDateIso == LocalDate.now().toString() &&
                profileVm.uiState.value.feedback?.scope == ProfileFeedbackScope.DAILY_GOALS
        }
        assertEquals(LocalDate.now().toString(), preferences.getSnapshot().lastAdaptiveReviewDateIso)
        assertEquals(ProfileFeedbackScope.DAILY_GOALS, profileVm.uiState.value.feedback?.scope)
        collectJob.cancel()

        // AnalyticsViewModel feedback isolation: WEIGHT_HISTORY feedback must not appear in ANALYTICS_ROOT uiState
        val analyticsVm = AnalyticsViewModel(
            savedStateHandle = SavedStateHandle(),
            nutritionRepository = repository,
            preferencesDataStore = preferences,
            weightTrendCalculator = WeightTrendCalculator(),
            adaptiveMetabolismEngine = AdaptiveMetabolismEngine(calculator),
        )
        val analyticsCollect = launch { analyticsVm.uiState.collect {} }
        analyticsVm.logNewWeight(77.3f, scope = AnalyticsFeedbackScope.WEIGHT_HISTORY)
        waitUntil { analyticsVm.weightHistoryFeedback.value.first != null }
        assertNull(analyticsVm.uiState.value.feedbackMessage)
        assertNull(analyticsVm.metabolismFeedback.value.first)
        analyticsCollect.cancel()
    }
}
