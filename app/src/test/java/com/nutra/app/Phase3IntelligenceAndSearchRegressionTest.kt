package com.nutra.app

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nutra.app.core.database.FoodFeedbackEntity
import com.nutra.app.core.database.FoodItemEntity
import com.nutra.app.core.database.MealLogEntity
import com.nutra.app.core.database.MealLogFoodMicroRow
import com.nutra.app.core.database.NutraDatabase
import com.nutra.app.core.database.TurkishFoodSeedCatalog
import com.nutra.app.core.datastore.UserPreferencesDataStore
import com.nutra.app.domain.bloodlab.BloodLabAnalyticsEngine
import com.nutra.app.domain.bloodlab.BloodLabReferencePolicy
import com.nutra.app.domain.intelligence.CulinarySubRole
import com.nutra.app.domain.intelligence.EdibilityStatus
import com.nutra.app.domain.intelligence.FoodCulinaryClassifier
import com.nutra.app.domain.intelligence.MealRecommendationEngine
import com.nutra.app.domain.intelligence.MealRole
import com.nutra.app.domain.intelligence.PortionOptimizer
import com.nutra.app.domain.intelligence.UserEatingProfileLearner
import com.nutra.app.domain.micronutrient.MicronutrientAnalyticsEngine
import com.nutra.app.domain.micronutrient.MicronutrientIntakeStatus
import com.nutra.app.domain.micronutrient.MicronutrientReferencePolicy
import com.nutra.app.domain.model.AllergenTag
import com.nutra.app.domain.model.BiologicalSex
import com.nutra.app.domain.model.BiomarkerType
import com.nutra.app.domain.model.BiomarkerUnit
import com.nutra.app.domain.model.BloodLabMeasurement
import com.nutra.app.domain.model.BloodLabRangeOption
import com.nutra.app.domain.model.BloodLabSession
import com.nutra.app.domain.model.BloodLabSessionWithMeasurements
import com.nutra.app.domain.model.DailyNutritionSummary
import com.nutra.app.domain.model.DietStyle
import com.nutra.app.domain.model.DietaryProfile
import com.nutra.app.domain.model.FastingState
import com.nutra.app.domain.model.FoodCategory
import com.nutra.app.domain.model.FoodFeedbackStatus
import com.nutra.app.domain.model.FoodItem
import com.nutra.app.domain.model.GoalType
import com.nutra.app.domain.model.MacroGoals
import com.nutra.app.domain.model.MealLogItem
import com.nutra.app.domain.model.MealSummary
import com.nutra.app.domain.model.MealType
import com.nutra.app.domain.model.MicronutrientType
import com.nutra.app.domain.model.SupplementDefinition
import com.nutra.app.domain.model.SupplementLogEntry
import com.nutra.app.domain.model.SupplementNutrientAmount
import com.nutra.app.domain.model.UserProfile
import com.nutra.app.domain.repository.NutritionRepository
import com.nutra.app.domain.usecase.ContextualMealRankerAndComboEngine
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
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
class Phase3IntelligenceAndSearchRegressionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val today = LocalDate.of(2026, 12, 24)
    private val refPolicy = MicronutrientReferencePolicy()
    private val microEngine = MicronutrientAnalyticsEngine(refPolicy)
    private val labPolicy = BloodLabReferencePolicy()
    private val labEngine = BloodLabAnalyticsEngine(labPolicy)
    private val classifier = FoodCulinaryClassifier()
    private val learner = UserEatingProfileLearner(refPolicy)
    private val recEngine = MealRecommendationEngine(classifier, learner, PortionOptimizer())
    private val ranker = ContextualMealRankerAndComboEngine(classifier)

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
        val prefsFile = File(tempFolder.newFolder("p3_ds_${UUID.randomUUID()}"), "nutra_p3.preferences_pb")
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
    fun catalogV5_fixesAllergensLiquidsMacrosDedupsAndAddsVeganStaples() {
        val foods = TurkishFoodSeedCatalog.initialFoods
        val byCode = foods.associateBy { it.catalogCode }
        assertEquals(632, foods.size)

        // Allergen & diet flag fixes (7 items)
        assertTrue(AllergenTag.GLUTEN in byCode.getValue("TR0884").allergens)
        assertTrue(byCode.getValue("TR0673").allergens.containsAll(setOf(AllergenTag.GLUTEN, AllergenTag.LEGUMES)))
        assertTrue(AllergenTag.GLUTEN in byCode.getValue("TR0241").allergens)
        assertTrue(byCode.getValue("TR0236").allergens.containsAll(setOf(AllergenTag.GLUTEN, AllergenTag.TREE_NUTS)))
        assertTrue(byCode.getValue("TR0677").allergens.containsAll(setOf(AllergenTag.DAIRY, AllergenTag.GLUTEN)))
        assertTrue(byCode.getValue("TR0677").dietFlags.containsDairy)
        assertTrue(AllergenTag.DAIRY in byCode.getValue("TR0086").allergens)
        assertTrue(byCode.getValue("TR0086").dietFlags.containsDairy)
        assertTrue(byCode.getValue("TR0251").allergens.containsAll(setOf(AllergenTag.GLUTEN, AllergenTag.SOY, AllergenTag.TREE_NUTS)))
        assertFalse(byCode.getValue("TR0251").dietFlags.containsAnimalProduct)

        // Liquids switched to ml
        assertEquals(53, foods.count { it.isLiquid })
        assertTrue(byCode.getValue("TR0459").isLiquid)
        assertEquals(200f, byCode.getValue("TR0459").defaultUnitGrams, 0.01f)
        assertTrue(byCode.getValue("TR0464").isLiquid)
        assertTrue(byCode.getValue("TR0465").isLiquid)
        assertEquals(15f, byCode.getValue("TR0465").defaultUnitGrams, 0.01f)
        assertFalse(byCode.getValue("TR0080").isLiquid)
        assertFalse(byCode.getValue("TR0280").isLiquid)

        // Macro / portion fixes
        val lor = byCode.getValue("TR0467")
        assertEquals(115, lor.caloriesPer100g)
        assertEquals(50f, lor.defaultUnitGrams, 0.01f)
        val bread = byCode.getValue("TR0122")
        assertEquals(30f, bread.defaultUnitGrams, 0.01f)
        assertEquals(433f, bread.sodiumMgPer100g ?: 0f, 0.1f)
        assertEquals(132, byCode.getValue("TR0587").caloriesPer100g)
        assertEquals(120f, byCode.getValue("TR0389").defaultUnitGrams, 0.01f)

        // Duplicates removed & zero duplicate names remain
        assertNull(byCode["TR0965"])
        assertNull(byCode["TR0863"])
        assertNull(byCode["TR0855"])
        assertEquals(foods.size, foods.map { it.name.lowercase().trim() }.toSet().size)

        // 14 new generic vegan protein & plant-milk staples
        for (i in 1001..1014) {
            val item = byCode.getValue("TR$i")
            assertNull("Vegan staple TR$i must be generic", item.brand)
            assertFalse("Vegan staple TR$i must be plant-only", item.dietFlags.containsAnimalProduct)
            assertEquals(0f, item.vitaminB12McgPer100g ?: -1f, 0.001f)
        }
    }

    @Test
    fun catalogSynchronizer_redirectsDeprecatedV4DuplicatesAndMergesFeedbackAndLogs() = runBlocking {
        val dao = database.nutraDao()
        val oldDupId = dao.insertFood(
            FoodItemEntity(
                name = "Superfresh Ispanaklı Rulo Börek",
                subtitle = "Eski v4 kopya",
                normalizedSearchText = "superfresh ispanakli rulo borek",
                category = "HOME_COOKED",
                caloriesPer100g = 206,
                proteinPer100g = 5.7f,
                carbsPer100g = 29.6f,
                fatPer100g = 7.1f,
                defaultUnitLabel = "100 Gram",
                defaultUnitGrams = 100f,
                alternateUnitsJson = "[]",
                preferredMealTypesCsv = "LUNCH,DINNER",
                isFavorite = true,
                catalogCode = "TR0965",
                allergenVerified = true,
                catalogVersion = 4,
            ),
        )
        val keptId = dao.insertFood(
            FoodItemEntity(
                name = "Superfresh Ispanaklı Rulo Börek",
                subtitle = "Asıl kayıt",
                normalizedSearchText = "superfresh ispanakli rulo borek",
                category = "HOME_COOKED",
                caloriesPer100g = 288,
                proteinPer100g = 6.4f,
                carbsPer100g = 36f,
                fatPer100g = 13f,
                defaultUnitLabel = "100 Gram",
                defaultUnitGrams = 100f,
                alternateUnitsJson = "[]",
                preferredMealTypesCsv = "LUNCH,DINNER",
                isFavorite = false,
                catalogCode = "TR0210",
                allergenVerified = true,
                catalogVersion = 4,
            ),
        )
        dao.insertMealLog(
            MealLogEntity(
                dateIso = today.toString(),
                mealType = "LUNCH",
                foodId = oldDupId,
                foodName = "Superfresh Ispanaklı Rulo Börek",
                unitLabel = "100 Gram",
                multiplier = 1f,
                totalGrams = 100f,
                calories = 206,
                proteinGrams = 5.7f,
                carbsGrams = 29.6f,
                fatGrams = 7.1f,
                timestampMillis = 1000L,
            ),
        )
        dao.upsertFoodFeedback(
            FoodFeedbackEntity(
                foodKey = "TR0965",
                foodId = oldDupId,
                foodName = "Superfresh Ispanaklı Rulo Börek",
                status = FoodFeedbackStatus.PINNED.name,
                acceptedCount = 3,
                dismissedCount = 1,
                updatedAtMillis = 2000L,
            ),
        )

        repository.ensureCatalogSeeded()

        val allFoods = dao.getAllFoodsSnapshot()
        assertEquals(TurkishFoodSeedCatalog.EXPECTED_CATALOG_SIZE, dao.countCatalogSeedFoods())
        assertNull("TR0965 must be removed after v5 sync", allFoods.firstOrNull { it.catalogCode == "TR0965" })
        val surviving = allFoods.first { it.catalogCode == "TR0210" }
        assertEquals(keptId, surviving.id)
        assertTrue("Favorite flag from TR0965 must merge into TR0210", surviving.isFavorite)
        assertEquals(keptId, dao.getAllMealLogsSnapshot().first().foodId)
        assertNull(dao.findFoodFeedbackByKey("TR0965"))
        val mergedFb = dao.findFoodFeedbackByKey("TR0210")
        assertNotNull(mergedFb)
        assertEquals(FoodFeedbackStatus.PINNED.name, mergedFb!!.status)
        assertEquals(keptId, mergedFb.foodId)
        assertEquals(3, mergedFb.acceptedCount)
    }

    @Test
    fun clinicalEngines_enforceUlVeganTargetsCommonDenominatorOneSidedRefAndAboveRefConflicts() {
        val veganFemale = UserProfile(
            sex = BiologicalSex.FEMALE,
            age = 27,
            goals = MacroGoals(calories = 1600),
            dietaryProfile = DietaryProfile(dietStyle = DietStyle.VEGAN),
        )
        // Vegan 1.8x Iron (18 * 1.8 = 32.4), 1.5x Zinc (8 * 1.5 = 12.0), deficit-friendly Fiber floor (>= 25g)
        assertEquals(32.4f, refPolicy.defaultTargetFor(MicronutrientType.IRON, veganFemale), 0.1f)
        assertEquals(12.0f, refPolicy.defaultTargetFor(MicronutrientType.ZINC, veganFemale), 0.1f)
        assertTrue(refPolicy.defaultTargetFor(MicronutrientType.FIBER, veganFemale) >= 25f)

        // Magnesium supplement UL (> 350 mg/day) + incomplete today excluded + tiny 50mg supplement does NOT hide LOW_CONFIDENCE
        val mealRows = listOf(
            // Full day yesterday with low micro coverage (200/1200 kcal known)
            MealLogFoodMicroRow(
                today.minusDays(1).toString(), 1L, "Paketli Ürün", 1000, 200f,
                null, 0.5f, null, null, null, null, null, null, null, null,
            ),
            MealLogFoodMicroRow(
                today.minusDays(1).toString(), 2L, "Ispanak", 200, 200f,
                2.5f, null, 150f, 500f, 100f, 3f, 30f, 60f, 0.5f, 0f,
            ),
            // Incomplete today (300 kcal) -> must be excluded from multi-day denominator
            MealLogFoodMicroRow(
                today.toString(), 3L, "Kahvaltı", 300, 100f,
                2f, null, 100f, 200f, 50f, 1f, 5f, 20f, 0.5f, 0f,
            ),
        )
        val suppLogs = listOf(
            SupplementLogEntry(
                id = 1L,
                dateIso = today.minusDays(1).toString(),
                definitionId = 10L,
                supplementName = "Mg + C",
                nutrients = listOf(
                    SupplementNutrientAmount(MicronutrientType.MAGNESIUM, 200f),
                    SupplementNutrientAmount(MicronutrientType.VITAMIN_C, 15f), // Too small to clear LOW_CONFIDENCE
                ),
                doseCount = 2f, // 2 * 200 = 400 mg Mg (> 350 mg supplement UL!)
            ),
        )
        val microRes = microEngine.analyze(
            mealRows = mealRows,
            supplementLogs = suppLogs,
            profile = veganFemale,
            rangeDays = 7,
            todayIso = today.toString(),
        )
        assertEquals("Incomplete today must be excluded", 1, microRes.loggedMealDaysCount)
        val mg = microRes.dietaryItems.first { it.type == MicronutrientType.MAGNESIUM }
        assertTrue("Mg 400mg supplement must trigger UL warning", mg.isAboveUpperLimit)
        assertEquals(MicronutrientIntakeStatus.ELEVATED_UPPER_LIMIT, mg.status)
        assertNotNull(mg.upperLimitWarningText)

        val vitC = microRes.dietaryItems.first { it.type == MicronutrientType.VITAMIN_C }
        assertEquals("Small 30mg supp must NOT suppress LOW_CONFIDENCE", MicronutrientIntakeStatus.LOW_CONFIDENCE, vitC.status)

        // Blood Lab: SODIUM never nudges dietary salt; one-sided custom range; ABOVE_REF conflict; fasting note; pre-lab correlation
        assertTrue(BiomarkerType.SODIUM.relatedDietaryNutrients.isEmpty())
        assertTrue(MicronutrientType.FOLATE in BiomarkerType.HEMOGLOBIN.relatedDietaryNutrients)

        val oneSided = labPolicy.resolveRangeCanonical(BiomarkerType.VITAMIN_D_25OH, veganFemale, customMinCanonical = 35f, customMaxCanonical = null)
        assertTrue(oneSided.isCustomLabRange)
        assertEquals(35f, oneSided.minCanonical, 0.01f)
        assertEquals(100f, oneSided.maxCanonical, 0.01f)

        val sessions = listOf(
            BloodLabSessionWithMeasurements(
                session = BloodLabSession(id = 1L, uid = "s1", dateIso = today.minusDays(10).toString(), fastingState = FastingState.NON_FASTING),
                measurements = listOf(
                    BloodLabMeasurement(1L, 1L, today.minusDays(10).toString(), BiomarkerType.SERUM_IRON, 220f, BiomarkerUnit.UG_DL),
                    BloodLabMeasurement(2L, 1L, today.minusDays(10).toString(), BiomarkerType.SODIUM, 130f, BiomarkerUnit.MMOL_L),
                ),
            ),
        )
        val activeSupps = listOf(
            SupplementDefinition(id = 1L, uid = "d1", name = "Demir Forte", nutrients = listOf(SupplementNutrientAmount(MicronutrientType.IRON, 40f))),
        )
        val preLabRows = listOf(
            MealLogFoodMicroRow(
                today.minusDays(20).toString(), 5L, "Mercimek", 350, 200f,
                7f, null, 20f, 350f, 20f, 3.3f, 2f, 36f, 1.3f, 0f,
            ),
        )
        val labRes = labEngine.analyze(
            sessions = sessions,
            profile = veganFemale,
            rangeOption = BloodLabRangeOption.YEAR_1,
            today = today,
            activeSupplements = activeSupps,
            preLabMealRows = preLabRows,
        )
        assertNull("Hyponatremia must NOT emit dietary sodium soft focus", labRes.softFocusHints[MicronutrientType.SODIUM])
        assertTrue(labRes.aboveRefLimitHints.containsKey(MicronutrientType.IRON))
        assertTrue("Active iron supplement with ABOVE_REF serum iron must emit conflict warning", labRes.supplementConflictWarnings.isNotEmpty())
        val ironSummary = labRes.summariesByType.getValue(BiomarkerType.SERUM_IRON)
        assertNotNull(ironSummary.fastingContextNote)
        assertNotNull(ironSummary.preLabNutritionCorrelation)
    }

    @Test
    fun eightProfilesAcrossFourMeals_passZeroViolationAndSynergyMatrix() {
        val catalog = TestCatalogFixtures.indexedFoods
        val emptySummary = { goals: MacroGoals ->
            DailyNutritionSummary(today.toString(), goals, MealType.entries.map { MealSummary(it, emptyList()) }, 0)
        }

        // Verify Peynirli Börek classifies as MAIN_COMPOSITE_DISH & plain milk is MILK_DRINK
        val peynirliBorek = FoodItem(
            id = 9990L, name = "Peynirli Börek", subtitle = "Ev yapımı", category = FoodCategory.HOME_COOKED,
            caloriesPer100g = 280, proteinPer100g = 10f, carbsPer100g = 32f, fatPer100g = 12f,
            defaultUnitLabel = "1 Dilim", defaultUnitGrams = 100f,
        )
        assertEquals(MealRole.MAIN_COMPOSITE_DISH, classifier.classifySingle(peynirliBorek).role)
        val sut = catalog.first { it.catalogCode == "TR0471" }
        assertEquals(CulinarySubRole.MILK_DRINK, classifier.classifySingle(sut).subRole)

        // Verify LocalTime-aware inferDefaultMealType
        val stdProfile = UserProfile(goals = MacroGoals(calories = 2200))
        assertEquals(MealType.BREAKFAST, recEngine.inferDefaultMealType(emptySummary(stdProfile.goals), stdProfile, LocalTime.of(8, 30)))
        assertEquals(MealType.LUNCH, recEngine.inferDefaultMealType(emptySummary(stdProfile.goals), stdProfile, LocalTime.of(13, 0)))
        assertEquals(MealType.DINNER, recEngine.inferDefaultMealType(emptySummary(stdProfile.goals), stdProfile, LocalTime.of(19, 30)))
        assertEquals(MealType.SNACK, recEngine.inferDefaultMealType(emptySummary(stdProfile.goals), stdProfile, LocalTime.of(22, 0)))

        val profiles = listOf(
            "STANDARD" to stdProfile,
            "VEGAN" to stdProfile.copy(dietaryProfile = DietaryProfile(dietStyle = DietStyle.VEGAN)),
            "GLUTEN_FREE" to stdProfile.copy(dietaryProfile = DietaryProfile(excludedAllergens = setOf(AllergenTag.GLUTEN))),
            "EGG_FREE" to stdProfile.copy(dietaryProfile = DietaryProfile(excludedAllergens = setOf(AllergenTag.EGG))),
            "LOW_CARB" to stdProfile.copy(dietaryProfile = DietaryProfile(dietStyle = DietStyle.LOW_CARB)),
            "ADOLESCENT" to stdProfile.copy(age = 16),
            "PREGNANCY_GUARDRAIL" to stdProfile.copy(sex = BiologicalSex.FEMALE, dietaryProfile = DietaryProfile(specialHealthGuardrail = true)),
            "HALAL_PORK_ALCOHOL_FREE" to stdProfile.copy(dietaryProfile = DietaryProfile(porkAndAlcoholFree = true)),
        )

        val classifiedByKey = classifier.classifyCatalog(catalog).associateBy { it.feedbackKey }
        for ((label, profile) in profiles) {
            for (meal in MealType.entries) {
                val report = recEngine.generateRecommendations(
                    profile = profile,
                    dailySummary = emptySummary(profile.goals),
                    mealType = meal,
                    catalogFoods = catalog,
                    historicalLogs = emptyList(),
                    today = today,
                )
                assertTrue("[$label/$meal] Expected recommendations", report.recommendations.isNotEmpty())
                for (rec in report.recommendations) {
                    for (portion in rec.items) {
                        val cf = classifiedByKey.getValue(portion.feedbackKey)
                        assertEquals("[$label/$meal] ${cf.food.name} must be READY_TO_EAT", EdibilityStatus.READY_TO_EAT, cf.edibility)
                        if (meal == MealType.LUNCH || meal == MealType.DINNER) {
                            assertFalse(
                                "[$label/$meal] Plain MILK_DRINK must not pair with Lunch/Dinner (${cf.food.name})",
                                cf.subRole == CulinarySubRole.MILK_DRINK,
                            )
                        }
                        if (profile.dietaryProfile.dietStyle == DietStyle.VEGAN) {
                            assertFalse("[$label/$meal] Vegan violation: ${cf.food.name}", cf.containsAnimalProduct)
                        }
                        for (alg in profile.dietaryProfile.excludedAllergens) {
                            assertFalse("[$label/$meal] Allergen $alg violation: ${cf.food.name}", alg in cf.allergens)
                        }
                        if (profile.dietaryProfile.porkAndAlcoholFree) {
                            assertFalse("[$label/$meal] Pork/alcohol violation: ${cf.food.name}", cf.containsPorkOrAlcohol)
                        }
                    }
                }
            }
        }

        // Blood-lab synergy: low Ferritin + B12 triggers lab-backed rationale note
        val labHints = mapOf(
            MicronutrientType.IRON to com.nutra.app.domain.micronutrient.MicronutrientFocusHint(
                MicronutrientType.IRON, BiomarkerType.FERRITIN, today.minusDays(20).toString(), "Son Ferritin tahlili referans altı",
            ),
            MicronutrientType.VITAMIN_B12 to com.nutra.app.domain.micronutrient.MicronutrientFocusHint(
                MicronutrientType.VITAMIN_B12, BiomarkerType.VITAMIN_B12, today.minusDays(20).toString(), "Son B12 tahlili referans altı",
            ),
        )
        val labSynced = recEngine.generateRecommendations(
            profile = stdProfile,
            dailySummary = emptySummary(stdProfile.goals),
            mealType = MealType.LUNCH,
            catalogFoods = catalog,
            historicalLogs = emptyList(),
            today = today,
            bloodLabFocusHints = labHints,
        )
        assertTrue(
            "Expected blood-lab priority note mentioning Ferritin",
            labSynced.prioritizedMicronutrientNote?.contains("Ferritin", ignoreCase = true) == true,
        )
    }

    @Test
    fun fiftyQueryTurkishSearchRecall5_customCategoryFilter_andSubsetSmartCombos() {
        val catalog = TestCatalogFixtures.indexedFoods
        val emptyStats = ranker.prepareMealUsageStats(emptyList(), MealType.LUNCH)

        // FoodCategory.CUSTOM excludes favorited catalog foods
        val favCatalogCount = catalog.count { it.isFavorite && !it.isCustom }
        assertTrue("Fixture should have catalog favorites", favCatalogCount > 0)
        val customOnly = ranker.rankFoodsWithStats(catalog, emptyStats, MealType.BREAKFAST, "", FoodCategory.CUSTOM)
        assertTrue("CUSTOM filter must NOT include catalog favorites", customOnly.none { !it.isCustom })

        // Exact 50 realistic Turkish search queries -> expected token substring in top-5 names/brands
        val queries: List<Pair<String, String>> = listOf(
            "elma" to "elma",
            "muz" to "muz",
            "ayran" to "ayran",
            "kefir" to "kefir",
            "yumurta" to "yumurta",
            "menemen" to "menemen",
            "yulaf" to "yulaf",
            "somon" to "somon",
            "bulgur" to "bulgur",
            "mercimek" to "mercimek",
            "nohut" to "nohut",
            "humus" to "humus",
            "kofte" to "köfte",
            "ezine" to "ezine",
            "lor" to "lor",
            "labne" to "labne",
            "kasar" to "kaşar",
            "ceviz" to "ceviz",
            "badem" to "badem",
            "avokado" to "avokado",
            "salatalik" to "salatalık",
            "domates" to "domates",
            "brokoli" to "brokoli",
            "ispanak" to "ıspanak",
            "tavugu" to "tavuk",
            "baligi" to "balı",
            "ekmegi" to "ekme",
            "yogurdu" to "yoğurt",
            "boregi" to "börek",
            "simidi" to "simit",
            "tavuk gogsu" to "tavuk",
            "yulfa" to "yulaf",
            "avokoda" to "avokado",
            "menemn" to "menemen",
            "mercmek" to "mercimek",
            "kefri" to "kefir",
            "brokli" to "brokoli",
            "salatalk" to "salatalık",
            "dardanel" to "dardanel",
            "sutas" to "sütaş",
            "eti" to "eti",
            "lays" to "lay",
            "8690559022374" to "dardanel",
            "tofu" to "tofu",
            "tempeh" to "tempeh",
            "seitan" to "seitan",
            "kinoa" to "kinoa",
            "edamame" to "edamame",
            "badem sutu" to "badem sütü",
            "yulaf sutu" to "yulaf sütü",
        )
        assertEquals(50, queries.size)

        var hits = 0
        val misses = ArrayList<String>()
        for ((q, expected) in queries) {
            val top5 = ranker.rankFoodsWithStats(catalog, emptyStats, MealType.LUNCH, q, FoodCategory.ALL).take(5)
            val matched = top5.any {
                it.name.lowercase(java.util.Locale.forLanguageTag("tr-TR")).contains(expected) ||
                    (it.brand?.lowercase(java.util.Locale.forLanguageTag("tr-TR"))?.contains(expected) == true)
            }
            if (matched) hits++ else misses.add("$q -> $expected (got ${top5.map { it.name }})")
        }
        val recall = hits.toDouble() / queries.size.toDouble()
        assertTrue("Expected Recall@5 >= 0.96 across 50 Turkish queries (got $hits/50 = $recall). Misses: $misses", recall >= 0.96)

        // Subset Smart Combo mining: varying 3-item baskets sharing Yumurta + Peynir surface Yumurta + Peynir combo
        val egg = catalog.first { it.catalogCode == "TR0460" }
        val cheese = catalog.first { it.catalogCode == "TR0850" }
        val bread = catalog.first { it.catalogCode == "TR0122" }
        val olive = catalog.first { it.catalogCode == "TR0332" }
        val cucumber = catalog.first { it.catalogCode == "TR0389" }
        fun log(id: Long, date: LocalDate, f: FoodItem) = MealLogItem(
            id, date.toString(), MealType.BREAKFAST, f.id, f.name, f.defaultUnitLabel, 1f, f.defaultUnitGrams,
            f.caloriesForGrams(f.defaultUnitGrams), f.proteinForGrams(f.defaultUnitGrams),
            f.carbsForGrams(f.defaultUnitGrams), f.fatForGrams(f.defaultUnitGrams), id * 1000L, f.displayUnitSuffix,
        )
        val history = listOf(
            log(1, today.minusDays(1), egg), log(2, today.minusDays(1), cheese), log(3, today.minusDays(1), bread),
            log(4, today.minusDays(2), egg), log(5, today.minusDays(2), cheese), log(6, today.minusDays(2), olive),
            log(7, today.minusDays(3), egg), log(8, today.minusDays(3), cheese), log(9, today.minusDays(3), cucumber),
        )
        val combos = ranker.buildSmartComboSuggestions(MealType.BREAKFAST, emptyList(), history, catalog)
        assertTrue(
            "Subset mining must detect recurring Yumurta + Peynir pair across varying baskets",
            combos.any { combo ->
                val ids = combo.items.mapNotNull { it.foodId }.toSet()
                egg.id in ids && cheese.id in ids && combo.coOccurrenceCount >= 3
            },
        )
    }
}
