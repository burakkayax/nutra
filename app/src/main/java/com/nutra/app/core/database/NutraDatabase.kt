package com.nutra.app.core.database

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        FoodItemEntity::class,
        MealLogEntity::class,
        WaterLogEntity::class,
        WeightLogEntity::class,
        GoalHistoryEntity::class,
        FoodFeedbackEntity::class,
        MetabolismSnapshotEntity::class,
        SupplementDefinitionEntity::class,
        SupplementLogEntity::class,
        BloodLabSessionEntity::class,
        BloodLabMeasurementEntity::class,
        SavedMealTemplateEntity::class,
    ],
    version = 9,
    exportSchema = true,
)
abstract class NutraDatabase : RoomDatabase() {
    abstract fun nutraDao(): NutraDao
}
