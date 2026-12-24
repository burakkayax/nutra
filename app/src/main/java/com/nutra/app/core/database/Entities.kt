package com.nutra.app.core.database

import android.content.ContentValues
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.nutra.app.domain.model.AllergenTag
import com.nutra.app.domain.model.BiomarkerType
import com.nutra.app.domain.model.BiomarkerUnit
import com.nutra.app.domain.model.BloodLabMeasurement
import com.nutra.app.domain.model.BloodLabSession
import com.nutra.app.domain.model.FastingState
import com.nutra.app.domain.model.FoodCategory
import com.nutra.app.domain.model.FoodDietFlags
import com.nutra.app.domain.model.FoodFeedbackRecord
import com.nutra.app.domain.model.FoodFeedbackStatus
import com.nutra.app.domain.model.FoodItem
import com.nutra.app.domain.model.GoalChangeSource
import com.nutra.app.domain.model.GoalHistoryEntry
import com.nutra.app.domain.model.GoalType
import com.nutra.app.domain.model.MealLogItem
import com.nutra.app.domain.model.MealType
import com.nutra.app.domain.model.MetabolismSnapshotRecord
import com.nutra.app.domain.model.SavedMealTemplate
import com.nutra.app.domain.model.SavedMealTemplateItem
import com.nutra.app.domain.model.ServingUnit
import com.nutra.app.domain.model.ServingUnitLabels
import com.nutra.app.domain.model.SupplementDefinition
import com.nutra.app.domain.model.SupplementLogEntry
import com.nutra.app.domain.model.SupplementNutrientAmount
import com.nutra.app.domain.model.WeightEntry
import com.nutra.app.domain.usecase.TurkishTextNormalizer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val entityJson = Json { ignoreUnknownKeys = true; coerceInputValues = true }
private val FOOD_CATEGORY_BY_NAME: Map<String, FoodCategory> = FoodCategory.entries.associateBy { it.name }
private val MEAL_TYPE_BY_NAME: Map<String, MealType> = MealType.entries.associateBy { it.name }
private val GOAL_TYPE_BY_NAME: Map<String, GoalType> = GoalType.entries.associateBy { it.name }
private val GOAL_SOURCE_BY_NAME: Map<String, GoalChangeSource> = GoalChangeSource.entries.associateBy { it.name }
private val FEEDBACK_STATUS_BY_NAME: Map<String, FoodFeedbackStatus> = FoodFeedbackStatus.entries.associateBy { it.name }
private val ALLERGEN_BY_NAME: Map<String, AllergenTag> = AllergenTag.entries.associateBy { it.name }

@Entity(
    tableName = "food_items",
    indices = [
        Index(value = ["catalogCode"]),
        Index(value = ["isFavorite", "name"], orders = [Index.Order.DESC, Index.Order.ASC]),
    ],
)
data class FoodItemEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val name: String,
    val subtitle: String,
    val normalizedSearchText: String,
    val category: String,
    val caloriesPer100g: Int,
    val proteinPer100g: Float,
    val carbsPer100g: Float,
    val fatPer100g: Float,
    val defaultUnitLabel: String,
    val defaultUnitGrams: Float,
    val alternateUnitsJson: String,
    val preferredMealTypesCsv: String,
    val barcode: String? = null,
    val isFavorite: Boolean = false,
    val isCustom: Boolean = false,
    val catalogCode: String? = null,
    val brand: String? = null,
    val baseUnit: String = "g",
    val saturatedFatPer100g: Float? = null,
    val sugarPer100g: Float? = null,
    val fiberPer100g: Float? = null,
    val saltPer100g: Float? = null,
    val sodiumMgPer100g: Float? = null,
    val calciumMgPer100g: Float? = null,
    val potassiumMgPer100g: Float? = null,
    val ironMgPer100g: Float? = null,
    val vitaminCMgPer100g: Float? = null,
    val magnesiumMgPer100g: Float? = null,
    val zincMgPer100g: Float? = null,
    val vitaminB12McgPer100g: Float? = null,
    val preparationState: String? = null,
    val allergensCsv: String = "",
    val dietFlagsMask: Int = 0,
    val allergenVerified: Boolean = false,
    val customUid: String? = null,
    val catalogVersion: Int = 2,
) {
    fun toDomain(): FoodItem {
        val units = if (alternateUnitsJson.isBlank() || alternateUnitsJson == "[]") {
            emptyList()
        } else {
            runCatching {
                entityJson.decodeFromString<List<ServingUnit>>(alternateUnitsJson)
            }.getOrDefault(emptyList())
        }

        val preferredMeals = when {
            preferredMealTypesCsv.isBlank() -> emptySet()
            !preferredMealTypesCsv.contains(',') -> {
                MEAL_TYPE_BY_NAME[preferredMealTypesCsv.trim()]?.let { setOf(it) } ?: emptySet()
            }
            else -> {
                preferredMealTypesCsv
                    .split(',')
                    .mapNotNull { token -> MEAL_TYPE_BY_NAME[token.trim()] }
                    .toSet()
            }
        }

        val parsedAllergens = when {
            allergensCsv.isBlank() -> emptySet()
            !allergensCsv.contains(',') -> {
                ALLERGEN_BY_NAME[allergensCsv.trim()]?.let { setOf(it) } ?: emptySet()
            }
            else -> {
                allergensCsv
                    .split(',')
                    .mapNotNull { token -> ALLERGEN_BY_NAME[token.trim()] }
                    .toSet()
            }
        }

        val cat = FOOD_CATEGORY_BY_NAME[category] ?: FoodCategory.HOME_COOKED

        return FoodItem(
            id = id,
            name = name,
            subtitle = subtitle,
            category = cat,
            caloriesPer100g = caloriesPer100g,
            proteinPer100g = proteinPer100g,
            carbsPer100g = carbsPer100g,
            fatPer100g = fatPer100g,
            defaultUnitLabel = defaultUnitLabel,
            defaultUnitGrams = defaultUnitGrams,
            alternateUnits = units,
            preferredMealTypes = preferredMeals,
            barcode = barcode,
            isFavorite = isFavorite,
            isCustom = isCustom,
            catalogCode = catalogCode,
            brand = brand,
            baseUnit = ServingUnitLabels.normalizedBaseUnit(baseUnit),
            saturatedFatPer100g = saturatedFatPer100g,
            sugarPer100g = sugarPer100g,
            fiberPer100g = fiberPer100g,
            saltPer100g = saltPer100g,
            sodiumMgPer100g = sodiumMgPer100g,
            calciumMgPer100g = calciumMgPer100g,
            potassiumMgPer100g = potassiumMgPer100g,
            ironMgPer100g = ironMgPer100g,
            vitaminCMgPer100g = vitaminCMgPer100g,
            magnesiumMgPer100g = magnesiumMgPer100g,
            zincMgPer100g = zincMgPer100g,
            vitaminB12McgPer100g = vitaminB12McgPer100g,
            preparationState = preparationState,
            allergens = parsedAllergens,
            dietFlags = FoodDietFlags.fromBitmask(dietFlagsMask),
            allergenVerified = allergenVerified,
            customUid = customUid,
            catalogVersion = catalogVersion,
            normalizedName = TurkishTextNormalizer.normalize(name),
            normalizedSearchText = normalizedSearchText.ifBlank {
                TurkishTextNormalizer.normalize("$name ${brand.orEmpty()}")
            },
        )
    }

    fun toContentValues(): ContentValues = ContentValues(36).apply {
        put("name", name)
        put("subtitle", subtitle)
        put("normalizedSearchText", normalizedSearchText)
        put("category", category)
        put("caloriesPer100g", caloriesPer100g)
        put("proteinPer100g", proteinPer100g)
        put("carbsPer100g", carbsPer100g)
        put("fatPer100g", fatPer100g)
        put("defaultUnitLabel", defaultUnitLabel)
        put("defaultUnitGrams", defaultUnitGrams)
        put("alternateUnitsJson", alternateUnitsJson)
        put("preferredMealTypesCsv", preferredMealTypesCsv)
        if (barcode != null) put("barcode", barcode) else putNull("barcode")
        put("isFavorite", if (isFavorite) 1 else 0)
        put("isCustom", if (isCustom) 1 else 0)
        if (catalogCode != null) put("catalogCode", catalogCode) else putNull("catalogCode")
        if (brand != null) put("brand", brand) else putNull("brand")
        put("baseUnit", ServingUnitLabels.normalizedBaseUnit(baseUnit))
        if (saturatedFatPer100g != null) put("saturatedFatPer100g", saturatedFatPer100g) else putNull("saturatedFatPer100g")
        if (sugarPer100g != null) put("sugarPer100g", sugarPer100g) else putNull("sugarPer100g")
        if (fiberPer100g != null) put("fiberPer100g", fiberPer100g) else putNull("fiberPer100g")
        if (saltPer100g != null) put("saltPer100g", saltPer100g) else putNull("saltPer100g")
        if (sodiumMgPer100g != null) put("sodiumMgPer100g", sodiumMgPer100g) else putNull("sodiumMgPer100g")
        if (calciumMgPer100g != null) put("calciumMgPer100g", calciumMgPer100g) else putNull("calciumMgPer100g")
        if (potassiumMgPer100g != null) put("potassiumMgPer100g", potassiumMgPer100g) else putNull("potassiumMgPer100g")
        if (ironMgPer100g != null) put("ironMgPer100g", ironMgPer100g) else putNull("ironMgPer100g")
        if (vitaminCMgPer100g != null) put("vitaminCMgPer100g", vitaminCMgPer100g) else putNull("vitaminCMgPer100g")
        if (magnesiumMgPer100g != null) put("magnesiumMgPer100g", magnesiumMgPer100g) else putNull("magnesiumMgPer100g")
        if (zincMgPer100g != null) put("zincMgPer100g", zincMgPer100g) else putNull("zincMgPer100g")
        if (vitaminB12McgPer100g != null) put("vitaminB12McgPer100g", vitaminB12McgPer100g) else putNull("vitaminB12McgPer100g")
        if (preparationState != null) put("preparationState", preparationState) else putNull("preparationState")
        put("allergensCsv", allergensCsv)
        put("dietFlagsMask", dietFlagsMask)
        put("allergenVerified", if (allergenVerified) 1 else 0)
        if (customUid != null) put("customUid", customUid) else putNull("customUid")
        put("catalogVersion", catalogVersion)
    }

    companion object {
        fun fromDomain(item: FoodItem, normalizedText: String): FoodItemEntity = FoodItemEntity(
            id = item.id,
            name = item.name,
            subtitle = item.subtitle,
            normalizedSearchText = normalizedText,
            category = item.category.name,
            caloriesPer100g = item.caloriesPer100g,
            proteinPer100g = item.proteinPer100g,
            carbsPer100g = item.carbsPer100g,
            fatPer100g = item.fatPer100g,
            defaultUnitLabel = item.defaultUnitLabel,
            defaultUnitGrams = item.defaultUnitGrams,
            alternateUnitsJson = entityJson.encodeToString(item.alternateUnits),
            preferredMealTypesCsv = item.preferredMealTypes.joinToString(",") { it.name },
            barcode = item.barcode,
            isFavorite = item.isFavorite,
            isCustom = item.isCustom,
            catalogCode = item.catalogCode,
            brand = item.brand,
            baseUnit = ServingUnitLabels.normalizedBaseUnit(item.baseUnit),
            saturatedFatPer100g = item.saturatedFatPer100g,
            sugarPer100g = item.sugarPer100g,
            fiberPer100g = item.fiberPer100g,
            saltPer100g = item.saltPer100g,
            sodiumMgPer100g = item.sodiumMgPer100g,
            calciumMgPer100g = item.calciumMgPer100g,
            potassiumMgPer100g = item.potassiumMgPer100g,
            ironMgPer100g = item.ironMgPer100g,
            vitaminCMgPer100g = item.vitaminCMgPer100g,
            magnesiumMgPer100g = item.magnesiumMgPer100g,
            zincMgPer100g = item.zincMgPer100g,
            vitaminB12McgPer100g = item.vitaminB12McgPer100g,
            preparationState = item.preparationState,
            allergensCsv = item.allergens.sortedBy { it.name }.joinToString(",") { it.name },
            dietFlagsMask = item.dietFlags.toBitmask(),
            allergenVerified = item.allergenVerified,
            customUid = item.customUid,
            catalogVersion = item.catalogVersion,
        )
    }
}

@Entity(
    tableName = "meal_logs",
    indices = [
        Index(value = ["dateIso", "timestampMillis"]),
        Index(value = ["foodId"]),
        Index(value = ["timestampMillis"]),
    ],
)
data class MealLogEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val dateIso: String,
    val mealType: String,
    val foodId: Long?,
    val foodName: String,
    val unitLabel: String,
    val multiplier: Float,
    val totalGrams: Float,
    val calories: Int,
    val proteinGrams: Float,
    val carbsGrams: Float,
    val fatGrams: Float,
    val timestampMillis: Long,
    val baseUnit: String = "g",
) {
    fun toDomain(): MealLogItem = MealLogItem(
        id = id,
        dateIso = dateIso,
        mealType = MEAL_TYPE_BY_NAME[mealType] ?: MealType.BREAKFAST,
        foodId = foodId,
        foodName = foodName,
        unitLabel = unitLabel,
        multiplier = multiplier,
        totalGrams = totalGrams,
        calories = calories,
        proteinGrams = proteinGrams,
        carbsGrams = carbsGrams,
        fatGrams = fatGrams,
        timestampMillis = timestampMillis,
        baseUnit = ServingUnitLabels.normalizedBaseUnit(baseUnit),
    )

    companion object {
        fun fromDomain(item: MealLogItem): MealLogEntity = MealLogEntity(
            id = item.id,
            dateIso = item.dateIso,
            mealType = item.mealType.name,
            foodId = item.foodId,
            foodName = item.foodName,
            unitLabel = item.unitLabel,
            multiplier = item.multiplier,
            totalGrams = item.totalGrams,
            calories = item.calories,
            proteinGrams = item.proteinGrams,
            carbsGrams = item.carbsGrams,
            fatGrams = item.fatGrams,
            timestampMillis = item.timestampMillis,
            baseUnit = ServingUnitLabels.normalizedBaseUnit(item.baseUnit),
        )
    }
}

@Entity(tableName = "water_logs")
data class WaterLogEntity(
    @PrimaryKey
    val dateIso: String,
    val waterMl: Int,
    val updatedAtMillis: Long,
)

@Entity(
    tableName = "weight_logs",
    indices = [Index(value = ["dateIso", "timestampMillis"])],
)
data class WeightLogEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val dateIso: String,
    val weightKg: Float,
    val timestampMillis: Long,
) {
    fun toDomain(): WeightEntry = WeightEntry(
        id = id,
        dateIso = dateIso,
        weightKg = weightKg,
        timestampMillis = timestampMillis,
    )
}

@Entity(
    tableName = "goal_history",
    indices = [Index(value = ["effectiveDateIso", "timestampMillis"])],
)
data class GoalHistoryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val effectiveDateIso: String,
    val calories: Int,
    val proteinGrams: Int,
    val carbsGrams: Int,
    val fatGrams: Int,
    val waterGoalMl: Int = 2500,
    val goalType: String,
    val targetWeightKg: Float,
    val source: String,
    val timestampMillis: Long,
) {
    fun toDomain(): GoalHistoryEntry = GoalHistoryEntry(
        id = id,
        effectiveDateIso = effectiveDateIso,
        calories = calories,
        proteinGrams = proteinGrams,
        carbsGrams = carbsGrams,
        fatGrams = fatGrams,
        waterGoalMl = waterGoalMl,
        goalType = GOAL_TYPE_BY_NAME[goalType] ?: GoalType.MAINTAIN,
        targetWeightKg = targetWeightKg,
        source = GOAL_SOURCE_BY_NAME[source] ?: GoalChangeSource.MANUAL,
        timestampMillis = timestampMillis,
    )

    companion object {
        fun fromDomain(entry: GoalHistoryEntry): GoalHistoryEntity = GoalHistoryEntity(
            id = entry.id,
            effectiveDateIso = entry.effectiveDateIso,
            calories = entry.calories,
            proteinGrams = entry.proteinGrams,
            carbsGrams = entry.carbsGrams,
            fatGrams = entry.fatGrams,
            waterGoalMl = entry.waterGoalMl,
            goalType = entry.goalType.name,
            targetWeightKg = entry.targetWeightKg,
            source = entry.source.name,
            timestampMillis = entry.timestampMillis,
        )
    }
}

@Entity(tableName = "food_feedback")
data class FoodFeedbackEntity(
    @PrimaryKey
    val foodKey: String,
    val foodId: Long? = null,
    val foodName: String = "",
    val status: String = FoodFeedbackStatus.NEUTRAL.name,
    val acceptedCount: Int = 0,
    val dismissedCount: Int = 0,
    val lastSuggestedMillis: Long = 0L,
    val lastAcceptedMillis: Long = 0L,
    val updatedAtMillis: Long = 0L,
) {
    fun toDomain(): FoodFeedbackRecord = FoodFeedbackRecord(
        foodKey = foodKey,
        foodId = foodId,
        foodName = foodName,
        status = FEEDBACK_STATUS_BY_NAME[status] ?: FoodFeedbackStatus.NEUTRAL,
        acceptedCount = acceptedCount,
        dismissedCount = dismissedCount,
        lastSuggestedMillis = lastSuggestedMillis,
        lastAcceptedMillis = lastAcceptedMillis,
        updatedAtMillis = updatedAtMillis,
    )

    companion object {
        fun fromDomain(record: FoodFeedbackRecord): FoodFeedbackEntity = FoodFeedbackEntity(
            foodKey = record.foodKey,
            foodId = record.foodId,
            foodName = record.foodName,
            status = record.status.name,
            acceptedCount = record.acceptedCount,
            dismissedCount = record.dismissedCount,
            lastSuggestedMillis = record.lastSuggestedMillis,
            lastAcceptedMillis = record.lastAcceptedMillis,
            updatedAtMillis = record.updatedAtMillis,
        )
    }
}

@Entity(tableName = "metabolism_snapshots")
data class MetabolismSnapshotEntity(
    @PrimaryKey
    val dateIso: String,
    val estimatedTdeeKcal: Int,
    val uncertaintyKcal: Int,
    val priorTdeeKcal: Int,
    val trendWeightKg: Float,
    val confidenceScore: Int,
    val qualityLevel: String,
    val updatedAtMillis: Long,
    val kalmanStateJson: String? = null,
) {
    fun toDomain(): MetabolismSnapshotRecord = MetabolismSnapshotRecord(
        dateIso = dateIso,
        estimatedTdeeKcal = estimatedTdeeKcal,
        uncertaintyKcal = uncertaintyKcal,
        priorTdeeKcal = priorTdeeKcal,
        trendWeightKg = trendWeightKg,
        confidenceScore = confidenceScore,
        qualityLevel = qualityLevel,
        updatedAtMillis = updatedAtMillis,
        kalmanStateJson = kalmanStateJson,
    )

    companion object {
        fun fromDomain(record: MetabolismSnapshotRecord): MetabolismSnapshotEntity = MetabolismSnapshotEntity(
            dateIso = record.dateIso,
            estimatedTdeeKcal = record.estimatedTdeeKcal,
            uncertaintyKcal = record.uncertaintyKcal,
            priorTdeeKcal = record.priorTdeeKcal,
            trendWeightKg = record.trendWeightKg,
            confidenceScore = record.confidenceScore,
            qualityLevel = record.qualityLevel,
            updatedAtMillis = record.updatedAtMillis,
            kalmanStateJson = record.kalmanStateJson,
        )
    }
}

@Entity(
    tableName = "supplement_definitions",
    indices = [
        Index(value = ["uid"], unique = true),
    ],
)
data class SupplementDefinitionEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val uid: String,
    val name: String,
    val nutrientsJson: String,
    val isActive: Boolean = true,
    val sortOrder: Int = 0,
    val createdAtMillis: Long,
) {
    fun toDomain(): SupplementDefinition {
        val parsed = if (nutrientsJson.isBlank() || nutrientsJson == "[]") {
            emptyList()
        } else {
            runCatching {
                entityJson.decodeFromString<List<SupplementNutrientAmount>>(nutrientsJson)
            }.getOrDefault(emptyList())
        }
        return SupplementDefinition(
            id = id,
            uid = uid,
            name = name,
            nutrients = parsed,
            isActive = isActive,
            sortOrder = sortOrder,
            createdAtMillis = createdAtMillis,
        )
    }

    companion object {
        fun fromDomain(item: SupplementDefinition): SupplementDefinitionEntity = SupplementDefinitionEntity(
            id = item.id,
            uid = item.uid,
            name = item.name,
            nutrientsJson = entityJson.encodeToString(item.nutrients),
            isActive = item.isActive,
            sortOrder = item.sortOrder,
            createdAtMillis = item.createdAtMillis,
        )
    }
}

@Entity(
    tableName = "supplement_logs",
    indices = [
        Index(value = ["dateIso", "definitionUid"], unique = true),
        Index(value = ["dateIso", "timestampMillis"]),
    ],
)
data class SupplementLogEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val dateIso: String,
    val definitionId: Long,
    val definitionUid: String,
    val supplementName: String,
    val nutrientsJson: String,
    val timestampMillis: Long,
    @ColumnInfo(defaultValue = "1.0")
    val doseCount: Float = 1f,
) {
    fun toDomain(): SupplementLogEntry {
        val parsed = if (nutrientsJson.isBlank() || nutrientsJson == "[]") {
            emptyList()
        } else {
            runCatching {
                entityJson.decodeFromString<List<SupplementNutrientAmount>>(nutrientsJson)
            }.getOrDefault(emptyList())
        }
        return SupplementLogEntry(
            id = id,
            dateIso = dateIso,
            definitionId = definitionId,
            definitionUid = definitionUid,
            supplementName = supplementName,
            nutrients = parsed,
            timestampMillis = timestampMillis,
            doseCount = doseCount.takeIf { it.isFinite() && it > 0f } ?: 1f,
        )
    }

    companion object {
        fun fromDomain(entry: SupplementLogEntry): SupplementLogEntity = SupplementLogEntity(
            id = entry.id,
            dateIso = entry.dateIso,
            definitionId = entry.definitionId,
            definitionUid = entry.definitionUid.ifBlank { "LEGACY_${entry.definitionId}" },
            supplementName = entry.supplementName,
            nutrientsJson = entityJson.encodeToString(entry.nutrients),
            timestampMillis = entry.timestampMillis,
            doseCount = entry.doseCount.takeIf { it.isFinite() && it > 0f } ?: 1f,
        )
    }
}

@Entity(
    tableName = "blood_lab_sessions",
    indices = [
        Index(value = ["uid"], unique = true),
        Index(value = ["dateIso", "createdAtMillis"]),
    ],
)
data class BloodLabSessionEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val uid: String,
    val dateIso: String,
    val labName: String? = null,
    val note: String? = null,
    val createdAtMillis: Long,
    @ColumnInfo(defaultValue = "'UNSPECIFIED'")
    val fastingState: String = FastingState.UNSPECIFIED.name,
) {
    fun toDomain(): BloodLabSession = BloodLabSession(
        id = id,
        uid = uid,
        dateIso = dateIso,
        labName = labName,
        note = note,
        createdAtMillis = createdAtMillis,
        fastingState = FastingState.BY_NAME[fastingState] ?: FastingState.UNSPECIFIED,
    )

    companion object {
        fun fromDomain(session: BloodLabSession): BloodLabSessionEntity = BloodLabSessionEntity(
            id = session.id,
            uid = session.uid,
            dateIso = session.dateIso,
            labName = session.labName,
            note = session.note,
            createdAtMillis = session.createdAtMillis,
            fastingState = session.fastingState.name,
        )
    }
}

@Entity(
    tableName = "blood_lab_measurements",
    indices = [
        Index(value = ["sessionId", "biomarkerType"], unique = true),
        Index(value = ["biomarkerType", "dateIso"]),
    ],
)
data class BloodLabMeasurementEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val sessionId: Long,
    val dateIso: String,
    val biomarkerType: String,
    val canonicalValue: Float,
    val displayUnit: String,
    val customRefMinCanonical: Float? = null,
    val customRefMaxCanonical: Float? = null,
    val timestampMillis: Long,
) {
    fun toDomain(): BloodLabMeasurement? {
        val type = BiomarkerType.BY_NAME[biomarkerType] ?: return null
        val unit = BiomarkerUnit.BY_NAME[displayUnit] ?: type.canonicalUnit
        return BloodLabMeasurement(
            id = id,
            sessionId = sessionId,
            dateIso = dateIso,
            biomarkerType = type,
            canonicalValue = canonicalValue,
            displayUnit = unit,
            customRefMinCanonical = customRefMinCanonical,
            customRefMaxCanonical = customRefMaxCanonical,
            timestampMillis = timestampMillis,
        )
    }

    companion object {
        fun fromDomain(item: BloodLabMeasurement): BloodLabMeasurementEntity = BloodLabMeasurementEntity(
            id = item.id,
            sessionId = item.sessionId,
            dateIso = item.dateIso,
            biomarkerType = item.biomarkerType.name,
            canonicalValue = item.canonicalValue,
            displayUnit = item.displayUnit.name,
            customRefMinCanonical = item.customRefMinCanonical,
            customRefMaxCanonical = item.customRefMaxCanonical,
            timestampMillis = item.timestampMillis,
        )
    }
}

@Entity(
    tableName = "saved_meal_templates",
    indices = [
        Index(value = ["uid"], unique = true),
    ],
)
data class SavedMealTemplateEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val uid: String,
    val name: String,
    val defaultMealType: String,
    val itemsJson: String,
    val totalCalories: Int,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
) {
    fun toDomain(): SavedMealTemplate {
        val parsed = if (itemsJson.isBlank() || itemsJson == "[]") {
            emptyList()
        } else {
            runCatching {
                entityJson.decodeFromString<List<SavedMealTemplateItem>>(itemsJson)
            }.getOrDefault(emptyList())
        }
        return SavedMealTemplate(
            id = id,
            uid = uid,
            name = name,
            defaultMealType = MEAL_TYPE_BY_NAME[defaultMealType] ?: MealType.LUNCH,
            items = parsed,
            totalCalories = totalCalories,
            createdAtMillis = createdAtMillis,
            updatedAtMillis = updatedAtMillis,
        )
    }

    companion object {
        fun fromDomain(item: SavedMealTemplate): SavedMealTemplateEntity = SavedMealTemplateEntity(
            id = item.id,
            uid = item.uid,
            name = item.name,
            defaultMealType = item.defaultMealType.name,
            itemsJson = entityJson.encodeToString(item.items),
            totalCalories = item.totalCalories,
            createdAtMillis = item.createdAtMillis,
            updatedAtMillis = item.updatedAtMillis,
        )
    }
}
