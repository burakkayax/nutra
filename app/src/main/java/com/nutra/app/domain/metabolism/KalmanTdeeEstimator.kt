package com.nutra.app.domain.metabolism

import com.nutra.app.domain.model.BiologicalSex
import com.nutra.app.domain.model.GoalHistoryEntry
import com.nutra.app.domain.model.UserProfile
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class KalmanTdeeResult(
    val estimatedTdeeKcal: Int,
    val uncertaintyKcal: Int,
    val posteriorSd: Double,
    val updatesCount: Int,
    val history: List<TdeeHistoryPoint>,
)

/**
 * 1D Bayesian / Kalman filter estimating latent daily TDEE with Huber robust gating,
 * dynamic scale/intake observation variance, and Forbes/Hall effective tissue energy density.
 */
internal object KalmanTdeeEstimator {

    const val HALL_MASS_ENERGY_COEFF_KCAL_PER_KG = 24.0
    private const val WEEKLY_PROCESS_NOISE_KCAL = 38.0
    private const val MIN_POSTERIOR_SD_KCAL = 65.0
    private const val CREDIBLE_Z_80 = 1.28

    fun estimate(
        profile: UserProfile,
        priorTdeeAtCurrent: Int,
        smoothedWeighIns: List<SmoothedWeighIn>,
        dailyTrendByDate: Map<LocalDate, Float>,
        intakeByDate: Map<LocalDate, DailyIntakeObservation>,
        dayValidityByDate: Map<LocalDate, DayIntakeValidity>,
        scaleVolatilityKg: Double,
        goalHistory: List<GoalHistoryEntry>,
        today: LocalDate,
        computeBmr: (BiologicalSex, Int, Int, Float) -> Float,
    ): KalmanTdeeResult {
        val priorSd = max(180.0, priorTdeeAtCurrent * 0.10)
        if (smoothedWeighIns.size < 2 || dailyTrendByDate.isEmpty()) {
            val point = TdeeHistoryPoint(
                dateIso = today.toString(),
                estimatedTdeeKcal = priorTdeeAtCurrent,
                uncertaintyKcal = (priorSd * CREDIBLE_Z_80).roundToInt().coerceIn(90, 360),
                priorTdeeKcal = priorTdeeAtCurrent,
                rollingIntakeAvgKcal = null,
            )
            return KalmanTdeeResult(
                estimatedTdeeKcal = priorTdeeAtCurrent,
                uncertaintyKcal = point.uncertaintyKcal,
                posteriorSd = priorSd,
                updatesCount = 0,
                history = listOf(point),
            )
        }

        val lookbackStart = today.minusDays(AdaptiveMetabolismEngine.LOOKBACK_DAYS - 1)
        val firstTrendDate = maxOf(lookbackStart, smoothedWeighIns.first().date)
        val lastTrendDate = minOf(smoothedWeighIns.last().date, today)
        val totalTrendDays = ChronoUnit.DAYS.between(firstTrendDate, lastTrendDate).toInt()
        if (totalTrendDays < 7) {
            val point = TdeeHistoryPoint(
                dateIso = lastTrendDate.toString(),
                estimatedTdeeKcal = priorTdeeAtCurrent,
                uncertaintyKcal = (priorSd * CREDIBLE_Z_80).roundToInt().coerceIn(90, 360),
                priorTdeeKcal = priorTdeeAtCurrent,
                rollingIntakeAvgKcal = null,
            )
            return KalmanTdeeResult(
                estimatedTdeeKcal = priorTdeeAtCurrent,
                uncertaintyKcal = point.uncertaintyKcal,
                posteriorSd = priorSd,
                updatesCount = 0,
                history = listOf(point),
            )
        }

        val startWeight = dailyTrendByDate[firstTrendDate] ?: smoothedWeighIns.first().trendWeightKg
        val startPriorTdee = computeBmr(profile.sex, profile.age, profile.heightCm, startWeight) *
            profile.activityLevel.multiplier

        var stateMean = startPriorTdee.toDouble()
        var stateVar = max(180.0, startPriorTdee * 0.10).pow(2)
        var updatesCount = 0

        val history = ArrayList<TdeeHistoryPoint>(16)
        history.add(
            TdeeHistoryPoint(
                dateIso = firstTrendDate.toString(),
                estimatedTdeeKcal = stateMean.roundToInt(),
                uncertaintyKcal = (sqrt(stateVar) * CREDIBLE_Z_80).roundToInt().coerceIn(75, 360),
                priorTdeeKcal = startPriorTdee.roundToInt(),
                rollingIntakeAvgKcal = null,
            ),
        )

        // Build global fallback median intake for short-gap imputation
        val validCalValues = dayValidityByDate.entries
            .filter { it.value == DayIntakeValidity.COMPLETE }
            .mapNotNull { intakeByDate[it.key]?.calories?.toFloat() }
        val globalMedianIntake = if (validCalValues.isNotEmpty()) {
            WeightSignalProcessor.medianFloat(validCalValues).toDouble()
        } else {
            null
        }

        // Step in 7-day cadence using a 14-day energy balance window (variance-inflated for 50% overlap)
        val evalDates = ArrayList<LocalDate>()
        var evalDate = firstTrendDate.plusDays(14)
        while (!evalDate.isAfter(lastTrendDate)) {
            evalDates.add(evalDate)
            evalDate = evalDate.plusDays(7)
        }
        if (evalDates.isEmpty() && totalTrendDays >= 10) {
            evalDates.add(lastTrendDate)
        } else if (evalDates.isNotEmpty() && ChronoUnit.DAYS.between(evalDates.last(), lastTrendDate) >= 4) {
            evalDates.add(lastTrendDate)
        }

        val actualFirstWeighInDate = smoothedWeighIns.first().date
        val goalChangeDates = goalHistory.mapNotNull { runCatching { LocalDate.parse(it.effectiveDateIso) }.getOrNull() }
        var prevStepDate = firstTrendDate
        var prevStepWeight = startWeight

        for (stepDate in evalDates) {
            val dtStep = ChronoUnit.DAYS.between(prevStepDate, stepDate).coerceAtLeast(1L).toDouble()
            val currWeight = dailyTrendByDate[stepDate] ?: prevStepWeight
            val currPriorTdee = computeBmr(profile.sex, profile.age, profile.heightCm, currWeight) *
                profile.activityLevel.multiplier

            // 1. Predict step (mass-dependent resting metabolic shift + adaptive process noise)
            val massShiftKcal = HALL_MASS_ENERGY_COEFF_KCAL_PER_KG * (currWeight - prevStepWeight)
            val predictedMean = stateMean + massShiftKcal
            val processVar = (WEEKLY_PROCESS_NOISE_KCAL * sqrt(dtStep / 7.0)).pow(2)
            val predictedVar = stateVar + processVar

            // 2. Build energy-balance observation over [stepDate - windowLen, stepDate]
            val windowLen = min(14L, ChronoUnit.DAYS.between(firstTrendDate, stepDate))
            val winStart = stepDate.minusDays(windowLen)
            val wStart = dailyTrendByDate[winStart]
            val wEnd = dailyTrendByDate[stepDate]

            // Collect completed intake days inside [winStart, stepDate - 1]
            var completeCount = 0
            var completeSum = 0.0
            var totalIntakeDays = 0
            val completeList = ArrayList<Float>(14)
            var d = winStart
            val intakeEnd = minOf(stepDate.minusDays(1), today.minusDays(1))
            while (!d.isAfter(intakeEnd)) {
                totalIntakeDays++
                val v = dayValidityByDate[d]
                val obs = intakeByDate[d]
                if (v == DayIntakeValidity.COMPLETE && obs != null) {
                    completeCount++
                    completeSum += obs.calories
                    completeList.add(obs.calories.toFloat())
                }
                d = d.plusDays(1)
            }

            val windowWeighIns = smoothedWeighIns.count { !it.date.isBefore(winStart) && !it.date.isAfter(stepDate) }
            val completeness = if (totalIntakeDays > 0) completeCount.toDouble() / totalIntakeDays.toDouble() else 0.0
            val avgWindowIntake = if (completeCount > 0) (completeSum / completeCount) else globalMedianIntake

            if (wStart != null &&
                wEnd != null &&
                windowLen >= 10 &&
                completeCount >= 6 &&
                completeness >= 0.45 &&
                windowWeighIns >= 3 &&
                avgWindowIntake != null
            ) {
                val deltaWeightKg = (wEnd - wStart).toDouble()
                val isLoss = deltaWeightKg <= 0.0
                val isNearFirstRecord = ChronoUnit.DAYS.between(actualFirstWeighInDate, winStart) in 0L..5L
                val isNearGoalChange = goalChangeDates.any { gc ->
                    val delta = ChronoUnit.DAYS.between(gc, winStart)
                    delta in -2L..7L
                }
                val isFirstWindow = isNearFirstRecord || isNearGoalChange
                val rho = estimateTissueEnergyDensityKcalPerKg(
                    sex = profile.sex,
                    age = profile.age,
                    heightCm = profile.heightCm,
                    weightKg = (wStart + wEnd) / 2f,
                    isLoss = isLoss,
                    isInitialPhase = isFirstWindow,
                )
                val dailyEnergyStorage = (deltaWeightKg * rho) / windowLen.toDouble()
                val observedTdee = avgWindowIntake - dailyEnergyStorage

                // Observation variance from scale noise + intake completeness + overlap autocorrelation
                val weightNoiseSd = (rho * sqrt(2.0) * scaleVolatilityKg) /
                    (windowLen.toDouble() * sqrt(max(1.0, windowWeighIns / 2.0)))
                val intakeSpreadSd = if (completeList.size >= 3) {
                    val mean = completeSum / completeList.size
                    val variance = completeList.sumOf { (it - mean).pow(2) } / completeList.size
                    (sqrt(variance) / sqrt(completeList.size.toDouble())).coerceIn(40.0, 220.0)
                } else {
                    120.0
                }
                val missingPenaltySd = 360.0 * (1.0 - completeness)
                val overlapFactor = if (dtStep < windowLen) 2.0 else 1.0
                val rawObsVar = overlapFactor * (
                    weightNoiseSd.pow(2) + (intakeSpreadSd + 75.0 + missingPenaltySd).pow(2)
                )

                // Huber robust gating protects against transient water flushes / unlogged holidays
                val innovation = observedTdee - predictedMean
                val innovationSd = sqrt(predictedVar + rawObsVar)
                val huberThreshold = 2.2 * innovationSd
                val effectiveObsVar = if (abs(innovation) > huberThreshold && huberThreshold > 1.0) {
                    val ratio = abs(innovation) / huberThreshold
                    rawObsVar * ratio * ratio
                } else {
                    rawObsVar
                }

                val kalmanGain = predictedVar / (predictedVar + effectiveObsVar)
                val lowerClamp = max(1050.0, currPriorTdee * 0.58)
                val upperClamp = min(5600.0, currPriorTdee * 1.52)
                stateMean = (predictedMean + kalmanGain * innovation).coerceIn(lowerClamp, upperClamp)
                stateVar = max(MIN_POSTERIOR_SD_KCAL.pow(2), (1.0 - kalmanGain) * predictedVar)
                updatesCount++
            } else {
                stateMean = predictedMean
                stateVar = min(priorSd.pow(2) * 1.25, predictedVar)
            }

            history.add(
                TdeeHistoryPoint(
                    dateIso = stepDate.toString(),
                    estimatedTdeeKcal = stateMean.roundToInt(),
                    uncertaintyKcal = (sqrt(stateVar) * CREDIBLE_Z_80).roundToInt().coerceIn(75, 360),
                    priorTdeeKcal = currPriorTdee.roundToInt(),
                    rollingIntakeAvgKcal = avgWindowIntake?.roundToInt(),
                ),
            )
            prevStepDate = stepDate
            prevStepWeight = currWeight
        }

        if (updatesCount == 0) {
            val uncalibratedUncertainty = (((priorSd * CREDIBLE_Z_80) + 5.0) / 10.0).toInt() * 10
            return KalmanTdeeResult(
                estimatedTdeeKcal = priorTdeeAtCurrent,
                uncertaintyKcal = uncalibratedUncertainty.coerceIn(90, 360),
                posteriorSd = priorSd,
                updatesCount = 0,
                history = history,
            )
        }

        val finalSd = sqrt(stateVar)
        val roundedTdee = (((stateMean + 5.0) / 10.0).toInt() * 10).coerceIn(1100, 5500)
        val roundedUncertainty = ((((finalSd * CREDIBLE_Z_80) + 5.0) / 10.0).toInt() * 10).coerceIn(70, 360)
        if (history.isNotEmpty()) {
            val lastIdx = history.lastIndex
            history[lastIdx] = history[lastIdx].copy(
                estimatedTdeeKcal = roundedTdee,
                uncertaintyKcal = roundedUncertainty,
            )
        }

        return KalmanTdeeResult(
            estimatedTdeeKcal = roundedTdee,
            uncertaintyKcal = roundedUncertainty,
            posteriorSd = finalSd,
            updatesCount = updatesCount,
            history = history,
        )
    }

    /**
     * Forbes / Hall-grounded effective tissue energy density (kcal/kg).
     * Avoids the overly rigid constant 7,700 kcal/kg assumption across lean/higher-adiposity bodies
     * and dampens early glycogen/water shifts in week 1.
     */
    fun estimateTissueEnergyDensityKcalPerKg(
        sex: BiologicalSex,
        age: Int,
        heightCm: Int,
        weightKg: Float,
        isLoss: Boolean,
        isInitialPhase: Boolean,
    ): Double {
        val hMeters = (heightCm.coerceIn(120, 230) / 100.0)
        val bmi = weightKg.coerceIn(35f, 250f) / (hMeters * hMeters)
        val sexBit = if (sex == BiologicalSex.MALE) 1.0 else 0.0
        val estBodyFatFrac = ((1.20 * bmi + 0.23 * age - 10.8 * sexBit - 5.4) / 100.0).coerceIn(0.10, 0.52)
        val estFatMassKg = weightKg * estBodyFatFrac

        val baseDensity = if (isLoss) {
            val fatFraction = (estFatMassKg / (estFatMassKg + 5.8)).coerceIn(0.68, 0.87)
            fatFraction * 9400.0 + (1.0 - fatFraction) * 1800.0
        } else {
            val fatFraction = (estFatMassKg / (estFatMassKg + 9.5)).coerceIn(0.48, 0.76)
            fatFraction * 9400.0 + (1.0 - fatFraction) * 2100.0
        }

        val phaseAdjusted = if (isInitialPhase) baseDensity * 0.86 else baseDensity
        return if (isLoss) {
            phaseAdjusted.coerceIn(6200.0, 8400.0)
        } else {
            phaseAdjusted.coerceIn(5500.0, 7600.0)
        }
    }

    fun computeConfidenceScore(
        priorSd: Double,
        posteriorSd: Double,
        dataQuality: DataQualityReport,
        kalmanUpdatesCount: Int,
    ): Int {
        if (dataQuality.level == DataQualityLevel.INSUFFICIENT || kalmanUpdatesCount == 0) {
            val starter = ((dataQuality.completeIntakeDaysLast28 / 14f) * 20f +
                (dataQuality.weighInCountLast28 / 6f) * 15f).roundToInt()
            return starter.coerceIn(0, 34)
        }
        val varianceReduction = (1.0 - (posteriorSd / priorSd).coerceIn(0.2, 1.0)) / 0.8
        val spanFactor = (dataQuality.spanDays / 28.0).coerceIn(0.0, 1.0)
        val completenessFactor = dataQuality.intakeCompletenessRatio.toDouble()
        val weighFactor = (dataQuality.weighInsPerWeek / 4.0).coerceIn(0.0, 1.0)
        val raw = 20.0 + 35.0 * varianceReduction + 20.0 * spanFactor + 15.0 * completenessFactor + 10.0 * weighFactor
        return raw.roundToInt().coerceIn(25, 95)
    }
}
