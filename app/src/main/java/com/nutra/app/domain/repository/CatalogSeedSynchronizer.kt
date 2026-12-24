package com.nutra.app.domain.repository

import android.content.Context
import androidx.room.withTransaction
import com.nutra.app.core.database.FoodFeedbackEntity
import com.nutra.app.core.database.FoodItemEntity
import com.nutra.app.core.database.NutraDao
import com.nutra.app.core.database.NutraDatabase
import com.nutra.app.core.database.TurkishFoodSeedCatalog
import com.nutra.app.domain.model.FoodFeedbackStatus
import com.nutra.app.domain.usecase.TurkishTextNormalizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Ensures the bundled 621-item Turkish food catalog is seeded and upgraded in-place
 * while preserving user favorites, primary-key meal log references, and custom foods.
 */
internal class CatalogSeedSynchronizer(
    private val appContext: Context,
    private val database: NutraDatabase,
    private val nutraDao: NutraDao,
    private val storageMutex: Mutex,
) {
    @Volatile
    private var catalogVerified = false

    suspend fun ensureCatalogSeeded() = withContext(Dispatchers.IO) {
        if (catalogVerified) return@withContext
        storageMutex.withLock {
            ensureCatalogSeededLocked()
        }
    }

    /**
     * Must be invoked ONLY while the caller already holds [storageMutex] (avoids non-reentrant
     * coroutine Mutex deadlocks during import or custom-food creation).
     */
    suspend fun ensureCatalogSeededLocked() {
        if (catalogVerified) return
        val deprecatedCodes = TurkishFoodSeedCatalog.DEPRECATED_CODE_REDIRECTS.keys.toList()
        val catalogSeedCount = nutraDao.countCatalogSeedFoods()
        val legacySeeds = nutraDao.getLegacySeedFoods()
        val minCatalogVersion = nutraDao.getMinSeedCatalogVersion() ?: 0
        val hasDeprecatedCodes = deprecatedCodes.isNotEmpty() &&
            nutraDao.countFoodsByCatalogCodes(deprecatedCodes) > 0
        val needsCatalogUpgrade = catalogSeedCount < TurkishFoodSeedCatalog.EXPECTED_CATALOG_SIZE ||
            legacySeeds.isNotEmpty() ||
            minCatalogVersion < TurkishFoodSeedCatalog.CURRENT_CATALOG_VERSION ||
            hasDeprecatedCodes

        if (needsCatalogUpgrade) {
            try {
                val catalogEntities = TurkishFoodSeedCatalog.toEntities(appContext)
                database.withTransaction {
                    val currentLegacySeeds = nutraDao.getLegacySeedFoods()
                    val existingCatalogByCode = nutraDao.getCatalogSeedFoods()
                        .mapNotNull { entity -> entity.catalogCode?.let { it to entity } }
                        .toMap()

                    if (currentLegacySeeds.isEmpty() && existingCatalogByCode.isEmpty()) {
                        nutraDao.insertFoods(catalogEntities)
                    } else {
                        val legacyFavNormNames = HashSet<String>()
                        val legacyFavCodes = HashSet<String>()
                        for (legacy in currentLegacySeeds) {
                            if (legacy.isFavorite) {
                                val norm = TurkishTextNormalizer.normalize(legacy.name)
                                legacyFavNormNames.add(norm)
                                TurkishFoodSeedCatalog.LEGACY_NAME_TO_CATALOG_CODE[norm]?.let {
                                    legacyFavCodes.add(it)
                                }
                            }
                        }
                        val preserveLegacyFavs = currentLegacySeeds.isNotEmpty()
                        val deprecatedFavTargets = HashSet<String>()
                        for ((oldCode, newCode) in TurkishFoodSeedCatalog.DEPRECATED_CODE_REDIRECTS) {
                            if (existingCatalogByCode[oldCode]?.isFavorite == true) {
                                deprecatedFavTargets.add(newCode)
                            }
                        }
                        val missingEntities = ArrayList<FoodItemEntity>()
                        val updatedEntities = ArrayList<FoodItemEntity>()
                        for (candidate in catalogEntities) {
                            val code = candidate.catalogCode ?: continue
                            val existing = existingCatalogByCode[code]
                            if (existing != null) {
                                val mergedFav = existing.isFavorite || code in deprecatedFavTargets
                                if (existing.catalogVersion < candidate.catalogVersion ||
                                    !existing.allergenVerified ||
                                    mergedFav != existing.isFavorite
                                ) {
                                    updatedEntities.add(
                                        candidate.copy(
                                            id = existing.id,
                                            isFavorite = mergedFav,
                                        ),
                                    )
                                }
                            } else if (preserveLegacyFavs || code in deprecatedFavTargets) {
                                val normName = TurkishTextNormalizer.normalize(candidate.name)
                                val wasFav = code in deprecatedFavTargets ||
                                    code in legacyFavCodes ||
                                    normName in legacyFavNormNames
                                missingEntities.add(candidate.copy(isFavorite = wasFav))
                            } else {
                                missingEntities.add(candidate)
                            }
                        }
                        if (updatedEntities.isNotEmpty()) {
                            nutraDao.updateFoods(updatedEntities)
                        }
                        if (missingEntities.isNotEmpty()) {
                            nutraDao.insertFoods(missingEntities)
                        }

                        val updatedCatalog = nutraDao.getCatalogSeedFoods()
                        val updatedByCode = updatedCatalog
                            .mapNotNull { e -> e.catalogCode?.let { it to e } }
                            .toMap()

                        val deletedDeprecatedCodes = ArrayList<String>()
                        for ((oldCode, newCode) in TurkishFoodSeedCatalog.DEPRECATED_CODE_REDIRECTS) {
                            val oldEntity = existingCatalogByCode[oldCode] ?: continue
                            val targetEntity = updatedByCode[newCode] ?: continue
                            nutraDao.remapMealLogFoodId(oldEntity.id, targetEntity.id)
                            nutraDao.remapFoodFeedbackFoodId(oldEntity.id, targetEntity.id)
                            mergeFeedbackKey(oldCode, newCode, targetEntity)
                            deletedDeprecatedCodes.add(oldCode)
                        }
                        if (deletedDeprecatedCodes.isNotEmpty()) {
                            nutraDao.deleteFoodsByCatalogCodes(deletedDeprecatedCodes)
                        }

                        if (currentLegacySeeds.isNotEmpty()) {
                            val idByCode = updatedByCode.mapValues { it.value.id }
                            val idByNormName = updatedCatalog
                                .associate { TurkishTextNormalizer.normalize(it.name) to it.id }

                            for (legacy in currentLegacySeeds) {
                                val legacyNorm = TurkishTextNormalizer.normalize(legacy.name)
                                val targetCode = TurkishFoodSeedCatalog.LEGACY_NAME_TO_CATALOG_CODE[legacyNorm]
                                val targetId = targetCode?.let { idByCode[it] } ?: idByNormName[legacyNorm]
                                nutraDao.remapMealLogFoodId(legacy.id, targetId)
                                nutraDao.remapFoodFeedbackFoodId(legacy.id, targetId)
                            }
                            nutraDao.deleteLegacySeedFoods()
                        }
                    }
                }
            } finally {
                TurkishFoodSeedCatalog.releaseCache()
            }
        }
        catalogVerified = true
    }

    private suspend fun mergeFeedbackKey(
        oldKey: String,
        newKey: String,
        targetEntity: FoodItemEntity,
    ) {
        val oldFb = nutraDao.findFoodFeedbackByKey(oldKey) ?: return
        val existingNew = nutraDao.findFoodFeedbackByKey(newKey)
        if (existingNew == null) {
            nutraDao.upsertFoodFeedback(
                oldFb.copy(
                    foodKey = newKey,
                    foodId = targetEntity.id,
                    foodName = targetEntity.name,
                ),
            )
        } else {
            val mergedStatus = when {
                oldFb.status == FoodFeedbackStatus.DISLIKED.name || existingNew.status == FoodFeedbackStatus.DISLIKED.name ->
                    FoodFeedbackStatus.DISLIKED.name
                oldFb.status == FoodFeedbackStatus.PINNED.name || existingNew.status == FoodFeedbackStatus.PINNED.name ->
                    FoodFeedbackStatus.PINNED.name
                else -> FoodFeedbackStatus.NEUTRAL.name
            }
            nutraDao.upsertFoodFeedback(
                FoodFeedbackEntity(
                    foodKey = newKey,
                    foodId = targetEntity.id,
                    foodName = targetEntity.name,
                    status = mergedStatus,
                    acceptedCount = existingNew.acceptedCount + oldFb.acceptedCount,
                    dismissedCount = existingNew.dismissedCount + oldFb.dismissedCount,
                    lastSuggestedMillis = maxOf(existingNew.lastSuggestedMillis, oldFb.lastSuggestedMillis),
                    lastAcceptedMillis = maxOf(existingNew.lastAcceptedMillis, oldFb.lastAcceptedMillis),
                    updatedAtMillis = maxOf(existingNew.updatedAtMillis, oldFb.updatedAtMillis),
                ),
            )
        }
        nutraDao.deleteFoodFeedbackByKey(oldKey)
    }
}
