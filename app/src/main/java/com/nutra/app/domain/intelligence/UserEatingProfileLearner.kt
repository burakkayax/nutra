package com.nutra.app.domain.intelligence

import com.nutra.app.core.common.NutraFormatters
import com.nutra.app.domain.micronutrient.MicronutrientReferencePolicy
import com.nutra.app.domain.model.FoodFeedbackRecord
import com.nutra.app.domain.model.FoodFeedbackStatus
import com.nutra.app.domain.model.MealLogItem
import com.nutra.app.domain.model.MealType
import com.nutra.app.domain.model.SupplementLogEntry
import com.nutra.app.domain.model.UserProfile
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import javax.inject.Inject
import kotlinx.collections.immutable.toImmutableList
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Learns the user's evolving nutrition habits, meal-time preferences, usual portions,
 * cuisine affinity, food co-occurrences, and missing-data-safe micronutrient trends.
 *
 * Cold-start guarantee: when logged history is sparse (< 3 days), returns [HabitMaturity.NONE]
 * with neutral priors so the engine never pretends to have learned personal habits.
 */
class UserEatingProfileLearner @Inject constructor(
    private val referencePolicy: MicronutrientReferencePolicy,
) {
    constructor() : this(MicronutrientReferencePolicy())

    companion object {
        private const val DECAY_HALF_LIFE_DAYS = 21.0
        private const val MIN_MICRONUTRIENT_COVERAGE = 0.60f
        private const val MIN_MICRONUTRIENT_DAYS = 2
        private val DEFAULT_MEAL_SHARES = mapOf(
            MealType.BREAKFAST to 0.25f,
            MealType.LUNCH to 0.33f,
            MealType.DINNER to 0.32f,
            MealType.SNACK to 0.10f,
        )
    }

    private data class ParsedLog(
        val log: MealLogItem,
        val date: LocalDate,
    )

    fun learn(
        profile: UserProfile,
        classifiedCatalog: List<ClassifiedFood>,
        historicalLogs: List<MealLogItem>,
        feedbackRecords: List<FoodFeedbackRecord>,
        today: LocalDate = LocalDate.now(),
        recentSupplementLogs: List<SupplementLogEntry> = emptyList(),
    ): UserEatingProfile {
        val byFoodId = HashMap<Long, ClassifiedFood>(classifiedCatalog.size)
        for (cf in classifiedCatalog) {
            if (cf.food.id > 0L) byFoodId[cf.food.id] = cf
        }
        val feedbackByKey = feedbackRecords.associateBy { it.foodKey }

        val validLogs = ArrayList<ParsedLog>(historicalLogs.size.coerceAtMost(512))
        val distinctDates = HashSet<String>(64)
        for (log in historicalLogs) {
            val d = runCatching { LocalDate.parse(log.dateIso) }.getOrNull() ?: continue
            if (!d.isAfter(today) && ChronoUnit.DAYS.between(d, today) <= 90L) {
                validLogs.add(ParsedLog(log, d))
                distinctDates.add(log.dateIso)
            }
        }
        val loggedDaysCount = distinctDates.size

        val maturity = when {
            loggedDaysCount < 3 -> HabitMaturity.NONE
            loggedDaysCount < 10 -> HabitMaturity.EARLY
            else -> HabitMaturity.ESTABLISHED
        }

        val foodWeightedCounts = HashMap<Long, Double>()
        val mealFoodWeightedCounts = MealType.entries.associateWith { HashMap<Long, Double>() }
        val gramsHistoryByFoodId = HashMap<Long, MutableList<Float>>()
        val recent24h = HashSet<Long>()
        val recent48h = HashSet<Long>()

        var homeCookedWeight = 0.0
        var totalMainDishWeight = 0.0

        val mealCalTotals = DoubleArray(MealType.entries.size)
        var totalTrackedCal = 0.0

        val basketItemsByDateMeal = HashMap<String, MutableList<Long>>()
        val basketDateByKey = HashMap<String, LocalDate>()

        val lambda = ln(2.0) / DECAY_HALF_LIFE_DAYS
        val yesterday = today.minusDays(1)
        val twoDaysAgo = today.minusDays(2)

        for (parsed in validLogs) {
            val log = parsed.log
            val d = parsed.date
            val ageDays = ChronoUnit.DAYS.between(d, today).coerceAtLeast(0L).toDouble()
            val decayWeight = exp(-lambda * ageDays)

            val safeCal = log.calories.coerceAtLeast(0)
            mealCalTotals[log.mealType.ordinal] += safeCal * decayWeight
            totalTrackedCal += safeCal * decayWeight

            val fid = log.foodId ?: continue
            foodWeightedCounts[fid] = (foodWeightedCounts[fid] ?: 0.0) + decayWeight
            val mealMap = mealFoodWeightedCounts.getValue(log.mealType)
            mealMap[fid] = (mealMap[fid] ?: 0.0) + decayWeight

            if (log.totalGrams > 0f && log.totalGrams.isFinite()) {
                gramsHistoryByFoodId.getOrPut(fid) { ArrayList(6) }.add(log.totalGrams)
            }

            if (!d.isBefore(yesterday)) recent24h.add(fid)
            if (!d.isBefore(twoDaysAgo)) recent48h.add(fid)

            val classified = byFoodId[fid]
            if (classified != null) {
                if (classified.role == MealRole.MAIN_PROTEIN ||
                    classified.role == MealRole.MAIN_COMPOSITE_DISH ||
                    classified.role == MealRole.SOUP ||
                    classified.role == MealRole.CARB_BASE
                ) {
                    totalMainDishWeight += decayWeight
                    if (classified.isTurkishHomeCooked) homeCookedWeight += decayWeight
                }
            }

            val basketKey = "${log.dateIso}|${log.mealType.name}"
            basketItemsByDateMeal.getOrPut(basketKey) { ArrayList(4) }.add(fid)
            basketDateByKey.putIfAbsent(basketKey, d)
        }

        // Incorporate explicit recommendation acceptance/pin/dismiss feedback with logarithmic cap & 30-day recency decay
        val nowMillis = today.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() + 86_400_000L
        val feedbackLambda = ln(2.0) / 30.0
        for (cf in classifiedCatalog) {
            val fb = feedbackByKey[cf.feedbackKey] ?: continue
            val fid = cf.food.id
            if (fid <= 0L) continue
            if (fb.acceptedCount > 0) {
                val daysSinceAccept = if (fb.lastAcceptedMillis > 0L) {
                    ((nowMillis - fb.lastAcceptedMillis).coerceAtLeast(0L) / 86_400_000.0).coerceAtLeast(0.0)
                } else {
                    0.0
                }
                val recencyDecay = exp(-feedbackLambda * daysSinceAccept)
                val cappedBoost = (ln(1.0 + fb.acceptedCount) * 0.85 * recencyDecay).coerceAtMost(2.5)
                foodWeightedCounts[fid] = (foodWeightedCounts[fid] ?: 0.0) + cappedBoost
            }
            if (fb.status == FoodFeedbackStatus.PINNED) {
                foodWeightedCounts[fid] = (foodWeightedCounts[fid] ?: 0.0) + 2.5
                val pinMeals = cf.food.preferredMealTypes.ifEmpty { MealType.entries.toSet() }
                for (meal in pinMeals) {
                    val mMap = mealFoodWeightedCounts.getValue(meal)
                    mMap[fid] = (mMap[fid] ?: 0.0) + 2.2
                }
            }
            if (fb.dismissedCount > 0 && fb.status != FoodFeedbackStatus.PINNED) {
                val penalty = (fb.dismissedCount.coerceAtMost(5)) * 0.35
                foodWeightedCounts[fid] = ((foodWeightedCounts[fid] ?: 0.0) - penalty).coerceAtLeast(0.0)
                for (meal in MealType.entries) {
                    val mMap = mealFoodWeightedCounts.getValue(meal)
                    if (mMap.containsKey(fid)) {
                        mMap[fid] = ((mMap[fid] ?: 0.0) - penalty * 0.7).coerceAtLeast(0.0)
                    }
                }
            }
        }

        // Normalize food affinities to [0..1]
        val maxGlobal = foodWeightedCounts.values.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0
        val foodAffinity = HashMap<Long, Float>(foodWeightedCounts.size)
        for ((fid, w) in foodWeightedCounts) {
            foodAffinity[fid] = (w / maxGlobal).toFloat().coerceIn(0f, 1f)
        }

        val normalizedMealAffinity = HashMap<MealType, Map<Long, Float>>(4)
        for ((meal, map) in mealFoodWeightedCounts) {
            val maxM = map.values.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0
            val mOut = HashMap<Long, Float>(map.size)
            for ((fid, w) in map) {
                mOut[fid] = (w / maxM).toFloat().coerceIn(0f, 1f)
            }
            normalizedMealAffinity[meal] = mOut
        }

        val usualGrams = HashMap<Long, Float>(gramsHistoryByFoodId.size)
        for ((fid, list) in gramsHistoryByFoodId) {
            // Avoid anchoring on a single outlier meal during cold-start
            if (list.size >= 2 || (maturity != HabitMaturity.NONE && list.isNotEmpty())) {
                list.sort()
                val mid = list.size / 2
                usualGrams[fid] = if (list.size % 2 == 1) list[mid] else (list[mid - 1] + list[mid]) / 2f
            }
        }

        // Shrink homeCookedAffinity smoothly toward neutral 0.50 when data is sparse
        val rawHomeAffinity = if (totalMainDishWeight > 0.1) (homeCookedWeight / totalMainDishWeight).toFloat() else 0.5f
        val shrinkage = when (maturity) {
            HabitMaturity.NONE -> 0f
            HabitMaturity.EARLY -> 0.45f
            HabitMaturity.ESTABLISHED -> 0.85f
        }
        val homeCookedAffinity = (0.5f * (1f - shrinkage) + rawHomeAffinity * shrinkage).coerceIn(0.15f, 0.95f)

        // Learned per-meal calorie shares blended with physiological defaults
        val mealShares = HashMap<MealType, Float>(4)
        for (meal in MealType.entries) {
            val defaultShare = DEFAULT_MEAL_SHARES.getValue(meal)
            val learnedShare = if (totalTrackedCal > 200.0) {
                (mealCalTotals[meal.ordinal] / totalTrackedCal).toFloat()
            } else {
                defaultShare
            }
            val shareBlend = if (maturity == HabitMaturity.ESTABLISHED) 0.55f else if (maturity == HabitMaturity.EARLY) 0.25f else 0f
            mealShares[meal] = (defaultShare * (1f - shareBlend) + learnedShare * shareBlend).coerceIn(0.08f, 0.48f)
        }
        val shareSum = mealShares.values.sum().coerceAtLeast(0.01f)
        for (meal in MealType.entries) {
            mealShares[meal] = mealShares.getValue(meal) / shareSum
        }

        // Build recency-decayed global AND per-MealType co-occurrence adjacency maps
        val pairWeights = HashMap<Pair<Long, Long>, Double>()
        val pairRawCounts = HashMap<Pair<Long, Long>, Int>()
        val mealPairWeights = MealType.entries.associateWith { HashMap<Pair<Long, Long>, Double>() }
        val mealPairRawCounts = MealType.entries.associateWith { HashMap<Pair<Long, Long>, Int>() }
        for ((basketKey, basket) in basketItemsByDateMeal) {
            val unique = basket.distinct()
            if (unique.size < 2) continue
            val bDate = basketDateByKey[basketKey] ?: today
            val ageDays = ChronoUnit.DAYS.between(bDate, today).coerceAtLeast(0L).toDouble()
            val decay = exp(-lambda * ageDays)
            val mealName = basketKey.substringAfter('|', "")
            val mealType = MealType.entries.firstOrNull { it.name == mealName }
            val mealWMap = mealType?.let { mealPairWeights.getValue(it) }
            val mealCMap = mealType?.let { mealPairRawCounts.getValue(it) }
            for (i in unique.indices) {
                for (j in i + 1 until unique.size) {
                    val a = minOf(unique[i], unique[j])
                    val b = maxOf(unique[i], unique[j])
                    val pair = a to b
                    pairWeights[pair] = (pairWeights[pair] ?: 0.0) + decay
                    pairRawCounts[pair] = (pairRawCounts[pair] ?: 0) + 1
                    if (mealWMap != null && mealCMap != null) {
                        mealWMap[pair] = (mealWMap[pair] ?: 0.0) + decay
                        mealCMap[pair] = (mealCMap[pair] ?: 0) + 1
                    }
                }
            }
        }
        val coOccurrence = HashMap<Long, MutableSet<Long>>()
        for ((pair, weight) in pairWeights.entries.sortedByDescending { it.value }) {
            val rawCount = pairRawCounts[pair] ?: 0
            if (weight >= 1.1 || rawCount >= 2) {
                coOccurrence.getOrPut(pair.first) { LinkedHashSet() }.add(pair.second)
                coOccurrence.getOrPut(pair.second) { LinkedHashSet() }.add(pair.first)
            }
        }
        val mealCoOccurrence = HashMap<MealType, Map<Long, List<Long>>>(4)
        for ((mealType, weights) in mealPairWeights) {
            val rawCounts = mealPairRawCounts.getValue(mealType)
            val rankedNeighbors = HashMap<Long, MutableList<Pair<Long, Double>>>()
            for ((pair, weight) in weights) {
                if (weight >= 1.1 || (rawCounts[pair] ?: 0) >= 2) {
                    rankedNeighbors.getOrPut(pair.first) { ArrayList() }.add(pair.second to weight)
                    rankedNeighbors.getOrPut(pair.second) { ArrayList() }.add(pair.first to weight)
                }
            }
            mealCoOccurrence[mealType] = rankedNeighbors.mapValues { (_, list) ->
                list.sortedWith(compareByDescending<Pair<Long, Double>> { it.second }.thenBy { it.first })
                    .map { it.first }
            }
        }

        // Missing-data-safe micronutrient evaluation over last 7 logged days (including supplements)
        val micronutrientSignals = evaluateRecentMicronutrients(
            profile = profile,
            byFoodId = byFoodId,
            validLogs = validLogs,
            recentSupplementLogs = recentSupplementLogs,
            today = today,
        )

        return UserEatingProfile(
            maturity = maturity,
            loggedDaysCount = loggedDaysCount,
            homeCookedAffinity = homeCookedAffinity,
            foodAffinityById = foodAffinity,
            mealFoodAffinity = normalizedMealAffinity,
            usualGramsByFoodId = usualGrams,
            recentlyEatenFoodIds24h = recent24h,
            recentlyEatenFoodIds48h = recent48h,
            mealCalorieShares = mealShares,
            coOccurrencePairs = coOccurrence,
            mealCoOccurrencePairs = mealCoOccurrence,
            micronutrientSignals = micronutrientSignals.toImmutableList(),
        )
    }

    /**
     * Aggregates micronutrient records from the past 7 days WITHOUT treating null values as zero.
     * Any micronutrient with < 60% caloric coverage or < 2 logged days is marked [NutrientSignalStatus.INSUFFICIENT_DATA].
     * Recent daily supplement logs are also credited so supplemented users aren't falsely flagged low.
     */
    private fun evaluateRecentMicronutrients(
        profile: UserProfile,
        byFoodId: Map<Long, ClassifiedFood>,
        validLogs: List<ParsedLog>,
        recentSupplementLogs: List<SupplementLogEntry>,
        today: LocalDate,
    ): List<MicronutrientSignal> {
        val windowStart = today.minusDays(6)
        val logsByDate = HashMap<String, MutableList<MealLogItem>>(8)
        val kcalByDate = HashMap<String, Int>(8)
        for (parsed in validLogs) {
            if (!parsed.date.isBefore(windowStart) && !parsed.date.isAfter(today)) {
                logsByDate.getOrPut(parsed.log.dateIso) { ArrayList() }.add(parsed.log)
                kcalByDate[parsed.log.dateIso] = (kcalByDate[parsed.log.dateIso] ?: 0) + parsed.log.calories.coerceAtLeast(0)
            }
        }
        // Prefer adequately logged days (>= 1000 kcal) so half-logged days don't trigger false low-micronutrient alerts
        val fullDates = kcalByDate.filterValues { it >= 1000 }.keys
        val effectiveDates = if (fullDates.size >= MIN_MICRONUTRIENT_DAYS) fullDates else kcalByDate.keys
        val recentLogs = ArrayList<MealLogItem>(validLogs.size.coerceAtMost(128))
        var totalKcal = 0f
        for (dateIso in effectiveDates) {
            logsByDate[dateIso]?.let { recentLogs.addAll(it) }
            totalKcal += (kcalByDate[dateIso] ?: 0)
        }
        val dayCount = effectiveDates.size

        val suppSumByType = HashMap<MicronutrientType, Double>()
        for (supp in recentSupplementLogs) {
            val d = runCatching { LocalDate.parse(supp.dateIso) }.getOrNull() ?: continue
            if (!d.isBefore(windowStart) && !d.isAfter(today) && supp.dateIso in effectiveDates) {
                val doseMult = if (supp.doseCount.isFinite()) supp.doseCount.coerceIn(0.25f, 10f).toDouble() else 1.0
                for (n in supp.nutrients) {
                    if (n.amount.isFinite() && n.amount > 0f) {
                        suppSumByType[n.type] = (suppSumByType[n.type] ?: 0.0) + n.amount * doseMult
                    }
                }
            }
        }

        val resolvedTargets = referencePolicy.resolveAllTargets(profile)

        return MicronutrientType.DIETARY_METRICS.map { type ->
            val ref = resolvedTargets.getValue(type).effectiveTarget
            if (dayCount < MIN_MICRONUTRIENT_DAYS || totalKcal < 400f) {
                return@map MicronutrientSignal(
                    type = type,
                    status = NutrientSignalStatus.INSUFFICIENT_DATA,
                    dailyAverageKnown = null,
                    referenceValue = ref,
                    coverageRatio = 0f,
                )
            }

            var knownSum = 0.0
            var knownKcal = 0.0

            for (log in recentLogs) {
                val cf = log.foodId?.let { byFoodId[it] } ?: continue
                val per100: Float? = when (type) {
                    MicronutrientType.FIBER -> cf.food.fiberPer100g
                    MicronutrientType.SODIUM -> cf.effectiveSodiumMgPer100g
                    MicronutrientType.POTASSIUM -> cf.food.potassiumMgPer100g
                    MicronutrientType.CALCIUM -> cf.food.calciumMgPer100g
                    MicronutrientType.IRON -> cf.food.ironMgPer100g
                    MicronutrientType.VITAMIN_C -> cf.food.vitaminCMgPer100g
                    MicronutrientType.MAGNESIUM -> cf.food.magnesiumMgPer100g
                    MicronutrientType.ZINC -> cf.food.zincMgPer100g
                    MicronutrientType.VITAMIN_B12 -> cf.food.vitaminB12McgPer100g
                    MicronutrientType.VITAMIN_D, MicronutrientType.SELENIUM, MicronutrientType.FOLATE -> null
                }
                if (per100 != null && per100.isFinite() && per100 >= 0f && log.totalGrams.isFinite() && log.totalGrams > 0f) {
                    knownSum += (per100 * log.totalGrams) / 100.0
                    knownKcal += log.calories.coerceAtLeast(0)
                }
            }

            val coverage = (knownKcal / totalKcal).toFloat().coerceIn(0f, 1f)
            if (coverage < MIN_MICRONUTRIENT_COVERAGE) {
                return@map MicronutrientSignal(
                    type = type,
                    status = NutrientSignalStatus.INSUFFICIENT_DATA,
                    dailyAverageKnown = null,
                    referenceValue = ref,
                    coverageRatio = coverage,
                )
            }

            // Include daily supplements on the evaluated days alongside recorded food intake
            val suppSum = suppSumByType[type] ?: 0.0
            val dailyAvg = ((knownSum + suppSum) / dayCount.toDouble()).toFloat()
            val status = if (type.isUpperLimit) {
                when {
                    dailyAvg > ref * 1.12f -> NutrientSignalStatus.ELEVATED_RECORDED
                    else -> NutrientSignalStatus.ADEQUATE
                }
            } else {
                val lowThreshold = if (type == MicronutrientType.FIBER) {
                    MicronutrientReferencePolicy.LOW_THRESHOLD_FIBER
                } else {
                    MicronutrientReferencePolicy.LOW_THRESHOLD_DEFAULT
                }
                when {
                    dailyAvg < ref * lowThreshold -> NutrientSignalStatus.LOW_RECORDED
                    else -> NutrientSignalStatus.ADEQUATE
                }
            }

            MicronutrientSignal(
                type = type,
                status = status,
                dailyAverageKnown = dailyAvg,
                referenceValue = ref,
                coverageRatio = coverage,
            )
        }
    }
}
