package com.nutra.app.feature.intelligence

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nutra.app.core.datastore.UserPreferencesDataStore
import com.nutra.app.core.common.NutraFormatters
import com.nutra.app.domain.bloodlab.BloodLabAnalyticsEngine
import com.nutra.app.domain.bloodlab.BloodLabReferencePolicy
import com.nutra.app.domain.intelligence.FoodCulinaryClassifier
import com.nutra.app.domain.intelligence.HabitMaturity
import com.nutra.app.domain.intelligence.IntelligenceReport
import com.nutra.app.domain.intelligence.MealRecommendation
import com.nutra.app.domain.intelligence.MealRecommendationEngine
import com.nutra.app.domain.intelligence.MicronutrientType
import com.nutra.app.domain.intelligence.NutrientSignalStatus
import com.nutra.app.domain.intelligence.RecommendedFoodPortion
import com.nutra.app.domain.intelligence.UserEatingProfile
import com.nutra.app.domain.intelligence.UserEatingProfileLearner
import com.nutra.app.domain.micronutrient.MicronutrientFocusHint
import com.nutra.app.domain.micronutrient.MicronutrientReferencePolicy
import com.nutra.app.domain.model.BloodLabSessionWithMeasurements
import com.nutra.app.domain.model.ComboFoodEntry
import com.nutra.app.domain.model.DailyNutritionSummary
import com.nutra.app.domain.model.FoodFeedbackRecord
import com.nutra.app.domain.model.FoodFeedbackStatus
import com.nutra.app.domain.model.FoodItem
import com.nutra.app.domain.model.MealLogItem
import com.nutra.app.domain.model.MealType
import com.nutra.app.domain.model.SupplementLogEntry
import com.nutra.app.domain.model.UserProfile
import com.nutra.app.domain.repository.NutritionRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

@Immutable
data class DashboardMealRecommendationPage(
    val mealType: MealType,
    val targetCalories: Int,
    val targetProteinGrams: Float,
    val topRecommendation: MealRecommendation?,
)

@Immutable
data class DashboardIntelligenceCardState(
    val defaultMealType: MealType,
    val maturity: HabitMaturity,
    val mealPages: ImmutableList<DashboardMealRecommendationPage>,
)

@Immutable
data class IntelligenceUiState(
    val isLoading: Boolean = true,
    val selectedDateIso: String = LocalDate.now().toString(),
    val selectedMealType: MealType = MealType.BREAKFAST,
    val report: IntelligenceReport? = null,
    val pinnedFoodKeys: ImmutableSet<String> = persistentSetOf(),
    val portionOverrides: ImmutableMap<String, ImmutableMap<Long, Float>> = persistentMapOf(),
    val lastDislikedFood: RecommendedFoodPortion? = null,
    val feedbackMessage: String? = null,
    val feedbackEventId: Long = 0L,
)

private data class StudioControlState(
    val manualMealType: MealType? = null,
    val variationSeed: Int = 0,
    val swappedRecsById: Map<String, MealRecommendation> = emptyMap(),
    val swappedOutIdsById: Map<String, Set<Long>> = emptyMap(),
    val portionOverrides: ImmutableMap<String, ImmutableMap<Long, Float>> = persistentMapOf(),
    val lastDislikedFood: RecommendedFoodPortion? = null,
    val feedbackMessage: String? = null,
    val feedbackEventId: Long = 0L,
)

private data class DateScopedData(
    val selectedDate: LocalDate,
    val summary: DailyNutritionSummary,
    val logs: List<MealLogItem>,
    val recentSupplements: List<SupplementLogEntry>,
)

private data class BaseRecommendationContext(
    val profile: UserProfile,
    val dateData: DateScopedData,
    val catalog: List<FoodItem>,
    val feedback: List<FoodFeedbackRecord>,
    val defaultMealType: MealType,
    val eatingProfile: UserEatingProfile,
    val bloodLabFocusHints: Map<MicronutrientType, MicronutrientFocusHint>,
    val bloodLabAboveRefNutrients: Set<MicronutrientType>,
)

private data class StudioReportSnapshot(
    val dateIso: String,
    val mealType: MealType,
    val report: IntelligenceReport,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class IntelligenceViewModel @Inject constructor(
    private val nutritionRepository: NutritionRepository,
    private val preferencesDataStore: UserPreferencesDataStore,
    private val recommendationEngine: MealRecommendationEngine,
    private val bloodLabAnalyticsEngine: BloodLabAnalyticsEngine = BloodLabAnalyticsEngine(BloodLabReferencePolicy()),
) : ViewModel() {

    private val fallbackClassifier = FoodCulinaryClassifier()
    private val fallbackLearner = UserEatingProfileLearner(MicronutrientReferencePolicy())

    private val selectedDateFlow = MutableStateFlow(LocalDate.now())
    private val studioControlFlow = MutableStateFlow(StudioControlState())
    private val requestedDashboardMealsFlow = MutableStateFlow<Set<MealType>>(emptySet())
    private val feedbackSeq = AtomicLong(0L)
    private val isLoggingGuard = AtomicBoolean(false)
    @Volatile
    private var latestBaseContext: BaseRecommendationContext? = null

    // Atomic date-scoped triple that NEVER subscribes to water_logs so water taps never wake this pipeline!
    private val dateScopedDataFlow = selectedDateFlow.flatMapLatest { date ->
        val dateIso = date.toString()
        combine(
            nutritionRepository.observeDailySummaryWithoutWater(dateIso),
            nutritionRepository.observeMealLogsInRange(date.minusDays(90).toString(), dateIso),
            nutritionRepository.observeSupplementLogsInRange(date.minusDays(6), date),
        ) { summary, logs, recentSupps ->
            DateScopedData(
                selectedDate = date,
                summary = summary,
                logs = logs,
                recentSupplements = recentSupps,
            )
        }
    }

    // Project only recommendation-relevant profile fields (excludes water, theme, dynamic color, water reminder, metabolism flags)
    private val recommendationProfileFlow = preferencesDataStore.userProfileFlow
        .map { p ->
            UserProfile(
                sex = p.sex,
                age = p.age,
                heightCm = p.heightCm,
                currentWeightKg = p.currentWeightKg,
                targetWeightKg = p.targetWeightKg,
                activityLevel = p.activityLevel,
                goalType = p.goalType,
                goals = p.goals.copy(waterMl = 2500),
                onboardingCompleted = true,
                dietaryProfile = p.dietaryProfile,
                micronutrientGoalOverrides = p.micronutrientGoalOverrides,
            )
        }
        .distinctUntilChanged()

    // Shared catalog & feedback flows eliminate duplicate Room queries
    private val sharedCatalogFlow = nutritionRepository.observeAllFoods()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(30_000),
            initialValue = null,
        )

    private val sharedFeedbackFlow = nutritionRepository.observeFoodFeedback()
        .shareIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(30_000),
            replay = 1,
        )

    private val sharedBloodLabsFlow = nutritionRepository.observeAllBloodLabSessionsWithMeasurements()
        .shareIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(30_000),
            replay = 1,
        )

    // Base recommendation context independent of Studio manualMealType & variationSeed:
    // learns eatingProfile, defaultMealType, and blood-lab synergy hints ONCE (never 4x).
    private val baseRecommendationContextFlow = combine(
        recommendationProfileFlow,
        dateScopedDataFlow,
        sharedCatalogFlow.filterNotNull(),
        sharedFeedbackFlow,
        sharedBloodLabsFlow,
    ) { args: Array<Any?> ->
        val profile = args[0] as UserProfile
        val dateData = args[1] as DateScopedData
        @Suppress("UNCHECKED_CAST")
        val catalog = args[2] as List<FoodItem>
        @Suppress("UNCHECKED_CAST")
        val feedback = args[3] as List<FoodFeedbackRecord>
        @Suppress("UNCHECKED_CAST")
        val labSessions = args[4] as List<BloodLabSessionWithMeasurements>

        val defaultMealType = recommendationEngine.inferDefaultMealType(
            dailySummary = dateData.summary,
            profile = profile,
            nowTime = if (dateData.selectedDate == LocalDate.now()) LocalTime.now() else null,
        )
        val labAnalysis = bloodLabAnalyticsEngine.analyze(
            sessions = labSessions,
            profile = profile,
            today = dateData.selectedDate,
        )
        val classified = fallbackClassifier.classifyCatalog(catalog)
        val eatingProfile = fallbackLearner.learn(
            profile = profile,
            classifiedCatalog = classified,
            historicalLogs = dateData.logs,
            feedbackRecords = feedback,
            today = dateData.selectedDate,
            recentSupplementLogs = dateData.recentSupplements,
        )
        BaseRecommendationContext(
            profile = profile,
            dateData = dateData,
            catalog = catalog,
            feedback = feedback,
            defaultMealType = defaultMealType,
            eatingProfile = eatingProfile,
            bloodLabFocusHints = labAnalysis.softFocusHints,
            bloodLabAboveRefNutrients = labAnalysis.aboveRefLimitHints.keys,
        )
    }.onEach { latestBaseContext = it }
        .flowOn(Dispatchers.Default)
        .shareIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(30_000),
            replay = 1,
        )

    /**
     * Lazy compact slice for DashboardScreen: eagerly generates ONLY [BaseRecommendationContext.defaultMealType]
     * (1x instead of 4x) and computes sibling meal pages on demand when the user swipes the pager.
     */
    val dashboardCardState: StateFlow<DashboardIntelligenceCardState?> = combine(
        baseRecommendationContextFlow,
        requestedDashboardMealsFlow,
    ) { ctx, requestedMeals ->
        val pages = MealType.entries.map { candidateMeal ->
            val budget = recommendationEngine.calculateMealBudget(
                dailySummary = ctx.dateData.summary,
                mealType = candidateMeal,
                eatingProfile = ctx.eatingProfile,
                dietStyle = ctx.profile.dietaryProfile.dietStyle,
            )
            val shouldCompute = candidateMeal == ctx.defaultMealType || candidateMeal in requestedMeals
            val topRec = if (shouldCompute) {
                recommendationEngine.generateRecommendations(
                    profile = ctx.profile,
                    dailySummary = ctx.dateData.summary,
                    mealType = candidateMeal,
                    catalogFoods = ctx.catalog,
                    historicalLogs = ctx.dateData.logs,
                    feedbackRecords = ctx.feedback,
                    today = ctx.dateData.selectedDate,
                    variationSeed = 0,
                    maxResults = 1,
                    precomputedEatingProfile = ctx.eatingProfile,
                    recentSupplementLogs = ctx.dateData.recentSupplements,
                    bloodLabFocusHints = ctx.bloodLabFocusHints,
                    bloodLabAboveRefNutrients = ctx.bloodLabAboveRefNutrients,
                ).recommendations.firstOrNull()
            } else {
                null
            }
            DashboardMealRecommendationPage(
                mealType = candidateMeal,
                targetCalories = budget.targetCalories,
                targetProteinGrams = budget.targetProteinGrams,
                topRecommendation = topRec,
            )
        }
        val hasDefaultContent = pages.any { it.mealType == ctx.defaultMealType && it.topRecommendation != null }
        if (!hasDefaultContent && pages.all { it.topRecommendation == null }) {
            null
        } else {
            DashboardIntelligenceCardState(
                defaultMealType = ctx.defaultMealType,
                maturity = ctx.eatingProfile.maturity,
                mealPages = pages.toImmutableList(),
            )
        }
    }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(30_000),
            initialValue = null,
        )

    fun requestDashboardMealPage(mealType: MealType) {
        requestedDashboardMealsFlow.update { current ->
            if (mealType in current) current else current + mealType
        }
    }

    // Studio-only report stream: switching meal tabs or refreshing alternatives runs 1x (reusing learned profile), never 4x!
    private val studioReportFlow = combine(
        baseRecommendationContextFlow,
        studioControlFlow.map { it.manualMealType to it.variationSeed }.distinctUntilChanged(),
    ) { ctx, (manualMeal, variationSeed) ->
        val mealType = manualMeal ?: ctx.defaultMealType
        val report = recommendationEngine.generateRecommendations(
            profile = ctx.profile,
            dailySummary = ctx.dateData.summary,
            mealType = mealType,
            catalogFoods = ctx.catalog,
            historicalLogs = ctx.dateData.logs,
            feedbackRecords = ctx.feedback,
            today = ctx.dateData.selectedDate,
            variationSeed = variationSeed,
            maxResults = 4,
            precomputedEatingProfile = ctx.eatingProfile,
            recentSupplementLogs = ctx.dateData.recentSupplements,
            bloodLabFocusHints = ctx.bloodLabFocusHints,
            bloodLabAboveRefNutrients = ctx.bloodLabAboveRefNutrients,
        )
        StudioReportSnapshot(
            dateIso = ctx.dateData.selectedDate.toString(),
            mealType = mealType,
            report = report,
        )
    }.flowOn(Dispatchers.Default)

    private fun overrideKey(dateIso: String, rec: MealRecommendation): String {
        val foodHash = rec.items.joinToString(",") { it.feedbackKey }
        return "$dateIso|${rec.id}|$foodHash"
    }

    private val pinnedFoodKeysFlow = sharedFeedbackFlow
        .map { list ->
            list.asSequence()
                .filter { it.status == FoodFeedbackStatus.PINNED }
                .map { it.foodKey }
                .toImmutableSet()
        }
        .distinctUntilChanged()

    private val resolvedReportFlow = combine(
        studioReportFlow,
        studioControlFlow.map { it.swappedRecsById to it.portionOverrides }.distinctUntilChanged(),
    ) { reportSnap, (swappedMap, overrides) ->
        if (swappedMap.isEmpty() && overrides.isEmpty()) {
            reportSnap
        } else {
            val report = reportSnap.report
            val lowMicros = report.eatingProfile.micronutrientSignals
                .filter { it.status == NutrientSignalStatus.LOW_RECORDED }
                .map { it.type }
                .toSet()
            val highSodium = report.eatingProfile.micronutrientSignals.any {
                it.type == MicronutrientType.SODIUM && it.status == NutrientSignalStatus.ELEVATED_RECORDED
            }
            val resolvedRecs = report.recommendations.map { baseRec ->
                val rec = swappedMap[baseRec.id] ?: baseRec
                val recOverrides = overrides[overrideKey(reportSnap.dateIso, rec)] ?: overrides[rec.id]
                if (recOverrides.isNullOrEmpty()) {
                    rec
                } else {
                    recommendationEngine.recomputeRecommendationWithPortions(
                        recommendation = rec,
                        gramOverridesByFoodId = recOverrides,
                        budget = report.budget,
                        lowMicronutrients = lowMicros,
                        highSodiumActive = highSodium,
                    )
                }
            }
            reportSnap.copy(report = report.copy(recommendations = resolvedRecs.toImmutableList()))
        }
    }.flowOn(Dispatchers.Default)

    val uiState: StateFlow<IntelligenceUiState> = combine(
        resolvedReportFlow,
        studioControlFlow,
        pinnedFoodKeysFlow,
    ) { reportSnap, control, pinnedKeys ->
        IntelligenceUiState(
            isLoading = false,
            selectedDateIso = reportSnap.dateIso,
            selectedMealType = reportSnap.mealType,
            report = reportSnap.report,
            pinnedFoodKeys = pinnedKeys,
            portionOverrides = control.portionOverrides,
            lastDislikedFood = control.lastDislikedFood,
            feedbackMessage = control.feedbackMessage,
            feedbackEventId = control.feedbackEventId,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = IntelligenceUiState(),
    )

    private var lastKnownToday: LocalDate = LocalDate.now()

    fun refreshToday() {
        val now = LocalDate.now()
        val prevToday = lastKnownToday
        if (now != prevToday) {
            lastKnownToday = now
            if (selectedDateFlow.value == prevToday) {
                selectedDateFlow.value = now
                studioControlFlow.update {
                    it.copy(
                        swappedRecsById = emptyMap(),
                        swappedOutIdsById = emptyMap(),
                        portionOverrides = persistentMapOf(),
                    )
                }
            }
        }
    }

    fun syncDate(date: LocalDate) {
        if (selectedDateFlow.value != date) {
            selectedDateFlow.value = date
            studioControlFlow.update {
                it.copy(
                    swappedRecsById = emptyMap(),
                    swappedOutIdsById = emptyMap(),
                    portionOverrides = persistentMapOf(),
                )
            }
        }
    }

    fun openForMeal(mealType: MealType? = null) {
        studioControlFlow.update {
            it.copy(
                manualMealType = mealType,
                swappedRecsById = emptyMap(),
                swappedOutIdsById = emptyMap(),
                portionOverrides = persistentMapOf(),
            )
        }
    }

    fun selectMealType(mealType: MealType) {
        studioControlFlow.update {
            it.copy(
                manualMealType = mealType,
                swappedRecsById = emptyMap(),
                swappedOutIdsById = emptyMap(),
                portionOverrides = persistentMapOf(),
            )
        }
    }

    fun refreshAlternatives() {
        studioControlFlow.update {
            it.copy(
                variationSeed = it.variationSeed + 1,
                swappedRecsById = emptyMap(),
                swappedOutIdsById = emptyMap(),
                portionOverrides = persistentMapOf(),
            )
        }
    }

    fun adjustRecommendationItemGrams(recId: String, portion: RecommendedFoodPortion, deltaGrams: Float) {
        val currentRec = uiState.value.report?.recommendations?.firstOrNull { it.id == recId }
        val key = if (currentRec != null) overrideKey(selectedDateFlow.value.toString(), currentRec) else recId
        studioControlFlow.update { state ->
            val currentMap = (state.portionOverrides[key] ?: state.portionOverrides[recId]).orEmpty().toMutableMap()
            val currentGrams = currentMap[portion.food.id] ?: portion.totalGrams
            val nextGrams = (currentGrams + deltaGrams).coerceIn(portion.minGrams, portion.maxGrams)
            currentMap[portion.food.id] = nextGrams
            val nextOverrides = state.portionOverrides.toMutableMap()
            nextOverrides[key] = currentMap.toImmutableMap()
            state.copy(portionOverrides = nextOverrides.toImmutableMap())
        }
    }

    fun hasManualEdits(recommendation: MealRecommendation): Boolean {
        val overrides = uiState.value.portionOverrides
        val key = overrideKey(selectedDateFlow.value.toString(), recommendation)
        return !overrides[key].isNullOrEmpty() || !overrides[recommendation.id].isNullOrEmpty()
    }

    fun resetRecommendationPortions(recId: String) {
        val currentRec = uiState.value.report?.recommendations?.firstOrNull { it.id == recId }
        val key = if (currentRec != null) overrideKey(selectedDateFlow.value.toString(), currentRec) else recId
        studioControlFlow.update { state ->
            val next = state.portionOverrides.toMutableMap()
            next.remove(key)
            next.remove(recId)
            state.copy(portionOverrides = next.toImmutableMap())
        }
    }

    fun logRecommendation(
        recommendation: MealRecommendation,
        emitStudioFeedback: Boolean = true,
        onLogged: (MealType, String) -> Unit = { _, _ -> },
    ) {
        if (!isLoggingGuard.compareAndSet(false, true)) return
        val dateIso = selectedDateFlow.value.toString()
        val key = overrideKey(dateIso, recommendation)
        val currentOverrides = studioControlFlow.value.portionOverrides[key]
            ?: studioControlFlow.value.portionOverrides[recommendation.id]
        val budget = uiState.value.report?.budget
        val effective = if (!currentOverrides.isNullOrEmpty() && budget != null) {
            recommendationEngine.recomputeRecommendationWithPortions(
                recommendation = recommendation,
                gramOverridesByFoodId = currentOverrides,
                budget = budget,
            )
        } else {
            recommendation
        }
        viewModelScope.launch {
            try {
                val entries: List<ComboFoodEntry> = effective.items.map { it.toComboEntry() }
                nutritionRepository.logComboItemsToMeal(
                    dateIso = dateIso,
                    mealType = effective.mealType,
                    entries = entries,
                )
                nutritionRepository.recordRecommendationAccepted(
                    effective.items.map { Triple(it.feedbackKey, it.food.id.takeIf { id -> id > 0L }, it.food.name) },
                )
                studioControlFlow.update {
                    it.copy(
                        swappedRecsById = emptyMap(),
                        swappedOutIdsById = emptyMap(),
                        portionOverrides = persistentMapOf(),
                        lastDislikedFood = null,
                    )
                }
                val mealTitle = if (effective.mealType == MealType.SNACK) "Ara öğün" else effective.mealType.title
                val msg = "$mealTitle eklendi (${NutraFormatters.formatInt(effective.totalCalories)} kcal)"
                if (emitStudioFeedback) {
                    emitFeedback(msg)
                }
                onLogged(effective.mealType, msg)
            } finally {
                isLoggingGuard.set(false)
            }
        }
    }

    fun togglePinFood(portion: RecommendedFoodPortion) {
        val nextPinned = portion.feedbackKey !in uiState.value.pinnedFoodKeys
        viewModelScope.launch {
            nutritionRepository.setFoodPinned(
                foodKey = portion.feedbackKey,
                foodId = portion.food.id.takeIf { it > 0L },
                foodName = portion.food.name,
                pinned = nextPinned,
            )
            emitFeedback(
                if (nextPinned) {
                    "${portion.food.name} önerilerde sabitlendi"
                } else {
                    "Sabitleme kaldırıldı"
                },
            )
        }
    }

    fun swapRecommendationItem(
        recommendation: MealRecommendation,
        portion: RecommendedFoodPortion,
    ) {
        val ctx = latestBaseContext ?: return
        val report = uiState.value.report ?: return
        val currentRec = studioControlFlow.value.swappedRecsById[recommendation.id] ?: recommendation
        val skipIds = studioControlFlow.value.swappedOutIdsById[recommendation.id].orEmpty() + portion.food.id
        val dietaryLowMicros = report.eatingProfile.micronutrientSignals
            .filter { it.status == NutrientSignalStatus.LOW_RECORDED }
            .map { it.type }
            .toSet()
        val lowMicros = (dietaryLowMicros + ctx.bloodLabFocusHints.keys) - ctx.bloodLabAboveRefNutrients
        val highSodium = report.eatingProfile.micronutrientSignals.any {
            it.type == MicronutrientType.SODIUM && it.status == NutrientSignalStatus.ELEVATED_RECORDED
        }

        val swapped = recommendationEngine.swapRecommendationItem(
            recommendation = currentRec,
            replaceFoodId = portion.food.id,
            profile = ctx.profile,
            dailySummary = ctx.dateData.summary,
            catalogFoods = ctx.catalog,
            feedbackRecords = ctx.feedback,
            eatingProfile = ctx.eatingProfile,
            budget = report.budget,
            lowMicronutrients = lowMicros,
            highSodiumActive = highSodium,
            bloodLabFocusHints = ctx.bloodLabFocusHints,
            bloodLabAboveRefNutrients = ctx.bloodLabAboveRefNutrients,
            skipFoodIds = skipIds,
        )
        if (swapped == null) {
            emitFeedback("Aynı rolde başka uygun alternatif bulunamadı")
            return
        }
        val oldOverrideKey = overrideKey(selectedDateFlow.value.toString(), currentRec)
        val newFoodName = swapped.items
            .firstOrNull { it.food.id !in currentRec.items.map { p -> p.food.id } }
            ?.food?.name
            ?: "Alternatif"
        val feedbackId = feedbackSeq.incrementAndGet()
        studioControlFlow.update { state ->
            val nextOverrides = state.portionOverrides.toMutableMap().apply {
                remove(oldOverrideKey)
                remove(recommendation.id)
            }
            state.copy(
                swappedRecsById = state.swappedRecsById + (recommendation.id to swapped),
                swappedOutIdsById = state.swappedOutIdsById + (recommendation.id to skipIds),
                portionOverrides = nextOverrides.toImmutableMap(),
                lastDislikedFood = null,
                feedbackMessage = "${portion.food.name} yerine $newFoodName önerildi",
                feedbackEventId = feedbackId,
            )
        }
    }

    fun dislikeFood(portion: RecommendedFoodPortion) {
        viewModelScope.launch {
            nutritionRepository.setFoodDisliked(
                foodKey = portion.feedbackKey,
                foodId = portion.food.id.takeIf { it > 0L },
                foodName = portion.food.name,
                disliked = true,
            )
            val id = feedbackSeq.incrementAndGet()
            studioControlFlow.update {
                it.copy(
                    portionOverrides = persistentMapOf(),
                    lastDislikedFood = portion,
                    feedbackMessage = "${portion.food.name} önerilerden gizlendi",
                    feedbackEventId = id,
                )
            }
        }
    }

    fun undoLastDislike() {
        val disliked = studioControlFlow.value.lastDislikedFood ?: return
        studioControlFlow.update { it.copy(lastDislikedFood = null, feedbackMessage = null) }
        viewModelScope.launch {
            nutritionRepository.setFoodDisliked(
                foodKey = disliked.feedbackKey,
                foodId = disliked.food.id.takeIf { it > 0L },
                foodName = disliked.food.name,
                disliked = false,
            )
            emitFeedback("${disliked.food.name} önerilere yeniden eklendi")
        }
    }

    fun clearFeedback() {
        studioControlFlow.update { it.copy(feedbackMessage = null, lastDislikedFood = null) }
    }

    private fun emitFeedback(message: String) {
        val id = feedbackSeq.incrementAndGet()
        studioControlFlow.update { it.copy(feedbackMessage = message, feedbackEventId = id) }
    }
}
