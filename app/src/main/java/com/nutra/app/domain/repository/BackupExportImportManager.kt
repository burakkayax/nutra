package com.nutra.app.domain.repository

import androidx.room.withTransaction
import com.nutra.app.core.database.BloodLabMeasurementEntity
import com.nutra.app.core.database.BloodLabSessionEntity
import com.nutra.app.core.database.FoodFeedbackEntity
import com.nutra.app.core.database.FoodItemEntity
import com.nutra.app.core.database.GoalHistoryEntity
import com.nutra.app.core.database.MealLogEntity
import com.nutra.app.core.database.MetabolismSnapshotEntity
import com.nutra.app.core.database.NutraDao
import com.nutra.app.core.database.NutraDatabase
import com.nutra.app.core.database.SavedMealTemplateEntity
import com.nutra.app.core.database.SupplementDefinitionEntity
import com.nutra.app.core.database.SupplementLogEntity
import com.nutra.app.core.database.TurkishFoodSeedCatalog
import com.nutra.app.core.database.WaterLogEntity
import com.nutra.app.core.database.WeightLogEntity
import com.nutra.app.core.datastore.UserPreferencesDataStore
import com.nutra.app.domain.model.AppResult
import com.nutra.app.domain.model.BloodLabMeasurement
import com.nutra.app.domain.model.BloodLabSessionWithMeasurements
import com.nutra.app.domain.model.ServingUnitLabels
import com.nutra.app.domain.model.SupplementNutrientAmount
import com.nutra.app.domain.usecase.TurkishTextNormalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/**
 * Handles atomic JSON backup export, bounded streaming inspection, and two-phase Room + DataStore
 * restore with full NonCancellable snapshot rollback on failure or cancellation.
 */
internal class BackupExportImportManager(
    private val database: NutraDatabase,
    private val nutraDao: NutraDao,
    private val preferencesDataStore: UserPreferencesDataStore,
    private val storageMutex: Mutex,
    private val ensureCatalogSeeded: suspend () -> Unit,
    private val clock: Clock = Clock.systemDefaultZone(),
) {
    private val backupJson by lazy {
        Json {
            prettyPrint = true
            ignoreUnknownKeys = true
            coerceInputValues = true
        }
    }

    private data class RoomBackupSnapshot(
        val seedFavoritesById: Map<Long, Boolean>,
        val customFoods: List<FoodItemEntity>,
        val mealLogs: List<MealLogEntity>,
        val waterLogs: List<WaterLogEntity>,
        val weightLogs: List<WeightLogEntity>,
        val goalHistory: List<GoalHistoryEntity>,
        val foodFeedback: List<FoodFeedbackEntity>,
        val metabolismSnapshots: List<MetabolismSnapshotEntity>,
        val supplementDefinitions: List<SupplementDefinitionEntity>,
        val supplementLogs: List<SupplementLogEntity>,
        val bloodLabSessions: List<BloodLabSessionEntity>,
        val bloodLabMeasurements: List<BloodLabMeasurementEntity>,
        val savedMealTemplates: List<SavedMealTemplateEntity>,
    )

    private suspend fun captureRoomSnapshot(): RoomBackupSnapshot = database.withTransaction {
        val allFoods = nutraDao.getAllFoodsSnapshot()
        RoomBackupSnapshot(
            seedFavoritesById = allFoods.filter { !it.isCustom }.associate { it.id to it.isFavorite },
            customFoods = allFoods.filter { it.isCustom },
            mealLogs = nutraDao.getAllMealLogsSnapshot(),
            waterLogs = nutraDao.getAllWaterLogsSnapshot(),
            weightLogs = nutraDao.getAllWeightLogsSnapshot(),
            goalHistory = nutraDao.getAllGoalHistorySnapshot(),
            foodFeedback = nutraDao.getAllFoodFeedbackSnapshot(),
            metabolismSnapshots = nutraDao.getAllMetabolismSnapshotsSnapshot(),
            supplementDefinitions = nutraDao.getAllSupplementDefinitionsSnapshot(),
            supplementLogs = nutraDao.getAllSupplementLogsSnapshot(),
            bloodLabSessions = nutraDao.getAllBloodLabSessionsSnapshot(),
            bloodLabMeasurements = nutraDao.getAllBloodLabMeasurementsSnapshot(),
            savedMealTemplates = nutraDao.getAllSavedMealTemplatesSnapshot(),
        )
    }

    private suspend fun rollbackRoomSnapshot(snapshot: RoomBackupSnapshot) {
        database.withTransaction {
            nutraDao.clearSeedFavorites()
            for ((seedId, isFav) in snapshot.seedFavoritesById) {
                if (isFav) nutraDao.updateFavorite(seedId, true)
            }
            nutraDao.deleteAllCustomFoods()
            if (snapshot.customFoods.isNotEmpty()) {
                nutraDao.insertFoods(snapshot.customFoods)
            }
            nutraDao.deleteAllMealLogs()
            if (snapshot.mealLogs.isNotEmpty()) {
                nutraDao.insertMealLogs(snapshot.mealLogs)
            }
            nutraDao.deleteAllWaterLogs()
            if (snapshot.waterLogs.isNotEmpty()) {
                nutraDao.upsertWaterLogs(snapshot.waterLogs)
            }
            nutraDao.deleteAllWeightLogs()
            if (snapshot.weightLogs.isNotEmpty()) {
                nutraDao.insertWeightLogs(snapshot.weightLogs)
            }
            nutraDao.deleteAllGoalHistory()
            if (snapshot.goalHistory.isNotEmpty()) {
                nutraDao.insertGoalHistoryEntries(snapshot.goalHistory)
            }
            nutraDao.deleteAllFoodFeedback()
            if (snapshot.foodFeedback.isNotEmpty()) {
                nutraDao.upsertFoodFeedbackList(snapshot.foodFeedback)
            }
            nutraDao.deleteAllMetabolismSnapshots()
            if (snapshot.metabolismSnapshots.isNotEmpty()) {
                nutraDao.upsertMetabolismSnapshots(snapshot.metabolismSnapshots)
            }
            nutraDao.deleteAllSupplementLogs()
            nutraDao.deleteAllSupplementDefinitions()
            if (snapshot.supplementDefinitions.isNotEmpty()) {
                nutraDao.insertSupplementDefinitions(snapshot.supplementDefinitions)
            }
            if (snapshot.supplementLogs.isNotEmpty()) {
                nutraDao.insertSupplementLogs(snapshot.supplementLogs)
            }
            nutraDao.deleteAllBloodLabMeasurements()
            nutraDao.deleteAllBloodLabSessions()
            if (snapshot.bloodLabSessions.isNotEmpty()) {
                nutraDao.insertBloodLabSessions(snapshot.bloodLabSessions)
            }
            if (snapshot.bloodLabMeasurements.isNotEmpty()) {
                nutraDao.insertBloodLabMeasurements(snapshot.bloodLabMeasurements)
            }
            nutraDao.deleteAllSavedMealTemplates()
            if (snapshot.savedMealTemplates.isNotEmpty()) {
                nutraDao.insertSavedMealTemplates(snapshot.savedMealTemplates)
            }
        }
    }

    private suspend fun buildBackupPayloadLocked(includeBloodLabs: Boolean): NutraBackupPayload {
        val profile = preferencesDataStore.getSnapshot()
        return database.withTransaction {
            val allFoods = nutraDao.getAllFoodsSnapshot().map { it.toDomain() }
            val customFoods = allFoods.filter { it.isCustom || it.isFavorite }
            val mealLogs = nutraDao.getAllMealLogsSnapshot().map { it.toDomain() }
            val waterLogs = nutraDao.getAllWaterLogsSnapshot().associate { it.dateIso to it.waterMl }
            val weightEntries = nutraDao.getAllWeightLogsSnapshot().map { it.toDomain() }
            val goalHistory = nutraDao.getAllGoalHistorySnapshot().map { it.toDomain() }
            val foodFeedback = nutraDao.getAllFoodFeedbackSnapshot().map { it.toDomain() }
            val metabolismSnapshots = nutraDao.getAllMetabolismSnapshotsSnapshot().map { it.toDomain() }
            val supplementDefs = nutraDao.getAllSupplementDefinitionsSnapshot().map { it.toDomain() }
            val supplementLogs = nutraDao.getAllSupplementLogsSnapshot().map { it.toDomain() }
            val savedMealTemplates = nutraDao.getAllSavedMealTemplatesSnapshot().map { it.toDomain() }
            val bloodLabBundles = if (includeBloodLabs) {
                val sessions = nutraDao.getAllBloodLabSessionsSnapshot().map { it.toDomain() }
                val measurementsBySession = HashMap<Long, MutableList<BloodLabMeasurement>>()
                for (m in nutraDao.getAllBloodLabMeasurementsSnapshot()) {
                    val domain = m.toDomain() ?: continue
                    measurementsBySession.getOrPut(domain.sessionId) { ArrayList() }.add(domain)
                }
                sessions.map { s ->
                    BloodLabSessionWithMeasurements(
                        session = s,
                        measurements = measurementsBySession[s.id].orEmpty(),
                    )
                }
            } else {
                emptyList()
            }
            NutraBackupPayload(
                version = SUPPORTED_BACKUP_VERSION,
                exportedAtDateIso = LocalDate.now(clock).toString(),
                userProfile = profile,
                customFoods = customFoods,
                mealLogs = mealLogs,
                waterLogs = waterLogs,
                weightEntries = weightEntries,
                goalHistory = goalHistory,
                foodFeedback = foodFeedback,
                supplementDefinitions = supplementDefs,
                supplementLogs = supplementLogs,
                bloodLabSessions = bloodLabBundles,
                includesBloodLabs = includeBloodLabs && bloodLabBundles.isNotEmpty(),
                metabolismSnapshots = metabolismSnapshots,
                savedMealTemplates = savedMealTemplates,
            )
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    suspend fun exportBackupToStream(
        outputStream: OutputStream,
        includeBloodLabs: Boolean = true,
    ): AppResult<Unit> = withContext(Dispatchers.IO) {
        try {
            val snapshot = storageMutex.withLock {
                buildBackupPayloadLocked(includeBloodLabs = includeBloodLabs)
            }
            val baos = ByteArrayOutputStream(64 * 1024)
            backupJson.encodeToStream(snapshot, baos)
            val bytes = baos.toByteArray()
            if (bytes.size > MAX_BACKUP_BYTES) {
                return@withContext AppResult.Error("Oluşturulan yedek izin verilen 20 MB sınırını aşıyor.")
            }
            outputStream.write(bytes)
            outputStream.flush()
            AppResult.Success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppResult.Error("Yedek dosyası yazılamadı. Depolama iznini kontrol edip tekrar dene.", e)
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    suspend fun inspectBackupStream(inputStream: InputStream): AppResult<BackupValidationReport> = withContext(Dispatchers.IO) {
        try {
            val buffer = ByteArray(16 * 1024)
            val baos = ByteArrayOutputStream()
            var totalRead = 0
            while (true) {
                val read = inputStream.read(buffer)
                if (read == -1) break
                totalRead += read
                if (totalRead > MAX_BACKUP_BYTES) {
                    return@withContext AppResult.Error("Yedek dosyası izin verilen 20 MB sınırını aşıyor.")
                }
                baos.write(buffer, 0, read)
            }
            val bytes = baos.toByteArray()
            if (bytes.isEmpty() || isBlankUtf8(bytes)) {
                return@withContext AppResult.Error("Yedek dosyası boş veya okunamadı.")
            }
            if (!verifyJsonNestingDepth(bytes)) {
                return@withContext AppResult.Error("Yedek dosyasının JSON yapısı bozuk veya aşırı iç içe.")
            }
            val bomOffset = utf8BomOffset(bytes)
            val payload = backupJson.decodeFromStream<NutraBackupPayload>(
                ByteArrayInputStream(bytes, bomOffset, bytes.size - bomOffset),
            )
            val report = analyzeBackupPayload(payload)
            if (report.blockingError != null) {
                AppResult.Error(report.blockingError)
            } else {
                AppResult.Success(report)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppResult.Error("Yedek dosyası okunamadı. Geçerli bir Nutra JSON yedeği seçtiğinden emin ol.", e)
        }
    }

    suspend fun importBackupPayload(payload: NutraBackupPayload): AppResult<Unit> = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            val report = analyzeBackupPayload(payload)
            if (report.blockingError != null) {
                return@withLock AppResult.Error(report.blockingError)
            }

            ensureCatalogSeeded()
            val previousRoomSnapshot = try {
                captureRoomSnapshot()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withLock AppResult.Error("Mevcut veriler yedeklenemediği için geri yükleme iptal edildi.", e)
            }

            try {
                database.withTransaction {
                    nutraDao.clearSeedFavorites()
                    nutraDao.deleteAllCustomFoods()

                    val existingFoods = nutraDao.getAllFoodsSnapshot()
                    val existingById = existingFoods.associateBy { it.id }
                    val existingSeedByCode = existingFoods
                        .filter { !it.isCustom && !it.catalogCode.isNullOrBlank() }
                        .associateBy { it.catalogCode!! }
                    val existingByBarcode = existingFoods
                        .filter { !it.barcode.isNullOrBlank() }
                        .associateBy { it.barcode!! }
                        .toMutableMap()
                    val existingSeedByName = existingFoods
                        .filter { !it.isCustom }
                        .associateBy { TurkishTextNormalizer.normalize(it.name) }
                    val restoredCustomByUid = HashMap<String, FoodItemEntity>()
                    val restoredCustomByName = HashMap<String, FoodItemEntity>()
                    val nameToTargetId = existingFoods
                        .associate { TurkishTextNormalizer.normalize(it.name) to it.id }
                        .toMutableMap()
                    for ((legacyNorm, targetCode) in TurkishFoodSeedCatalog.LEGACY_NAME_TO_CATALOG_CODE) {
                        val targetEntity = existingSeedByCode[targetCode] ?: continue
                        nameToTargetId.putIfAbsent(legacyNorm, targetEntity.id)
                    }
                    val importedFoodIdMap = HashMap<Long, Long>()

                    for (rawItem in payload.customFoods) {
                        if (!isValidBackupFood(rawItem)) continue
                        val normName = TurkishTextNormalizer.normalize(rawItem.name)
                        if (normName.isBlank()) continue
                        val normSearch = TurkishTextNormalizer.normalize("${rawItem.name} ${rawItem.brand.orEmpty()}")

                        if (!rawItem.isCustom) {
                            val seedMatch = rawItem.catalogCode?.takeIf { it.isNotBlank() }?.let { existingSeedByCode[it] }
                                ?: TurkishFoodSeedCatalog.LEGACY_NAME_TO_CATALOG_CODE[normName]?.let { existingSeedByCode[it] }
                                ?: rawItem.barcode?.takeIf { it.isNotBlank() }?.let { existingByBarcode[it] }?.takeIf { !it.isCustom }
                                ?: existingSeedByName[normName]

                            if (seedMatch != null) {
                                if (seedMatch.isFavorite != rawItem.isFavorite) {
                                    nutraDao.updateFavorite(seedMatch.id, rawItem.isFavorite)
                                }
                                if (rawItem.id > 0L) importedFoodIdMap[rawItem.id] = seedMatch.id
                                nameToTargetId[normName] = seedMatch.id
                            } else {
                                val fallbackUid = rawItem.customUid?.takeIf { it.isNotBlank() }
                                    ?: "IMPORTED_${UUID.randomUUID()}"
                                val sanitizedCustom = sanitizeImportedCustomFood(rawItem, fallbackUid, normName, normSearch)
                                val entity = FoodItemEntity.fromDomain(sanitizedCustom, normSearch)
                                val newId = nutraDao.insertFood(entity)
                                val inserted = entity.copy(id = newId)
                                restoredCustomByUid[fallbackUid] = inserted
                                restoredCustomByName[normName] = inserted
                                if (rawItem.id > 0L) importedFoodIdMap[rawItem.id] = newId
                                nameToTargetId[normName] = newId
                            }
                        } else {
                            val uid = rawItem.customUid?.takeIf { it.isNotBlank() }
                                ?: "CUSTOM_${UUID.randomUUID()}"
                            val existingCustomMatch = if (!rawItem.customUid.isNullOrBlank()) {
                                restoredCustomByUid[uid]
                            } else {
                                restoredCustomByUid[uid] ?: restoredCustomByName[normName]
                            }
                            val sanitizedCustom = sanitizeImportedCustomFood(rawItem, uid, normName, normSearch)
                            if (existingCustomMatch != null) {
                                val updatedEntity = FoodItemEntity.fromDomain(
                                    item = sanitizedCustom.copy(id = existingCustomMatch.id),
                                    normalizedText = normSearch,
                                )
                                nutraDao.updateFood(updatedEntity)
                                restoredCustomByUid[uid] = updatedEntity
                                restoredCustomByName[normName] = updatedEntity
                                if (rawItem.id > 0L) importedFoodIdMap[rawItem.id] = existingCustomMatch.id
                                nameToTargetId[normName] = existingCustomMatch.id
                            } else {
                                val entity = FoodItemEntity.fromDomain(sanitizedCustom.copy(id = 0L), normSearch)
                                val newId = nutraDao.insertFood(entity)
                                val inserted = entity.copy(id = newId)
                                restoredCustomByUid[uid] = inserted
                                restoredCustomByName[normName] = inserted
                                if (!inserted.barcode.isNullOrBlank()) {
                                    existingByBarcode[inserted.barcode] = inserted
                                }
                                if (rawItem.id > 0L) importedFoodIdMap[rawItem.id] = newId
                                nameToTargetId[normName] = newId
                            }
                        }
                    }

                    nutraDao.deleteAllMealLogs()
                    val mealEntities = payload.mealLogs
                        .filter(::isValidBackupMealLog)
                        .map { log ->
                            val normFoodName = TurkishTextNormalizer.normalize(log.foodName)
                            val mappedId = log.foodId?.let { oldId ->
                                importedFoodIdMap[oldId] ?: existingById[oldId]
                                    ?.takeIf { TurkishTextNormalizer.normalize(it.name) == normFoodName }
                                    ?.id
                            } ?: nameToTargetId[normFoodName]

                            val isRawUnit = ServingUnitLabels.isRawUnitLabel(log.unitLabel)
                            val safeMultiplier = if (log.multiplier.isFinite()) {
                                if (isRawUnit) log.multiplier.coerceIn(1f, 10_000f) else log.multiplier.coerceIn(0.1f, 50f)
                            } else {
                                if (isRawUnit) 100f else 1f
                            }
                            val safeGrams = if (log.totalGrams.isFinite()) log.totalGrams.coerceIn(1f, 10_000f) else 100f
                            val safeProtein = if (log.proteinGrams.isFinite()) log.proteinGrams.coerceIn(0f, 2_500f) else 0f
                            val safeCarbs = if (log.carbsGrams.isFinite()) log.carbsGrams.coerceIn(0f, 2_500f) else 0f
                            val safeFat = if (log.fatGrams.isFinite()) log.fatGrams.coerceIn(0f, 2_500f) else 0f

                            MealLogEntity.fromDomain(
                                log.copy(
                                    id = 0L,
                                    foodId = mappedId,
                                    multiplier = safeMultiplier,
                                    totalGrams = safeGrams,
                                    calories = log.calories.coerceIn(0, 25_000),
                                    proteinGrams = safeProtein,
                                    carbsGrams = safeCarbs,
                                    fatGrams = safeFat,
                                    timestampMillis = log.timestampMillis.coerceAtLeast(0L),
                                ),
                            )
                        }
                    if (mealEntities.isNotEmpty()) {
                        nutraDao.insertMealLogs(mealEntities)
                    }

                    nutraDao.deleteAllWaterLogs()
                    val now = System.currentTimeMillis()
                    val waterEntities = payload.waterLogs
                        .filterKeys(::isValidBackupIsoDate)
                        .map { (dateIso, ml) ->
                            WaterLogEntity(
                                dateIso = dateIso,
                                waterMl = ml.coerceIn(0, 10000),
                                updatedAtMillis = now,
                            )
                        }
                    if (waterEntities.isNotEmpty()) {
                        nutraDao.upsertWaterLogs(waterEntities)
                    }

                    nutraDao.deleteAllWeightLogs()
                    val weightEntities = payload.weightEntries
                        .filter(::isValidBackupWeightEntry)
                        .map {
                            WeightLogEntity(
                                dateIso = it.dateIso,
                                weightKg = it.weightKg.coerceIn(30f, 300f),
                                timestampMillis = it.timestampMillis.coerceAtLeast(0L),
                            )
                        }
                    if (weightEntities.isNotEmpty()) {
                        nutraDao.insertWeightLogs(weightEntities)
                    }

                    nutraDao.deleteAllGoalHistory()
                    val goalHistoryEntities = payload.goalHistory
                        .filter { isValidBackupIsoDate(it.effectiveDateIso) && it.calories > 0 }
                        .map { GoalHistoryEntity.fromDomain(sanitizeImportedGoalHistory(it)) }
                    if (goalHistoryEntities.isNotEmpty()) {
                        nutraDao.insertGoalHistoryEntries(goalHistoryEntities)
                    }

                    nutraDao.deleteAllFoodFeedback()
                    val feedbackEntities = payload.foodFeedback
                        .filter { it.foodKey.isNotBlank() }
                        .map { record ->
                            FoodFeedbackEntity.fromDomain(
                                remapAndSanitizeFoodFeedback(
                                    record = record,
                                    importedFoodIdMap = importedFoodIdMap,
                                    nameToTargetId = nameToTargetId,
                                ),
                            )
                        }
                    if (feedbackEntities.isNotEmpty()) {
                        nutraDao.upsertFoodFeedbackList(feedbackEntities)
                    }

                    nutraDao.deleteAllMetabolismSnapshots()
                    val validMetabolismSnapshots = payload.metabolismSnapshots
                        .filter {
                            isValidBackupIsoDate(it.dateIso) &&
                                it.estimatedTdeeKcal in 1000..6000 &&
                                it.trendWeightKg.isFinite() &&
                                it.trendWeightKg in 30f..300f
                        }
                        .distinctBy { it.dateIso }
                        .map { MetabolismSnapshotEntity.fromDomain(it) }
                    if (validMetabolismSnapshots.isNotEmpty()) {
                        nutraDao.upsertMetabolismSnapshots(validMetabolismSnapshots)
                    }

                    // Restore Supplements (remap definition IDs and UIDs cleanly so unique (dateIso, definitionUid) never collides)
                    nutraDao.deleteAllSupplementLogs()
                    nutraDao.deleteAllSupplementDefinitions()
                    val suppDefIdByOldId = HashMap<Long, Long>()
                    val suppDefIdByUid = HashMap<String, Long>()
                    val suppDefUidByNewId = HashMap<Long, String>()
                    val seenSuppUids = HashSet<String>()
                    for ((idx, rawDef) in payload.supplementDefinitions.withIndex()) {
                        if (!isValidBackupSupplementDefinition(rawDef)) continue
                        val uid = rawDef.uid.takeIf { it.isNotBlank() && it !in seenSuppUids }
                            ?: "SUPP_${UUID.randomUUID()}"
                        seenSuppUids.add(uid)
                        val cleanNutrients = rawDef.nutrients
                            .filter { it.type.trackInSupplements && it.amount.isFinite() && it.amount > 0f }
                            .map {
                                SupplementNutrientAmount(
                                    type = it.type,
                                    amount = it.amount.coerceAtMost(it.type.maxSupplementDose),
                                )
                            }
                        if (cleanNutrients.isEmpty()) continue
                        val newId = nutraDao.insertSupplementDefinition(
                            SupplementDefinitionEntity.fromDomain(
                                rawDef.copy(
                                    id = 0L,
                                    uid = uid,
                                    name = rawDef.name.trim().take(60),
                                    nutrients = cleanNutrients,
                                    sortOrder = idx,
                                    createdAtMillis = rawDef.createdAtMillis.coerceAtLeast(0L),
                                ),
                            ),
                        )
                        if (rawDef.id > 0L) suppDefIdByOldId[rawDef.id] = newId
                        suppDefIdByUid[uid] = newId
                        suppDefUidByNewId[newId] = uid
                        if (rawDef.uid.isNotBlank()) suppDefIdByUid.putIfAbsent(rawDef.uid, newId)
                    }

                    val suppLogEntities = ArrayList<SupplementLogEntity>()
                    val seenDateUidPairs = HashSet<Pair<String, String>>()
                    val orphanDefIdByKey = HashMap<String, Long>()
                    var nextOrphanDefId = -1L
                    for (rawLog in payload.supplementLogs) {
                        if (!isValidBackupSupplementLog(rawLog)) continue
                        val mappedActiveId = rawLog.definitionUid.takeIf { it.isNotBlank() }?.let { suppDefIdByUid[it] }
                            ?: suppDefIdByOldId[rawLog.definitionId]
                        val remappedDefId = mappedActiveId ?: run {
                            val orphanKey = rawLog.definitionUid.ifBlank { "LEGACY_${rawLog.definitionId}" }
                            orphanDefIdByKey.getOrPut(orphanKey) { nextOrphanDefId-- }
                        }
                        val resolvedUid = if (mappedActiveId != null) {
                            suppDefUidByNewId[mappedActiveId] ?: rawLog.definitionUid.ifBlank { "SUPP_$mappedActiveId" }
                        } else {
                            rawLog.definitionUid.ifBlank { "ORPHAN_$remappedDefId" }
                        }
                        if (!seenDateUidPairs.add(rawLog.dateIso to resolvedUid)) continue
                        val cleanNutrients = rawLog.nutrients
                            .filter { it.type.trackInSupplements && it.amount.isFinite() && it.amount > 0f }
                            .map {
                                SupplementNutrientAmount(
                                    type = it.type,
                                    amount = it.amount.coerceAtMost(it.type.maxSupplementDose),
                                )
                            }
                        if (cleanNutrients.isEmpty()) continue
                        suppLogEntities.add(
                            SupplementLogEntity.fromDomain(
                                rawLog.copy(
                                    id = 0L,
                                    definitionId = remappedDefId,
                                    definitionUid = resolvedUid,
                                    supplementName = rawLog.supplementName.trim().take(60),
                                    nutrients = cleanNutrients,
                                    timestampMillis = rawLog.timestampMillis.coerceAtLeast(0L),
                                    doseCount = rawLog.doseCount.takeIf { it.isFinite() && it > 0f } ?: 1f,
                                ),
                            ),
                        )
                    }
                    if (suppLogEntities.isNotEmpty()) {
                        nutraDao.insertSupplementLogs(suppLogEntities)
                    }

                    // Restore Saved Meal Templates
                    nutraDao.deleteAllSavedMealTemplates()
                    val seenTemplateUids = HashSet<String>()
                    val templateEntities = payload.savedMealTemplates
                        .filter { it.name.isNotBlank() && it.items.isNotEmpty() }
                        .map { t ->
                            val uid = t.uid.takeIf { it.isNotBlank() && it !in seenTemplateUids }
                                ?: "TPL_${UUID.randomUUID()}"
                            seenTemplateUids.add(uid)
                            val remappedItems = t.items.map { item ->
                                val normItemName = TurkishTextNormalizer.normalize(item.foodName)
                                val mappedFoodId = item.foodId?.let { importedFoodIdMap[it] } ?: nameToTargetId[normItemName]
                                item.copy(foodId = mappedFoodId)
                            }
                            SavedMealTemplateEntity.fromDomain(
                                t.copy(
                                    id = 0L,
                                    uid = uid,
                                    name = t.name.trim().take(60),
                                    items = remappedItems,
                                    totalCalories = remappedItems.sumOf { it.calories.coerceAtLeast(0) },
                                    createdAtMillis = t.createdAtMillis.coerceAtLeast(0L),
                                    updatedAtMillis = t.updatedAtMillis.coerceAtLeast(0L),
                                ),
                            )
                        }
                    if (templateEntities.isNotEmpty()) {
                        nutraDao.insertSavedMealTemplates(templateEntities)
                    }

                    // Restore Blood Lab Sessions & Measurements only when included in backup payload
                    // so privacy-safe exports (includesBloodLabs=false) or v1/v2 backups never wipe local labs.
                    if (payload.includesBloodLabs || payload.bloodLabSessions.isNotEmpty()) {
                        nutraDao.deleteAllBloodLabMeasurements()
                        nutraDao.deleteAllBloodLabSessions()
                        val seenLabUids = HashSet<String>()
                        for (bundle in payload.bloodLabSessions) {
                            if (!isValidBackupBloodLabSession(bundle)) continue
                            val s = bundle.session
                            val uid = s.uid.takeIf { it.isNotBlank() && it !in seenLabUids }
                                ?: "LAB_${UUID.randomUUID()}"
                            seenLabUids.add(uid)
                            val newSessionId = nutraDao.insertBloodLabSession(
                                BloodLabSessionEntity(
                                    id = 0L,
                                    uid = uid,
                                    dateIso = s.dateIso,
                                    labName = s.labName?.trim()?.take(80)?.takeIf { it.isNotEmpty() },
                                    note = s.note?.trim()?.take(240)?.takeIf { it.isNotEmpty() },
                                    createdAtMillis = s.createdAtMillis.coerceAtLeast(0L),
                                    fastingState = s.fastingState.name,
                                ),
                            )
                            val seenTypesInSession = HashSet<String>()
                            val measurementEntities = bundle.measurements
                                .filter(::isValidBackupBloodLabMeasurement)
                                .mapNotNull { m ->
                                    if (!seenTypesInSession.add(m.biomarkerType.name)) return@mapNotNull null
                                    val type = m.biomarkerType
                                    val safeUnit = if (m.displayUnit in type.supportedUnits) m.displayUnit else type.canonicalUnit
                                    val safeVal = m.canonicalValue.coerceIn(type.minPlausibleCanonical, type.maxPlausibleCanonical)
                                    val minC = m.customRefMinCanonical?.takeIf { it.isFinite() && it >= 0f }
                                    val maxC = m.customRefMaxCanonical?.takeIf { it.isFinite() && it > 0f }
                                    val validRange = minC != null && maxC != null && maxC > minC
                                    BloodLabMeasurementEntity.fromDomain(
                                        m.copy(
                                            id = 0L,
                                            sessionId = newSessionId,
                                            dateIso = s.dateIso,
                                            canonicalValue = safeVal,
                                            displayUnit = safeUnit,
                                            customRefMinCanonical = if (validRange) minC else null,
                                            customRefMaxCanonical = if (validRange) maxC else null,
                                            timestampMillis = m.timestampMillis.coerceAtLeast(0L),
                                        ),
                                    )
                                }
                            if (measurementEntities.isNotEmpty()) {
                                nutraDao.insertBloodLabMeasurements(measurementEntities)
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withLock AppResult.Error("Veritabanı geri yüklenirken hata oluştu; mevcut kayıtların korundu.", e)
            }

            try {
                preferencesDataStore.restoreProfile(payload.userProfile)
                AppResult.Success(Unit)
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    runCatching { rollbackRoomSnapshot(previousRoomSnapshot) }
                }
                throw e
            } catch (e: Exception) {
                withContext(NonCancellable) {
                    runCatching { rollbackRoomSnapshot(previousRoomSnapshot) }
                }
                AppResult.Error("Profil ayarları geri yüklenemedi; önceki tüm verilerin güvenle geri alındı.", e)
            }
        }
    }
}
