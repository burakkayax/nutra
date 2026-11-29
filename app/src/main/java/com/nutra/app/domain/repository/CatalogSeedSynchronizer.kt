package com.nutra.app.domain.repository

import android.content.Context
import androidx.room.withTransaction
import com.nutra.app.core.database.FoodItemEntity
import com.nutra.app.core.database.NutraDao
import com.nutra.app.core.database.NutraDatabase
import com.nutra.app.core.database.TurkishFoodSeedCatalog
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
) {
    private val seedMutex = Mutex()

    @Volatile
    private var catalogVerified = false

    suspend fun ensureCatalogSeeded() = withContext(Dispatchers.IO) {
        if (catalogVerified) return@withContext
        seedMutex.withLock {
            if (!catalogVerified) {
                val catalogSeedCount = nutraDao.countCatalogSeedFoods()
                val legacySeeds = nutraDao.getLegacySeedFoods()
                val minCatalogVersion = nutraDao.getMinSeedCatalogVersion() ?: 0
                val needsCatalogUpgrade = catalogSeedCount < TurkishFoodSeedCatalog.EXPECTED_CATALOG_SIZE ||
                    legacySeeds.isNotEmpty() ||
                    minCatalogVersion < TurkishFoodSeedCatalog.CURRENT_CATALOG_VERSION

                if (needsCatalogUpgrade) {
                    try {
                        val catalogEntities = TurkishFoodSeedCatalog.toEntities(appContext)
                        database.withTransaction {
                            val existingCatalogByCode = nutraDao.getCatalogSeedFoods()
                                .mapNotNull { entity -> entity.catalogCode?.let { it to entity } }
                                .toMap()

                            if (legacySeeds.isEmpty() && existingCatalogByCode.isEmpty()) {
                                nutraDao.insertFoods(catalogEntities)
                            } else {
                                val legacyFavNormNames = HashSet<String>()
                                val legacyFavCodes = HashSet<String>()
                                for (legacy in legacySeeds) {
                                    if (legacy.isFavorite) {
                                        val norm = TurkishTextNormalizer.normalize(legacy.name)
                                        legacyFavNormNames.add(norm)
                                        TurkishFoodSeedCatalog.LEGACY_NAME_TO_CATALOG_CODE[norm]?.let {
                                            legacyFavCodes.add(it)
                                        }
                                    }
                                }
                                val preserveLegacyFavs = legacySeeds.isNotEmpty()
                                val missingEntities = ArrayList<FoodItemEntity>()
                                val updatedEntities = ArrayList<FoodItemEntity>()
                                for (candidate in catalogEntities) {
                                    val code = candidate.catalogCode ?: continue
                                    val existing = existingCatalogByCode[code]
                                    if (existing != null) {
                                        if (existing.catalogVersion < candidate.catalogVersion || !existing.allergenVerified) {
                                            updatedEntities.add(
                                                candidate.copy(
                                                    id = existing.id,
                                                    isFavorite = existing.isFavorite,
                                                ),
                                            )
                                        }
                                    } else if (preserveLegacyFavs) {
                                        val normName = TurkishTextNormalizer.normalize(candidate.name)
                                        val wasFav = code in legacyFavCodes || normName in legacyFavNormNames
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
                                if (legacySeeds.isNotEmpty()) {
                                    val updatedCatalog = nutraDao.getCatalogSeedFoods()
                                    val idByCode = updatedCatalog
                                        .mapNotNull { e -> e.catalogCode?.let { it to e.id } }
                                        .toMap()
                                    val idByNormName = updatedCatalog
                                        .associate { TurkishTextNormalizer.normalize(it.name) to it.id }

                                    for (legacy in legacySeeds) {
                                        val legacyNorm = TurkishTextNormalizer.normalize(legacy.name)
                                        val targetCode = TurkishFoodSeedCatalog.LEGACY_NAME_TO_CATALOG_CODE[legacyNorm]
                                        val targetId = targetCode?.let { idByCode[it] } ?: idByNormName[legacyNorm]
                                        nutraDao.remapMealLogFoodId(legacy.id, targetId)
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
        }
    }
}
