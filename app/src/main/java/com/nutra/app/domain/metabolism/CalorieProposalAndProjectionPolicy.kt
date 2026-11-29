package com.nutra.app.domain.metabolism

import com.nutra.app.core.common.NutraFormatters
import com.nutra.app.domain.model.BiologicalSex
import com.nutra.app.domain.model.GoalChangeSource
import com.nutra.app.domain.model.GoalHistoryEntry
import com.nutra.app.domain.model.GoalType
import com.nutra.app.domain.model.UserProfile
import com.nutra.app.domain.usecase.MacroGoalBounds
import com.nutra.app.domain.usecase.NutritionCalculatorUseCase
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Safety-guarded calorie proposal policy, Hall/Forbes 78-week non-linear weight trajectory
 * projection, target ETA range builder, and plain-language summary generator.
 */
internal object CalorieProposalAndProjectionPolicy {

    fun buildCalorieTargetProposal(
        nutritionCalculator: NutritionCalculatorUseCase,
        profile: UserProfile,
        guardrailState: MetabolismGuardrailState,
        priorBmr: Float,
        estimatedTdee: Int,
        uncertaintyKcal: Int,
        confidenceScore: Int,
        dataQuality: DataQualityReport,
        plateau: PlateauAssessment,
        currentTrendWeightKg: Float,
        weeklyRateKg: Float,
        today: LocalDate,
        goalHistory: List<GoalHistoryEntry>,
    ): CalorieTargetProposal? {
        // Hard safety gates: never recommend adult deficits for adolescents or special health mode
        if (guardrailState != MetabolismGuardrailState.NORMAL_ADULT) return null
        if (!profile.adaptiveMetabolismEnabled) return null

        // Evidence gates: require sufficient data & confidence
        if (dataQuality.level == DataQualityLevel.INSUFFICIENT ||
            dataQuality.level == DataQualityLevel.LOW ||
            confidenceScore < 55 ||
            dataQuality.completeIntakeDaysLast28 < 14 ||
            dataQuality.weighInCountLast28 < 6
        ) {
            return null
        }

        // Respect plateau wait policy: never recommend cutting calories when plateau evidence is inconclusive
        if (plateau.isStalled && plateau.recommendsWaiting) return null

        // Cooldown gate: avoid nagging if user reviewed/applied a target recently (order-independent across goalHistory)
        val lastReviewDate = profile.lastAdaptiveReviewDateIso?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val lastAdaptiveHistoryDate = goalHistory
            .asSequence()
            .filter { it.source == GoalChangeSource.ADAPTIVE_APPROVED }
            .mapNotNull { runCatching { LocalDate.parse(it.effectiveDateIso) }.getOrNull() }
            .maxOrNull()
        val latestDecisionDate = listOfNotNull(lastReviewDate, lastAdaptiveHistoryDate).maxOrNull()
        if (latestDecisionDate != null && ChronoUnit.DAYS.between(latestDecisionDate, today) < AdaptiveMetabolismEngine.PROPOSAL_COOLDOWN_DAYS) {
            return null
        }

        val currentCalories = profile.goals.calories
        val sexFloor = if (profile.sex == BiologicalSex.FEMALE) {
            AdaptiveMetabolismEngine.FEMALE_MIN_CALORIES
        } else {
            AdaptiveMetabolismEngine.MALE_MIN_CALORIES
        }
        val bmrFloor = (((priorBmr * 0.85f) + 9f) / 10f).toInt() * 10
        val safetyFloor = max(sexFloor, bmrFloor)

        val rawIdealCalories = when (profile.goalType) {
            GoalType.LOSE_WEIGHT -> {
                val targetWeeklyLossKg = (currentTrendWeightKg * 0.005f).coerceIn(0.25f, 0.75f)
                val rho = KalmanTdeeEstimator.estimateTissueEnergyDensityKcalPerKg(
                    sex = profile.sex,
                    age = profile.age,
                    heightCm = profile.heightCm,
                    weightKg = currentTrendWeightKg,
                    isLoss = true,
                    isInitialPhase = false,
                )
                val maxSafeDeficit = min(600, (estimatedTdee * 0.25).roundToInt()).coerceAtLeast(250)
                val idealDeficit = ((targetWeeklyLossKg * rho) / 7.0).roundToInt()
                    .coerceIn(250, maxSafeDeficit)
                estimatedTdee - idealDeficit
            }
            GoalType.MAINTAIN -> estimatedTdee
            GoalType.GAIN_MUSCLE -> {
                val targetWeeklyGainKg = (currentTrendWeightKg * 0.003f).coerceIn(0.15f, 0.35f)
                val rho = KalmanTdeeEstimator.estimateTissueEnergyDensityKcalPerKg(
                    sex = profile.sex,
                    age = profile.age,
                    heightCm = profile.heightCm,
                    weightKg = currentTrendWeightKg,
                    isLoss = false,
                    isInitialPhase = false,
                )
                val idealSurplus = ((targetWeeklyGainKg * rho) / 7.0).roundToInt().coerceIn(180, 350)
                estimatedTdee + idealSurplus
            }
        }

        val stepClamped = rawIdealCalories.coerceIn(
            currentCalories - AdaptiveMetabolismEngine.MAX_SINGLE_STEP_KCAL,
            currentCalories + AdaptiveMetabolismEngine.MAX_SINGLE_STEP_KCAL,
        )
        val isSafetyClamped = stepClamped < safetyFloor
        val floored = stepClamped.coerceIn(safetyFloor, 4800)
        val proposedCalories = ((floored + 5) / 10) * 10

        // Never propose lowering calories if user is already at or below the clinical floor
        if (currentCalories <= safetyFloor && proposedCalories <= currentCalories) return null

        val delta = proposedCalories - currentCalories
        if (abs(delta) < AdaptiveMetabolismEngine.MIN_MEANINGFUL_PROPOSAL_DELTA_KCAL) return null

        // Scale macros via NutritionCalculatorUseCase while protecting lean-mass protein adequacy
        // without ever overflowing proposedCalories (4P + 4C + 9F <= proposedCalories)
        val scaledGoals = nutritionCalculator.scaleMacrosForCalorieGoal(
            baselineGoals = profile.goals,
            targetCalories = proposedCalories,
            bounds = MacroGoalBounds(),
        ).let { base ->
            if (profile.goalType == GoalType.LOSE_WEIGHT) {
                val maxProteinFittingCalories = ((proposedCalories - (60 * 4) - (35 * 9)) / 4).coerceAtLeast(30)
                val minProtectiveProtein = (currentTrendWeightKg * 1.4f).roundToInt()
                    .coerceAtMost(((proposedCalories * 0.38f) / 4f).roundToInt())
                    .coerceAtMost(maxProteinFittingCalories)
                if (base.proteinGrams < minProtectiveProtein) {
                    val extraP = minProtectiveProtein - base.proteinGrams
                    val carbsReduction = min(extraP, (base.carbsGrams - 60).coerceAtLeast(0))
                    val nextCarbs = base.carbsGrams - carbsReduction
                    val leftoverKcal = (extraP - carbsReduction) * 4
                    val fatReduction = if (leftoverKcal > 0) ceil(leftoverKcal / 9.0).toInt() else 0
                    val nextFat = (base.fatGrams - fatReduction).coerceAtLeast(35)
                    base.copy(proteinGrams = minProtectiveProtein, carbsGrams = nextCarbs, fatGrams = nextFat)
                } else {
                    base
                }
            } else {
                base
            }
        }

        val directionPhrase = if (delta < 0) "biraz daha düşük" else "biraz daha yüksek"
        val rationale = buildString {
            append("Son ${dataQuality.spanDays.coerceAtMost(28)} günlük kilo trendin ")
            append("(${formatSignedRate(weeklyRateKg)} kg/hafta) ve kalori kayıtların değerlendirildiğinde ")
            append("günlük enerji harcaman (~${NutraFormatters.formatInt(estimatedTdee)} kcal) doğrultusunda ")
            append("hedefin için önerilen günlük alımın mevcut hedefine kıyasla $directionPhrase olması gerektiği görülüyor. ")
            append("Dengeli ilerlemek için günlük kaloriyi ")
            append("${NutraFormatters.formatInt(currentCalories)} → ${NutraFormatters.formatInt(proposedCalories)} kcal ")
            append("olarak güncellemek değerlendirilebilir.")
        }

        val safetyNote = if (isSafetyClamped) {
            "Sağlıklı minimum enerji sınırı (${NutraFormatters.formatInt(safetyFloor)} kcal) gözetilerek daha düşük bir hedef önerilmedi."
        } else {
            null
        }

        return CalorieTargetProposal(
            currentGoals = profile.goals,
            proposedGoals = scaledGoals,
            deltaKcal = delta,
            title = if (delta < 0) "Kalori hedefinde ölçülü düşüş önerisi" else "Kalori hedefinde artış önerisi",
            rationale = rationale,
            uncertaintyNote = "Tahmin belirsizliği ±${NutraFormatters.formatInt(uncertaintyKcal)} kcal · Güncelleme yalnızca senin onayınla uygulanır.",
            isSafetyClamped = isSafetyClamped,
            safetyNote = safetyNote,
        )
    }

    fun resolveProjectionIntake(
        profile: UserProfile,
        avgIntake28: Int?,
        avgIntake14: Int?,
        dataQuality: DataQualityReport,
    ): Int {
        val observed = avgIntake14 ?: avgIntake28
        return when {
            observed == null || dataQuality.level == DataQualityLevel.INSUFFICIENT -> profile.goals.calories
            dataQuality.intakeCompletenessRatio >= 0.70f ->
                (0.65f * observed + 0.35f * profile.goals.calories).roundToInt()
            else ->
                (0.35f * observed + 0.65f * profile.goals.calories).roundToInt()
        }
    }

    /**
     * Non-linear Hall (2011) / Forbes dynamic body-weight simulator.
     */
    fun projectDynamicWeight(
        profile: UserProfile,
        targetWeightKg: Float,
        startWeightKg: Float,
        estimatedTdee: Int,
        uncertaintyKcal: Int,
        projectedIntakeKcal: Int,
        dataQuality: DataQualityReport,
        today: LocalDate,
    ): Pair<List<WeightProjectionPoint>, TargetEtaRange?> {
        val targetWeight = targetWeightKg.coerceIn(35f, 250f)
        val isLosing = profile.goalType == GoalType.LOSE_WEIGHT ||
            (profile.goalType != GoalType.GAIN_MUSCLE && targetWeight < startWeightKg - 0.5f)
        val isGaining = profile.goalType == GoalType.GAIN_MUSCLE

        val bandKcal = uncertaintyKcal.coerceIn(70, 300)
        val optimisticTdee = if (isLosing) estimatedTdee + bandKcal else estimatedTdee - bandKcal
        val conservativeTdee = if (isLosing) estimatedTdee - bandKcal else estimatedTdee + bandKcal

        fun stepNextWeek(currW: Double, baseTdeeAtStart: Double): Double {
            val dynamicTdee = baseTdeeAtStart +
                KalmanTdeeEstimator.HALL_MASS_ENERGY_COEFF_KCAL_PER_KG * (currW - startWeightKg)
            val dailyBalance = projectedIntakeKcal.toDouble() - dynamicTdee
            val rho = KalmanTdeeEstimator.estimateTissueEnergyDensityKcalPerKg(
                sex = profile.sex,
                age = profile.age,
                heightCm = profile.heightCm,
                weightKg = currW.toFloat().coerceIn(35f, 250f),
                isLoss = dailyBalance <= 0.0,
                isInitialPhase = false,
            )
            return (currW + (7.0 * dailyBalance) / rho).coerceIn(35.0, 250.0)
        }

        val curve = ArrayList<WeightProjectionPoint>(17)
        var wExp = startWeightKg.toDouble()
        var wOpt = startWeightKg.toDouble()
        var wCon = startWeightKg.toDouble()

        var expectedWeekHit: Int? = null
        var earliestWeekHit: Int? = null
        var latestWeekHit: Int? = null

        val alreadyAtTarget = when {
            isLosing -> startWeightKg <= targetWeight + 0.4f
            isGaining -> startWeightKg >= targetWeight - 0.4f
            else -> abs(startWeightKg - targetWeight) <= 0.4f
        }

        for (week in 0..78) {
            if (week <= 16) {
                curve.add(
                    WeightProjectionPoint(
                        dateIso = today.plusWeeks(week.toLong()).toString(),
                        weekOffset = week,
                        expectedKg = round1(wExp.toFloat()),
                        optimisticKg = round1(wOpt.toFloat()),
                        conservativeKg = round1(wCon.toFloat()),
                    ),
                )
            }
            if (!alreadyAtTarget && week > 0) {
                if (isLosing) {
                    if (earliestWeekHit == null && wOpt <= targetWeight + 0.15) earliestWeekHit = week
                    if (expectedWeekHit == null && wExp <= targetWeight + 0.15) expectedWeekHit = week
                    if (latestWeekHit == null && wCon <= targetWeight + 0.15) latestWeekHit = week
                } else if (isGaining) {
                    if (earliestWeekHit == null && wOpt >= targetWeight - 0.15) earliestWeekHit = week
                    if (expectedWeekHit == null && wExp >= targetWeight - 0.15) expectedWeekHit = week
                    if (latestWeekHit == null && wCon >= targetWeight - 0.15) latestWeekHit = week
                }
            }
            wExp = stepNextWeek(wExp, estimatedTdee.toDouble())
            wOpt = stepNextWeek(wOpt, optimisticTdee.toDouble())
            wCon = stepNextWeek(wCon, conservativeTdee.toDouble())
        }

        val equilibriumKg = (startWeightKg + (projectedIntakeKcal - estimatedTdee) / KalmanTdeeEstimator.HALL_MASS_ENERGY_COEFF_KCAL_PER_KG)
            .toFloat()
            .coerceIn(35f, 250f)

        val eta = when {
            dataQuality.level == DataQualityLevel.INSUFFICIENT -> null
            profile.goalType == GoalType.MAINTAIN -> TargetEtaRange(
                reachesTarget = true,
                alreadyAtTarget = true,
                minWeeks = 0,
                maxWeeks = 0,
                expectedWeeks = 0,
                earliestDateIso = today.toString(),
                latestDateIso = today.toString(),
                equilibriumWeightKg = round1(equilibriumKg),
                summaryText = "Kilo koruma modunda mevcut denge ağırlığı ~${NutraFormatters.formatKg(equilibriumKg)} kg.",
            )
            alreadyAtTarget -> TargetEtaRange(
                reachesTarget = true,
                alreadyAtTarget = true,
                minWeeks = 0,
                maxWeeks = 0,
                expectedWeeks = 0,
                earliestDateIso = today.toString(),
                latestDateIso = today.toString(),
                equilibriumWeightKg = round1(equilibriumKg),
                summaryText = "Hedef kilona (${NutraFormatters.formatKg(targetWeight)} kg) ulaştın.",
            )
            expectedWeekHit != null && latestWeekHit != null -> {
                val minW = (earliestWeekHit ?: max(1, (expectedWeekHit * 0.75).roundToInt())).coerceAtLeast(1)
                val maxW = latestWeekHit.coerceAtLeast(minW + 1)
                val earliestDate = today.plusWeeks(minW.toLong())
                val latestDate = today.plusWeeks(maxW.toLong())
                val earliestLabel = NutraFormatters.formatShortDateWithYearIfNeeded(earliestDate.toString(), today)
                val latestLabel = NutraFormatters.formatShortDateWithYearIfNeeded(latestDate.toString(), today)
                TargetEtaRange(
                    reachesTarget = true,
                    alreadyAtTarget = false,
                    minWeeks = minW,
                    maxWeeks = maxW,
                    expectedWeeks = expectedWeekHit,
                    earliestDateIso = earliestDate.toString(),
                    latestDateIso = latestDate.toString(),
                    equilibriumWeightKg = round1(equilibriumKg),
                    summaryText = "Mevcut ritimle hedefe tahmini ulaşma: $minW – $maxW hafta ($earliestLabel – $latestLabel)",
                )
            }
            expectedWeekHit != null -> {
                val minW = (earliestWeekHit ?: max(1, (expectedWeekHit * 0.75).roundToInt())).coerceAtLeast(1)
                val earliestDate = today.plusWeeks(minW.toLong())
                val earliestLabel = NutraFormatters.formatShortDateWithYearIfNeeded(earliestDate.toString(), today)
                TargetEtaRange(
                    reachesTarget = true,
                    alreadyAtTarget = false,
                    minWeeks = minW,
                    maxWeeks = null,
                    expectedWeeks = expectedWeekHit,
                    earliestDateIso = earliestDate.toString(),
                    latestDateIso = null,
                    equilibriumWeightKg = round1(equilibriumKg),
                    summaryText = "Mevcut ritimle tahmini ulaşma: en az $minW hafta ($earliestLabel sonrası · üst sınır mevcut belirsizlikle belirlenemiyor)",
                )
            }
            else -> {
                TargetEtaRange(
                    reachesTarget = false,
                    alreadyAtTarget = false,
                    minWeeks = earliestWeekHit,
                    maxWeeks = null,
                    expectedWeeks = null,
                    earliestDateIso = earliestWeekHit?.let { today.plusWeeks(it.toLong()).toString() },
                    latestDateIso = null,
                    equilibriumWeightKg = round1(equilibriumKg),
                    summaryText = "Mevcut kalori alımıyla kilo değişimi doğrusal sürmez; ağırlığın ~${NutraFormatters.formatKg(equilibriumKg)} kg civarında dengeye oturabilir.",
                )
            }
        }

        return curve to eta
    }

    fun buildPlainSummary(
        guardrailState: MetabolismGuardrailState,
        dataQuality: DataQualityReport,
        priorTdee: Int,
        estimatedTdee: Int,
        uncertaintyKcal: Int,
        weeklyRateKg: Float,
        isCalibrated: Boolean,
        goalType: GoalType,
    ): String {
        if (guardrailState != MetabolismGuardrailState.NORMAL_ADULT) {
            return "Günlük enerji harcaman formüle göre yaklaşık ${NutraFormatters.formatInt(priorTdee)} kcal tahmin ediliyor. Güvenlik modu nedeniyle yalnızca trend gözlemi sunuluyor."
        }
        if (!isCalibrated || dataQuality.level == DataQualityLevel.INSUFFICIENT) {
            return "Başlangıç formülüne göre günlük enerji harcaman ~${NutraFormatters.formatInt(priorTdee)} kcal (±${NutraFormatters.formatInt(uncertaintyKcal)} kcal). Düzenli öğün ve tartı kaydı arttıkça tahmin gerçek verilerinle kişiselleşir."
        }
        val diff = estimatedTdee - priorTdee
        val shiftText = when {
            diff <= -70 -> "başlangıç tahmininden yaklaşık ${NutraFormatters.formatInt(abs(diff))} kcal daha düşük"
            diff >= 70 -> "başlangıç tahmininden yaklaşık ${NutraFormatters.formatInt(diff)} kcal daha yüksek"
            else -> "başlangıç formülüyle büyük ölçüde uyumlu"
        }
        val goalLabel = when (goalType) {
            GoalType.LOSE_WEIGHT -> "kilo verme"
            GoalType.MAINTAIN -> "kilo koruma"
            GoalType.GAIN_MUSCLE -> "hacim kazanımı"
        }
        return "Gerçek kilo trendin (${formatSignedRate(weeklyRateKg)} kg/hafta) ve kalori kayıtlarına göre günlük enerji harcaman ~${NutraFormatters.formatInt(estimatedTdee)} ± ${NutraFormatters.formatInt(uncertaintyKcal)} kcal aralığında; bu değer $shiftText ($goalLabel hedefi)."
    }

    private fun formatSignedRate(rateKg: Float): String {
        val sign = if (rateKg > 0.04f) "+" else ""
        return "$sign${NutraFormatters.formatKg(rateKg)}"
    }

    private fun round1(v: Float): Float = (v * 10f).roundToInt() / 10f
}
