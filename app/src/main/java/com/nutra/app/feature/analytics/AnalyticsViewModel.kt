package com.nutra.app.feature.analytics

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nutra.app.core.datastore.UserPreferencesDataStore
import com.nutra.app.core.common.NutraFormatters
import com.nutra.app.domain.bloodlab.BloodLabAnalysisResult
import com.nutra.app.domain.bloodlab.BloodLabAnalyticsEngine
import com.nutra.app.domain.bloodlab.BloodLabReferencePolicy
import com.nutra.app.domain.metabolism.AdaptiveMetabolismEngine
import com.nutra.app.domain.metabolism.CalorieProposalAndProjectionPolicy
import com.nutra.app.domain.metabolism.CalorieTargetProposal
import com.nutra.app.domain.metabolism.MetabolismAnalysisResult
import com.nutra.app.domain.metabolism.TargetEtaRange
import com.nutra.app.domain.metabolism.WeightProjectionPoint
import com.nutra.app.domain.micronutrient.MicronutrientAnalyticsEngine
import com.nutra.app.domain.micronutrient.MicronutrientRangeAnalysis
import com.nutra.app.domain.micronutrient.MicronutrientReferencePolicy
import com.nutra.app.domain.model.BiomarkerType
import com.nutra.app.domain.model.BloodLabEntryDraft
import com.nutra.app.domain.model.BloodLabRangeOption
import com.nutra.app.domain.model.BloodLabSessionWithMeasurements
import com.nutra.app.domain.model.DailyAnalyticsPoint
import com.nutra.app.domain.model.DietaryProfile
import com.nutra.app.domain.model.FastingState
import com.nutra.app.domain.model.GoalType
import com.nutra.app.domain.model.MacroGoals
import com.nutra.app.domain.model.MetabolismSnapshotRecord
import com.nutra.app.domain.model.MicronutrientType
import com.nutra.app.domain.model.SupplementDefinition
import com.nutra.app.domain.model.SupplementNutrientAmount
import com.nutra.app.domain.model.UserProfile
import com.nutra.app.domain.model.WeightEntry
import com.nutra.app.domain.model.WeightTrendPoint
import com.nutra.app.domain.repository.NutritionRepository
import com.nutra.app.domain.usecase.BodyMetricBounds
import com.nutra.app.domain.usecase.WeightTrendCalculator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import kotlin.math.roundToInt

enum class AnalyticsRangeOption(val days: Int, val title: String) {
    DAYS_7(7, "7 Gün"),
    DAYS_14(14, "14 Gün"),
    DAYS_30(30, "30 Gün"),
}

enum class AnalyticsFeedbackScope {
    ANALYTICS_ROOT,
    METABOLISM_DETAIL,
    WEIGHT_HISTORY,
    MICRONUTRIENT_DETAIL,
    SUPPLEMENT_MANAGER,
    BLOOD_LAB_DETAIL,
}

@Immutable
data class AnalyticsProfileSlice(
    val goals: MacroGoals = MacroGoals(),
    val currentWeightKg: Float = 75f,
    val targetWeightKg: Float = 70f,
    val goalType: GoalType = GoalType.LOSE_WEIGHT,
)

@Immutable
data class AnalyticsUiState(
    val isLoading: Boolean = true,
    val todayIso: String = LocalDate.now().toString(),
    val selectedRange: AnalyticsRangeOption = AnalyticsRangeOption.DAYS_7,
    val dailyPoints: ImmutableList<DailyAnalyticsPoint> = persistentListOf(),
    val averageCalories: Int = 0,
    val loggedCalorieDaysCount: Int = 0,
    val averageWaterMl: Int = 0,
    val loggedWaterDaysCount: Int = 0,
    val averageProteinGrams: Float = 0f,
    val averageCarbsGrams: Float = 0f,
    val averageFatGrams: Float = 0f,
    val weightTrendPoints: ImmutableList<WeightTrendPoint> = persistentListOf(),
    val latestRecordedWeightKg: Float? = null,
    val hasAnyWeightHistory: Boolean = false,
    val profile: AnalyticsProfileSlice = AnalyticsProfileSlice(),
    val showAddWeightDialog: Boolean = false,
    val feedbackMessage: String? = null,
    val feedbackEventId: Long = 0L,
)

internal data class AnalyticsRangeSummary(
    val points: ImmutableList<DailyAnalyticsPoint>,
    val averageCalories: Int,
    val loggedCalorieDaysCount: Int = 0,
    val averageWaterMl: Int,
    val loggedWaterDaysCount: Int = 0,
    val averageProteinGrams: Float,
    val averageCarbsGrams: Float,
    val averageFatGrams: Float,
    val option: AnalyticsRangeOption = AnalyticsRangeOption.DAYS_7,
    val endDateIso: String = "",
)

internal data class WeightRangeSummary(
    val pointsInRange: ImmutableList<WeightTrendPoint>,
    val latestRecordedWeightKg: Float?,
    val hasAnyHistory: Boolean,
    val option: AnalyticsRangeOption = AnalyticsRangeOption.DAYS_7,
    val endDateIso: String = "",
)

internal fun summarizeAnalyticsRange(
    points: List<DailyAnalyticsPoint>,
    option: AnalyticsRangeOption = AnalyticsRangeOption.DAYS_7,
    endDateIso: String = "",
): AnalyticsRangeSummary {
    var calSum = 0
    var calCount = 0
    var waterSum = 0
    var waterCount = 0
    var proteinSum = 0.0
    var carbsSum = 0.0
    var fatSum = 0.0
    var macroDayCount = 0
    for (i in points.indices) {
        val pt = points[i]
        if (pt.calories > 0) {
            calSum += pt.calories
            calCount++
        }
        if (pt.waterMl > 0) {
            waterSum += pt.waterMl
            waterCount++
        }
        if (pt.proteinGrams > 0f || pt.carbsGrams > 0f || pt.fatGrams > 0f) {
            proteinSum += pt.proteinGrams
            carbsSum += pt.carbsGrams
            fatSum += pt.fatGrams
            macroDayCount++
        }
    }
    return AnalyticsRangeSummary(
        points = points.toImmutableList(),
        averageCalories = if (calCount == 0) 0 else (calSum.toFloat() / calCount).roundToInt(),
        loggedCalorieDaysCount = calCount,
        averageWaterMl = if (waterCount == 0) 0 else (waterSum.toFloat() / waterCount).roundToInt(),
        loggedWaterDaysCount = waterCount,
        averageProteinGrams = if (macroDayCount == 0) 0f else (proteinSum / macroDayCount).toFloat(),
        averageCarbsGrams = if (macroDayCount == 0) 0f else (carbsSum / macroDayCount).toFloat(),
        averageFatGrams = if (macroDayCount == 0) 0f else (fatSum / macroDayCount).toFloat(),
        option = option,
        endDateIso = endDateIso,
    )
}

internal fun filterWeightTrendForRange(
    allTrendPoints: List<WeightTrendPoint>,
    option: AnalyticsRangeOption,
    endDate: LocalDate,
    @Suppress("UNUSED_PARAMETER") rawEntries: List<WeightEntry> = emptyList(),
): WeightRangeSummary {
    val startIso = endDate.minusDays((option.days - 1).toLong()).toString()
    val endIso = endDate.toString()
    return WeightRangeSummary(
        pointsInRange = allTrendPoints.filter { it.dateIso in startIso..endIso }.toImmutableList(),
        latestRecordedWeightKg = allTrendPoints.lastOrNull()?.rawWeightKg,
        hasAnyHistory = allTrendPoints.isNotEmpty(),
        option = option,
        endDateIso = endIso,
    )
}

private data class AnalyticsDialogFeedbackState(
    val showAddWeightDialog: Boolean,
    val feedbackMessage: String?,
    val feedbackEventId: Long,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class AnalyticsViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    private val nutritionRepository: NutritionRepository,
    private val preferencesDataStore: UserPreferencesDataStore,
    private val weightTrendCalculator: WeightTrendCalculator,
    private val adaptiveMetabolismEngine: AdaptiveMetabolismEngine,
    private val micronutrientAnalyticsEngine: MicronutrientAnalyticsEngine = MicronutrientAnalyticsEngine(MicronutrientReferencePolicy()),
    private val bloodLabAnalyticsEngine: BloodLabAnalyticsEngine = BloodLabAnalyticsEngine(BloodLabReferencePolicy()),
) : ViewModel() {

    private companion object {
        const val KEY_SELECTED_RANGE = "analytics_selected_range"
        val RANGE_BY_NAME: Map<String, AnalyticsRangeOption> = AnalyticsRangeOption.entries.associateBy { it.name }
    }

    private val todayFlow = MutableStateFlow(LocalDate.now())
    private val rangeFlow = MutableStateFlow(
        savedStateHandle.get<String>(KEY_SELECTED_RANGE)?.let { RANGE_BY_NAME[it] }
            ?: AnalyticsRangeOption.DAYS_7,
    )
    private val scrubbedDayIndexFlow = MutableStateFlow<Int?>(null)
    private val scrubbedWaterIndexFlow = MutableStateFlow<Int?>(null)
    private val scrubbedWeightIndexFlow = MutableStateFlow<Int?>(null)

    // Exposed separately from uiState so chart scrubbing never recomposes AnalyticsScreen or sibling cards.
    val scrubbedDayIndex: StateFlow<Int?> = scrubbedDayIndexFlow.asStateFlow()
    val scrubbedWaterIndex: StateFlow<Int?> = scrubbedWaterIndexFlow.asStateFlow()
    val scrubbedWeightIndex: StateFlow<Int?> = scrubbedWeightIndexFlow.asStateFlow()

    private val showWeightDialogFlow = MutableStateFlow(false)
    private val bloodLabRangeFlow = MutableStateFlow(BloodLabRangeOption.YEAR_1)
    private val selectedBiomarkerFlow = MutableStateFlow(BiomarkerType.FERRITIN)
    private val feedbackSeq = AtomicLong(0L)
    private val analyticsFeedbackFlow = MutableStateFlow<Pair<String?, Long>>(null to 0L)
    private val metabolismFeedbackFlow = MutableStateFlow<Pair<String?, Long>>(null to 0L)
    private val weightHistoryFeedbackFlow = MutableStateFlow<Pair<String?, Long>>(null to 0L)
    private val micronutrientFeedbackFlow = MutableStateFlow<Pair<String?, Long>>(null to 0L)
    private val supplementFeedbackFlow = MutableStateFlow<Pair<String?, Long>>(null to 0L)
    private val bloodLabFeedbackFlow = MutableStateFlow<Pair<String?, Long>>(null to 0L)
    private val isUpdatingProposal = AtomicBoolean(false)

    val metabolismFeedback: StateFlow<Pair<String?, Long>> = metabolismFeedbackFlow.asStateFlow()
    val weightHistoryFeedback: StateFlow<Pair<String?, Long>> = weightHistoryFeedbackFlow.asStateFlow()
    val micronutrientFeedback: StateFlow<Pair<String?, Long>> = micronutrientFeedbackFlow.asStateFlow()
    val supplementFeedback: StateFlow<Pair<String?, Long>> = supplementFeedbackFlow.asStateFlow()
    val bloodLabFeedback: StateFlow<Pair<String?, Long>> = bloodLabFeedbackFlow.asStateFlow()
    val bloodLabRange: StateFlow<BloodLabRangeOption> = bloodLabRangeFlow.asStateFlow()
    val selectedBiomarker: StateFlow<BiomarkerType> = selectedBiomarkerFlow.asStateFlow()

    private fun feedbackFlowFor(scope: AnalyticsFeedbackScope): MutableStateFlow<Pair<String?, Long>> = when (scope) {
        AnalyticsFeedbackScope.ANALYTICS_ROOT -> analyticsFeedbackFlow
        AnalyticsFeedbackScope.METABOLISM_DETAIL -> metabolismFeedbackFlow
        AnalyticsFeedbackScope.WEIGHT_HISTORY -> weightHistoryFeedbackFlow
        AnalyticsFeedbackScope.MICRONUTRIENT_DETAIL -> micronutrientFeedbackFlow
        AnalyticsFeedbackScope.SUPPLEMENT_MANAGER -> supplementFeedbackFlow
        AnalyticsFeedbackScope.BLOOD_LAB_DETAIL -> bloodLabFeedbackFlow
    }

    private fun emitFeedback(scope: AnalyticsFeedbackScope, message: String) {
        feedbackFlowFor(scope).value = message to feedbackSeq.incrementAndGet()
    }

    private val rangeSummaryFlow = combine(rangeFlow, todayFlow) { option, end ->
        option to end
    }.flatMapLatest { (option, end) ->
        val start = end.minusDays((option.days - 1).toLong())
        val endIso = end.toString()
        nutritionRepository.observeAnalyticsRange(start, end)
            .map { points -> summarizeAnalyticsRange(points, option = option, endDateIso = endIso) }
            .flowOn(Dispatchers.Default)
    }

    private val sharedWeightEntriesFlow = nutritionRepository.observeWeightEntries()
        .shareIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(30_000),
            replay = 1,
        )

    /** All recorded weight measurements ordered newest-first for WeightHistoryScreen. */
    val allWeightEntries: StateFlow<ImmutableList<WeightEntry>> = sharedWeightEntriesFlow
        .map { entries -> entries.reversed().toImmutableList() }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(30_000),
            initialValue = persistentListOf(),
        )

    private val allWeightTrendPointsFlow = sharedWeightEntriesFlow
        .map { entries -> weightTrendCalculator.calculateTrend(entries) }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)

    private val metabolismIntakeFlow = todayFlow.flatMapLatest { end ->
        nutritionRepository.observeDailyMetabolismIntake(
            startDate = end.minusDays(AdaptiveMetabolismEngine.LOOKBACK_DAYS - 1),
            endDate = end,
        )
    }

    // Project only metabolism-relevant profile fields so UI/theme/water/diet changes never re-run the Kalman filter
    private val metabolismProfileInputFlow = preferencesDataStore.userProfileFlow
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
                dietaryProfile = DietaryProfile(
                    specialHealthGuardrail = p.dietaryProfile.specialHealthGuardrail,
                ),
                adaptiveMetabolismEnabled = p.adaptiveMetabolismEnabled,
                lastAdaptiveReviewDateIso = p.lastAdaptiveReviewDateIso,
            )
        }
        .distinctUntilChanged()

    private val latestMetabolismProfileFlow: StateFlow<UserProfile> = metabolismProfileInputFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(30_000),
            initialValue = preferencesDataStore.currentCachedProfile() ?: UserProfile(),
        )

    private val warmStartSnapshotFlow = todayFlow.flatMapLatest { end ->
        val lookbackStartIso = end.minusDays(AdaptiveMetabolismEngine.LOOKBACK_DAYS - 1).toString()
        nutritionRepository.observeMetabolismSnapshots().map { list ->
            list.lastOrNull { it.dateIso < lookbackStartIso }
        }
    }.distinctUntilChanged()

    val metabolismAnalysis: StateFlow<MetabolismAnalysisResult?> = combine(
        combine(metabolismProfileInputFlow, metabolismIntakeFlow, sharedWeightEntriesFlow, ::Triple),
        combine(nutritionRepository.observeGoalHistory(), warmStartSnapshotFlow, todayFlow, ::Triple),
    ) { (profile, intakeDays, weights), (goalHistory, warmStart, today) ->
        adaptiveMetabolismEngine.analyze(
            profile = profile,
            intakeObservations = intakeDays,
            weightEntries = weights,
            goalHistory = goalHistory,
            today = today,
            warmStartSnapshot = warmStart,
        )
    }.distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(30_000),
            initialValue = null,
        )

    private val weightRangeSummaryFlow = combine(
        allWeightTrendPointsFlow,
        sharedWeightEntriesFlow,
        rangeFlow,
        todayFlow,
    ) { allPoints, rawEntries, option, end ->
        filterWeightTrendForRange(allPoints, option, end, rawEntries)
    }.flowOn(Dispatchers.Default)

    private val dialogFeedbackStateFlow = combine(
        showWeightDialogFlow,
        analyticsFeedbackFlow,
    ) { showDialog, (feedbackMsg, feedbackId) ->
        AnalyticsDialogFeedbackState(
            showAddWeightDialog = showDialog,
            feedbackMessage = feedbackMsg,
            feedbackEventId = feedbackId,
        )
    }

    private val analyticsProfileFlow = preferencesDataStore.userProfileFlow
        .map { profile ->
            AnalyticsProfileSlice(
                goals = profile.goals,
                currentWeightKg = profile.currentWeightKg,
                targetWeightKg = profile.targetWeightKg,
                goalType = profile.goalType,
            )
        }
        .distinctUntilChanged()

    val hideBloodLabCard: StateFlow<Boolean> = preferencesDataStore.userProfileFlow
        .map { it.hideBloodLabCardOnAnalytics }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(30_000),
            initialValue = false,
        )

    val allSupplementDefinitions: StateFlow<ImmutableList<SupplementDefinition>> =
        nutritionRepository.observeAllSupplementDefinitions()
            .map { it.toImmutableList() }
            .distinctUntilChanged()
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(30_000),
                initialValue = persistentListOf(),
            )

    private val microProfileInputFlow = preferencesDataStore.userProfileFlow
        .map { p ->
            UserProfile(
                sex = p.sex,
                age = p.age,
                currentWeightKg = p.currentWeightKg,
                goalType = p.goalType,
                goals = p.goals.copy(waterMl = 2500),
                dietaryProfile = DietaryProfile(
                    dietStyle = p.dietaryProfile.dietStyle,
                    specialHealthGuardrail = p.dietaryProfile.specialHealthGuardrail,
                ),
                micronutrientGoalOverrides = p.micronutrientGoalOverrides,
            )
        }
        .distinctUntilChanged()

    private val preLabNutritionContextFlow = todayFlow.flatMapLatest { today ->
        val start = today.minusDays(180L)
        combine(
            nutritionRepository.observeMealMicroRowsInRange(start, today),
            nutritionRepository.observeSupplementLogsInRange(start, today),
        ) { mealRows, suppLogs ->
            mealRows to suppLogs
        }
    }

    val bloodLabAnalysis: StateFlow<BloodLabAnalysisResult> = combine(
        nutritionRepository.observeAllBloodLabSessionsWithMeasurements(),
        microProfileInputFlow,
        bloodLabRangeFlow,
        todayFlow,
        allSupplementDefinitions,
        preLabNutritionContextFlow,
    ) { args: Array<Any?> ->
        @Suppress("UNCHECKED_CAST")
        val sessions = args[0] as List<BloodLabSessionWithMeasurements>
        val profile = args[1] as UserProfile
        val rangeOpt = args[2] as BloodLabRangeOption
        val today = args[3] as LocalDate
        @Suppress("UNCHECKED_CAST")
        val supplements = args[4] as List<SupplementDefinition>
        @Suppress("UNCHECKED_CAST")
        val preLabPair = args[5] as Pair<List<com.nutra.app.core.database.MealLogFoodMicroRow>, List<com.nutra.app.domain.model.SupplementLogEntry>>
        bloodLabAnalyticsEngine.analyze(
            sessions = sessions,
            profile = profile,
            rangeOption = rangeOpt,
            today = today,
            activeSupplements = supplements,
            preLabMealRows = preLabPair.first,
            preLabSupplementLogs = preLabPair.second,
        )
    }.distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(30_000),
            initialValue = bloodLabAnalyticsEngine.analyze(emptyList(), UserProfile()),
        )

    private val rangeMicronutrientDataFlow = combine(rangeFlow, todayFlow) { option, end ->
        option to end
    }.flatMapLatest { (option, end) ->
        val start = end.minusDays((option.days - 1).toLong())
        combine(
            nutritionRepository.observeMealMicroRowsInRange(start, end),
            nutritionRepository.observeSupplementLogsInRange(start, end),
        ) { mealRows, suppLogs ->
            Triple(option, mealRows, suppLogs)
        }
    }

    val micronutrientAnalysis: StateFlow<MicronutrientRangeAnalysis?> = combine(
        rangeMicronutrientDataFlow,
        microProfileInputFlow,
        bloodLabAnalysis.map { it.softFocusHints }.distinctUntilChanged(),
        todayFlow,
    ) { (option, mealRows, suppLogs), profile, focusHints, today ->
        micronutrientAnalyticsEngine.analyze(
            mealRows = mealRows,
            supplementLogs = suppLogs,
            profile = profile,
            rangeDays = option.days,
            focusHintsByNutrient = focusHints,
            todayIso = today.toString(),
        )
    }.distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(30_000),
            initialValue = null,
        )

    // Pair rangeSummary and weightRangeSummary atomically so rapid 7 -> 30 -> 14 switches never mix periods.
    val uiState: StateFlow<AnalyticsUiState> = combine(
        rangeSummaryFlow,
        weightRangeSummaryFlow,
        analyticsProfileFlow,
        dialogFeedbackStateFlow,
    ) { summary, weightSummary, profile, dialogFeedback ->
        if (summary.option != weightSummary.option || summary.endDateIso != weightSummary.endDateIso) {
            return@combine null
        }
        AnalyticsUiState(
            isLoading = false,
            todayIso = summary.endDateIso.ifBlank { todayFlow.value.toString() },
            selectedRange = summary.option,
            dailyPoints = summary.points,
            averageCalories = summary.averageCalories,
            loggedCalorieDaysCount = summary.loggedCalorieDaysCount,
            averageWaterMl = summary.averageWaterMl,
            loggedWaterDaysCount = summary.loggedWaterDaysCount,
            averageProteinGrams = summary.averageProteinGrams,
            averageCarbsGrams = summary.averageCarbsGrams,
            averageFatGrams = summary.averageFatGrams,
            weightTrendPoints = weightSummary.pointsInRange,
            latestRecordedWeightKg = weightSummary.latestRecordedWeightKg,
            hasAnyWeightHistory = weightSummary.hasAnyHistory,
            profile = profile,
            showAddWeightDialog = dialogFeedback.showAddWeightDialog,
            feedbackMessage = dialogFeedback.feedbackMessage,
            feedbackEventId = dialogFeedback.feedbackEventId,
        )
    }.filterNotNull().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(30_000),
        initialValue = AnalyticsUiState(selectedRange = rangeFlow.value),
    )

    fun refreshToday() {
        val now = LocalDate.now()
        if (todayFlow.value != now) {
            todayFlow.value = now
            scrubbedDayIndexFlow.value = null
            scrubbedWaterIndexFlow.value = null
            scrubbedWeightIndexFlow.value = null
        }
    }

    fun selectRange(option: AnalyticsRangeOption) {
        if (rangeFlow.value == option) return
        rangeFlow.value = option
        savedStateHandle[KEY_SELECTED_RANGE] = option.name
        scrubbedDayIndexFlow.value = null
        scrubbedWaterIndexFlow.value = null
        scrubbedWeightIndexFlow.value = null
    }

    fun updateScrubbedDayIndex(index: Int?) {
        scrubbedDayIndexFlow.value = index
    }

    fun updateScrubbedWaterIndex(index: Int?) {
        scrubbedWaterIndexFlow.value = index
    }

    fun updateScrubbedWeightIndex(index: Int?) {
        scrubbedWeightIndexFlow.value = index
    }

    fun openAddWeightDialog() {
        showWeightDialogFlow.value = true
    }

    fun closeAddWeightDialog() {
        showWeightDialogFlow.value = false
    }

    fun logNewWeight(
        weightKg: Float,
        scope: AnalyticsFeedbackScope = AnalyticsFeedbackScope.ANALYTICS_ROOT,
        dateIso: String? = null,
    ) {
        if (!weightKg.isFinite()) return
        val safeWeight = weightKg.coerceIn(BodyMetricBounds.MIN_WEIGHT_KG, BodyMetricBounds.MAX_WEIGHT_KG)
        val today = LocalDate.now()
        val targetDate = if (dateIso.isNullOrBlank()) {
            today
        } else {
            val parsed = runCatching { LocalDate.parse(dateIso.trim()) }.getOrNull()
            if (parsed == null || parsed.isAfter(today)) {
                emitFeedback(scope, "Geçerli ve bugünden ileri olmayan bir tartı tarihi seç.")
                return
            }
            parsed
        }
        viewModelScope.launch {
            todayFlow.value = today
            nutritionRepository.logWeight(targetDate.toString(), safeWeight)
            showWeightDialogFlow.value = false
            val msg = if (targetDate == today) {
                "${NutraFormatters.formatKg(safeWeight)} kg tartı kaydedildi"
            } else {
                "${NutraFormatters.formatShortDate(targetDate.toString(), today.toString())} · ${NutraFormatters.formatKg(safeWeight)} kg tartı kaydedildi"
            }
            emitFeedback(scope, msg)
        }
    }

    fun updateWeightEntry(
        entry: WeightEntry,
        newWeightKg: Float,
        scope: AnalyticsFeedbackScope = AnalyticsFeedbackScope.WEIGHT_HISTORY,
    ) {
        if (!newWeightKg.isFinite()) return
        val safeWeight = newWeightKg.coerceIn(BodyMetricBounds.MIN_WEIGHT_KG, BodyMetricBounds.MAX_WEIGHT_KG)
        viewModelScope.launch {
            nutritionRepository.updateWeightEntry(entry, safeWeight)
            emitFeedback(
                scope,
                "${NutraFormatters.formatShortDate(entry.dateIso)} tartısı ${NutraFormatters.formatKg(safeWeight)} kg olarak güncellendi",
            )
        }
    }

    fun deleteWeightEntry(
        entry: WeightEntry,
        scope: AnalyticsFeedbackScope = AnalyticsFeedbackScope.WEIGHT_HISTORY,
    ) {
        viewModelScope.launch {
            nutritionRepository.deleteWeightEntry(entry.id)
            scrubbedWeightIndexFlow.value = null
            emitFeedback(scope, "${NutraFormatters.formatShortDate(entry.dateIso)} tartı kaydı silindi")
        }
    }

    fun clearFeedback(
        scope: AnalyticsFeedbackScope = AnalyticsFeedbackScope.ANALYTICS_ROOT,
        eventId: Long? = null,
    ) {
        val targetFlow = feedbackFlowFor(scope)
        if (eventId == null || targetFlow.value.second == eventId) {
            targetFlow.value = null to targetFlow.value.second
        }
    }

    fun approveCalorieProposal(
        proposal: CalorieTargetProposal,
        scope: AnalyticsFeedbackScope = AnalyticsFeedbackScope.ANALYTICS_ROOT,
    ) {
        if (!isUpdatingProposal.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                val profile = preferencesDataStore.getSnapshot()
                val todayIso = LocalDate.now().toString()
                nutritionRepository.approveAdaptiveCalorieProposal(
                    proposedGoals = proposal.proposedGoals.copy(waterMl = profile.goals.waterMl),
                    profile = profile,
                    todayIso = todayIso,
                )
                metabolismAnalysis.value?.let { analysis ->
                    nutritionRepository.saveMetabolismSnapshots(
                        listOf(
                            MetabolismSnapshotRecord(
                                dateIso = analysis.analysisDateIso,
                                estimatedTdeeKcal = analysis.estimatedTdeeKcal,
                                uncertaintyKcal = analysis.uncertaintyKcal,
                                priorTdeeKcal = analysis.priorTdeeKcal,
                                trendWeightKg = analysis.currentTrendWeightKg,
                                confidenceScore = analysis.confidenceScore,
                                qualityLevel = analysis.dataQuality.level.name,
                                updatedAtMillis = System.currentTimeMillis(),
                                kalmanStateJson = analysis.warmStartStateJson,
                            ),
                        ),
                    )
                }
                emitFeedback(
                    scope,
                    "Günlük kalori hedefi ${NutraFormatters.formatInt(proposal.proposedGoals.calories)} kcal olarak güncellendi",
                )
            } finally {
                isUpdatingProposal.set(false)
            }
        }
    }

    fun dismissCalorieProposal(
        scope: AnalyticsFeedbackScope = AnalyticsFeedbackScope.ANALYTICS_ROOT,
    ) {
        if (!isUpdatingProposal.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                nutritionRepository.dismissAdaptiveCalorieProposal(LocalDate.now().toString())
                emitFeedback(scope, "Mevcut kalori hedefin korundu")
            } finally {
                isUpdatingProposal.set(false)
            }
        }
    }

    fun simulateWhatIfProjection(
        dailyCaloriesKcal: Int,
    ): Pair<ImmutableList<WeightProjectionPoint>, TargetEtaRange?>? {
        val analysis = metabolismAnalysis.value ?: return null
        val profile = latestMetabolismProfileFlow.value
        val safeKcal = dailyCaloriesKcal.coerceIn(1000, 6000)
        val today = runCatching { LocalDate.parse(analysis.analysisDateIso) }.getOrDefault(LocalDate.now())
        val (curve, eta) = CalorieProposalAndProjectionPolicy.projectDynamicWeight(
            profile = profile,
            targetWeightKg = analysis.targetWeightKg,
            startWeightKg = analysis.currentTrendWeightKg,
            estimatedTdee = analysis.estimatedTdeeKcal,
            uncertaintyKcal = analysis.uncertaintyKcal,
            projectedIntakeKcal = safeKcal,
            dataQuality = analysis.dataQuality,
            today = today,
        )
        return curve.toImmutableList() to eta
    }

    fun updateMicronutrientGoalOverride(type: MicronutrientType, customTarget: Float?) {
        viewModelScope.launch {
            preferencesDataStore.updateMicronutrientGoalOverride(type, customTarget)
            val msg = if (customTarget == null) {
                "${type.title} hedefi varsayılana sıfırlandı"
            } else {
                "${type.title} hedefi ${NutraFormatters.formatNutrientAmount(customTarget, type.unit)} olarak güncellendi"
            }
            emitFeedback(AnalyticsFeedbackScope.MICRONUTRIENT_DETAIL, msg)
        }
    }

    fun saveSupplementDefinition(
        name: String,
        nutrients: List<SupplementNutrientAmount>,
        existing: SupplementDefinition?,
    ) {
        viewModelScope.launch {
            runCatching {
                nutritionRepository.saveSupplementDefinition(
                    name = name,
                    nutrients = nutrients,
                    existingId = existing?.id,
                    existingUid = existing?.uid,
                    isActive = existing?.isActive ?: true,
                )
            }.onSuccess {
                val action = if (existing == null) "eklendi" else "güncellendi"
                emitFeedback(AnalyticsFeedbackScope.SUPPLEMENT_MANAGER, "$name takviyesi $action")
            }.onFailure {
                emitFeedback(AnalyticsFeedbackScope.SUPPLEMENT_MANAGER, "Takviye kaydedilemedi. Değerleri kontrol edip tekrar dene.")
            }
        }
    }

    fun toggleSupplementDefinitionActive(definition: SupplementDefinition, active: Boolean) {
        viewModelScope.launch {
            nutritionRepository.setSupplementDefinitionActive(definition.id, active)
            val status = if (active) "aktifleştirildi" else "duraklatıldı"
            emitFeedback(AnalyticsFeedbackScope.SUPPLEMENT_MANAGER, "${definition.name} $status")
        }
    }

    fun deleteSupplementDefinition(definition: SupplementDefinition) {
        viewModelScope.launch {
            nutritionRepository.deleteSupplementDefinition(definition.id)
            emitFeedback(AnalyticsFeedbackScope.SUPPLEMENT_MANAGER, "${definition.name} silindi")
        }
    }

    fun selectBloodLabRange(option: BloodLabRangeOption) {
        bloodLabRangeFlow.value = option
    }

    fun selectBiomarker(type: BiomarkerType) {
        selectedBiomarkerFlow.value = type
    }

    fun saveBloodLabSession(
        dateIso: String,
        labName: String?,
        note: String?,
        entries: List<BloodLabEntryDraft>,
        existing: BloodLabSessionWithMeasurements?,
        fastingState: FastingState = FastingState.UNSPECIFIED,
    ) {
        viewModelScope.launch {
            runCatching {
                nutritionRepository.saveBloodLabSession(
                    dateIso = dateIso,
                    labName = labName,
                    note = note,
                    entries = entries,
                    existingSessionId = existing?.session?.id,
                    existingSessionUid = existing?.session?.uid,
                    fastingState = fastingState,
                )
                preferencesDataStore.updateHideBloodLabCardOnAnalytics(false)
            }.onSuccess {
                entries.firstOrNull()?.biomarkerType?.let { selectedBiomarkerFlow.value = it }
                val verb = if (existing == null) "kaydedildi" else "güncellendi"
                emitFeedback(
                    AnalyticsFeedbackScope.BLOOD_LAB_DETAIL,
                    "${NutraFormatters.formatFullDate(dateIso)} kan tahlili $verb (${entries.size} değer)",
                )
            }.onFailure {
                emitFeedback(
                    AnalyticsFeedbackScope.BLOOD_LAB_DETAIL,
                    "Kan tahlili kaydedilemedi. Değerleri kontrol edip tekrar dene.",
                )
            }
        }
    }

    fun deleteBloodLabSession(bundle: BloodLabSessionWithMeasurements) {
        viewModelScope.launch {
            nutritionRepository.deleteBloodLabSession(bundle.session.id)
            emitFeedback(
                AnalyticsFeedbackScope.BLOOD_LAB_DETAIL,
                "${NutraFormatters.formatFullDate(bundle.session.dateIso)} kan tahlili silindi",
            )
        }
    }

    fun hideBloodLabCardOnAnalytics() {
        viewModelScope.launch {
            preferencesDataStore.updateHideBloodLabCardOnAnalytics(true)
            emitFeedback(
                AnalyticsFeedbackScope.ANALYTICS_ROOT,
                "Kan tahlilleri kartı gizlendi · Profil'den yeniden açabilirsin",
            )
        }
    }
}
