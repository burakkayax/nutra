package com.nutra.app.domain.repository

import android.content.Context
import androidx.room.withTransaction
import com.nutra.app.core.database.BloodLabMeasurementEntity
import com.nutra.app.core.database.BloodLabSessionEntity
import com.nutra.app.core.database.DailyMealTotalsTuple
import com.nutra.app.core.database.FoodFeedbackEntity
import com.nutra.app.core.database.FoodItemEntity
import com.nutra.app.core.database.GoalHistoryEntity
import com.nutra.app.core.database.MealLogEntity
import com.nutra.app.core.database.MealLogFoodMicroRow
import com.nutra.app.core.database.MetabolismSnapshotEntity
import com.nutra.app.core.database.NutraDao
import com.nutra.app.core.database.NutraDatabase
import com.nutra.app.core.database.SupplementDefinitionEntity
import com.nutra.app.core.database.SupplementLogEntity
import com.nutra.app.core.database.WeightLogEntity
import com.nutra.app.core.datastore.UserPreferencesDataStore
import com.nutra.app.domain.bloodlab.BloodLabReferencePolicy
import com.nutra.app.domain.metabolism.DailyIntakeObservation
import com.nutra.app.domain.model.AppResult
import com.nutra.app.domain.model.BloodLabEntryDraft
import com.nutra.app.domain.model.BloodLabMeasurement
import com.nutra.app.domain.model.BloodLabSession
import com.nutra.app.domain.model.BloodLabSessionWithMeasurements
import com.nutra.app.domain.model.ComboFoodEntry
import com.nutra.app.domain.model.DailyAnalyticsPoint
import com.nutra.app.domain.model.DailyNutritionSummary
import com.nutra.app.domain.model.FoodFeedbackRecord
import com.nutra.app.domain.model.FoodFeedbackStatus
import com.nutra.app.domain.model.FoodItem
import com.nutra.app.domain.model.GoalChangeSource
import com.nutra.app.domain.model.GoalHistoryEntry
import com.nutra.app.domain.model.GoalType
import com.nutra.app.domain.model.MacroGoals
import com.nutra.app.domain.model.MealLogItem
import com.nutra.app.domain.model.MealSummary
import com.nutra.app.domain.model.MealType
import com.nutra.app.domain.model.MetabolismSnapshotRecord
import com.nutra.app.domain.model.ServingUnitLabels
import com.nutra.app.domain.model.SupplementDefinition
import com.nutra.app.domain.model.SupplementLogEntry
import com.nutra.app.domain.model.SupplementNutrientAmount
import com.nutra.app.domain.model.UserProfile
import com.nutra.app.domain.model.WeightEntry
import com.nutra.app.domain.usecase.TurkishTextNormalizer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.time.Clock
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Facade coordinating Nutra's Room tables and DataStore preferences.
 *
 * Delegates catalog seeding/upgrades to [CatalogSeedSynchronizer] and JSON backup/restore
 * (including NonCancellable snapshot rollback) to [BackupExportImportManager].
 */
@Singleton
open class NutritionRepository internal constructor(
    private val appContext: Context,
    private val database: NutraDatabase,
    private val nutraDao: NutraDao,
    private val preferencesDataStore: UserPreferencesDataStore,
    private val clock: Clock,
) {
    @Inject
    constructor(
        @ApplicationContext appContext: Context,
        database: NutraDatabase,
        nutraDao: NutraDao,
        preferencesDataStore: UserPreferencesDataStore,
    ) : this(appContext, database, nutraDao, preferencesDataStore, Clock.systemDefaultZone())

    private val repositoryScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val storageMutex = Mutex()
    private val catalogSeedSynchronizer = CatalogSeedSynchronizer(appContext, database, nutraDao)
    private val backupManager = BackupExportImportManager(
        database = database,
        nutraDao = nutraDao,
        preferencesDataStore = preferencesDataStore,
        storageMutex = storageMutex,
        ensureCatalogSeeded = ::ensureCatalogSeeded,
    )

    private val goalsFlow = preferencesDataStore.userProfileFlow
        .map { it.goals }
        .distinctUntilChanged()

    private val calorieGoalFlow = goalsFlow
        .map { it.calories }
        .distinctUntilChanged()

    private val sharedAllFoodsFlow: SharedFlow<List<FoodItem>> by lazy {
        flow {
            ensureCatalogSeeded()
            var previousById = emptyMap<Long, Pair<FoodItemEntity, FoodItem>>()
            nutraDao.observeAllFoods().collect { entities ->
                val nextById = HashMap<Long, Pair<FoodItemEntity, FoodItem>>(entities.size.coerceAtLeast(16))
                val domainList = ArrayList<FoodItem>(entities.size)
                for (i in entities.indices) {
                    val entity = entities[i]
                    val prev = previousById[entity.id]
                    val domain = when {
                        prev != null && prev.first == entity -> prev.second
                        prev != null && prev.first.copy(isFavorite = entity.isFavorite) == entity ->
                            prev.second.copy(isFavorite = entity.isFavorite)
                        else -> entity.toDomain()
                    }
                    nextById[entity.id] = entity to domain
                    domainList.add(domain)
                }
                previousById = nextById
                emit(domainList)
            }
        }
            .flowOn(Dispatchers.Default)
            .shareIn(
                scope = repositoryScope,
                started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 30_000L),
                replay = 1,
            )
    }

    private val sharedGoalHistoryFlow: SharedFlow<List<GoalHistoryEntry>> by lazy {
        nutraDao.observeGoalHistory()
            .map { list -> list.map { it.toDomain() } }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .shareIn(
                scope = repositoryScope,
                started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 30_000L),
                replay = 1,
            )
    }

    private val sharedFoodFeedbackFlow: SharedFlow<List<FoodFeedbackRecord>> by lazy {
        nutraDao.observeAllFoodFeedback()
            .map { list -> list.map { it.toDomain() } }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .shareIn(
                scope = repositoryScope,
                started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 30_000L),
                replay = 1,
            )
    }

    suspend fun ensureCatalogSeeded() = catalogSeedSynchronizer.ensureCatalogSeeded()

    fun observeAllFoods(): Flow<List<FoodItem>> = sharedAllFoodsFlow

    fun observeRecentHistoricalMealLogs(): Flow<List<MealLogItem>> =
        nutraDao.observeRecentHistoricalMealLogs()
            .map { list -> list.map { it.toDomain() } }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    fun observeMealLogsInRange(startDateIso: String, endDateIso: String): Flow<List<MealLogItem>> =
        nutraDao.observeMealLogsInRange(startDateIso, endDateIso)
            .map { list -> list.map { it.toDomain() } }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    fun observeDailyMetabolismIntake(
        startDate: LocalDate,
        endDate: LocalDate,
    ): Flow<List<DailyIntakeObservation>> =
        nutraDao.observeDailyMetabolismIntakeInRange(startDate.toString(), endDate.toString())
            .map { tuples ->
                tuples.map { t ->
                    DailyIntakeObservation(
                        dateIso = t.dateIso,
                        calories = t.totalCalories,
                        proteinGrams = 0f,
                        carbsGrams = 0f,
                        fatGrams = 0f,
                        mealTypeCount = t.mealTypeCount,
                        itemCount = t.itemCount,
                    )
                }
            }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    fun observeGoalHistory(): Flow<List<GoalHistoryEntry>> = sharedGoalHistoryFlow

    fun observeFoodFeedback(): Flow<List<FoodFeedbackRecord>> = sharedFoodFeedbackFlow

    suspend fun recordGoalHistory(
        goals: MacroGoals,
        goalType: GoalType,
        targetWeightKg: Float,
        source: GoalChangeSource,
        effectiveDateIso: String = LocalDate.now().toString(),
    ) = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            recordGoalHistoryLocked(goals, goalType, targetWeightKg, source, effectiveDateIso)
        }
    }

    private suspend fun recordGoalHistoryLocked(
        goals: MacroGoals,
        goalType: GoalType,
        targetWeightKg: Float,
        source: GoalChangeSource,
        effectiveDateIso: String,
    ) {
        val safeTargetWeight = (if (targetWeightKg.isFinite()) targetWeightKg else 70f).coerceIn(30f, 300f)
        val now = System.currentTimeMillis()
        database.withTransaction {
            val latest = nutraDao.findLatestGoalHistoryForDate(effectiveDateIso)
            if (latest != null && latest.source == source.name) {
                nutraDao.updateGoalHistory(
                    latest.copy(
                        calories = goals.calories,
                        proteinGrams = goals.proteinGrams,
                        carbsGrams = goals.carbsGrams,
                        fatGrams = goals.fatGrams,
                        waterGoalMl = goals.waterMl,
                        goalType = goalType.name,
                        targetWeightKg = safeTargetWeight,
                        timestampMillis = now,
                    ),
                )
            } else {
                nutraDao.insertGoalHistory(
                    GoalHistoryEntity(
                        effectiveDateIso = effectiveDateIso,
                        calories = goals.calories,
                        proteinGrams = goals.proteinGrams,
                        carbsGrams = goals.carbsGrams,
                        fatGrams = goals.fatGrams,
                        waterGoalMl = goals.waterMl,
                        goalType = goalType.name,
                        targetWeightKg = safeTargetWeight,
                        source = source.name,
                        timestampMillis = now,
                    ),
                )
            }
        }
    }

    suspend fun approveAdaptiveCalorieProposal(
        proposedGoals: MacroGoals,
        profile: UserProfile,
        todayIso: String = LocalDate.now().toString(),
    ) = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            preferencesDataStore.updateGoalsAndAdaptiveReview(proposedGoals, todayIso)
            recordGoalHistoryLocked(
                goals = proposedGoals,
                goalType = profile.goalType,
                targetWeightKg = profile.targetWeightKg,
                source = GoalChangeSource.ADAPTIVE_APPROVED,
                effectiveDateIso = todayIso,
            )
        }
    }

    suspend fun dismissAdaptiveCalorieProposal(
        todayIso: String = LocalDate.now(clock).toString(),
    ) = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            preferencesDataStore.recordAdaptiveReviewDate(todayIso)
        }
    }

    suspend fun recordRecommendationAccepted(
        foodKeysWithIdsAndNames: List<Triple<String, Long?, String>>,
    ) = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            val now = System.currentTimeMillis()
            database.withTransaction {
                for ((key, fid, name) in foodKeysWithIdsAndNames) {
                    val existing = nutraDao.findFoodFeedbackByKey(key)
                    val updated = if (existing != null) {
                        existing.copy(
                            foodId = fid ?: existing.foodId,
                            foodName = name.ifBlank { existing.foodName },
                            acceptedCount = existing.acceptedCount + 1,
                            lastAcceptedMillis = now,
                            updatedAtMillis = now,
                        )
                    } else {
                        FoodFeedbackEntity(
                            foodKey = key,
                            foodId = fid,
                            foodName = name,
                            status = FoodFeedbackStatus.NEUTRAL.name,
                            acceptedCount = 1,
                            dismissedCount = 0,
                            lastSuggestedMillis = now,
                            lastAcceptedMillis = now,
                            updatedAtMillis = now,
                        )
                    }
                    nutraDao.upsertFoodFeedback(updated)
                }
            }
        }
    }

    suspend fun setFoodDisliked(
        foodKey: String,
        foodId: Long?,
        foodName: String,
        disliked: Boolean,
    ) = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            val now = System.currentTimeMillis()
            database.withTransaction {
                val existing = nutraDao.findFoodFeedbackByKey(foodKey)
                val nextStatus = if (disliked) FoodFeedbackStatus.DISLIKED.name else FoodFeedbackStatus.NEUTRAL.name
                val updated = if (existing != null) {
                    existing.copy(
                        foodId = foodId ?: existing.foodId,
                        foodName = foodName.ifBlank { existing.foodName },
                        status = nextStatus,
                        dismissedCount = if (disliked) existing.dismissedCount + 1 else existing.dismissedCount,
                        updatedAtMillis = now,
                    )
                } else {
                    FoodFeedbackEntity(
                        foodKey = foodKey,
                        foodId = foodId,
                        foodName = foodName,
                        status = nextStatus,
                        dismissedCount = if (disliked) 1 else 0,
                        updatedAtMillis = now,
                    )
                }
                nutraDao.upsertFoodFeedback(updated)
            }
        }
    }

    suspend fun saveMetabolismSnapshots(snapshots: List<MetabolismSnapshotRecord>) = withContext(Dispatchers.IO) {
        if (snapshots.isEmpty()) return@withContext
        storageMutex.withLock {
            val latestIncoming = snapshots.maxByOrNull { it.dateIso } ?: return@withLock
            val existingLatest = nutraDao.getLatestMetabolismSnapshot()
            if (existingLatest != null &&
                existingLatest.dateIso == latestIncoming.dateIso &&
                existingLatest.qualityLevel == latestIncoming.qualityLevel &&
                abs(existingLatest.estimatedTdeeKcal - latestIncoming.estimatedTdeeKcal) < 15 &&
                abs(existingLatest.uncertaintyKcal - latestIncoming.uncertaintyKcal) < 10
            ) {
                return@withLock
            }
            nutraDao.upsertMetabolismSnapshots(snapshots.map { MetabolismSnapshotEntity.fromDomain(it) })
        }
    }

    private fun resolveEffectiveGoalsForDate(
        dateIso: String,
        todayIso: String,
        liveGoals: MacroGoals,
        goalHistory: List<GoalHistoryEntry>,
    ): MacroGoals {
        if (dateIso >= todayIso) return liveGoals
        return goalHistory
            .asSequence()
            .filter { it.effectiveDateIso <= dateIso }
            .maxWithOrNull(compareBy<GoalHistoryEntry> { it.effectiveDateIso }.thenBy { it.timestampMillis })
            ?.let { entry ->
                MacroGoals(
                    calories = entry.calories,
                    proteinGrams = entry.proteinGrams,
                    carbsGrams = entry.carbsGrams,
                    fatGrams = entry.fatGrams,
                    waterMl = entry.waterGoalMl,
                )
            } ?: liveGoals
    }

    private fun observeMealsGroupedForDate(dateIso: String): Flow<List<MealSummary>> =
        nutraDao.observeMealLogsForDate(dateIso)
            .map { mealEntities ->
                val buckets = Array(MealType.entries.size) { mutableListOf<MealLogItem>() }
                for (i in mealEntities.indices) {
                    val item = mealEntities[i].toDomain()
                    buckets[item.mealType.ordinal].add(item)
                }
                MealType.entries.map { type ->
                    MealSummary(
                        mealType = type,
                        items = buckets[type.ordinal],
                    )
                }
            }
            .distinctUntilChanged()

    /**
     * Observes daily meal summary and macro goals WITHOUT subscribing to the `water_logs` table,
     * so water logging never wakes downstream recommendation pipelines.
     */
    fun observeDailySummaryWithoutWater(dateIso: String): Flow<DailyNutritionSummary> {
        val goalsWithoutWaterFlow = goalsFlow
            .map { it.copy(waterMl = 2500) }
            .distinctUntilChanged()

        return combine(
            goalsWithoutWaterFlow,
            observeGoalHistory(),
            observeMealsGroupedForDate(dateIso),
        ) { liveGoals, goalHistory, mealsByType ->
            val todayIso = LocalDate.now(clock).toString()
            val effectiveGoals = resolveEffectiveGoalsForDate(
                dateIso = dateIso,
                todayIso = todayIso,
                liveGoals = liveGoals,
                goalHistory = goalHistory,
            ).copy(waterMl = 2500)
            DailyNutritionSummary(
                dateIso = dateIso,
                goals = effectiveGoals,
                meals = mealsByType,
                waterMl = 0,
            )
        }.distinctUntilChanged().flowOn(Dispatchers.Default)
    }

    fun observeDailySummary(dateIso: String): Flow<DailyNutritionSummary> {
        val mealsFlow = observeMealsGroupedForDate(dateIso)
        val waterMlFlow = nutraDao.observeWaterForDate(dateIso)
            .map { it?.waterMl ?: 0 }
            .distinctUntilChanged()

        return combine(
            goalsFlow,
            observeGoalHistory(),
            mealsFlow,
            waterMlFlow,
        ) { liveGoals, goalHistory, mealsByType, waterMl ->
            val todayIso = LocalDate.now(clock).toString()
            val effectiveGoals = resolveEffectiveGoalsForDate(
                dateIso = dateIso,
                todayIso = todayIso,
                liveGoals = liveGoals,
                goalHistory = goalHistory,
            )
            DailyNutritionSummary(
                dateIso = dateIso,
                goals = effectiveGoals,
                meals = mealsByType,
                waterMl = waterMl,
            )
        }.distinctUntilChanged().flowOn(Dispatchers.Default)
    }

    fun observeAnalyticsRange(
        startDate: LocalDate,
        endDate: LocalDate,
    ): Flow<List<DailyAnalyticsPoint>> {
        val startIso = startDate.toString()
        val endIso = endDate.toString()

        val totalsByDateFlow = nutraDao.observeDailyMealTotalsInRange(startIso, endIso)
            .map { rows ->
                val map = HashMap<String, DailyMealTotalsTuple>(rows.size.coerceAtLeast(8))
                for (i in rows.indices) {
                    val row = rows[i]
                    map[row.dateIso] = row
                }
                map
            }
            .distinctUntilChanged()

        val waterByDateFlow = nutraDao.observeWaterInRange(startIso, endIso)
            .map { waterLogs ->
                val map = HashMap<String, Int>(waterLogs.size.coerceAtLeast(8))
                for (i in waterLogs.indices) {
                    val water = waterLogs[i]
                    map[water.dateIso] = water.waterMl
                }
                map
            }
            .distinctUntilChanged()

        return combine(
            calorieGoalFlow,
            observeGoalHistory(),
            totalsByDateFlow,
            waterByDateFlow,
        ) { currentTargetCalories, goalHistory, totalsByDate, waterByDate ->
            val todayIso = LocalDate.now(clock).toString()
            val daysCount = (ChronoUnit.DAYS.between(startDate, endDate).toInt() + 1).coerceAtLeast(1)
            val points = ArrayList<DailyAnalyticsPoint>(daysCount)
            var cursor = startDate
            var histIdx = 0
            var effectiveHistoricalCalories: Int? = null
            while (!cursor.isAfter(endDate)) {
                val iso = cursor.toString()
                while (histIdx < goalHistory.size && goalHistory[histIdx].effectiveDateIso <= iso) {
                    effectiveHistoricalCalories = goalHistory[histIdx].calories
                    histIdx++
                }
                val resolvedTargetCalories = if (iso < todayIso) {
                    effectiveHistoricalCalories ?: currentTargetCalories
                } else {
                    currentTargetCalories
                }
                val acc = totalsByDate[iso]
                val dayWater = waterByDate[iso] ?: 0
                points.add(
                    DailyAnalyticsPoint(
                        dateIso = iso,
                        calories = acc?.totalCalories ?: 0,
                        targetCalories = resolvedTargetCalories,
                        proteinGrams = acc?.totalProtein?.toFloat() ?: 0f,
                        carbsGrams = acc?.totalCarbs?.toFloat() ?: 0f,
                        fatGrams = acc?.totalFat?.toFloat() ?: 0f,
                        waterMl = dayWater,
                    ),
                )
                cursor = cursor.plusDays(1)
            }
            points
        }.distinctUntilChanged().flowOn(Dispatchers.Default)
    }

    fun observeWeightEntries(): Flow<List<WeightEntry>> =
        nutraDao.observeAllWeightLogs()
            .map { list -> list.map { it.toDomain() } }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    suspend fun logFoodToMeal(
        dateIso: String,
        mealType: MealType,
        food: FoodItem,
        unitLabel: String,
        unitGrams: Float,
        multiplier: Float,
    ): MealLogItem = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            val item = buildMealLogItem(
                dateIso = dateIso,
                mealType = mealType,
                food = food,
                unitLabel = unitLabel,
                unitGrams = unitGrams,
                multiplier = multiplier,
            )
            val newId = nutraDao.insertMealLog(MealLogEntity.fromDomain(item))
            item.copy(id = newId)
        }
    }

    suspend fun createCustomFoodAndLog(
        dateIso: String,
        mealType: MealType,
        food: FoodItem,
    ): FoodItem = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            ensureCatalogSeeded()
            val normName = TurkishTextNormalizer.normalize(food.name)
            val normSearch = TurkishTextNormalizer.normalize("${food.name} ${food.brand.orEmpty()}")
            val uid = food.customUid?.takeIf { it.isNotBlank() } ?: "CUSTOM_${UUID.randomUUID()}"
            val prepared = food.copy(
                isCustom = true,
                allergenVerified = false,
                customUid = uid,
                normalizedName = normName,
                normalizedSearchText = normSearch,
            )
            database.withTransaction {
                val id = nutraDao.insertFood(FoodItemEntity.fromDomain(prepared, normSearch))
                val savedFood = prepared.copy(id = id)
                val logItem = buildMealLogItem(
                    dateIso = dateIso,
                    mealType = mealType,
                    food = savedFood,
                    unitLabel = savedFood.defaultUnitLabel,
                    unitGrams = savedFood.defaultUnitGrams,
                    multiplier = 1f,
                )
                nutraDao.insertMealLog(MealLogEntity.fromDomain(logItem))
                savedFood
            }
        }
    }

    private fun buildMealLogItem(
        dateIso: String,
        mealType: MealType,
        food: FoodItem,
        unitLabel: String,
        unitGrams: Float,
        multiplier: Float,
    ): MealLogItem {
        val isRawUnitMode = ServingUnitLabels.isRawUnitLabel(unitLabel)
        val finiteMultiplier = if (multiplier.isFinite()) multiplier else if (isRawUnitMode) 100f else 1f
        val finiteUnitGrams = if (unitGrams.isFinite() && unitGrams > 0f) {
            unitGrams
        } else {
            food.defaultUnitGrams.takeIf { it.isFinite() && it > 0f } ?: 100f
        }
        val safeMultiplier = if (isRawUnitMode) {
            finiteMultiplier.coerceIn(1f, 3000f)
        } else {
            finiteMultiplier.coerceIn(0.1f, 50f)
        }
        val totalGrams = if (isRawUnitMode) {
            safeMultiplier
        } else {
            (finiteUnitGrams * safeMultiplier).coerceAtLeast(1f)
        }
        return MealLogItem(
            dateIso = dateIso,
            mealType = mealType,
            foodId = food.id.takeIf { it > 0L },
            foodName = food.name,
            unitLabel = unitLabel,
            multiplier = safeMultiplier,
            totalGrams = totalGrams,
            calories = food.caloriesForGrams(totalGrams),
            proteinGrams = food.proteinForGrams(totalGrams),
            carbsGrams = food.carbsForGrams(totalGrams),
            fatGrams = food.fatForGrams(totalGrams),
            timestampMillis = System.currentTimeMillis(),
            baseUnit = food.displayUnitSuffix,
        )
    }

    suspend fun logComboItemsToMeal(
        dateIso: String,
        mealType: MealType,
        entries: List<ComboFoodEntry>,
    ) = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            val baseTime = System.currentTimeMillis()
            val entities = entries.mapIndexed { idx, entry ->
                MealLogEntity(
                    dateIso = dateIso,
                    mealType = mealType.name,
                    foodId = entry.foodId,
                    foodName = entry.foodName,
                    unitLabel = entry.unitLabel,
                    multiplier = entry.multiplier,
                    totalGrams = entry.totalGrams,
                    calories = entry.calories,
                    proteinGrams = entry.proteinGrams,
                    carbsGrams = entry.carbsGrams,
                    fatGrams = entry.fatGrams,
                    timestampMillis = baseTime + idx,
                    baseUnit = ServingUnitLabels.normalizedBaseUnit(entry.baseUnit),
                )
            }
            nutraDao.insertMealLogs(entities)
        }
    }

    suspend fun restoreMealLogItem(item: MealLogItem) = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            nutraDao.insertMealLog(MealLogEntity.fromDomain(item))
        }
    }

    suspend fun updateMealLogMultiplier(
        logItem: MealLogItem,
        newMultiplier: Float,
    ) = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            val isRawUnitMode = ServingUnitLabels.isRawUnitLabel(logItem.unitLabel)
            val finiteNewMult = if (newMultiplier.isFinite()) newMultiplier else logItem.multiplier.takeIf { it.isFinite() } ?: 1f
            val safeNewMult = if (isRawUnitMode) {
                finiteNewMult.coerceIn(1f, 3000f)
            } else {
                finiteNewMult.coerceIn(0.25f, 20f)
            }
            val safeOldMult = (if (logItem.multiplier.isFinite()) logItem.multiplier else 1f).coerceAtLeast(0.05f)
            val sourceFood = logItem.foodId?.let { nutraDao.findFoodById(it)?.toDomain() }

            val updated = if (sourceFood != null) {
                val newTotalGrams = if (isRawUnitMode) {
                    safeNewMult
                } else {
                    val unitGrams = (logItem.totalGrams / safeOldMult).coerceAtLeast(1f)
                    (unitGrams * safeNewMult).coerceAtLeast(1f)
                }
                logItem.copy(
                    multiplier = safeNewMult,
                    totalGrams = newTotalGrams,
                    calories = sourceFood.caloriesForGrams(newTotalGrams),
                    proteinGrams = sourceFood.proteinForGrams(newTotalGrams),
                    carbsGrams = sourceFood.carbsForGrams(newTotalGrams),
                    fatGrams = sourceFood.fatForGrams(newTotalGrams),
                )
            } else {
                val ratio = safeNewMult / safeOldMult
                val newTotalGrams = if (isRawUnitMode) {
                    safeNewMult
                } else {
                    (logItem.totalGrams * ratio).coerceAtLeast(1f)
                }
                logItem.copy(
                    multiplier = safeNewMult,
                    totalGrams = newTotalGrams,
                    calories = (logItem.calories * ratio).roundToInt().coerceAtLeast(0),
                    proteinGrams = ((logItem.proteinGrams * ratio) * 10f).roundToInt() / 10f,
                    carbsGrams = ((logItem.carbsGrams * ratio) * 10f).roundToInt() / 10f,
                    fatGrams = ((logItem.fatGrams * ratio) * 10f).roundToInt() / 10f,
                )
            }
            nutraDao.updateMealLog(MealLogEntity.fromDomain(updated))
        }
    }

    suspend fun deleteMealLog(logId: Long) = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            nutraDao.deleteMealLogById(logId)
        }
    }

    suspend fun flipFavoriteFood(foodId: Long): Boolean? = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            val current = nutraDao.findFoodById(foodId) ?: return@withLock null
            val next = !current.isFavorite
            nutraDao.updateFavorite(foodId, next)
            next
        }
    }

    open suspend fun getWaterMl(dateIso: String): Int = withContext(Dispatchers.IO) {
        nutraDao.getWaterForDate(dateIso)?.waterMl ?: 0
    }

    suspend fun addWaterMl(dateIso: String, deltaMl: Int) = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            nutraDao.addWaterDeltaAtomic(
                dateIso = dateIso,
                deltaMl = deltaMl,
                updatedAtMillis = System.currentTimeMillis(),
            )
        }
    }

    suspend fun logWeight(
        dateIso: String,
        weightKg: Float,
        syncProfileWeight: Boolean = true,
    ) = withContext(Dispatchers.IO) {
        if (!weightKg.isFinite()) return@withContext
        storageMutex.withLock {
            val safeWeight = weightKg.coerceIn(30f, 300f)
            nutraDao.insertWeightLog(
                WeightLogEntity(
                    dateIso = dateIso,
                    weightKg = safeWeight,
                    timestampMillis = System.currentTimeMillis(),
                ),
            )
            if (syncProfileWeight) {
                preferencesDataStore.updateCurrentWeight(safeWeight)
            }
        }
    }

    suspend fun upsertDailyWeight(
        dateIso: String,
        weightKg: Float,
        syncProfileWeight: Boolean = false,
    ) = withContext(Dispatchers.IO) {
        if (!weightKg.isFinite()) return@withContext
        storageMutex.withLock {
            val safeWeight = weightKg.coerceIn(30f, 300f)
            val now = System.currentTimeMillis()
            database.withTransaction {
                val existing = nutraDao.findLatestWeightLogForDate(dateIso)
                if (existing != null) {
                    nutraDao.updateWeightLog(
                        existing.copy(
                            weightKg = safeWeight,
                            timestampMillis = now,
                        ),
                    )
                } else {
                    nutraDao.insertWeightLog(
                        WeightLogEntity(
                            dateIso = dateIso,
                            weightKg = safeWeight,
                            timestampMillis = now,
                        ),
                    )
                }
            }
            if (syncProfileWeight) {
                preferencesDataStore.updateCurrentWeight(safeWeight)
            }
        }
    }

    suspend fun updateWeightEntry(entry: WeightEntry, newWeightKg: Float) = withContext(Dispatchers.IO) {
        if (!newWeightKg.isFinite() || entry.id <= 0L) return@withContext
        storageMutex.withLock {
            val safeWeight = newWeightKg.coerceIn(30f, 300f)
            nutraDao.updateWeightLog(
                WeightLogEntity(
                    id = entry.id,
                    dateIso = entry.dateIso,
                    weightKg = safeWeight,
                    timestampMillis = entry.timestampMillis,
                ),
            )
            val latest = nutraDao.getLatestWeightLog()
            if (latest != null) {
                preferencesDataStore.updateCurrentWeight(latest.weightKg)
            }
        }
    }

    suspend fun deleteWeightEntry(entryId: Long) = withContext(Dispatchers.IO) {
        if (entryId <= 0L) return@withContext
        storageMutex.withLock {
            nutraDao.deleteWeightLogById(entryId)
            val latest = nutraDao.getLatestWeightLog()
            if (latest != null) {
                preferencesDataStore.updateCurrentWeight(latest.weightKg)
            }
        }
    }

    private val bloodLabReferencePolicy = BloodLabReferencePolicy()

    fun observeMealMicroRowsInRange(
        startDate: LocalDate,
        endDate: LocalDate,
    ): Flow<List<MealLogFoodMicroRow>> =
        nutraDao.observeMealLogFoodMicroRowsInRange(startDate.toString(), endDate.toString())
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    fun observeActiveSupplementDefinitions(): Flow<List<SupplementDefinition>> =
        nutraDao.observeActiveSupplementDefinitions()
            .map { list -> list.map { it.toDomain() } }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    fun observeAllSupplementDefinitions(): Flow<List<SupplementDefinition>> =
        nutraDao.observeAllSupplementDefinitions()
            .map { list -> list.map { it.toDomain() } }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    fun observeSupplementLogsForDate(dateIso: String): Flow<List<SupplementLogEntry>> =
        nutraDao.observeSupplementLogsForDate(dateIso)
            .map { list -> list.map { it.toDomain() } }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    fun observeSupplementLogsInRange(
        startDate: LocalDate,
        endDate: LocalDate,
    ): Flow<List<SupplementLogEntry>> =
        nutraDao.observeSupplementLogsInRange(startDate.toString(), endDate.toString())
            .map { list -> list.map { it.toDomain() } }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    suspend fun saveSupplementDefinition(
        name: String,
        nutrients: List<SupplementNutrientAmount>,
        existingId: Long? = null,
        existingUid: String? = null,
        isActive: Boolean = true,
    ): Long = withContext(Dispatchers.IO) {
        val cleanName = name.trim().take(60)
        val cleanNutrients = nutrients
            .filter { it.type.trackInSupplements && it.amount.isFinite() && it.amount > 0f }
            .groupBy { it.type }
            .map { (type, list) ->
                SupplementNutrientAmount(
                    type = type,
                    amount = list.sumOf { it.amount.toDouble() }.toFloat().coerceAtMost(type.maxCustomGoal * 10f),
                )
            }
        require(cleanName.isNotBlank() && cleanNutrients.isNotEmpty()) {
            "Takviye adı ve en az bir geçerli mikrobesin dozu gereklidir."
        }
        storageMutex.withLock {
            val uid = existingUid?.takeIf { it.isNotBlank() } ?: "SUPP_${UUID.randomUUID()}"
            val now = System.currentTimeMillis()
            if (existingId != null && existingId > 0L) {
                val entity = SupplementDefinitionEntity.fromDomain(
                    SupplementDefinition(
                        id = existingId,
                        uid = uid,
                        name = cleanName,
                        nutrients = cleanNutrients,
                        isActive = isActive,
                        sortOrder = 0,
                        createdAtMillis = now,
                    ),
                )
                nutraDao.updateSupplementDefinition(entity)
                existingId
            } else {
                val existingAll = nutraDao.getAllSupplementDefinitionsSnapshot()
                val nextOrder = (existingAll.maxOfOrNull { it.sortOrder } ?: -1) + 1
                nutraDao.insertSupplementDefinition(
                    SupplementDefinitionEntity.fromDomain(
                        SupplementDefinition(
                            id = 0L,
                            uid = uid,
                            name = cleanName,
                            nutrients = cleanNutrients,
                            isActive = isActive,
                            sortOrder = nextOrder,
                            createdAtMillis = now,
                        ),
                    ),
                )
            }
        }
    }

    suspend fun setSupplementDefinitionActive(id: Long, isActive: Boolean) = withContext(Dispatchers.IO) {
        if (id <= 0L) return@withContext
        storageMutex.withLock {
            nutraDao.updateSupplementDefinitionActive(id, isActive)
        }
    }

    suspend fun deleteSupplementDefinition(id: Long) = withContext(Dispatchers.IO) {
        if (id <= 0L) return@withContext
        storageMutex.withLock {
            nutraDao.deleteSupplementDefinitionById(id)
        }
    }

    suspend fun toggleSupplementTaken(
        dateIso: String,
        definition: SupplementDefinition,
    ): Boolean = withContext(Dispatchers.IO) {
        if (definition.id <= 0L) return@withContext false
        storageMutex.withLock {
            database.withTransaction {
                val existing = nutraDao.findSupplementLog(dateIso, definition.id)
                if (existing != null) {
                    nutraDao.deleteSupplementLog(dateIso, definition.id)
                    false
                } else {
                    nutraDao.insertSupplementLog(
                        SupplementLogEntity.fromDomain(
                            SupplementLogEntry(
                                id = 0L,
                                dateIso = dateIso,
                                definitionId = definition.id,
                                definitionUid = definition.uid,
                                supplementName = definition.name,
                                nutrients = definition.nutrients,
                                timestampMillis = System.currentTimeMillis(),
                            ),
                        ),
                    )
                    true
                }
            }
        }
    }

    fun observeBloodLabSessionCount(): Flow<Int> =
        nutraDao.observeBloodLabSessionCount().distinctUntilChanged()

    fun observeAllBloodLabSessionsWithMeasurements(): Flow<List<BloodLabSessionWithMeasurements>> =
        combine(
            nutraDao.observeAllBloodLabSessions(),
            nutraDao.observeAllBloodLabMeasurements(),
        ) { sessionEntities, measurementEntities ->
            val grouped = HashMap<Long, MutableList<BloodLabMeasurement>>()
            for (entity in measurementEntities) {
                val domain = entity.toDomain() ?: continue
                grouped.getOrPut(domain.sessionId) { ArrayList() }.add(domain)
            }
            sessionEntities.map { s ->
                BloodLabSessionWithMeasurements(
                    session = s.toDomain(),
                    measurements = grouped[s.id].orEmpty(),
                )
            }
        }.distinctUntilChanged().flowOn(Dispatchers.Default)

    suspend fun saveBloodLabSession(
        dateIso: String,
        labName: String?,
        note: String?,
        entries: List<BloodLabEntryDraft>,
        existingSessionId: Long? = null,
        existingSessionUid: String? = null,
    ): Long = withContext(Dispatchers.IO) {
        val validDrafts = entries
            .filter { it.rawValue.isFinite() && it.rawValue > 0f }
            .distinctBy { it.biomarkerType }
        require(validDrafts.isNotEmpty()) {
            "En az bir geçerli kan tahlili değeri girilmelidir."
        }
        storageMutex.withLock {
            val now = System.currentTimeMillis()
            val cleanLab = labName?.trim()?.take(80)?.takeIf { it.isNotEmpty() }
            val cleanNote = note?.trim()?.take(240)?.takeIf { it.isNotEmpty() }
            val uid = existingSessionUid?.takeIf { it.isNotBlank() } ?: "LAB_${UUID.randomUUID()}"

            database.withTransaction {
                val sessionId = if (existingSessionId != null && existingSessionId > 0L) {
                    nutraDao.updateBloodLabSession(
                        BloodLabSessionEntity(
                            id = existingSessionId,
                            uid = uid,
                            dateIso = dateIso,
                            labName = cleanLab,
                            note = cleanNote,
                            createdAtMillis = now,
                        ),
                    )
                    nutraDao.deleteBloodLabMeasurementsBySessionId(existingSessionId)
                    existingSessionId
                } else {
                    nutraDao.insertBloodLabSession(
                        BloodLabSessionEntity(
                            id = 0L,
                            uid = uid,
                            dateIso = dateIso,
                            labName = cleanLab,
                            note = cleanNote,
                            createdAtMillis = now,
                        ),
                    )
                }

                val measurementEntities = validDrafts.mapIndexed { idx, draft ->
                    val type = draft.biomarkerType
                    val safeUnit = if (draft.unit in type.supportedUnits) draft.unit else type.canonicalUnit
                    val canonicalVal = bloodLabReferencePolicy
                        .toCanonical(type, draft.rawValue, safeUnit)
                        .coerceIn(type.minPlausibleCanonical, type.maxPlausibleCanonical)
                    val customMinCanon = draft.customRefMinInUnit
                        ?.takeIf { it.isFinite() && it >= 0f }
                        ?.let { bloodLabReferencePolicy.toCanonical(type, it, safeUnit) }
                    val customMaxCanon = draft.customRefMaxInUnit
                        ?.takeIf { it.isFinite() && it > 0f }
                        ?.let { bloodLabReferencePolicy.toCanonical(type, it, safeUnit) }
                    val validCustomPair = customMinCanon != null && customMaxCanon != null && customMaxCanon > customMinCanon

                    BloodLabMeasurementEntity.fromDomain(
                        BloodLabMeasurement(
                            id = 0L,
                            sessionId = sessionId,
                            dateIso = dateIso,
                            biomarkerType = type,
                            canonicalValue = canonicalVal,
                            displayUnit = safeUnit,
                            customRefMinCanonical = if (validCustomPair) customMinCanon else null,
                            customRefMaxCanonical = if (validCustomPair) customMaxCanon else null,
                            timestampMillis = now + idx,
                        ),
                    )
                }
                nutraDao.insertBloodLabMeasurements(measurementEntities)
                sessionId
            }
        }
    }

    suspend fun deleteBloodLabSession(sessionId: Long) = withContext(Dispatchers.IO) {
        if (sessionId <= 0L) return@withContext
        storageMutex.withLock {
            database.withTransaction {
                nutraDao.deleteBloodLabMeasurementsBySessionId(sessionId)
                nutraDao.deleteBloodLabSessionById(sessionId)
            }
        }
    }

    suspend fun exportBackupToStream(
        outputStream: OutputStream,
        includeBloodLabs: Boolean = true,
    ): AppResult<Unit> =
        backupManager.exportBackupToStream(outputStream, includeBloodLabs = includeBloodLabs)

    suspend fun inspectBackupStream(inputStream: InputStream): AppResult<BackupValidationReport> =
        backupManager.inspectBackupStream(inputStream)

    suspend fun importBackupPayload(payload: NutraBackupPayload): AppResult<Unit> =
        backupManager.importBackupPayload(payload)
}
