package com.nutra.app.domain.metabolism

import com.nutra.app.core.common.NutraFormatters
import com.nutra.app.domain.model.GoalHistoryEntry
import com.nutra.app.domain.model.GoalType
import com.nutra.app.domain.model.UserProfile
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Multi-hypothesis plateau diagnostics evaluating competing non-metabolic causes
 * (water retention, incomplete logging, sparse weigh-ins, goal mismatch) before
 * concluding metabolic or NEAT adaptation.
 */
internal object PlateauDiagnosticEvaluator {

    fun evaluate(
        profile: UserProfile,
        targetWeightKg: Float,
        dailyTrendByDate: Map<LocalDate, Float>,
        smoothedWeighIns: List<SmoothedWeighIn>,
        intakeByDate: Map<LocalDate, DailyIntakeObservation>,
        dayValidityByDate: Map<LocalDate, DayIntakeValidity>,
        scaleVolatilityKg: Double,
        dataQuality: DataQualityReport,
        avgIntake28: Int?,
        currentTrendWeightKg: Float,
        today: LocalDate,
        goalHistory: List<GoalHistoryEntry> = emptyList(),
    ): PlateauAssessment {
        if (profile.goalType == GoalType.MAINTAIN) {
            return PlateauAssessment(
                isStalled = false,
                stallDurationDays = 0,
                headline = "Kilo koruma hedefi aktif",
                explanation = "Kilonu koruma hedefinde yatay seyir beklenen ve sağlıklı bir durumdur.",
                factors = persistentListOf(),
                recommendsWaiting = false,
            )
        }

        val alreadyAtOrPastTarget = when (profile.goalType) {
            GoalType.LOSE_WEIGHT -> currentTrendWeightKg <= targetWeightKg + 0.4f
            GoalType.GAIN_MUSCLE -> currentTrendWeightKg >= targetWeightKg - 0.4f
            GoalType.MAINTAIN -> true
        }
        if (alreadyAtOrPastTarget) {
            return PlateauAssessment(
                isStalled = false,
                stallDurationDays = 0,
                headline = "Hedef kilona ulaştın",
                explanation = "Trend kilon hedef kilona ulaşmış görünüyor; plato yerine koruma dengesi ön planda.",
                factors = persistentListOf(),
                recommendsWaiting = false,
            )
        }

        if (smoothedWeighIns.size < 4 || dataQuality.spanDays < 14) {
            return PlateauAssessment(
                isStalled = false,
                stallDurationDays = 0,
                headline = "Plato değerlendirmesi için veri toplanıyor",
                explanation = "Kilo durağanlığını güvenilir biçimde ayırt etmek için en az 2–3 haftalık tartı ve öğün takibi gerekir.",
                factors = persistentListOf(),
                recommendsWaiting = true,
            )
        }

        val endDate = minOf(smoothedWeighIns.last().date, today)
        val endWeight = dailyTrendByDate[endDate] ?: currentTrendWeightKg

        // Single O(W) backward OLS pass from endDate (shift-invariant x = -offset gives exact window slope)
        var stallDays = 0
        var olsN = 0
        var olsSumX = 0.0
        var olsSumY = 0.0
        var olsSumXX = 0.0
        var olsSumXY = 0.0
        val progressThresholdKg = if (profile.goalType == GoalType.LOSE_WEIGHT) {
            (currentTrendWeightKg * 0.003f).coerceIn(0.20f, 0.35f)
        } else {
            (currentTrendWeightKg * 0.002f).coerceIn(0.15f, 0.25f)
        }
        var worstEndpointProgress = 0f
        for (daysBack in 0..35) {
            val pastDate = endDate.minusDays(daysBack.toLong())
            val pastWeight = dailyTrendByDate[pastDate]
            if (pastWeight != null) {
                val x = (-daysBack).toDouble()
                val y = pastWeight.toDouble()
                olsN++
                olsSumX += x
                olsSumY += y
                olsSumXX += x * x
                olsSumXY += x * y
            }
            if (daysBack < 14) continue
            if (pastWeight == null) break

            val windowRateKgPerWeek = if (olsN < 3) {
                0f
            } else {
                val denom = olsN * olsSumXX - olsSumX * olsSumX
                if (abs(denom) < 1e-6) {
                    0f
                } else {
                    (((olsN * olsSumXY - olsSumX * olsSumY) / denom) * 7.0).toFloat().coerceIn(-3.0f, 3.0f)
                }
            }
            val modeledProgressTowardGoal = when (profile.goalType) {
                GoalType.LOSE_WEIGHT -> -(windowRateKgPerWeek * (daysBack / 7f))
                GoalType.GAIN_MUSCLE -> (windowRateKgPerWeek * (daysBack / 7f))
                GoalType.MAINTAIN -> 0f
            }
            val endpointProgressTowardGoal = when (profile.goalType) {
                GoalType.LOSE_WEIGHT -> pastWeight - endWeight
                GoalType.GAIN_MUSCLE -> endWeight - pastWeight
                GoalType.MAINTAIN -> 0f
            }
            // Blended OLS + endpoint progress prevents early false alarms on transient bumps or whooshes
            val effectiveProgress = 0.65f * modeledProgressTowardGoal + 0.35f * endpointProgressTowardGoal
            if (effectiveProgress < progressThresholdKg) {
                stallDays = daysBack
                worstEndpointProgress = endpointProgressTowardGoal
            } else {
                break
            }
        }

        if (stallDays < 14) {
            return PlateauAssessment(
                isStalled = false,
                stallDurationDays = 0,
                headline = "Kilo trendi hedefine doğru ilerliyor",
                explanation = "Son haftalarda anlamlı bir durağanlık tespit edilmedi; mevcut ritmini koruyabilirsin.",
                factors = persistentListOf(),
                recommendsWaiting = false,
            )
        }

        // Stall detected (>= 14 days): evaluate competing non-metabolic hypotheses BEFORE assuming slowdown!
        val factors = ArrayList<PlateauFactor>(5)
        val lookDays = stallDays.coerceIn(14, 28)
        val stallStart = endDate.minusDays(lookDays.toLong())
        var completeInStall = 0
        var totalInStall = 0
        var stallIntakeSum = 0L
        var d = stallStart
        val intakeEnd = minOf(endDate.minusDays(1), today.minusDays(1))
        while (!d.isAfter(intakeEnd)) {
            totalInStall++
            if (dayValidityByDate[d] == DayIntakeValidity.COMPLETE) {
                completeInStall++
                stallIntakeSum += intakeByDate[d]?.calories ?: 0
            }
            d = d.plusDays(1)
        }
        val stallCompleteness = if (totalInStall > 0) completeInStall.toFloat() / totalInStall.toFloat() else 0f
        val stallAvgIntake = if (completeInStall > 0) (stallIntakeSum.toFloat() / completeInStall).roundToInt() else avgIntake28
        val weighInsInStall = smoothedWeighIns.count { !it.date.isBefore(stallStart) && !it.date.isAfter(endDate) }
        val weighInsPerWeekInStall = weighInsInStall / (lookDays / 7f)

        // Hypothesis 1: Transient water/glycogen retention
        if (stallDays < 21 || scaleVolatilityKg >= 0.50) {
            val score = (if (stallDays < 21) 0.78f else 0.48f) + (if (scaleVolatilityKg >= 0.55) 0.15f else 0f)
            factors.add(
                PlateauFactor(
                    type = PlateauFactorType.WATER_RETENTION_NOISE,
                    likelihoodScore = score.coerceAtMost(0.95f),
                    explanation = "Tuz alımı, karbonhidrat/glikojen değişimi, antrenman yoğunluğu veya uyku kaynaklı geçici su tutulması 2–3 haftalık yağ değişimini maskeleyebilir.",
                ),
            )
        }

        // Hypothesis 2: Incomplete food logging
        if (stallCompleteness < 0.80f) {
            val pct = (stallCompleteness * 100f).roundToInt()
            factors.add(
                PlateauFactor(
                    type = PlateauFactorType.INCOMPLETE_LOGGING,
                    likelihoodScore = (1f - stallCompleteness + 0.35f).coerceIn(0.45f, 0.95f),
                    explanation = "Son $lookDays günde öğün kayıt tamlığı %$pct düzeyinde. Kaydedilmeyen atıştırmalıklar, yağlar veya hafta sonu öğünleri ortalama alımı yükseltebilir.",
                ),
            )
        }

        // Hypothesis 3: Sparse weigh-ins
        if (weighInsPerWeekInStall < 3.0f) {
            factors.add(
                PlateauFactor(
                    type = PlateauFactorType.SPARSE_WEIGH_INS,
                    likelihoodScore = 0.72f,
                    explanation = "Bu dönemde haftalık tartı sıklığı ${NutraFormatters.formatKg(weighInsPerWeekInStall)} gün. Az tartım nedeniyle gerçek eğilim henüz netleşmemiş olabilir.",
                ),
            )
        }

        // Hypothesis 4: Actual logged intake diverging from the goal active during the stall window
        val activeStallGoalCalories = resolveMedianGoalCaloriesInWindow(
            goalHistory = goalHistory,
            startDate = stallStart,
            endDate = endDate,
            fallbackCalories = profile.goals.calories,
        )
        val goalMismatchKcal = if (stallAvgIntake != null) {
            when (profile.goalType) {
                GoalType.LOSE_WEIGHT -> stallAvgIntake - activeStallGoalCalories
                GoalType.GAIN_MUSCLE -> activeStallGoalCalories - stallAvgIntake
                GoalType.MAINTAIN -> 0
            }
        } else {
            0
        }
        if (stallAvgIntake != null && goalMismatchKcal >= 120) {
            val directionText = if (profile.goalType == GoalType.LOSE_WEIGHT) {
                "ortalama günlük alımın (${NutraFormatters.formatInt(stallAvgIntake)} kcal) hedefinin ${NutraFormatters.formatInt(goalMismatchKcal)} kcal üzerinde."
            } else {
                "ortalama günlük alımın (${NutraFormatters.formatInt(stallAvgIntake)} kcal) hedefinin ${NutraFormatters.formatInt(goalMismatchKcal)} kcal altında."
            }
            factors.add(
                PlateauFactor(
                    type = PlateauFactorType.INTAKE_GOAL_MISMATCH,
                    likelihoodScore = (0.58f + (goalMismatchKcal / 600f)).coerceIn(0.60f, 0.95f),
                    explanation = "Bu dönemde $directionText Hedefi değiştirmeden mevcut hedefe yaklaşmak ilk adım olabilir.",
                ),
            )
        }

        // Hypothesis 5: True metabolic / NEAT shift (only rises when data quality is strong & stall >= 21 days)
        val hasStrongEvidence = stallDays >= 21 &&
            stallCompleteness >= 0.80f &&
            weighInsPerWeekInStall >= 3.0f &&
            goalMismatchKcal < 120

        factors.add(
            PlateauFactor(
                type = PlateauFactorType.METABOLIC_OR_ACTIVITY_SHIFT,
                likelihoodScore = if (hasStrongEvidence) 0.80f else 0.30f,
                explanation = if (hasStrongEvidence) {
                    "3 haftayı aşan düzenli kayıtlarda kilo sabit seyrediyor. Günlük hareket (NEAT) azalması veya vücut ağırlığı düştükçe enerji harcamasının uyumu etkili olabilir."
                } else {
                    "Metabolizma yavaşlamasından söz edebilmek için önce en az 3 haftalık düzenli öğün ve tartı kaydıyla diğer olasılıkların elenmesi gerekir."
                },
            ),
        )

        factors.sortByDescending { it.likelihoodScore }

        // Normalize factor likelihood scores so they sum to 1.0 (100%)
        val totalRawScore = factors.sumOf { it.likelihoodScore.toDouble() }.coerceAtLeast(1e-6)
        val normalizedFactors = factors.map { f ->
            f.copy(likelihoodScore = (f.likelihoodScore / totalRawScore).toFloat())
        }

        val isDriftingOpposite = worstEndpointProgress < -0.4f
        val recommendsWaiting = !hasStrongEvidence
        val headline = when {
            isDriftingOpposite -> "Son $stallDays gündür kilo hedefin tersi yönde"
            recommendsWaiting -> "Son $stallDays gündür kilo sabit — acele etme"
            else -> "Son $stallDays gündür belirgin kilo platosu"
        }
        val explanation = if (recommendsWaiting) {
            "Tartıdaki durağanlık mutlaka metabolizmanın yavaşladığı anlamına gelmez. Mevcut verilerde su tutulması, kayıt düzeni veya tartı sıklığı gibi etkenler öne çıkıyor; kalori hedefini hemen düşürmeden 1 hafta daha gözlemlemek daha güvenilir."
        } else {
            "Düzenli öğün ve tartı kayıtlarına rağmen 3 haftadır kilo trendi yatay seyrediyor. Günlük adım/aktivite düzeyini kontrol edebilir veya yukarıdaki ölçülü kalori güncellemesini değerlendirebilirsin."
        }

        val actionSuggestion = when (normalizedFactors.firstOrNull()?.type) {
            PlateauFactorType.WATER_RETENTION_NOISE -> "Sodyum ve su alımını 4–5 gün düzenli takip edip sabah aç tartılarını karşılaştır."
            PlateauFactorType.INCOMPLETE_LOGGING -> "3 gün boyunca atıştırmalık, sos ve yağlar dahil her öğünü eksiksiz kaydet."
            PlateauFactorType.SPARSE_WEIGH_INS -> "Haftada en az 3–4 sabah aynı saatte tartılarak gerçek eğilimi netleştir."
            PlateauFactorType.INTAKE_GOAL_MISMATCH -> "Hedefi değiştirmeden önce 7 gün mevcut günlük kalori hedefine yaklaşmayı dene."
            PlateauFactorType.METABOLIC_OR_ACTIVITY_SHIFT -> "Günlük adım/hareket düzeyini gözden geçir veya kontrollü bir hedef güncellemesi/diyet molası değerlendir."
            null -> null
        }

        return PlateauAssessment(
            isStalled = true,
            stallDurationDays = stallDays,
            headline = headline,
            explanation = explanation,
            factors = normalizedFactors.toImmutableList(),
            recommendsWaiting = recommendsWaiting,
            actionSuggestion = actionSuggestion,
        )
    }

    private fun resolveMedianGoalCaloriesInWindow(
        goalHistory: List<GoalHistoryEntry>,
        startDate: LocalDate,
        endDate: LocalDate,
        fallbackCalories: Int,
    ): Int {
        if (goalHistory.isEmpty()) return fallbackCalories
        val sorted = goalHistory
            .mapNotNull { entry ->
                val date = runCatching { LocalDate.parse(entry.effectiveDateIso) }.getOrNull() ?: return@mapNotNull null
                Triple(date, entry.timestampMillis, entry.calories)
            }
            .sortedWith(compareBy<Triple<LocalDate, Long, Int>> { it.first }.thenBy { it.second })
        if (sorted.isEmpty()) return fallbackCalories
        val dailyGoals = ArrayList<Float>(28)
        var d = startDate
        while (!d.isAfter(endDate)) {
            val active = sorted.lastOrNull { !it.first.isAfter(d) }?.third ?: fallbackCalories
            dailyGoals.add(active.toFloat())
            d = d.plusDays(1)
        }
        return if (dailyGoals.isEmpty()) fallbackCalories else WeightSignalProcessor.medianFloat(dailyGoals).roundToInt()
    }
}
