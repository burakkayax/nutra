package com.nutra.app.core.database

import androidx.annotation.VisibleForTesting
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

data class DailyMealTotalsTuple(
    val dateIso: String,
    val totalCalories: Int,
    val totalProtein: Double,
    val totalCarbs: Double,
    val totalFat: Double,
)

data class DailyMetabolismIntakeTuple(
    val dateIso: String,
    val totalCalories: Int,
    val totalProtein: Double,
    val totalCarbs: Double,
    val totalFat: Double,
    val totalSodiumMg: Double,
    val mealTypeCount: Int,
    val itemCount: Int,
)

data class MealLogFoodMicroRow(
    val dateIso: String,
    val foodId: Long?,
    val foodName: String,
    val calories: Int,
    val totalGrams: Float,
    val fiberPer100g: Float?,
    val saltPer100g: Float?,
    val sodiumMgPer100g: Float?,
    val potassiumMgPer100g: Float?,
    val calciumMgPer100g: Float?,
    val ironMgPer100g: Float?,
    val vitaminCMgPer100g: Float?,
    val magnesiumMgPer100g: Float?,
    val zincMgPer100g: Float?,
    val vitaminB12McgPer100g: Float?,
)

@Dao
interface NutraDao {

    // --- Food Catalog ---
    @Query("SELECT * FROM food_items ORDER BY isFavorite DESC, name ASC")
    fun observeAllFoods(): Flow<List<FoodItemEntity>>

    @Query("SELECT * FROM food_items")
    suspend fun getAllFoodsSnapshot(): List<FoodItemEntity>

    @VisibleForTesting
    @Query("SELECT COUNT(*) FROM food_items")
    suspend fun getFoodCount(): Int

    @Query("SELECT COUNT(*) FROM food_items WHERE isCustom = 0 AND catalogCode IS NOT NULL")
    suspend fun countCatalogSeedFoods(): Int

    @Query("SELECT * FROM food_items WHERE isCustom = 0 AND catalogCode IS NULL")
    suspend fun getLegacySeedFoods(): List<FoodItemEntity>

    @Query("SELECT * FROM food_items WHERE isCustom = 0 AND catalogCode IS NOT NULL")
    suspend fun getCatalogSeedFoods(): List<FoodItemEntity>

    @Query("DELETE FROM food_items WHERE isCustom = 0 AND catalogCode IS NULL")
    suspend fun deleteLegacySeedFoods()

    @Query("DELETE FROM food_items WHERE catalogCode IN (:codes) AND isCustom = 0")
    suspend fun deleteFoodsByCatalogCodes(codes: List<String>)

    @Query("SELECT COUNT(*) FROM food_items WHERE catalogCode IN (:codes) AND isCustom = 0")
    suspend fun countFoodsByCatalogCodes(codes: List<String>): Int

    @Query("UPDATE meal_logs SET foodId = :newFoodId WHERE foodId = :oldFoodId")
    suspend fun remapMealLogFoodId(oldFoodId: Long, newFoodId: Long?)

    @Query("UPDATE food_feedback SET foodId = :newFoodId WHERE foodId = :oldFoodId")
    suspend fun remapFoodFeedbackFoodId(oldFoodId: Long, newFoodId: Long?)

    @Query("SELECT * FROM food_items WHERE id = :foodId LIMIT 1")
    suspend fun findFoodById(foodId: Long): FoodItemEntity?

    @Query("DELETE FROM food_items WHERE isCustom = 1")
    suspend fun deleteAllCustomFoods()

    @Query("DELETE FROM food_items WHERE id = :foodId AND isCustom = 1")
    suspend fun deleteCustomFoodById(foodId: Long)

    @Query("SELECT MIN(catalogVersion) FROM food_items WHERE isCustom = 0 AND catalogCode IS NOT NULL")
    suspend fun getMinSeedCatalogVersion(): Int?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFoods(foods: List<FoodItemEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFood(food: FoodItemEntity): Long

    @Update
    suspend fun updateFood(food: FoodItemEntity)

    @Update
    suspend fun updateFoods(foods: List<FoodItemEntity>)

    @Query("UPDATE food_items SET isFavorite = :isFavorite WHERE id = :foodId")
    suspend fun updateFavorite(foodId: Long, isFavorite: Boolean)

    @Query("UPDATE food_items SET isFavorite = 0 WHERE isCustom = 0")
    suspend fun clearSeedFavorites()

    // --- Meal Logs ---
    @Query("SELECT * FROM meal_logs WHERE dateIso = :dateIso ORDER BY timestampMillis ASC")
    fun observeMealLogsForDate(dateIso: String): Flow<List<MealLogEntity>>

    @Query("SELECT * FROM meal_logs WHERE dateIso = :dateIso ORDER BY timestampMillis ASC")
    suspend fun getMealLogsForDateSnapshot(dateIso: String): List<MealLogEntity>

    @Query("SELECT * FROM meal_logs WHERE dateIso BETWEEN :startDateIso AND :endDateIso ORDER BY dateIso ASC, timestampMillis ASC")
    fun observeMealLogsInRange(startDateIso: String, endDateIso: String): Flow<List<MealLogEntity>>

    @Query(
        """
        SELECT dateIso,
               COALESCE(SUM(calories), 0) AS totalCalories,
               COALESCE(SUM(proteinGrams), 0.0) AS totalProtein,
               COALESCE(SUM(carbsGrams), 0.0) AS totalCarbs,
               COALESCE(SUM(fatGrams), 0.0) AS totalFat
        FROM meal_logs
        WHERE dateIso BETWEEN :startDateIso AND :endDateIso
        GROUP BY dateIso
        """,
    )
    fun observeDailyMealTotalsInRange(
        startDateIso: String,
        endDateIso: String,
    ): Flow<List<DailyMealTotalsTuple>>

    @Query("SELECT * FROM meal_logs ORDER BY timestampMillis DESC LIMIT 600")
    fun observeRecentHistoricalMealLogs(): Flow<List<MealLogEntity>>

    @Query("SELECT * FROM meal_logs WHERE dateIso >= :startDateIso ORDER BY dateIso DESC, timestampMillis DESC")
    fun observeHistoricalMealLogsSince(startDateIso: String): Flow<List<MealLogEntity>>

    @Query(
        """
        SELECT m.dateIso,
               COALESCE(SUM(m.calories), 0) AS totalCalories,
               COALESCE(SUM(m.proteinGrams), 0.0) AS totalProtein,
               COALESCE(SUM(m.carbsGrams), 0.0) AS totalCarbs,
               COALESCE(SUM(m.fatGrams), 0.0) AS totalFat,
               COALESCE(SUM(COALESCE(f.sodiumMgPer100g, f.saltPer100g * 393.4, 0.0) * (m.totalGrams / 100.0)), 0.0) AS totalSodiumMg,
               COUNT(DISTINCT m.mealType) AS mealTypeCount,
               COUNT(*) AS itemCount
        FROM meal_logs m
        LEFT JOIN food_items f ON f.id = m.foodId
        WHERE m.dateIso BETWEEN :startDateIso AND :endDateIso
        GROUP BY m.dateIso
        ORDER BY m.dateIso ASC
        """,
    )
    fun observeDailyMetabolismIntakeInRange(
        startDateIso: String,
        endDateIso: String,
    ): Flow<List<DailyMetabolismIntakeTuple>>

    @Query("SELECT * FROM meal_logs ORDER BY timestampMillis ASC")
    suspend fun getAllMealLogsSnapshot(): List<MealLogEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMealLog(log: MealLogEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMealLogs(logs: List<MealLogEntity>)

    @Update
    suspend fun updateMealLog(log: MealLogEntity)

    @Query("DELETE FROM meal_logs WHERE id = :logId")
    suspend fun deleteMealLogById(logId: Long)

    @Query("DELETE FROM meal_logs")
    suspend fun deleteAllMealLogs()

    // --- Water Logs ---
    @Query("SELECT * FROM water_logs WHERE dateIso = :dateIso LIMIT 1")
    fun observeWaterForDate(dateIso: String): Flow<WaterLogEntity?>

    @Query("SELECT * FROM water_logs WHERE dateIso = :dateIso LIMIT 1")
    suspend fun getWaterForDate(dateIso: String): WaterLogEntity?

    @Query("SELECT * FROM water_logs WHERE dateIso BETWEEN :startDateIso AND :endDateIso")
    fun observeWaterInRange(startDateIso: String, endDateIso: String): Flow<List<WaterLogEntity>>

    @Query("SELECT * FROM water_logs")
    suspend fun getAllWaterLogsSnapshot(): List<WaterLogEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWaterLogs(waterLogs: List<WaterLogEntity>)

    @Query(
        """
        INSERT INTO water_logs (dateIso, waterMl, updatedAtMillis)
        VALUES (:dateIso, MIN(10000, MAX(0, :deltaMl)), :updatedAtMillis)
        ON CONFLICT(dateIso) DO UPDATE SET
            waterMl = MIN(10000, MAX(0, waterMl + :deltaMl)),
            updatedAtMillis = :updatedAtMillis
        """,
    )
    suspend fun addWaterDeltaAtomic(dateIso: String, deltaMl: Int, updatedAtMillis: Long)

    @Query("DELETE FROM water_logs")
    suspend fun deleteAllWaterLogs()

    // --- Weight Logs ---
    @Query("SELECT * FROM weight_logs ORDER BY dateIso ASC, timestampMillis ASC, id ASC")
    fun observeAllWeightLogs(): Flow<List<WeightLogEntity>>

    @Query("SELECT * FROM weight_logs ORDER BY dateIso ASC, timestampMillis ASC, id ASC")
    suspend fun getAllWeightLogsSnapshot(): List<WeightLogEntity>

    @Query("SELECT * FROM weight_logs ORDER BY dateIso DESC, timestampMillis DESC, id DESC LIMIT 1")
    suspend fun getLatestWeightLog(): WeightLogEntity?

    @Query("SELECT * FROM weight_logs WHERE dateIso = :dateIso ORDER BY timestampMillis DESC, id DESC LIMIT 1")
    suspend fun findLatestWeightLogForDate(dateIso: String): WeightLogEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWeightLog(weightLog: WeightLogEntity): Long

    @Update
    suspend fun updateWeightLog(weightLog: WeightLogEntity)

    @Query("DELETE FROM weight_logs WHERE id = :id")
    suspend fun deleteWeightLogById(id: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWeightLogs(weightLogs: List<WeightLogEntity>)

    @Query("DELETE FROM weight_logs")
    suspend fun deleteAllWeightLogs()

    // --- Goal History ---
    @Query("SELECT * FROM goal_history ORDER BY effectiveDateIso ASC, timestampMillis ASC, id ASC")
    fun observeGoalHistory(): Flow<List<GoalHistoryEntity>>

    @Query("SELECT * FROM goal_history ORDER BY effectiveDateIso ASC, timestampMillis ASC, id ASC")
    suspend fun getAllGoalHistorySnapshot(): List<GoalHistoryEntity>

    @Query("SELECT * FROM goal_history WHERE effectiveDateIso = :effectiveDateIso ORDER BY timestampMillis DESC, id DESC LIMIT 1")
    suspend fun findLatestGoalHistoryForDate(effectiveDateIso: String): GoalHistoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertGoalHistory(entry: GoalHistoryEntity): Long

    @Update
    suspend fun updateGoalHistory(entry: GoalHistoryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertGoalHistoryEntries(entries: List<GoalHistoryEntity>)

    @Query("DELETE FROM goal_history")
    suspend fun deleteAllGoalHistory()

    // --- Food Feedback ---
    @Query("SELECT * FROM food_feedback")
    fun observeAllFoodFeedback(): Flow<List<FoodFeedbackEntity>>

    @Query("SELECT * FROM food_feedback")
    suspend fun getAllFoodFeedbackSnapshot(): List<FoodFeedbackEntity>

    @Query("SELECT * FROM food_feedback WHERE foodKey = :foodKey LIMIT 1")
    suspend fun findFoodFeedbackByKey(foodKey: String): FoodFeedbackEntity?

    @Query("DELETE FROM food_feedback WHERE foodKey = :foodKey")
    suspend fun deleteFoodFeedbackByKey(foodKey: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFoodFeedback(entity: FoodFeedbackEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFoodFeedbackList(entities: List<FoodFeedbackEntity>)

    @Query("DELETE FROM food_feedback")
    suspend fun deleteAllFoodFeedback()

    // --- Metabolism Snapshots ---
    @Query("SELECT * FROM metabolism_snapshots ORDER BY dateIso ASC")
    fun observeAllMetabolismSnapshots(): Flow<List<MetabolismSnapshotEntity>>

    @Query("SELECT * FROM metabolism_snapshots ORDER BY dateIso ASC")
    suspend fun getAllMetabolismSnapshotsSnapshot(): List<MetabolismSnapshotEntity>

    @Query("SELECT * FROM metabolism_snapshots WHERE dateIso < :beforeDateIso ORDER BY dateIso DESC LIMIT 1")
    suspend fun findLatestMetabolismSnapshotBefore(beforeDateIso: String): MetabolismSnapshotEntity?

    @Query("SELECT * FROM metabolism_snapshots ORDER BY dateIso DESC LIMIT 1")
    suspend fun getLatestMetabolismSnapshot(): MetabolismSnapshotEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMetabolismSnapshots(snapshots: List<MetabolismSnapshotEntity>)

    @Query("DELETE FROM metabolism_snapshots")
    suspend fun deleteAllMetabolismSnapshots()

    // --- Micronutrient JOIN projection (retroactive on catalog upgrades) ---
    @Query(
        """
        SELECT m.dateIso AS dateIso,
               m.foodId AS foodId,
               m.foodName AS foodName,
               m.calories AS calories,
               m.totalGrams AS totalGrams,
               f.fiberPer100g AS fiberPer100g,
               f.saltPer100g AS saltPer100g,
               f.sodiumMgPer100g AS sodiumMgPer100g,
               f.potassiumMgPer100g AS potassiumMgPer100g,
               f.calciumMgPer100g AS calciumMgPer100g,
               f.ironMgPer100g AS ironMgPer100g,
               f.vitaminCMgPer100g AS vitaminCMgPer100g,
               f.magnesiumMgPer100g AS magnesiumMgPer100g,
               f.zincMgPer100g AS zincMgPer100g,
               f.vitaminB12McgPer100g AS vitaminB12McgPer100g
        FROM meal_logs m
        LEFT JOIN food_items f ON m.foodId = f.id
        WHERE m.dateIso BETWEEN :startDateIso AND :endDateIso
        ORDER BY m.dateIso ASC, m.timestampMillis ASC
        """,
    )
    fun observeMealLogFoodMicroRowsInRange(
        startDateIso: String,
        endDateIso: String,
    ): Flow<List<MealLogFoodMicroRow>>

    // --- Supplements ---
    @Query("SELECT * FROM supplement_definitions WHERE isActive = 1 ORDER BY sortOrder ASC, id ASC")
    fun observeActiveSupplementDefinitions(): Flow<List<SupplementDefinitionEntity>>

    @Query("SELECT * FROM supplement_definitions ORDER BY isActive DESC, sortOrder ASC, id ASC")
    fun observeAllSupplementDefinitions(): Flow<List<SupplementDefinitionEntity>>

    @Query("SELECT * FROM supplement_definitions WHERE id = :id LIMIT 1")
    suspend fun findSupplementDefinitionById(id: Long): SupplementDefinitionEntity?

    @Query("SELECT * FROM supplement_definitions ORDER BY sortOrder ASC, id ASC")
    suspend fun getAllSupplementDefinitionsSnapshot(): List<SupplementDefinitionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSupplementDefinition(entity: SupplementDefinitionEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSupplementDefinitions(entities: List<SupplementDefinitionEntity>)

    @Update
    suspend fun updateSupplementDefinition(entity: SupplementDefinitionEntity)

    @Query("UPDATE supplement_definitions SET isActive = :isActive WHERE id = :id")
    suspend fun updateSupplementDefinitionActive(id: Long, isActive: Boolean)

    @Query("DELETE FROM supplement_definitions WHERE id = :id")
    suspend fun deleteSupplementDefinitionById(id: Long)

    @Query("DELETE FROM supplement_definitions")
    suspend fun deleteAllSupplementDefinitions()

    @Query("SELECT * FROM supplement_logs WHERE dateIso = :dateIso ORDER BY timestampMillis ASC")
    fun observeSupplementLogsForDate(dateIso: String): Flow<List<SupplementLogEntity>>

    @Query("SELECT * FROM supplement_logs WHERE dateIso BETWEEN :startDateIso AND :endDateIso ORDER BY dateIso ASC, timestampMillis ASC")
    fun observeSupplementLogsInRange(startDateIso: String, endDateIso: String): Flow<List<SupplementLogEntity>>

    @Query("SELECT * FROM supplement_logs ORDER BY dateIso ASC, timestampMillis ASC")
    suspend fun getAllSupplementLogsSnapshot(): List<SupplementLogEntity>

    @Query("SELECT * FROM supplement_logs WHERE dateIso = :dateIso AND definitionId = :definitionId LIMIT 1")
    suspend fun findSupplementLog(dateIso: String, definitionId: Long): SupplementLogEntity?

    @Query("SELECT * FROM supplement_logs WHERE dateIso = :dateIso AND definitionUid = :definitionUid LIMIT 1")
    suspend fun findSupplementLogByUid(dateIso: String, definitionUid: String): SupplementLogEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSupplementLog(entity: SupplementLogEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSupplementLogs(entities: List<SupplementLogEntity>)

    @Query("DELETE FROM supplement_logs WHERE dateIso = :dateIso AND definitionId = :definitionId")
    suspend fun deleteSupplementLog(dateIso: String, definitionId: Long)

    @Query("DELETE FROM supplement_logs WHERE dateIso = :dateIso AND definitionUid = :definitionUid")
    suspend fun deleteSupplementLogByUid(dateIso: String, definitionUid: String)

    @Query("DELETE FROM supplement_logs")
    suspend fun deleteAllSupplementLogs()

    // --- Blood Labs ---
    @Query("SELECT * FROM blood_lab_sessions ORDER BY dateIso DESC, createdAtMillis DESC")
    fun observeAllBloodLabSessions(): Flow<List<BloodLabSessionEntity>>

    @Query("SELECT * FROM blood_lab_sessions WHERE id = :sessionId LIMIT 1")
    suspend fun findBloodLabSessionById(sessionId: Long): BloodLabSessionEntity?

    @Query("SELECT * FROM blood_lab_sessions ORDER BY dateIso ASC, createdAtMillis ASC")
    suspend fun getAllBloodLabSessionsSnapshot(): List<BloodLabSessionEntity>

    @Query("SELECT COUNT(*) FROM blood_lab_sessions")
    fun observeBloodLabSessionCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBloodLabSession(entity: BloodLabSessionEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBloodLabSessions(entities: List<BloodLabSessionEntity>)

    @Update
    suspend fun updateBloodLabSession(entity: BloodLabSessionEntity)

    @Query("DELETE FROM blood_lab_sessions WHERE id = :sessionId")
    suspend fun deleteBloodLabSessionById(sessionId: Long)

    @Query("DELETE FROM blood_lab_sessions")
    suspend fun deleteAllBloodLabSessions()

    @Query("SELECT * FROM blood_lab_measurements ORDER BY dateIso ASC, timestampMillis ASC")
    fun observeAllBloodLabMeasurements(): Flow<List<BloodLabMeasurementEntity>>

    @Query("SELECT * FROM blood_lab_measurements ORDER BY dateIso ASC, timestampMillis ASC")
    suspend fun getAllBloodLabMeasurementsSnapshot(): List<BloodLabMeasurementEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBloodLabMeasurements(entities: List<BloodLabMeasurementEntity>)

    @Query("DELETE FROM blood_lab_measurements WHERE sessionId = :sessionId")
    suspend fun deleteBloodLabMeasurementsBySessionId(sessionId: Long)

    @Query("DELETE FROM blood_lab_measurements")
    suspend fun deleteAllBloodLabMeasurements()

    // --- Saved Meal Templates ---
    @Query("SELECT * FROM saved_meal_templates ORDER BY updatedAtMillis DESC, id DESC")
    fun observeAllSavedMealTemplates(): Flow<List<SavedMealTemplateEntity>>

    @Query("SELECT * FROM saved_meal_templates ORDER BY updatedAtMillis DESC, id DESC")
    suspend fun getAllSavedMealTemplatesSnapshot(): List<SavedMealTemplateEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSavedMealTemplate(entity: SavedMealTemplateEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSavedMealTemplates(entities: List<SavedMealTemplateEntity>)

    @Update
    suspend fun updateSavedMealTemplate(entity: SavedMealTemplateEntity)

    @Query("DELETE FROM saved_meal_templates WHERE id = :id")
    suspend fun deleteSavedMealTemplateById(id: Long)

    @Query("DELETE FROM saved_meal_templates")
    suspend fun deleteAllSavedMealTemplates()
}
