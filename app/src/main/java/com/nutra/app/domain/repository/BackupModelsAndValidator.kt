package com.nutra.app.domain.repository

import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.Immutable
import com.nutra.app.domain.model.BloodLabMeasurement
import com.nutra.app.domain.model.BloodLabSessionWithMeasurements
import com.nutra.app.domain.model.FoodFeedbackRecord
import com.nutra.app.domain.model.FoodItem
import com.nutra.app.domain.model.GoalHistoryEntry
import com.nutra.app.domain.model.MealLogItem
import com.nutra.app.domain.model.MetabolismSnapshotRecord
import com.nutra.app.domain.model.SavedMealTemplate
import com.nutra.app.domain.model.ServingUnit
import com.nutra.app.domain.model.ServingUnitLabels
import com.nutra.app.domain.model.SupplementDefinition
import com.nutra.app.domain.model.SupplementLogEntry
import com.nutra.app.domain.model.UserProfile
import com.nutra.app.domain.model.WeightEntry
import com.nutra.app.domain.usecase.TurkishTextNormalizer
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.util.Locale

// Keep in package `com.nutra.app.domain.repository` to match ProGuard rules for serialization!
@Immutable
@Serializable
data class NutraBackupPayload(
    val version: Int = SUPPORTED_BACKUP_VERSION,
    val exportedAtDateIso: String,
    val userProfile: UserProfile,
    val customFoods: List<FoodItem>,
    val mealLogs: List<MealLogItem>,
    val waterLogs: Map<String, Int>,
    val weightEntries: List<WeightEntry>,
    val goalHistory: List<GoalHistoryEntry> = emptyList(),
    val foodFeedback: List<FoodFeedbackRecord> = emptyList(),
    val supplementDefinitions: List<SupplementDefinition> = emptyList(),
    val supplementLogs: List<SupplementLogEntry> = emptyList(),
    val bloodLabSessions: List<BloodLabSessionWithMeasurements> = emptyList(),
    val includesBloodLabs: Boolean = false,
    val metabolismSnapshots: List<MetabolismSnapshotRecord> = emptyList(),
    val savedMealTemplates: List<SavedMealTemplate> = emptyList(),
)

@Immutable
data class BackupValidationReport(
    val payload: NutraBackupPayload,
    val validCustomFoods: Int,
    val skippedCustomFoods: Int,
    val validMealLogs: Int,
    val skippedMealLogs: Int,
    val validWaterDays: Int,
    val skippedWaterDays: Int,
    val validWeightEntries: Int,
    val skippedWeightEntries: Int,
    val validGoalHistory: Int,
    val skippedGoalHistory: Int,
    val validFoodFeedback: Int,
    val skippedFoodFeedback: Int,
    val warnings: List<String>,
    val blockingError: String?,
    val validFavoriteFoods: Int = 0,
    val validSupplementDefinitions: Int = 0,
    val skippedSupplementDefinitions: Int = 0,
    val validSupplementLogs: Int = 0,
    val skippedSupplementLogs: Int = 0,
    val validBloodLabSessions: Int = 0,
    val skippedBloodLabSessions: Int = 0,
    val validBloodLabMeasurements: Int = 0,
) {
    val totalSkippedCount: Int
        get() = skippedCustomFoods + skippedMealLogs + skippedWaterDays +
            skippedWeightEntries + skippedGoalHistory + skippedFoodFeedback +
            skippedSupplementDefinitions + skippedSupplementLogs + skippedBloodLabSessions

    @VisibleForTesting
    val hasWarnings: Boolean
        get() = warnings.isNotEmpty() || totalSkippedCount > 0
}

internal const val MIN_SUPPORTED_BACKUP_VERSION = 1
internal const val SUPPORTED_BACKUP_VERSION = 3
internal const val MAX_BACKUP_BYTES = 20 * 1024 * 1024 // 20 MiB
internal const val MAX_JSON_NESTING_DEPTH = 16

internal fun utf8BomOffset(bytes: ByteArray): Int =
    if (bytes.size >= 3 &&
        bytes[0] == 0xEF.toByte() &&
        bytes[1] == 0xBB.toByte() &&
        bytes[2] == 0xBF.toByte()
    ) {
        3
    } else {
        0
    }

internal fun isBlankUtf8(bytes: ByteArray): Boolean {
    var i = utf8BomOffset(bytes)
    while (i < bytes.size) {
        val b = bytes[i].toInt() and 0xFF
        if (b != 0x20 && b != 0x09 && b != 0x0A && b != 0x0D) return false
        i++
    }
    return true
}

internal fun verifyJsonNestingDepth(bytes: ByteArray, maxDepth: Int = MAX_JSON_NESTING_DEPTH): Boolean {
    var depth = 0
    var inString = false
    var escaped = false
    var i = utf8BomOffset(bytes)
    while (i < bytes.size) {
        val b = bytes[i].toInt() and 0xFF
        if (inString) {
            if (escaped) {
                escaped = false
            } else if (b == 0x5C) { // '\\'
                escaped = true
            } else if (b == 0x22) { // '"'
                inString = false
            }
            i++
            continue
        }
        when (b) {
            0x22 -> inString = true // '"'
            0x7B, 0x5B -> { // '{', '['
                depth++
                if (depth > maxDepth) return false
            }
            0x7D, 0x5D -> { // '}', ']'
                depth--
                if (depth < 0) return false
            }
        }
        i++
    }
    return depth == 0 && !inString && !inString
}

internal fun verifyJsonNestingDepth(rawJson: String, maxDepth: Int = MAX_JSON_NESTING_DEPTH): Boolean {
    var depth = 0
    var inString = false
    var escaped = false
    for (i in 0 until rawJson.length) {
        val ch = rawJson[i]
        if (inString) {
            if (escaped) {
                escaped = false
            } else if (ch == '\\') {
                escaped = true
            } else if (ch == '"') {
                inString = false
            }
            continue
        }
        when (ch) {
            '"' -> inString = true
            '{', '[' -> {
                depth++
                if (depth > maxDepth) return false
            }
            '}', ']' -> {
                depth--
                if (depth < 0) return false
            }
        }
    }
    return depth == 0 && !inString
}

internal fun analyzeBackupPayload(payload: NutraBackupPayload): BackupValidationReport {
    val warnings = mutableListOf<String>()
    var blockingError: String? = null

    if (payload.version !in MIN_SUPPORTED_BACKUP_VERSION..SUPPORTED_BACKUP_VERSION) {
        blockingError = "Bu yedek sürümü (v${payload.version}) bu uygulama sürümüyle uyumlu değil."
    }

    val validCustom = payload.customFoods.count { it.isCustom && isValidBackupFood(it) }
    val validFavorites = payload.customFoods.count { !it.isCustom && isValidBackupFood(it) }
    val skippedCustom = payload.customFoods.count { !isValidBackupFood(it) }
    val validMeals = payload.mealLogs.count { isValidBackupMealLog(it) }
    val skippedMeals = payload.mealLogs.size - validMeals
    val validWater = payload.waterLogs.keys.count(::isValidBackupIsoDate)
    val skippedWater = payload.waterLogs.size - validWater
    val validWeights = payload.weightEntries.count { isValidBackupWeightEntry(it) }
    val skippedWeights = payload.weightEntries.size - validWeights
    val validGoals = payload.goalHistory.count { isValidBackupIsoDate(it.effectiveDateIso) && it.calories > 0 }
    val skippedGoals = payload.goalHistory.size - validGoals
    val validFeedback = payload.foodFeedback.count { it.foodKey.isNotBlank() }
    val skippedFeedback = payload.foodFeedback.size - validFeedback
    val validSuppDefs = payload.supplementDefinitions.count(::isValidBackupSupplementDefinition)
    val skippedSuppDefs = payload.supplementDefinitions.size - validSuppDefs
    val validSuppLogs = payload.supplementLogs.count(::isValidBackupSupplementLog)
    val skippedSuppLogs = payload.supplementLogs.size - validSuppLogs
    val validLabSessions = payload.bloodLabSessions.count(::isValidBackupBloodLabSession)
    val skippedLabSessions = payload.bloodLabSessions.size - validLabSessions
    val validLabSessionsList = payload.bloodLabSessions.filter(::isValidBackupBloodLabSession)
    val validLabMeasurements = validLabSessionsList.sumOf { bundle ->
        bundle.measurements.count(::isValidBackupBloodLabMeasurement)
    }
    val skippedLabMeasurements = validLabSessionsList.sumOf { bundle ->
        bundle.measurements.count { !isValidBackupBloodLabMeasurement(it) }
    }

    if (blockingError == null) {
        if (payload.mealLogs.isNotEmpty() && validMeals == 0) {
            blockingError = "Yedek dosyasındaki öğün kayıtları geçersiz veya bozuk."
        } else if (payload.waterLogs.isNotEmpty() && validWater == 0) {
            blockingError = "Yedek dosyasındaki su kayıtları geçersiz veya bozuk."
        } else if (payload.weightEntries.isNotEmpty() && validWeights == 0) {
            blockingError = "Yedek dosyasındaki kilo kayıtları geçersiz veya bozuk."
        } else if (payload.goalHistory.isNotEmpty() && validGoals == 0) {
            blockingError = "Yedek dosyasındaki hedef geçmişi geçersiz veya bozuk."
        } else if (payload.bloodLabSessions.isNotEmpty() && validLabSessions == 0) {
            blockingError = "Yedek dosyasındaki kan tahlili kayıtları geçersiz veya bozuk."
        }
    }

    if (skippedMeals > 0) warnings.add("$skippedMeals geçersiz öğün kaydı atlanacak.")
    if (skippedWeights > 0) warnings.add("$skippedWeights geçersiz kilo kaydı atlanacak.")
    if (skippedWater > 0) warnings.add("$skippedWater geçersiz su kaydı atlanacak.")
    if (skippedCustom > 0) warnings.add("$skippedCustom geçersiz özel besin atlanacak.")
    if (skippedGoals > 0) warnings.add("$skippedGoals geçersiz hedef geçmişi kaydı atlanacak.")
    if (skippedFeedback > 0) warnings.add("$skippedFeedback geçersiz geri bildirim kaydı atlanacak.")
    if (skippedSuppDefs > 0) warnings.add("$skippedSuppDefs geçersiz takviye tanımı atlanacak.")
    if (skippedSuppLogs > 0) warnings.add("$skippedSuppLogs geçersiz takviye kaydı atlanacak.")
    if (skippedLabSessions > 0) warnings.add("$skippedLabSessions geçersiz kan tahlili oturumu atlanacak.")
    if (skippedLabMeasurements > 0) warnings.add("$skippedLabMeasurements geçersiz kan tahlili ölçümü atlanacak.")

    return BackupValidationReport(
        payload = payload,
        validCustomFoods = validCustom,
        skippedCustomFoods = skippedCustom,
        validMealLogs = validMeals,
        skippedMealLogs = skippedMeals,
        validWaterDays = validWater,
        skippedWaterDays = skippedWater,
        validWeightEntries = validWeights,
        skippedWeightEntries = skippedWeights,
        validGoalHistory = validGoals,
        skippedGoalHistory = skippedGoals,
        validFoodFeedback = validFeedback,
        skippedFoodFeedback = skippedFeedback,
        warnings = warnings,
        blockingError = blockingError,
        validFavoriteFoods = validFavorites,
        validSupplementDefinitions = validSuppDefs,
        skippedSupplementDefinitions = skippedSuppDefs,
        validSupplementLogs = validSuppLogs,
        skippedSupplementLogs = skippedSuppLogs,
        validBloodLabSessions = validLabSessions,
        skippedBloodLabSessions = skippedLabSessions,
        validBloodLabMeasurements = validLabMeasurements,
    )
}

internal @VisibleForTesting
fun validateBackupPayload(payload: NutraBackupPayload): String? =
    analyzeBackupPayload(payload).blockingError

internal fun isValidBackupFood(food: FoodItem): Boolean =
    food.name.isNotBlank() &&
        food.caloriesPer100g >= 0 &&
        food.proteinPer100g.isFinite() && food.proteinPer100g >= 0f &&
        food.carbsPer100g.isFinite() && food.carbsPer100g >= 0f &&
        food.fatPer100g.isFinite() && food.fatPer100g >= 0f &&
        food.defaultUnitGrams.isFinite() && food.defaultUnitGrams > 0f

internal fun isValidBackupMealLog(log: MealLogItem): Boolean =
    log.foodName.isNotBlank() && isValidBackupIsoDate(log.dateIso)

internal fun isValidBackupWeightEntry(entry: WeightEntry): Boolean =
    isValidBackupIsoDate(entry.dateIso) && entry.weightKg.isFinite() && entry.weightKg in 20f..400f

internal fun isValidBackupIsoDate(dateIso: String): Boolean =
    runCatching { LocalDate.parse(dateIso) }.isSuccess

internal fun isValidBackupSupplementDefinition(def: SupplementDefinition): Boolean =
    def.name.isNotBlank() &&
        def.nutrients.any { it.type.trackInSupplements && it.amount.isFinite() && it.amount > 0f }

internal fun isValidBackupSupplementLog(log: SupplementLogEntry): Boolean =
    isValidBackupIsoDate(log.dateIso) &&
        log.supplementName.isNotBlank() &&
        log.nutrients.any { it.type.trackInSupplements && it.amount.isFinite() && it.amount > 0f }

internal fun isValidBackupBloodLabMeasurement(m: BloodLabMeasurement): Boolean =
    isValidBackupIsoDate(m.dateIso) &&
        m.canonicalValue.isFinite() &&
        m.canonicalValue > 0f

internal fun isValidBackupBloodLabSession(bundle: BloodLabSessionWithMeasurements): Boolean =
    isValidBackupIsoDate(bundle.session.dateIso) &&
        bundle.measurements.any(::isValidBackupBloodLabMeasurement)

internal fun sanitizeImportedGoalHistory(entry: GoalHistoryEntry): GoalHistoryEntry {
    val safeTargetWeight = (if (entry.targetWeightKg.isFinite()) entry.targetWeightKg else 70f).coerceIn(30f, 300f)
    return entry.copy(
        id = 0L,
        calories = entry.calories.coerceIn(1000, 6000),
        proteinGrams = entry.proteinGrams.coerceIn(30, 400),
        carbsGrams = entry.carbsGrams.coerceIn(20, 600),
        fatGrams = entry.fatGrams.coerceIn(20, 250),
        waterGoalMl = entry.waterGoalMl.coerceIn(1000, 7000),
        targetWeightKg = safeTargetWeight,
        timestampMillis = entry.timestampMillis.coerceAtLeast(0L),
    )
}

internal fun remapAndSanitizeFoodFeedback(
    record: FoodFeedbackRecord,
    importedFoodIdMap: Map<Long, Long>,
    nameToTargetId: Map<String, Long>,
): FoodFeedbackRecord {
    val remappedId = record.foodId?.let { importedFoodIdMap[it] }
        ?: record.foodName.takeIf { it.isNotBlank() }?.let { nameToTargetId[TurkishTextNormalizer.normalize(it)] }
    val remappedKey = if (record.foodKey.startsWith("custom:") && remappedId != null && remappedId > 0L) {
        val parts = record.foodKey.split(':', limit = 3)
        val normSuffix = parts.getOrNull(2)?.takeIf { it.isNotBlank() }
            ?: TurkishTextNormalizer.normalize(record.foodName)
        if (normSuffix.isNotBlank()) "custom:$remappedId:$normSuffix" else record.foodKey.trim()
    } else {
        record.foodKey.trim()
    }
    return record.copy(
        foodKey = remappedKey,
        foodId = remappedId,
        foodName = record.foodName.trim(),
        acceptedCount = record.acceptedCount.coerceAtLeast(0),
        dismissedCount = record.dismissedCount.coerceAtLeast(0),
        lastSuggestedMillis = record.lastSuggestedMillis.coerceAtLeast(0L),
        lastAcceptedMillis = record.lastAcceptedMillis.coerceAtLeast(0L),
        updatedAtMillis = record.updatedAtMillis.coerceAtLeast(0L),
    )
}

private fun sanitizeOptionalNutrient(value: Float?, maxBound: Float): Float? =
    value?.takeIf { it.isFinite() }?.coerceIn(0f, maxBound)

internal fun sanitizeImportedCustomFood(
    raw: FoodItem,
    uid: String,
    normName: String,
    normSearch: String,
): FoodItem = raw.copy(
    id = 0L,
    name = raw.name.trim(),
    subtitle = raw.subtitle.trim(),
    caloriesPer100g = raw.caloriesPer100g.coerceIn(0, 1200),
    proteinPer100g = (if (raw.proteinPer100g.isFinite()) raw.proteinPer100g else 0f).coerceIn(0f, 100f),
    carbsPer100g = (if (raw.carbsPer100g.isFinite()) raw.carbsPer100g else 0f).coerceIn(0f, 100f),
    fatPer100g = (if (raw.fatPer100g.isFinite()) raw.fatPer100g else 0f).coerceIn(0f, 100f),
    defaultUnitLabel = raw.defaultUnitLabel.trim().ifBlank { "1 Porsiyon" },
    defaultUnitGrams = (if (raw.defaultUnitGrams.isFinite()) raw.defaultUnitGrams else 100f).coerceIn(1f, 5000f),
    alternateUnits = raw.alternateUnits
        .asSequence()
        .mapNotNull { unit ->
            val cleanLabel = unit.label.trim()
            if (cleanLabel.isEmpty() || !unit.grams.isFinite() || unit.grams <= 0f) {
                null
            } else {
                ServingUnit(label = cleanLabel.take(40), grams = unit.grams.coerceIn(1f, 5000f))
            }
        }
        .distinctBy { it.label.lowercase(Locale.ROOT) }
        .take(12)
        .toList(),
    saturatedFatPer100g = sanitizeOptionalNutrient(raw.saturatedFatPer100g, 100f),
    sugarPer100g = sanitizeOptionalNutrient(raw.sugarPer100g, 100f),
    fiberPer100g = sanitizeOptionalNutrient(raw.fiberPer100g, 100f),
    saltPer100g = sanitizeOptionalNutrient(raw.saltPer100g, 100f),
    sodiumMgPer100g = sanitizeOptionalNutrient(raw.sodiumMgPer100g, 50_000f),
    calciumMgPer100g = sanitizeOptionalNutrient(raw.calciumMgPer100g, 20_000f),
    potassiumMgPer100g = sanitizeOptionalNutrient(raw.potassiumMgPer100g, 20_000f),
    ironMgPer100g = sanitizeOptionalNutrient(raw.ironMgPer100g, 5_000f),
    vitaminCMgPer100g = sanitizeOptionalNutrient(raw.vitaminCMgPer100g, 10_000f),
    magnesiumMgPer100g = sanitizeOptionalNutrient(raw.magnesiumMgPer100g, 5_000f),
    zincMgPer100g = sanitizeOptionalNutrient(raw.zincMgPer100g, 1_000f),
    vitaminB12McgPer100g = sanitizeOptionalNutrient(raw.vitaminB12McgPer100g, 1_000f),
    isCustom = true,
    catalogCode = null,
    allergenVerified = false,
    customUid = uid,
    baseUnit = ServingUnitLabels.normalizedBaseUnit(raw.baseUnit),
    normalizedName = normName,
    normalizedSearchText = normSearch,
)
