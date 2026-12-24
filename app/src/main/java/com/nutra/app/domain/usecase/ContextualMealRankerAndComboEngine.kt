package com.nutra.app.domain.usecase

import com.nutra.app.core.common.NutraFormatters
import com.nutra.app.domain.intelligence.FoodCulinaryClassifier
import com.nutra.app.domain.model.ComboFoodEntry
import com.nutra.app.domain.model.DietaryProfile
import com.nutra.app.domain.model.FoodCategory
import com.nutra.app.domain.model.FoodFeedbackRecord
import com.nutra.app.domain.model.FoodItem
import com.nutra.app.domain.model.MealLogItem
import com.nutra.app.domain.model.MealType
import com.nutra.app.domain.model.SmartComboSuggestion
import java.text.Collator
import java.util.Locale
import javax.inject.Inject
import kotlin.math.exp
import kotlin.math.ln

private data class ScoredFood(
    val food: FoodItem,
    val score: Double,
)

private class HistoricalBasketGroup(
    val sampleBasket: List<MealLogItem>,
    var count: Int,
    var latestTimestamp: Long,
)

/**
 * Pre-aggregated historical usage statistics for a specific [MealType],
 * allowing repeated search and category filtering without re-scanning historical logs.
 */
data class MealUsageStats(
    val mealSpecificCounts: Map<Long, Int>,
    val mealSpecificLatestTime: Map<Long, Long>,
    val globalCounts: Map<Long, Int>,
    val maxTimestamp: Long,
)

class ContextualMealRankerAndComboEngine @Inject constructor(
    private val classifier: FoodCulinaryClassifier,
) {
    constructor() : this(FoodCulinaryClassifier())

    fun prepareMealUsageStats(
        historicalLogs: List<MealLogItem>,
        mealType: MealType,
    ): MealUsageStats {
        val mealSpecificCounts = HashMap<Long, Int>()
        val mealSpecificLatestTime = HashMap<Long, Long>()
        val globalCounts = HashMap<Long, Int>()
        var maxTimestamp = 1L

        for (log in historicalLogs) {
            val fid = log.foodId ?: continue
            globalCounts[fid] = (globalCounts[fid] ?: 0) + 1
            if (log.mealType == mealType) {
                mealSpecificCounts[fid] = (mealSpecificCounts[fid] ?: 0) + 1
                val prevLatest = mealSpecificLatestTime[fid] ?: 0L
                if (log.timestampMillis > prevLatest) {
                    mealSpecificLatestTime[fid] = log.timestampMillis
                    if (log.timestampMillis > maxTimestamp) {
                        maxTimestamp = log.timestampMillis
                    }
                }
            }
        }
        return MealUsageStats(
            mealSpecificCounts = mealSpecificCounts,
            mealSpecificLatestTime = mealSpecificLatestTime,
            globalCounts = globalCounts,
            maxTimestamp = maxTimestamp,
        )
    }

    /**
     * Ranks foods specifically for the active [mealType] using pre-aggregated [MealUsageStats], prioritizing:
     * 1. Recent & frequent items logged in this specific [mealType]
     * 2. User favorites & custom foods
     * 3. Natural meal affinity ([FoodItem.preferredMealTypes])
     * 4. Overall usage frequency
     */
    fun rankFoodsWithStats(
        allFoods: List<FoodItem>,
        stats: MealUsageStats,
        mealType: MealType,
        query: String,
        selectedCategory: FoodCategory,
    ): List<FoodItem> {
        val trimmedQuery = query.trim()
        val isDigitsBarcodeQuery = trimmedQuery.length in 8..14 && trimmedQuery.all(Char::isDigit)
        val normQuery = if (trimmedQuery.isEmpty()) "" else TurkishTextNormalizer.normalize(trimmedQuery)
        val queryTokens = if (normQuery.isEmpty()) emptyList() else TurkishTextNormalizer.tokenizeNormalized(normQuery)
        val mealSpecificCounts = stats.mealSpecificCounts
        val mealSpecificLatestTime = stats.mealSpecificLatestTime
        val globalCounts = stats.globalCounts
        val maxTimestamp = stats.maxTimestamp
        val hasMaxTimestamp = maxTimestamp > 0L

        val scored = ArrayList<ScoredFood>(if (queryTokens.isEmpty()) allFoods.size else (allFoods.size / 4).coerceAtLeast(16))
        for (i in allFoods.indices) {
            val food = allFoods[i]
            val categoryMatch = selectedCategory == FoodCategory.ALL ||
                (selectedCategory == FoodCategory.CUSTOM && food.isCustom) ||
                food.category == selectedCategory
            if (!categoryMatch) continue

            val exactBarcodeHit = isDigitsBarcodeQuery && food.barcode == trimmedQuery
            var searchMatchBonus = 0.0
            if (queryTokens.isNotEmpty() && !exactBarcodeHit) {
                val normSearch = food.normalizedSearchText.ifBlank {
                    TurkishTextNormalizer.normalize(
                        buildString(96) {
                            append(food.name)
                            if (!food.brand.isNullOrBlank()) {
                                append(' ')
                                append(food.brand)
                            }
                            if (food.subtitle.isNotBlank()) {
                                append(' ')
                                append(food.subtitle)
                            }
                            if (!food.barcode.isNullOrBlank()) {
                                append(' ')
                                append(food.barcode)
                            }
                        },
                    )
                }
                val searchTokens = TurkishTextNormalizer.tokenizeNormalized(normSearch)
                var totalMatchScore = 0.0
                var allMatched = true
                for (tIdx in queryTokens.indices) {
                    val mScore = TurkishTextNormalizer.tokenMatchScore(normSearch, searchTokens, queryTokens[tIdx])
                    if (mScore <= 0.0) {
                        allMatched = false
                        break
                    }
                    totalMatchScore += mScore
                }
                if (!allMatched) continue
                searchMatchBonus = (totalMatchScore / queryTokens.size.toDouble()) * 32.0
            }

            val mealFreq = mealSpecificCounts[food.id] ?: 0
            val globalFreq = globalCounts[food.id] ?: 0
            val latestTs = mealSpecificLatestTime[food.id] ?: 0L
            val recencyRatio = if (latestTs > 0L && hasMaxTimestamp) {
                val ageDays = (maxTimestamp - latestTs).coerceAtLeast(0L) / 86_400_000.0
                exp(-LN_2 * ageDays / RECENCY_HALF_LIFE_DAYS)
            } else {
                0.0
            }

            var score = 0.0
            // Logarithmic cap prevents one staple logged 200x from burying exact/better search matches
            score += ln(1.0 + mealFreq) * 28.0
            score += recencyRatio * 18.0
            score += ln(1.0 + globalFreq) * 6.0
            if (food.isFavorite) score += 22.0
            if (food.preferredMealTypes.contains(mealType)) score += 14.0
            if (exactBarcodeHit) {
                score += 120.0
            } else if (normQuery.isNotEmpty()) {
                val normName = food.normalizedName.ifBlank {
                    TurkishTextNormalizer.normalize(food.name)
                }
                val nameTokens = TurkishTextNormalizer.tokenizeNormalized(normName)
                var nameMatchSum = 0.0
                var allInName = true
                for (tIdx in queryTokens.indices) {
                    val ns = TurkishTextNormalizer.tokenMatchScore(normName, nameTokens, queryTokens[tIdx])
                    if (ns <= 0.0) allInName = false else nameMatchSum += ns
                }
                score += searchMatchBonus
                when {
                    normName == normQuery -> score += 65.0
                    normName.startsWith(normQuery) -> score += 40.0
                    allInName -> score += 20.0 + (nameMatchSum / queryTokens.size) * 14.0
                }
                if (food.brand == null && !food.isCustom) {
                    score += 4.0
                }
            }
            scored.add(ScoredFood(food, score))
        }

        val trCollator = TR_COLLATOR
        scored.sortWith { a, b ->
            val cmp = b.score.compareTo(a.score)
            if (cmp != 0) cmp else trCollator.compare(a.food.name, b.food.name)
        }
        val result = ArrayList<FoodItem>(scored.size)
        for (i in scored.indices) {
            result.add(scored[i].food)
        }
        return result
    }

    /**
     * Mines co-occurrence patterns from the user's historical meal baskets and current meal items
     * to suggest frequently paired foods that can be logged together in a single tap.
     */
    fun buildSmartComboSuggestions(
        mealType: MealType,
        currentDateMealItems: List<MealLogItem>,
        historicalLogs: List<MealLogItem>,
        catalogFoods: List<FoodItem>,
        dietaryProfile: DietaryProfile = DietaryProfile(),
        feedbackByKey: Map<String, FoodFeedbackRecord> = emptyMap(),
    ): List<SmartComboSuggestion> {
        val normCache = HashMap<String, String>(64)
        fun cachedNorm(text: String): String =
            normCache.getOrPut(text) { TurkishTextNormalizer.normalize(text) }

        val classifiedCatalog = classifier.classifyCatalog(catalogFoods)
        val eligibilityMatcher = classifier.prepareEligibilityMatcher(dietaryProfile, feedbackByKey)
        val classifiedById = HashMap<Long, com.nutra.app.domain.intelligence.ClassifiedFood>(classifiedCatalog.size)
        val classifiedByNormName = HashMap<String, com.nutra.app.domain.intelligence.ClassifiedFood>(classifiedCatalog.size)
        val eligibleCatalog = ArrayList<FoodItem>(classifiedCatalog.size)
        for (cf in classifiedCatalog) {
            if (cf.food.id > 0L) classifiedById[cf.food.id] = cf
            val nName = cf.food.normalizedName.ifBlank { cachedNorm(cf.food.name) }
            classifiedByNormName.putIfAbsent(nName, cf)
            if (eligibilityMatcher.isEligible(cf, requireReadyToEat = true, forAutomaticRecommendation = true)) {
                eligibleCatalog.add(cf.food)
            }
        }

        fun isHistoricalItemEligible(log: MealLogItem): Boolean {
            val matched = log.foodId?.let { classifiedById[it] }
                ?: classifiedByNormName[cachedNorm(log.foodName)]
            if (matched != null) {
                return eligibilityMatcher.isEligible(
                    classified = matched,
                    requireReadyToEat = false,
                    forAutomaticRecommendation = true,
                )
            }
            // Unknown/deleted custom item: do not recommend when strict dietary/allergen rules are active
            val hasStrictRules = dietaryProfile.excludedAllergens.isNotEmpty() ||
                dietaryProfile.dietStyle != com.nutra.app.domain.model.DietStyle.STANDARD ||
                dietaryProfile.excludedKeywords.isNotEmpty()
            return !hasStrictRules
        }

        val currentFoodNames = HashSet<String>(currentDateMealItems.size.coerceAtLeast(4))
        for (i in currentDateMealItems.indices) {
            val item = currentDateMealItems[i]
            if (item.mealType == mealType) {
                currentFoodNames.add(cachedNorm(item.foodName))
            }
        }

        val suggestions = ArrayList<SmartComboSuggestion>(2)

        // 1. Mine historical baskets for this MealType grouped by dateIso
        val basketsByDate = LinkedHashMap<String, MutableList<MealLogItem>>()
        for (i in historicalLogs.indices) {
            val log = historicalLogs[i]
            if (log.mealType == mealType && isHistoricalItemEligible(log)) {
                basketsByDate.getOrPut(log.dateIso) { ArrayList(4) }.add(log)
            }
        }

        if (basketsByDate.isNotEmpty()) {
            val signatureMap = LinkedHashMap<String, HistoricalBasketGroup>()
            val seenNorms = HashSet<String>(8)
            val keyBuilder = StringBuilder(64)

            for (basket in basketsByDate.values) {
                if (basket.size < 2) continue
                seenNorms.clear()
                val distinctItems = ArrayList<MealLogItem>(basket.size)
                var basketMaxTs = Long.MIN_VALUE
                for (i in basket.indices) {
                    val item = basket[i]
                    if (seenNorms.add(cachedNorm(item.foodName))) {
                        distinctItems.add(item)
                        if (item.timestampMillis > basketMaxTs) {
                            basketMaxTs = item.timestampMillis
                        }
                    }
                }
                if (distinctItems.size >= 2) {
                    distinctItems.sortBy { it.foodName }
                    keyBuilder.setLength(0)
                    for (i in distinctItems.indices) {
                        if (i > 0) keyBuilder.append('|')
                        keyBuilder.append(cachedNorm(distinctItems[i].foodName))
                    }
                    val key = keyBuilder.toString()
                    val existing = signatureMap[key]
                    if (existing == null) {
                        signatureMap[key] = HistoricalBasketGroup(
                            sampleBasket = distinctItems,
                            count = 1,
                            latestTimestamp = basketMaxTs,
                        )
                    } else {
                        existing.count++
                        if (basketMaxTs > existing.latestTimestamp) {
                            existing.latestTimestamp = basketMaxTs
                        }
                    }
                    // Also mine frequent 2-item and 3-item subsets so varying baskets still surface core pairs
                    if (distinctItems.size >= 3) {
                        val subsetCap = distinctItems.size.coerceAtMost(6)
                        for (a in 0 until subsetCap) {
                            for (b in a + 1 until subsetCap) {
                                val pairList = listOf(distinctItems[a], distinctItems[b])
                                val pKey = "${cachedNorm(pairList[0].foodName)}|${cachedNorm(pairList[1].foodName)}"
                                val pExisting = signatureMap[pKey]
                                if (pExisting == null) {
                                    signatureMap[pKey] = HistoricalBasketGroup(pairList, 1, basketMaxTs)
                                } else {
                                    pExisting.count++
                                    if (basketMaxTs > pExisting.latestTimestamp) pExisting.latestTimestamp = basketMaxTs
                                }
                            }
                        }
                    }
                }
            }

            val topHistoricalBaskets = ArrayList(signatureMap.values)
            topHistoricalBaskets.sortWith { a, b ->
                val countCmp = b.count.compareTo(a.count)
                if (countCmp != 0) {
                    countCmp
                } else {
                    val sizeCmp = b.sampleBasket.size.compareTo(a.sampleBasket.size)
                    if (sizeCmp != 0) sizeCmp else b.latestTimestamp.compareTo(a.latestTimestamp)
                }
            }

            val addedSignatures = HashSet<String>(4)
            for (group in topHistoricalBaskets) {
                if (suggestions.size >= 2) break
                val sampleBasket = group.sampleBasket
                val missingItems = ArrayList<MealLogItem>(sampleBasket.size)
                for (i in sampleBasket.indices) {
                    val item = sampleBasket[i]
                    if (cachedNorm(item.foodName) !in currentFoodNames) {
                        missingItems.add(item)
                    }
                }
                if (missingItems.size >= 2) {
                    val missSig = missingItems.map { cachedNorm(it.foodName) }.sorted().joinToString("|")
                    if (!addedSignatures.add(missSig)) continue
                    val count = group.count
                    val title = missingItems.take(3).joinToString(" + ") { shortComboFoodName(it.foodName) }
                    val mealTitle = if (mealType == MealType.SNACK) "Ara öğünde" else "${mealType.title} öğününde"
                    val subtitle = if (count >= 2) {
                        "$mealTitle $count kez birlikte tükettin"
                    } else {
                        "Son ${NutraFormatters.lowercaseTr(mealType.title)} kaydından hızlı kombin"
                    }
                    suggestions.add(
                        SmartComboSuggestion(
                            id = "hist_${mealType.name}_${missSig.hashCode().toUInt().toString(16)}",
                            title = title,
                            subtitle = subtitle,
                            items = missingItems.map { log ->
                                ComboFoodEntry(
                                    foodId = log.foodId,
                                    foodName = log.foodName,
                                    unitLabel = log.unitLabel,
                                    multiplier = log.multiplier,
                                    totalGrams = log.totalGrams,
                                    calories = log.calories,
                                    proteinGrams = log.proteinGrams,
                                    carbsGrams = log.carbsGrams,
                                    fatGrams = log.fatGrams,
                                    baseUnit = log.baseUnit,
                                )
                            },
                            coOccurrenceCount = count,
                        ),
                    )
                }
            }
        }

        if (suggestions.size >= 2) return suggestions.take(2)

        // 2. Contextual Companion Pairing (prefer exact normalized name matches over substring matches)
        val blueprintSpecs = BLUEPRINTS_BY_MEAL[mealType].orEmpty()

        val keywordsNeeded = HashSet<String>(8)
        for (spec in blueprintSpecs) keywordsNeeded.addAll(spec.third)
        val exactMatchedByKeyword = HashMap<String, FoodItem>(keywordsNeeded.size)
        val partialMatchedByKeyword = HashMap<String, FoodItem>(keywordsNeeded.size)
        for (i in eligibleCatalog.indices) {
            if (exactMatchedByKeyword.size == keywordsNeeded.size) break
            val food = eligibleCatalog[i]
            val normName = food.normalizedName.ifBlank { cachedNorm(food.name) }
            for (kw in keywordsNeeded) {
                if (!exactMatchedByKeyword.containsKey(kw)) {
                    if (normName == kw) {
                        exactMatchedByKeyword[kw] = food
                    } else if (!partialMatchedByKeyword.containsKey(kw) && normName.contains(kw)) {
                        partialMatchedByKeyword[kw] = food
                    }
                }
            }
        }

        for ((idx, blueprint) in blueprintSpecs.withIndex()) {
            if (suggestions.size >= 2) break
            val validFoods = blueprint.third.mapNotNull { kw ->
                val food = exactMatchedByKeyword[kw] ?: partialMatchedByKeyword[kw] ?: return@mapNotNull null
                val normName = food.normalizedName.ifBlank { cachedNorm(food.name) }
                if (normName in currentFoodNames) null else food
            }
            if (validFoods.size >= 2) {
                val comboEntries = validFoods.map { food ->
                    val grams = food.defaultUnitGrams
                    ComboFoodEntry(
                        foodId = food.id,
                        foodName = food.name,
                        unitLabel = food.defaultUnitLabel,
                        multiplier = 1f,
                        totalGrams = grams,
                        calories = food.caloriesForGrams(grams),
                        proteinGrams = food.proteinForGrams(grams),
                        carbsGrams = food.carbsForGrams(grams),
                        fatGrams = food.fatForGrams(grams),
                        baseUnit = food.displayUnitSuffix,
                    )
                }
                val alreadySuggestedSameTitle = suggestions.any { it.title == blueprint.first }
                if (!alreadySuggestedSameTitle) {
                    suggestions.add(
                        SmartComboSuggestion(
                            id = "curated_${mealType.name}_$idx",
                            title = blueprint.first,
                            subtitle = blueprint.second,
                            items = comboEntries,
                            coOccurrenceCount = 1,
                        ),
                    )
                }
            }
        }

        return suggestions.take(2)
    }

    private fun shortComboFoodName(name: String): String {
        val cleaned = name
            .replace(" (Derisiz, Izgara)", "")
            .replace(" (Derisiz, Haşlama)", "")
            .replace(" (Haşlama, Derisiz)", "")
            .replace(" (Pişmiş)", "")
            .replace(" (Orta)", "")
            .substringBefore(",")
            .trim()
        return if (cleaned.length <= 22) cleaned else cleaned.take(20).trimEnd() + "…"
    }

    private companion object {
        val TR_COLLATOR: Collator = Collator.getInstance(Locale.forLanguageTag("tr-TR")).apply {
            strength = Collator.PRIMARY
        }
        val LN_2 = ln(2.0)
        const val RECENCY_HALF_LIFE_DAYS = 14.0
        val BLUEPRINTS_BY_MEAL: Map<MealType, List<Triple<String, String, List<String>>>> = mapOf(
            MealType.BREAKFAST to listOf(
                Triple(
                    "Klasik Dengeli Kahvaltı Kombini",
                    "Birlikte sık tüketilen yüksek proteinli kahvaltı üçlüsü",
                    listOf("haslanmis yumurta", "ezine peyniri", "tam bugday ekmegi"),
                ),
                Triple(
                    "Yulaf & Yoğurt Enerji Kasesi",
                    "Pratik sabah kombinasyonu",
                    listOf("yulaf ezmesi", "suzme yogurt burdur", "ceviz"),
                ),
                Triple(
                    "Bitkisel Kahvaltı Tabağı",
                    "Hayvansal ürün içermeyen dengeli sabah ikilisi",
                    listOf("yulaf ezmesi", "muz", "badem"),
                ),
            ),
            MealType.LUNCH to listOf(
                Triple(
                    "Izgara Tavuk & Bulgur Menü",
                    "Öğle öğününde sıkça beraber tercih edilen dengeli tabak",
                    listOf("tavuk gogus derisiz izgara", "bulgur pilavi", "ayran"),
                ),
                Triple(
                    "Mercimek Çorbası & Çoban Salata",
                    "Hafif ve doyurucu öğle ikilisi",
                    listOf("mercimek corbasi", "coban salatasi"),
                ),
                Triple(
                    "Zeytinyağlı Baklagil & Salata",
                    "Lif açısından zengin bitkisel öğle tabağı",
                    listOf("kuru fasulye etsiz", "coban salatasi"),
                ),
            ),
            MealType.DINNER to listOf(
                Triple(
                    "Izgara Köfte & Salata Menü",
                    "Akşam öğününde sıkça birlikte tüketilen klasik kombin",
                    listOf("izgara kofte", "coban salatasi", "ayran"),
                ),
                Triple(
                    "Ev Yemeği & Yoğurt Kombini",
                    "Dengeli akşam yemeği üçlüsü",
                    listOf("kuru fasulye etli", "pirinc pilavi sivi yagli", "yogurt tam yagli"),
                ),
                Triple(
                    "Izgara Somon & Salata",
                    "Omega-3 açısından zengin hafif akşam tabağı",
                    listOf("somon baligi pismis", "coban salatasi"),
                ),
                Triple(
                    "Nohut & Pilav Ev Menüsü",
                    "Doyurucu bitkisel akşam kombinasyonu",
                    listOf("nohut yemegi etsiz", "pirinc pilavi sivi yagli"),
                ),
            ),
            MealType.SNACK to listOf(
                Triple(
                    "Elma & Badem Ara Öğünü",
                    "Kan şekerini dengeleyen sık tüketilen ikili",
                    listOf("elma", "badem"),
                ),
                Triple(
                    "Muz & Kefir Ara Öğünü",
                    "Pratik ve ferah ara öğün ikilisi",
                    listOf("muz", "kefir"),
                ),
                Triple(
                    "Muz & Ceviz Ara Öğünü",
                    "Bitkisel ve pratik enerji ikilisi",
                    listOf("muz", "ceviz"),
                ),
            ),
        )
    }
}
