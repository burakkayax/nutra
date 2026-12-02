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
            val supplementDefs = nutraDao.getAllSupplementDefinitionsSnapshot().map { it.toDomain() }
            val supplementLogs = nutraDao.getAllSupplementLogsSnapshot().map { it.toDomain() }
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
                exportedAtDateIso = LocalDate.now().toString(),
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
            )
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    suspend fun exportBackupToStream(
        outputStream: OutputStream,
        includeBloodLabs: Boolean = true,
    ): AppResult<Unit> = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            try {
                val snapshot = buildBackupPayloadLocked(includeBloodLabs = includeBloodLabs)
                backupJson.encodeToStream(snapshot, outputStream)
                outputStream.flush()
                AppResult.Success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppResult.Error("Yedek dosyası yazılamadı. Depolama iznini kontrol edip tekrar dene.", e)
            }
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
                            val existingCustomMatch = restoredCustomByUid[uid] ?: restoredCustomByName[normName]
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

                    // Restore Supplements (remap definition IDs cleanly via UID)
                    nutraDao.deleteAllSupplementLogs()
                    nutraDao.deleteAllSupplementDefinitions()
                    val suppDefIdByOldId = HashMap<Long, Long>()
                    val suppDefIdByUid = HashMap<String, Long>()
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
                                    amount = it.amount.coerceAtMost(it.type.maxCustomGoal * 10f),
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
                        if (rawDef.uid.isNotBlank()) suppDefIdByUid[rawDef.uid] = newId
                    }

                    val suppLogEntities = ArrayList<SupplementLogEntity>()
                    val seenDateDefPairs = HashSet<Pair<String, Long>>()
                    for (rawLog in payload.supplementLogs) {
                        if (!isValidBackupSupplementLog(rawLog)) continue
                        val remappedDefId = rawLog.definitionUid.takeIf { it.isNotBlank() }?.let { suppDefIdByUid[it] }
                            ?: suppDefIdByOldId[rawLog.definitionId]
                            ?: rawLog.definitionId.takeIf { it > 0L }
                            ?: continue
                        if (!seenDateDefPairs.add(rawLog.dateIso to remappedDefId)) continue
                        val cleanNutrients = rawLog.nutrients
                            .filter { it.type.trackInSupplements && it.amount.isFinite() && it.amount > 0f }
                            .map {
                                SupplementNutrientAmount(
                                    type = it.type,
                                    amount = it.amount.coerceAtMost(it.type.maxCustomGoal * 10f),
                                )
                            }
                        if (cleanNutrients.isEmpty()) continue
                        suppLogEntities.add(
                            SupplementLogEntity.fromDomain(
                                rawLog.copy(
                                    id = 0L,
                                    definitionId = remappedDefId,
                                    supplementName = rawLog.supplementName.trim().take(60),
                                    nutrients = cleanNutrients,
                                    timestampMillis = rawLog.timestampMillis.coerceAtLeast(0L),
                                ),
                            ),
                        )
                    }
                    if (suppLogEntities.isNotEmpty()) {
                        nutraDao.insertSupplementLogs(suppLogEntities)
                    }

                    // Restore Blood Lab Sessions & Measurements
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
