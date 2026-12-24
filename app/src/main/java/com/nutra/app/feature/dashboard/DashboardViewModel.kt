package com.nutra.app.feature.dashboard

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nutra.app.core.datastore.UserPreferencesDataStore
import com.nutra.app.core.common.NutraFormatters
import com.nutra.app.core.notification.WaterReminderScheduler
import com.nutra.app.domain.intelligence.CustomPortionOptimizationResult
import com.nutra.app.domain.intelligence.FoodCulinaryClassifier
import com.nutra.app.domain.intelligence.FoodEligibilityPolicy
import com.nutra.app.domain.intelligence.MealBudget
import com.nutra.app.domain.intelligence.MealBudgetMode
import com.nutra.app.domain.intelligence.PortionOptimizer
import com.nutra.app.domain.model.AllergenTag
import com.nutra.app.domain.model.ComboFoodEntry
import com.nutra.app.domain.model.DailyNutritionSummary
import com.nutra.app.domain.model.DailySupplementChecklistItem
import com.nutra.app.domain.model.DietaryProfile
import com.nutra.app.domain.model.FoodCategory
import com.nutra.app.domain.model.FoodFeedbackRecord
import com.nutra.app.domain.model.FoodItem
import com.nutra.app.domain.model.MacroGoals
import com.nutra.app.domain.model.MealLogItem
import com.nutra.app.domain.model.MealSummary
import com.nutra.app.domain.model.MealType
import com.nutra.app.domain.model.SavedMealTemplate
import com.nutra.app.domain.model.SavedMealTemplateItem
import com.nutra.app.domain.model.ServingUnitLabels
import com.nutra.app.domain.model.SmartComboSuggestion
import com.nutra.app.domain.model.SupplementDefinition
import com.nutra.app.domain.repository.NutritionRepository
import com.nutra.app.domain.usecase.ContextualMealRankerAndComboEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

@Immutable
data class CustomFoodDraft(
    val name: String = "",
    val unitLabel: String = "",
    val unitGrams: String = "100",
    val baseUnit: String = "g",
    val calories: String = "",
    val protein: String = "",
    val carbs: String = "",
    val fat: String = "",
    val fiber: String = "",
    val sodiumMg: String = "",
    val calciumMg: String = "",
    val potassiumMg: String = "",
    val ironMg: String = "",
    val vitaminCMg: String = "",
    val magnesiumMg: String = "",
    val zincMg: String = "",
    val vitaminB12Mcg: String = "",
)

@Immutable
data class DashboardUiState(
    val isLoading: Boolean = true,
    val today: LocalDate = LocalDate.now(),
    val selectedDate: LocalDate = LocalDate.now(),
    val isWeekCalendarVisible: Boolean = false,
    val weekStart: LocalDate = LocalDate.now().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)),
    val loggedDatesInWeek: ImmutableSet<String> = persistentSetOf(),
    val lastWaterDeltaMl: Int? = null,
    val dailySummary: DailyNutritionSummary = DailyNutritionSummary(
        dateIso = LocalDate.now().toString(),
        goals = MacroGoals(),
        meals = MealType.entries.map { MealSummary(it, emptyList()) },
        waterMl = 0,
    ),
    val expandedMeals: ImmutableSet<MealType> = persistentSetOf(),
    val activeLoggingMealType: MealType? = null,
    val editingLogItem: MealLogItem? = null,
    val lastDeletedItem: MealLogItem? = null,
    val statusBannerMessage: String? = null,
    val bannerEventId: Long = 0L,
)

@Immutable
data class LoggingSheetUiState(
    val activeLoggingMealType: MealType = MealType.BREAKFAST,
    val isCreatingCustomFood: Boolean = false,
    val selectedCategory: FoodCategory = FoodCategory.ALL,
    val favoritesOnly: Boolean = false,
    val isSearchActive: Boolean = false,
    val isCatalogLoading: Boolean = true,
    val rankedFoods: ImmutableList<FoodItem> = persistentListOf(),
    val smartCombos: ImmutableList<SmartComboSuggestion> = persistentListOf(),
    val hasStrictDietaryGuardrail: Boolean = false,
    val excludedAllergens: ImmutableSet<AllergenTag> = persistentSetOf(),
    val selectedFoodForPortion: FoodItem? = null,
    val customFoodDraft: CustomFoodDraft = CustomFoodDraft(),
    val sheetFeedbackMessage: String? = null,
    val sheetFeedbackEventId: Long = 0L,
) {
    val shouldShowSmartCombos: Boolean
        get() = !isSearchActive && !favoritesOnly && selectedCategory == FoodCategory.ALL && smartCombos.isNotEmpty()
}

private data class CatalogAndCombosState(
    val isSearchActive: Boolean = false,
    val isCatalogLoading: Boolean = true,
    val rankedFoods: ImmutableList<FoodItem> = persistentListOf(),
    val smartCombos: ImmutableList<SmartComboSuggestion> = persistentListOf(),
)

private data class DashboardBannerState(
    val editingLogItem: MealLogItem? = null,
    val lastDeletedItem: MealLogItem? = null,
    val statusBannerMessage: String? = null,
    val bannerEventId: Long = 0L,
    val lastWaterDeltaMl: Int? = null,
)

private data class LoggingModalInternalState(
    val activeLoggingMealType: MealType? = null,
    val isCreatingCustomFood: Boolean = false,
    val selectedCategory: FoodCategory = FoodCategory.ALL,
    val favoritesOnly: Boolean = false,
    val selectedFoodForPortion: FoodItem? = null,
    val customFoodDraft: CustomFoodDraft = CustomFoodDraft(),
    val sheetFeedbackMessage: String? = null,
    val sheetFeedbackEventId: Long = 0L,
)

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class DashboardViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    private val nutritionRepository: NutritionRepository,
    private val preferencesDataStore: UserPreferencesDataStore,
    private val rankerAndComboEngine: ContextualMealRankerAndComboEngine,
    private val eligibilityPolicy: FoodEligibilityPolicy,
    private val culinaryClassifier: FoodCulinaryClassifier = FoodCulinaryClassifier(),
    private val portionOptimizer: PortionOptimizer = PortionOptimizer(),
) : ViewModel() {

    @Inject
    lateinit var waterReminderScheduler: WaterReminderScheduler

    private companion object {
        const val KEY_SELECTED_DATE_ISO = "dashboard_selected_date_iso"
        const val KEY_WEEK_CALENDAR_VISIBLE = "dashboard_week_calendar_visible"
        const val KEY_EXPANDED_MEALS = "dashboard_expanded_meals"
        val MEAL_TYPE_BY_NAME: Map<String, MealType> = MealType.entries.associateBy { it.name }
    }

    private val todayFlow = MutableStateFlow(LocalDate.now())
    private val selectedDateFlow = MutableStateFlow(
        savedStateHandle.get<String>(KEY_SELECTED_DATE_ISO)
            ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?: todayFlow.value,
    )
    private val isWeekCalendarVisibleFlow = MutableStateFlow(
        savedStateHandle.get<Boolean>(KEY_WEEK_CALENDAR_VISIBLE) ?: false,
    )
    private val expandedMealsFlow = MutableStateFlow<ImmutableSet<MealType>>(
        savedStateHandle.get<List<String>>(KEY_EXPANDED_MEALS)
            ?.mapNotNull { MEAL_TYPE_BY_NAME[it] }
            ?.toImmutableSet()
            ?: persistentSetOf(defaultMealForTime(LocalTime.now())),
    )
    private val bannerStateFlow = MutableStateFlow(DashboardBannerState())
    private val modalStateFlow = MutableStateFlow(LoggingModalInternalState())
    private val searchQueryFlow = MutableStateFlow("")
    private val bannerSeq = AtomicLong(0L)
    private val sheetFeedbackSeq = AtomicLong(0L)
    private val isSubmittingModalAction = AtomicBoolean(false)
    private val isUpdatingLoggedItem = AtomicBoolean(false)
    private val _isReady = MutableStateFlow(false)
    val isReady: StateFlow<Boolean> = _isReady.asStateFlow()
    @Volatile
    private var lastCatalogAndCombos = CatalogAndCombosState()
    val searchQueryState: StateFlow<String> = searchQueryFlow

    private val dateDependentSummaryFlow = selectedDateFlow.flatMapLatest { date ->
        val weekStart = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        nutritionRepository.observeDailySummary(date.toString()).map { summary ->
            Triple(date, weekStart, summary)
        }
    }

    private val loggedDatesInWeekFlow: StateFlow<ImmutableSet<String>> = selectedDateFlow
        .map { it.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) }
        .distinctUntilChanged()
        .flatMapLatest { weekStart ->
            nutritionRepository.observeLoggedDatesInRange(
                startDateIso = weekStart.toString(),
                endDateIso = weekStart.plusDays(6).toString(),
            ).map { it.toImmutableSet() }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(30_000),
            initialValue = persistentSetOf(),
        )

    /** Isolated supplement checklist stream so 1-tap check-ins never recompose Hero/Water/Meals. */
    val dailySupplements: StateFlow<ImmutableList<DailySupplementChecklistItem>> = combine(
        nutritionRepository.observeActiveSupplementDefinitions(),
        selectedDateFlow.flatMapLatest { date ->
            nutritionRepository.observeSupplementLogsForDate(date.toString())
        },
    ) { defs, logs ->
        if (defs.isEmpty()) {
            persistentListOf()
        } else {
            val logByDefId = logs.associateBy { it.definitionId }
            defs.map { def ->
                val log = logByDefId[def.id]
                DailySupplementChecklistItem(
                    definition = def,
                    isTakenToday = log != null,
                    logId = log?.id,
                    doseCount = log?.doseCount ?: 1f,
                )
            }.toImmutableList()
        }
    }.distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(30_000),
            initialValue = persistentListOf(),
        )

    val savedMealTemplates: StateFlow<ImmutableList<SavedMealTemplate>> =
        nutritionRepository.observeSavedMealTemplates()
            .map { it.toImmutableList() }
            .distinctUntilChanged()
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(30_000),
                initialValue = persistentListOf(),
            )

    private val activeLoggingMealTypeFlow = modalStateFlow
        .map { it.activeLoggingMealType }
        .distinctUntilChanged()

    private val isCatalogTabActiveFlow = modalStateFlow
        .map { it.activeLoggingMealType != null && !it.isCreatingCustomFood }
        .distinctUntilChanged()

    val uiState: StateFlow<DashboardUiState> = combine(
        todayFlow,
        dateDependentSummaryFlow,
        combine(expandedMealsFlow, isWeekCalendarVisibleFlow, loggedDatesInWeekFlow, ::Triple),
        activeLoggingMealTypeFlow,
        bannerStateFlow,
    ) { today, (selectedDate, weekStart, summary), (expandedMeals, isWeekCalendarVisible, loggedDates), activeLoggingMeal, banner ->
        DashboardUiState(
            isLoading = false,
            today = today,
            selectedDate = selectedDate,
            isWeekCalendarVisible = isWeekCalendarVisible,
            weekStart = weekStart,
            loggedDatesInWeek = loggedDates,
            lastWaterDeltaMl = banner.lastWaterDeltaMl,
            dailySummary = summary,
            expandedMeals = expandedMeals,
            activeLoggingMealType = activeLoggingMeal,
            editingLogItem = banner.editingLogItem,
            lastDeletedItem = banner.lastDeletedItem,
            statusBannerMessage = banner.statusBannerMessage,
            bannerEventId = banner.bannerEventId,
        )
    }.onEach {
        if (!_isReady.value) _isReady.value = true
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(30_000),
        initialValue = DashboardUiState(),
    )

    private val cachedFoodsFlow: StateFlow<List<FoodItem>?> = nutritionRepository
        .observeAllFoods()
        .map<List<FoodItem>, List<FoodItem>?> { it }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(30_000),
            initialValue = null,
        )

    val customFoods: StateFlow<ImmutableList<FoodItem>> = cachedFoodsFlow
        .map { foods -> foods.orEmpty().filter { it.isCustom }.toImmutableList() }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(30_000),
            initialValue = persistentListOf(),
        )

    private val cachedRecentLogsFlow: StateFlow<List<MealLogItem>> = nutritionRepository
        .observeRecentHistoricalMealLogs()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(30_000),
            initialValue = emptyList(),
        )

    val usualGramsByFoodId: StateFlow<Map<Long, Float>> = cachedRecentLogsFlow
        .map { logs -> computeUsualGramsByFoodId(logs) }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(30_000),
            initialValue = emptyMap(),
        )

    private val dietaryProfileFlow: StateFlow<DietaryProfile> = preferencesDataStore.userProfileFlow
        .map { it.dietaryProfile }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(30_000),
            initialValue = preferencesDataStore.currentCachedProfile()?.dietaryProfile ?: DietaryProfile(),
        )

    private val feedbackByKeyFlow: StateFlow<Map<String, FoodFeedbackRecord>> = nutritionRepository
        .observeFoodFeedback()
        .map { list -> list.associateBy { it.foodKey } }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(30_000),
            initialValue = emptyMap(),
        )

    init {
        viewModelScope.launch {
            // Trigger initial Dashboard load and gently warm catalog cache after first frame settles.
            uiState.first { !it.isLoading }
            delay(500L)
            nutritionRepository.ensureCatalogSeeded()
            cachedFoodsFlow.first { it != null }
        }
    }

    private val debouncedSearchQueryFlow = searchQueryFlow
        .debounce { query -> if (query.isBlank()) 0L else 45L }
        .distinctUntilChanged()

    private val selectedCategoryFilterFlow = modalStateFlow
        .map { it.selectedCategory to it.favoritesOnly }
        .distinctUntilChanged()

    private val activeModalMealFlow = activeLoggingMealTypeFlow
        .map { it ?: MealType.BREAKFAST }
        .distinctUntilChanged()

    private val mealUsageStatsFlow = combine(
        cachedRecentLogsFlow,
        activeModalMealFlow,
    ) { logs, mealType ->
        rankerAndComboEngine.prepareMealUsageStats(logs, mealType)
    }.flowOn(Dispatchers.Default)

    private val catalogAndCombosFlow = combine(
        activeLoggingMealTypeFlow,
        isCatalogTabActiveFlow,
    ) { activeMeal, isCatalogActive ->
        activeMeal to isCatalogActive
    }.distinctUntilChanged().flatMapLatest { (activeMeal, isCatalogActive) ->
        when {
            activeMeal == null -> flow {
                // Keep isCatalogLoading = false if catalog is already warm to prevent 1-frame skeleton flash on reopen
                val idle = CatalogAndCombosState(isCatalogLoading = cachedFoodsFlow.value == null)
                lastCatalogAndCombos = idle
                emit(idle)
            }
            !isCatalogActive -> flow { emit(lastCatalogAndCombos) }
            else -> {
                val rankedFlow = combine(
                    cachedFoodsFlow,
                    mealUsageStatsFlow,
                    debouncedSearchQueryFlow,
                    selectedCategoryFilterFlow,
                ) { foods, stats, query, (category, favoritesOnly) ->
                    val isSearchActive = query.isNotBlank()
                    when {
                        foods == null -> Triple(isSearchActive, true, persistentListOf())
                        foods.isEmpty() -> Triple(isSearchActive, false, persistentListOf())
                        else -> {
                            val sourceFoods = if (favoritesOnly) {
                                foods.filter { it.isFavorite }
                            } else {
                                foods
                            }
                            val ranked = rankerAndComboEngine.rankFoodsWithStats(
                                allFoods = sourceFoods,
                                stats = stats,
                                mealType = activeMeal,
                                query = query,
                                selectedCategory = if (favoritesOnly) FoodCategory.ALL else category,
                            ).toImmutableList()
                            Triple(isSearchActive, false, ranked)
                        }
                    }
                }.flowOn(Dispatchers.Default)

                val currentMealItemsForMealFlow = uiState
                    .map { summary ->
                        summary.dailySummary.meals.firstOrNull { it.mealType == activeMeal }?.items.orEmpty()
                    }
                    .distinctUntilChanged()

                // Coalesce simultaneous Room meal_logs invalidations (today summary + recent history) into 1 pass.
                val coalescedMealLogsForCombosFlow = combine(
                    currentMealItemsForMealFlow,
                    cachedRecentLogsFlow,
                ) { currentMealItems, logs ->
                    currentMealItems to logs
                }.debounce(16L).distinctUntilChanged()

                val showCombosEligibilityFlow = combine(
                    debouncedSearchQueryFlow,
                    selectedCategoryFilterFlow,
                ) { query, (category, favoritesOnly) ->
                    query.isBlank() && !favoritesOnly && category == FoodCategory.ALL
                }.distinctUntilChanged()

                val combosFlow = showCombosEligibilityFlow.flatMapLatest { eligible ->
                    if (!eligible) {
                        flowOf(persistentListOf())
                    } else {
                        combine(
                            coalescedMealLogsForCombosFlow,
                            cachedFoodsFlow,
                            dietaryProfileFlow,
                            feedbackByKeyFlow,
                        ) { (currentMealItems, logs), foods, dietaryProfile, feedbackByKey ->
                            if (foods.isNullOrEmpty()) {
                                persistentListOf()
                            } else {
                                rankerAndComboEngine.buildSmartComboSuggestions(
                                    mealType = activeMeal,
                                    currentDateMealItems = currentMealItems,
                                    historicalLogs = logs,
                                    catalogFoods = foods,
                                    dietaryProfile = dietaryProfile,
                                    feedbackByKey = feedbackByKey,
                                ).toImmutableList()
                            }
                        }.flowOn(Dispatchers.Default)
                    }
                }

                combine(rankedFlow, combosFlow) { (isSearchActive, isCatalogLoading, rankedFoods), smartCombos ->
                    CatalogAndCombosState(
                        isSearchActive = isSearchActive,
                        isCatalogLoading = isCatalogLoading,
                        rankedFoods = rankedFoods,
                        smartCombos = if (isCatalogLoading) persistentListOf() else smartCombos,
                    )
                }.onEach { snapshot ->
                    lastCatalogAndCombos = snapshot
                }
            }
        }
    }

    val loggingUiState: StateFlow<LoggingSheetUiState> = combine(
        modalStateFlow,
        catalogAndCombosFlow,
        dietaryProfileFlow,
    ) { modal, catalogAndCombos, dietaryProfile ->
        LoggingSheetUiState(
            activeLoggingMealType = modal.activeLoggingMealType ?: MealType.BREAKFAST,
            isCreatingCustomFood = modal.isCreatingCustomFood,
            selectedCategory = modal.selectedCategory,
            favoritesOnly = modal.favoritesOnly,
            isSearchActive = catalogAndCombos.isSearchActive,
            isCatalogLoading = catalogAndCombos.isCatalogLoading,
            rankedFoods = catalogAndCombos.rankedFoods,
            smartCombos = catalogAndCombos.smartCombos,
            hasStrictDietaryGuardrail = eligibilityPolicy.hasStrictAllergenOrDietRules(dietaryProfile),
            excludedAllergens = dietaryProfile.excludedAllergens.toImmutableSet(),
            selectedFoodForPortion = modal.selectedFoodForPortion,
            customFoodDraft = modal.customFoodDraft,
            sheetFeedbackMessage = modal.sheetFeedbackMessage,
            sheetFeedbackEventId = modal.sheetFeedbackEventId,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(30_000),
        initialValue = LoggingSheetUiState(),
    )

    private fun updateSelectedDate(date: LocalDate) {
        selectedDateFlow.value = date
        savedStateHandle[KEY_SELECTED_DATE_ISO] = date.toString()
    }

    private fun updateExpandedMeals(transform: (Set<MealType>) -> Set<MealType>) {
        expandedMealsFlow.update { current ->
            val next = transform(current).toImmutableSet()
            savedStateHandle[KEY_EXPANDED_MEALS] = ArrayList(next.map { it.name })
            next
        }
    }

    fun refreshToday() {
        val now = LocalDate.now()
        val prevToday = todayFlow.value
        if (now != prevToday) {
            todayFlow.value = now
            if (selectedDateFlow.value == prevToday) {
                updateSelectedDate(now)
            }
        }
    }

    fun selectDate(date: LocalDate) {
        updateSelectedDate(date)
        bannerStateFlow.update { it.copy(lastWaterDeltaMl = null) }
    }

    fun selectPreviousDay() {
        selectDate(selectedDateFlow.value.minusDays(1))
    }

    fun selectNextDay() {
        val next = selectedDateFlow.value.plusDays(1)
        if (!next.isAfter(todayFlow.value)) {
            selectDate(next)
        }
    }

    fun toggleWeekCalendar() {
        isWeekCalendarVisibleFlow.update { current ->
            val next = !current
            savedStateHandle[KEY_WEEK_CALENDAR_VISIBLE] = next
            next
        }
    }

    fun shiftWeek(weeksDelta: Long) {
        selectDate(selectedDateFlow.value.plusWeeks(weeksDelta))
    }

    fun jumpToToday() {
        val now = LocalDate.now()
        todayFlow.value = now
        selectDate(now)
    }

    fun toggleMealExpanded(mealType: MealType) {
        updateExpandedMeals { current ->
            if (current.contains(mealType)) current - mealType else current + mealType
        }
    }

    fun addWater(deltaMl: Int) {
        if (deltaMl == 0) return
        val dateIso = selectedDateFlow.value.toString()
        viewModelScope.launch {
            val beforeWater = nutritionRepository.getWaterMl(dateIso)
            nutritionRepository.addWaterMl(dateIso, deltaMl)
            val updatedWater = nutritionRepository.getWaterMl(dateIso)
            val actualDelta = updatedWater - beforeWater
            if (actualDelta != 0) {
                bannerStateFlow.update { it.copy(lastWaterDeltaMl = actualDelta) }
            }
            if (deltaMl > 0 && dateIso == LocalDate.now().toString() && ::waterReminderScheduler.isInitialized) {
                val goalMl = runCatching { preferencesDataStore.getSnapshot().goals.waterMl }.getOrNull()
                if (goalMl != null && updatedWater >= goalMl) {
                    waterReminderScheduler.dismissNotification()
                }
            }
        }
    }

    fun undoLastWaterChange() {
        val lastDelta = bannerStateFlow.getAndUpdate { it.copy(lastWaterDeltaMl = null) }.lastWaterDeltaMl ?: return
        if (lastDelta == 0) return
        val dateIso = selectedDateFlow.value.toString()
        viewModelScope.launch {
            nutritionRepository.addWaterMl(dateIso, -lastDelta)
        }
    }

    fun openAddFoodModal(mealType: MealType) {
        searchQueryFlow.value = ""
        modalStateFlow.update {
            it.copy(
                activeLoggingMealType = mealType,
                isCreatingCustomFood = false,
                selectedCategory = FoodCategory.ALL,
                favoritesOnly = false,
                selectedFoodForPortion = null,
                customFoodDraft = CustomFoodDraft(),
                sheetFeedbackMessage = null,
            )
        }
    }

    fun closeAddFoodModal() {
        searchQueryFlow.value = ""
        modalStateFlow.update {
            it.copy(
                activeLoggingMealType = null,
                isCreatingCustomFood = false,
                selectedFoodForPortion = null,
                sheetFeedbackMessage = null,
            )
        }
    }

    fun dismissSheetFeedback() {
        modalStateFlow.update { it.copy(sheetFeedbackMessage = null) }
    }

    fun openCustomFoodCreator() {
        modalStateFlow.update {
            it.copy(
                isCreatingCustomFood = true,
                selectedFoodForPortion = null,
            )
        }
    }

    fun closeCustomFoodCreator() {
        modalStateFlow.update {
            it.copy(isCreatingCustomFood = false)
        }
    }

    fun selectLoggingMealType(mealType: MealType) {
        modalStateFlow.update { it.copy(activeLoggingMealType = mealType) }
    }

    fun updateSearchQuery(query: String) {
        searchQueryFlow.value = query
    }

    fun selectCategory(category: FoodCategory) {
        modalStateFlow.update { it.copy(selectedCategory = category, favoritesOnly = false) }
    }

    fun selectFavoritesOnly() {
        modalStateFlow.update { it.copy(favoritesOnly = true, selectedCategory = FoodCategory.ALL) }
    }

    fun openPortionPicker(food: FoodItem) {
        modalStateFlow.update { it.copy(selectedFoodForPortion = food) }
    }

    fun closePortionPicker() {
        modalStateFlow.update { it.copy(selectedFoodForPortion = null) }
    }

    fun toggleFavorite(food: FoodItem) {
        viewModelScope.launch {
            val nextFav = nutritionRepository.flipFavoriteFood(food.id) ?: return@launch
            modalStateFlow.update { state ->
                val currentPortion = state.selectedFoodForPortion
                if (currentPortion != null && currentPortion.id == food.id) {
                    state.copy(selectedFoodForPortion = currentPortion.copy(isFavorite = nextFav))
                } else {
                    state
                }
            }
        }
    }

    fun quickLogDefaultFood(food: FoodItem) {
        val usualGrams = usualGramsByFoodId.value[food.id]?.takeIf { it.isFinite() && it > 0f }
        if (usualGrams != null && abs(usualGrams - food.defaultUnitGrams) / food.defaultUnitGrams.coerceAtLeast(1f) > 0.08f) {
            val cleanUnit = resolvePreferredUnitForGrams(food, usualGrams)
            logFoodWithPortion(
                food = food,
                unitLabel = cleanUnit.first,
                unitGrams = cleanUnit.second,
                multiplier = cleanUnit.third,
            )
        } else {
            logFoodWithPortion(
                food = food,
                unitLabel = food.defaultUnitLabel,
                unitGrams = food.defaultUnitGrams,
                multiplier = 1f,
            )
        }
    }

    fun logFoodWithPortion(
        food: FoodItem,
        unitLabel: String,
        unitGrams: Float,
        multiplier: Float,
    ) {
        val mealType = modalStateFlow.value.activeLoggingMealType ?: return
        if (!isSubmittingModalAction.compareAndSet(false, true)) return
        val dateIso = selectedDateFlow.value.toString()
        viewModelScope.launch {
            try {
                nutritionRepository.logFoodToMeal(
                    dateIso = dateIso,
                    mealType = mealType,
                    food = food,
                    unitLabel = unitLabel,
                    unitGrams = unitGrams,
                    multiplier = multiplier,
                )
                updateExpandedMeals { it + mealType }
                val feedbackId = sheetFeedbackSeq.incrementAndGet()
                modalStateFlow.update {
                    it.copy(
                        selectedFoodForPortion = null,
                        sheetFeedbackMessage = "${food.name} (${mealType.title}) eklendi",
                        sheetFeedbackEventId = feedbackId,
                    )
                }
            } finally {
                isSubmittingModalAction.set(false)
            }
        }
    }

    fun logSmartCombo(combo: SmartComboSuggestion) {
        val mealType = modalStateFlow.value.activeLoggingMealType ?: return
        if (!isSubmittingModalAction.compareAndSet(false, true)) return
        val dateIso = selectedDateFlow.value.toString()
        viewModelScope.launch {
            try {
                nutritionRepository.logComboItemsToMeal(
                    dateIso = dateIso,
                    mealType = mealType,
                    entries = combo.items,
                )
                updateExpandedMeals { it + mealType }
                modalStateFlow.update { it.copy(activeLoggingMealType = null, isCreatingCustomFood = false) }
                showStatusBanner("${combo.title} (${NutraFormatters.formatInt(combo.totalCalories)} kcal) eklendi")
            } finally {
                isSubmittingModalAction.set(false)
            }
        }
    }

    fun openEditLoggedItem(item: MealLogItem) {
        bannerStateFlow.update { it.copy(editingLogItem = item) }
    }

    fun closeEditLoggedItem() {
        bannerStateFlow.update { it.copy(editingLogItem = null) }
    }

    fun updateLoggedItemMultiplier(item: MealLogItem, newMultiplier: Float) {
        if (!isUpdatingLoggedItem.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                nutritionRepository.updateMealLogMultiplier(item, newMultiplier)
                bannerStateFlow.update { it.copy(editingLogItem = null) }
            } finally {
                isUpdatingLoggedItem.set(false)
            }
        }
    }

    fun updateLoggedItemUnitAndMeal(
        item: MealLogItem,
        newUnitLabel: String,
        newUnitGrams: Float,
        newMultiplier: Float,
        newMealType: MealType,
    ) {
        if (!isUpdatingLoggedItem.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                nutritionRepository.updateMealLogUnitAndMeal(
                    logItem = item,
                    newUnitLabel = newUnitLabel,
                    newUnitGrams = newUnitGrams,
                    newMultiplier = newMultiplier,
                    newMealType = newMealType,
                )
                if (newMealType != item.mealType) {
                    updateExpandedMeals { it + newMealType }
                }
                bannerStateFlow.update { it.copy(editingLogItem = null) }
                if (newMealType != item.mealType) {
                    showStatusBanner("${item.foodName} → ${newMealType.title} öğününe taşındı")
                }
            } finally {
                isUpdatingLoggedItem.set(false)
            }
        }
    }

    fun copyYesterdayMeals() {
        val targetDate = selectedDateFlow.value
        val sourceDate = targetDate.minusDays(1)
        viewModelScope.launch {
            val copiedCount = nutritionRepository.copyMealsFromDate(
                sourceDateIso = sourceDate.toString(),
                targetDateIso = targetDate.toString(),
            )
            if (copiedCount > 0) {
                showStatusBanner("Dünden $copiedCount besin kopyalandı")
            } else {
                showStatusBanner("Önceki günde kopyalanacak öğün bulunamadı")
            }
        }
    }

    fun copyYesterdayMeal(mealType: MealType) {
        val targetDate = selectedDateFlow.value
        val sourceDate = targetDate.minusDays(1)
        viewModelScope.launch {
            val copiedCount = nutritionRepository.copyMealsFromDate(
                sourceDateIso = sourceDate.toString(),
                targetDateIso = targetDate.toString(),
                mealTypeFilter = mealType,
            )
            if (copiedCount > 0) {
                updateExpandedMeals { it + mealType }
                showStatusBanner("Dünkü ${mealType.title} ($copiedCount besin) kopyalandı")
            } else {
                showStatusBanner("Önceki gün ${mealType.title} öğününde kayıt yok")
            }
        }
    }

    fun logQuickCalories(
        mealType: MealType,
        label: String,
        calories: Int,
        proteinGrams: Float = 0f,
        carbsGrams: Float = 0f,
        fatGrams: Float = 0f,
    ) {
        val dateIso = selectedDateFlow.value.toString()
        viewModelScope.launch {
            val saved = nutritionRepository.logQuickCalories(
                dateIso = dateIso,
                mealType = mealType,
                label = label,
                calories = calories,
                proteinGrams = proteinGrams,
                carbsGrams = carbsGrams,
                fatGrams = fatGrams,
            )
            updateExpandedMeals { it + mealType }
            showStatusBanner("${saved.foodName} (${NutraFormatters.formatInt(saved.calories)} kcal) eklendi")
        }
    }

    fun saveMealAsTemplate(mealType: MealType, name: String) {
        val cleanName = name.trim().take(60)
        if (cleanName.isBlank()) {
            showStatusBanner("Şablon adı boş bırakılamaz")
            return
        }
        val items = uiState.value.dailySummary.meals
            .firstOrNull { it.mealType == mealType }
            ?.items
            .orEmpty()
        if (items.isEmpty()) {
            showStatusBanner("Bu öğünde kaydedilecek besin yok")
            return
        }
        viewModelScope.launch {
            val templateItems = items.map { log ->
                SavedMealTemplateItem(
                    foodId = log.foodId,
                    foodName = log.foodName,
                    unitLabel = log.unitLabel,
                    multiplier = log.multiplier,
                    totalGrams = log.totalGrams,
                    calories = log.calories,
                    proteinGrams = log.proteinGrams,
                    carbsGrams = log.carbsGrams,
                    fatGrams = log.fatGrams,
                    baseUnit = log.baseUnit,
                )
            }
            nutritionRepository.saveMealTemplate(
                SavedMealTemplate(
                    name = cleanName,
                    defaultMealType = mealType,
                    items = templateItems,
                ),
            )
            showStatusBanner("\"$cleanName\" şablon olarak kaydedildi")
        }
    }

    fun deleteSavedMealTemplate(templateId: Long) {
        viewModelScope.launch {
            nutritionRepository.deleteMealTemplate(templateId)
            showStatusBanner("Kayıtlı öğün şablonu silindi")
        }
    }

    fun previewBalancedTemplate(
        template: SavedMealTemplate,
        mealType: MealType = template.defaultMealType,
    ): CustomPortionOptimizationResult {
        val summary = uiState.value.dailySummary
        val budget = buildRemainingBudgetForTemplate(summary, mealType)
        val foodById = cachedFoodsFlow.value.orEmpty().associateBy { it.id }
        val classifiedFoods = template.items.map { item ->
            val food = item.foodId?.let { foodById[it] } ?: syntheticFoodFromTemplateItem(item)
            culinaryClassifier.classifySingle(food)
        }
        return portionOptimizer.optimizePortions(
            foods = classifiedFoods,
            budget = budget,
            usualGramsByFoodId = usualGramsByFoodId.value,
        )
    }

    fun logSavedMealTemplate(
        template: SavedMealTemplate,
        mealType: MealType = template.defaultMealType,
        balanceToRemainingMacros: Boolean = false,
    ) {
        if (template.items.isEmpty()) return
        val dateIso = selectedDateFlow.value.toString()
        viewModelScope.launch {
            val entries = if (balanceToRemainingMacros) {
                previewBalancedTemplate(template, mealType).items.map { it.toComboEntry() }
            } else {
                template.items.map { item ->
                    ComboFoodEntry(
                        foodId = item.foodId,
                        foodName = item.foodName,
                        unitLabel = item.unitLabel,
                        multiplier = item.multiplier,
                        totalGrams = item.totalGrams,
                        calories = item.calories,
                        proteinGrams = item.proteinGrams,
                        carbsGrams = item.carbsGrams,
                        fatGrams = item.fatGrams,
                        baseUnit = item.baseUnit,
                    )
                }
            }
            if (entries.isEmpty()) return@launch
            nutritionRepository.logComboItemsToMeal(dateIso, mealType, entries)
            updateExpandedMeals { it + mealType }
            val totalCal = entries.sumOf { it.calories }
            val suffix = if (balanceToRemainingMacros) " (kalan makroya dengelendi)" else ""
            showStatusBanner("${template.name} · ${NutraFormatters.formatInt(totalCal)} kcal eklendi$suffix")
        }
    }

    fun updateCustomFood(foodId: Long, draft: CustomFoodDraft): String? {
        val parsedGrams = NutraFormatters.parseLocalizedFloat(draft.unitGrams)
            ?: return "Geçerli bir porsiyon miktarı gir"
        val parsedCalories = draft.calories.trim().toIntOrNull()
            ?: return "Geçerli bir kalori değeri gir"
        val parsedProtein = NutraFormatters.parseLocalizedFloat(draft.protein) ?: 0f
        val parsedCarbs = NutraFormatters.parseLocalizedFloat(draft.carbs) ?: 0f
        val parsedFat = NutraFormatters.parseLocalizedFloat(draft.fat) ?: 0f
        val validation = buildValidatedCustomFoodFromDraft(
            draft = draft,
            name = draft.name,
            unitLabel = draft.unitLabel,
            unitGrams = parsedGrams,
            caloriesPerServing = parsedCalories,
            proteinPerServing = parsedProtein,
            carbsPerServing = parsedCarbs,
            fatPerServing = parsedFat,
            baseUnit = draft.baseUnit,
        )
        val builtFood = when (validation) {
            is CustomFoodValidationResult.Invalid -> return validation.errorMessage
            is CustomFoodValidationResult.Valid -> validation.food.copy(id = foodId)
        }
        viewModelScope.launch {
            val updated = nutritionRepository.updateCustomFood(builtFood)
            if (updated != null) {
                showStatusBanner("${updated.name} güncellendi")
            } else {
                showStatusBanner("Özel besin güncellenemedi")
            }
        }
        return null
    }

    fun deleteCustomFood(foodId: Long) {
        viewModelScope.launch {
            val deleted = nutritionRepository.deleteCustomFood(foodId)
            if (deleted) {
                showStatusBanner("Özel besin silindi")
            }
        }
    }

    fun findFoodById(foodId: Long?): FoodItem? {
        if (foodId == null) return null
        return cachedFoodsFlow.value?.firstOrNull { it.id == foodId }
    }

    fun deleteLoggedItem(item: MealLogItem) {
        viewModelScope.launch {
            nutritionRepository.deleteMealLog(item.id)
            val eventId = bannerSeq.incrementAndGet()
            bannerStateFlow.update {
                it.copy(
                    editingLogItem = null,
                    lastDeletedItem = item,
                    statusBannerMessage = null,
                    bannerEventId = eventId,
                )
            }
        }
    }

    private fun showStatusBanner(message: String) {
        val eventId = bannerSeq.incrementAndGet()
        bannerStateFlow.update {
            it.copy(
                lastDeletedItem = null,
                statusBannerMessage = message,
                bannerEventId = eventId,
            )
        }
    }

    fun onIntelligenceMealLogged(mealType: MealType, message: String, showBanner: Boolean = true) {
        updateExpandedMeals { it + mealType }
        if (showBanner) {
            showStatusBanner(message)
        }
    }

    fun undoDeleteLoggedItem() {
        val deleted = bannerStateFlow.getAndUpdate { it.copy(lastDeletedItem = null) }.lastDeletedItem ?: return
        viewModelScope.launch {
            nutritionRepository.restoreMealLogItem(deleted)
        }
    }

    fun dismissUndoBanner() {
        bannerStateFlow.update { it.copy(lastDeletedItem = null, statusBannerMessage = null) }
    }

    // --- Custom Food Creation ---
    fun updateCustomFoodDraft(draft: CustomFoodDraft) {
        modalStateFlow.update { it.copy(customFoodDraft = draft) }
    }

    fun createAndLogCustomFood(
        name: String,
        unitLabel: String,
        unitGrams: Float,
        caloriesPerServing: Int,
        proteinPerServing: Float,
        carbsPerServing: Float,
        fatPerServing: Float,
        baseUnit: String = "g",
    ) {
        val currentDraft = modalStateFlow.value.customFoodDraft
        val validation = buildValidatedCustomFoodFromDraft(
            draft = currentDraft,
            name = name,
            unitLabel = unitLabel,
            unitGrams = unitGrams,
            caloriesPerServing = caloriesPerServing,
            proteinPerServing = proteinPerServing,
            carbsPerServing = carbsPerServing,
            fatPerServing = fatPerServing,
            baseUnit = baseUnit,
        )
        val newFood = when (validation) {
            is CustomFoodValidationResult.Invalid -> {
                emitSheetFeedback(validation.errorMessage)
                return
            }
            is CustomFoodValidationResult.Valid -> validation.food
        }

        val mealType = modalStateFlow.value.activeLoggingMealType ?: return
        if (!isSubmittingModalAction.compareAndSet(false, true)) return
        val dateIso = selectedDateFlow.value.toString()

        viewModelScope.launch {
            try {
                val savedFood = nutritionRepository.createCustomFoodAndLog(
                    dateIso = dateIso,
                    mealType = mealType,
                    food = newFood,
                )
                updateExpandedMeals { it + mealType }
                modalStateFlow.update {
                    it.copy(
                        activeLoggingMealType = null,
                        isCreatingCustomFood = false,
                        customFoodDraft = CustomFoodDraft(),
                    )
                }
                showStatusBanner("${savedFood.name} oluşturuldu ve öğüne eklendi")
            } finally {
                isSubmittingModalAction.set(false)
            }
        }
    }

    fun toggleSupplement(definition: SupplementDefinition) {
        val dateIso = selectedDateFlow.value.toString()
        viewModelScope.launch {
            nutritionRepository.toggleSupplementTaken(dateIso, definition)
        }
    }

    fun setSupplementDose(definition: SupplementDefinition, doseCount: Float) {
        val dateIso = selectedDateFlow.value.toString()
        viewModelScope.launch {
            nutritionRepository.logSupplementWithDose(dateIso, definition, doseCount)
        }
    }

    private fun buildValidatedCustomFoodFromDraft(
        draft: CustomFoodDraft,
        name: String,
        unitLabel: String,
        unitGrams: Float,
        caloriesPerServing: Int,
        proteinPerServing: Float,
        carbsPerServing: Float,
        fatPerServing: Float,
        baseUnit: String,
    ): CustomFoodValidationResult = CustomFoodValidator.validateAndBuild(
        name = name,
        unitLabel = unitLabel,
        unitGrams = unitGrams,
        caloriesPerServing = caloriesPerServing,
        proteinPerServing = proteinPerServing,
        carbsPerServing = carbsPerServing,
        fatPerServing = fatPerServing,
        baseUnit = baseUnit,
        fiberPerServing = parseOptionalMicro(draft.fiber),
        sodiumMgPerServing = parseOptionalMicro(draft.sodiumMg),
        calciumMgPerServing = parseOptionalMicro(draft.calciumMg),
        potassiumMgPerServing = parseOptionalMicro(draft.potassiumMg),
        ironMgPerServing = parseOptionalMicro(draft.ironMg),
        vitaminCMgPerServing = parseOptionalMicro(draft.vitaminCMg),
        magnesiumMgPerServing = parseOptionalMicro(draft.magnesiumMg),
        zincMgPerServing = parseOptionalMicro(draft.zincMg),
        vitaminB12McgPerServing = parseOptionalMicro(draft.vitaminB12Mcg),
    )

    private fun parseOptionalMicro(raw: String): Float? =
        raw.trim().takeIf { it.isNotEmpty() }?.let { NutraFormatters.parseLocalizedFloat(it) }

    private fun emitSheetFeedback(message: String) {
        val feedbackId = sheetFeedbackSeq.incrementAndGet()
        modalStateFlow.update {
            it.copy(
                sheetFeedbackMessage = message,
                sheetFeedbackEventId = feedbackId,
            )
        }
    }
}

private fun defaultMealForTime(time: LocalTime): MealType = when (time.hour) {
    in 5..10 -> MealType.BREAKFAST
    in 11..15 -> MealType.LUNCH
    in 16..20 -> MealType.DINNER
    else -> MealType.SNACK
}

private fun computeUsualGramsByFoodId(logs: List<MealLogItem>): Map<Long, Float> {
    if (logs.isEmpty()) return emptyMap()
    val grouped = HashMap<Long, MutableList<Float>>()
    for (log in logs) {
        val fid = log.foodId ?: continue
        if (log.totalGrams.isFinite() && log.totalGrams > 0f) {
            grouped.getOrPut(fid) { ArrayList(4) }.add(log.totalGrams)
        }
    }
    if (grouped.isEmpty()) return emptyMap()
    val result = HashMap<Long, Float>(grouped.size)
    for ((fid, samples) in grouped) {
        if (samples.size < 2) {
            result[fid] = samples[0]
        } else {
            samples.sort()
            val mid = samples.size / 2
            result[fid] = if (samples.size % 2 == 1) {
                samples[mid]
            } else {
                (samples[mid - 1] + samples[mid]) / 2f
            }
        }
    }
    return result
}

private fun resolvePreferredUnitForGrams(food: FoodItem, targetGrams: Float): Triple<String, Float, Float> {
    val cleanMultipliers = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 2.5f, 3f, 4f)
    for (unit in food.allUnits) {
        if (ServingUnitLabels.isRawUnitLabel(unit.label)) continue
        if (!unit.grams.isFinite() || unit.grams <= 0f) continue
        for (m in cleanMultipliers) {
            val g = unit.grams * m
            if (abs(g - targetGrams) / targetGrams.coerceAtLeast(10f) <= 0.08f) {
                return Triple(unit.label, unit.grams, m)
            }
        }
    }
    val rounded = targetGrams.roundToInt().coerceIn(1, 3000).toFloat()
    return Triple(ServingUnitLabels.rawUnitFor(food.baseUnit), 1f, rounded)
}

private fun buildRemainingBudgetForTemplate(
    summary: DailyNutritionSummary,
    mealType: MealType,
): MealBudget {
    val goals = summary.goals
    val remCal = goals.calories - summary.consumedCalories
    val remP = (goals.proteinGrams - summary.consumedProtein).coerceAtLeast(0f)
    val remC = (goals.carbsGrams - summary.consumedCarbs).coerceAtLeast(0f)
    val remF = (goals.fatGrams - summary.consumedFat).coerceAtLeast(0f)
    return if (remCal >= 150) {
        MealBudget(
            mealType = mealType,
            targetCalories = remCal.coerceAtLeast(150),
            targetProteinGrams = max(10f, remP),
            targetCarbsGrams = max(10f, remC),
            targetFatGrams = max(5f, remF),
            dailyRemainingCalories = remCal,
            dailyRemainingProtein = remP,
            dailyRemainingCarbs = remC,
            dailyRemainingFat = remF,
            mode = MealBudgetMode.REMAINING_FOR_DAY,
            budgetSummaryText = "Kalan hedef: ${NutraFormatters.formatInt(remCal)} kcal",
        )
    } else {
        val share = when (mealType) {
            MealType.BREAKFAST -> 0.25f
            MealType.LUNCH -> 0.32f
            MealType.DINNER -> 0.32f
            MealType.SNACK -> 0.15f
        }
        val targetCal = (goals.calories * share).roundToInt().coerceAtLeast(180)
        MealBudget(
            mealType = mealType,
            targetCalories = targetCal,
            targetProteinGrams = max(10f, goals.proteinGrams * share),
            targetCarbsGrams = max(15f, goals.carbsGrams * share),
            targetFatGrams = max(6f, goals.fatGrams * share),
            dailyRemainingCalories = remCal,
            dailyRemainingProtein = remP,
            dailyRemainingCarbs = remC,
            dailyRemainingFat = remF,
            mode = MealBudgetMode.LIGHT_OVER_BUDGET,
            budgetSummaryText = "Hafif öğün hedefi: ${NutraFormatters.formatInt(targetCal)} kcal",
        )
    }
}

private fun syntheticFoodFromTemplateItem(item: SavedMealTemplateItem): FoodItem {
    val safeGrams = item.totalGrams.takeIf { it.isFinite() && it > 0f } ?: 100f
    val factor = 100f / safeGrams
    return FoodItem(
        id = item.foodId ?: 0L,
        name = item.foodName,
        subtitle = "Kayıtlı öğün",
        category = FoodCategory.HOME_COOKED,
        caloriesPer100g = (item.calories * factor).roundToInt().coerceAtLeast(0),
        proteinPer100g = (item.proteinGrams * factor).coerceIn(0f, 100f),
        carbsPer100g = (item.carbsGrams * factor).coerceIn(0f, 100f),
        fatPer100g = (item.fatGrams * factor).coerceIn(0f, 100f),
        defaultUnitLabel = item.unitLabel.ifBlank { "1 Porsiyon" },
        defaultUnitGrams = safeGrams,
        baseUnit = ServingUnitLabels.normalizedBaseUnit(item.baseUnit),
        isCustom = item.foodId == null,
    )
}
