package com.nutra.app.domain.metabolism

import com.nutra.app.domain.model.BiologicalSex
import com.nutra.app.domain.model.GoalHistoryEntry
import com.nutra.app.domain.model.MetabolismSnapshotRecord
import com.nutra.app.domain.model.UserProfile
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

@Serializable
internal data class Kalman2DStateSnapshot(
    val dateIso: String,
    val weightKg: Double,
    val tdeeKcal: Double,
    val p00: Double,
    val p01: Double,
    val p11: Double,
)

internal data class KalmanTdeeResult(
    val estimatedTdeeKcal: Int,
    val uncertaintyKcal: Int,
    val posteriorSd: Double,
    val finalWeightKg: Float,
    val updatesCount: Int,
    val history: List<TdeeHistoryPoint>,
    val finalStateJson: String?,
)

/**
 * 2D Daily State-Space Kalman filter jointly estimating latent true body weight `W_t`
 * and daily energy expenditure `TDEE_t` directly from raw non-outlier scale weigh-ins.
 *
 * Eliminates causal EMA lag (~236 kcal/day downward bias in window 1) and overlapping-window
 * autocorrelation while incorporating:
 * - PAL-scaled Hall mass-energy feedback
 * - Forbes C = 10.4 kg tissue composition with smooth sigmoid transition at dE = 0
 * - Linear Huber robust gating (never redescending Cauchy lockout on genuine activity shifts)
 * - Carbohydrate, sodium, and goal-change hydration variance inflation
 * - Mild protein TEF adjustment and MNAR weekend missing-intake uncertainty
 */
internal object KalmanTdeeEstimator {

    const val HALL_MASS_ENERGY_COEFF_KCAL_PER_KG = 24.0
    private const val WEEKLY_PROCESS_NOISE_KCAL = 48.0
    private const val MIN_POSTERIOR_SD_KCAL = 65.0
    private const val MIN_WEIGHT_VAR_KG2 = 0.04
    private const val CREDIBLE_Z_80 = 1.28
    private const val MIN_OVERLAP_COMPLETE_DAYS = 6

    private val snapshotJson = Json { ignoreUnknownKeys = true }

    fun hallMassEnergyCoeffKcalPerKg(activityMultiplier: Float): Double {
        val pal = activityMultiplier.toDouble().coerceIn(1.15, 2.2)
        return 10.0 * pal + 5.0 * (pal - 1.0)
    }

    fun estimate(
        profile: UserProfile,
        priorTdeeAtCurrent: Int,
        validWeighIns: List<CleanedWeightEntry>,
        intakeByDate: Map<LocalDate, DailyIntakeObservation>,
        dayValidityByDate: Map<LocalDate, DayIntakeValidity>,
        scaleVolatilityKg: Double,
        goalHistory: List<GoalHistoryEntry>,
        today: LocalDate,
        computeBmr: (BiologicalSex, Int, Int, Float) -> Float,
        warmStartSnapshot: MetabolismSnapshotRecord? = null,
    ): KalmanTdeeResult {
        val priorSd = max(180.0, priorTdeeAtCurrent * 0.10)
        val fallbackWeight = validWeighIns.lastOrNull()?.weightKg ?: profile.currentWeightKg.coerceIn(35f, 250f)

        if (validWeighIns.size < 2) {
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
                finalWeightKg = fallbackWeight,
                updatesCount = 0,
                history = listOf(point),
                finalStateJson = null,
            )
        }

        val lookbackStart = today.minusDays(AdaptiveMetabolismEngine.LOOKBACK_DAYS - 1)
        val firstDate = maxOf(lookbackStart, validWeighIns.first().date)
        val lastDate = minOf(validWeighIns.last().date, today)
        val totalSpanDays = ChronoUnit.DAYS.between(firstDate, lastDate).toInt()
        if (totalSpanDays < 7) {
            val point = TdeeHistoryPoint(
                dateIso = lastDate.toString(),
                estimatedTdeeKcal = priorTdeeAtCurrent,
                uncertaintyKcal = (priorSd * CREDIBLE_Z_80).roundToInt().coerceIn(90, 360),
                priorTdeeKcal = priorTdeeAtCurrent,
                rollingIntakeAvgKcal = null,
            )
            return KalmanTdeeResult(
                estimatedTdeeKcal = priorTdeeAtCurrent,
                uncertaintyKcal = point.uncertaintyKcal,
                posteriorSd = priorSd,
                finalWeightKg = fallbackWeight,
                updatesCount = 0,
                history = listOf(point),
                finalStateJson = null,
            )
        }

        // Zero-intake-evidence invariant: never drift TDEE without at least 6 complete overlapping intake days
        val intakeEnd = today.minusDays(1)
        var totalCompleteOverlapDays = 0
        var overlapCursor = firstDate
        while (!overlapCursor.isAfter(intakeEnd)) {
            if (dayValidityByDate[overlapCursor] == DayIntakeValidity.COMPLETE && intakeByDate[overlapCursor] != null) {
                totalCompleteOverlapDays++
            }
            overlapCursor = overlapCursor.plusDays(1)
        }
        if (totalCompleteOverlapDays < MIN_OVERLAP_COMPLETE_DAYS) {
            val uncalibratedUncertainty = (((priorSd * CREDIBLE_Z_80) + 5.0) / 10.0).toInt() * 10
            val point = TdeeHistoryPoint(
                dateIso = lastDate.toString(),
                estimatedTdeeKcal = priorTdeeAtCurrent,
                uncertaintyKcal = uncalibratedUncertainty.coerceIn(90, 360),
                priorTdeeKcal = priorTdeeAtCurrent,
                rollingIntakeAvgKcal = null,
            )
            return KalmanTdeeResult(
                estimatedTdeeKcal = priorTdeeAtCurrent,
                uncertaintyKcal = point.uncertaintyKcal,
                posteriorSd = priorSd,
                finalWeightKg = fallbackWeight,
                updatesCount = 0,
                history = listOf(point),
                finalStateJson = null,
            )
        }

        val weighInByDate = HashMap<LocalDate, Float>(validWeighIns.size)
        for (w in validWeighIns) {
            if (!w.date.isBefore(firstDate) && !w.date.isAfter(today)) {
                weighInByDate[w.date] = w.weightKg
            }
        }

        val completeObservations = dayValidityByDate.entries
            .filter { it.value == DayIntakeValidity.COMPLETE }
            .mapNotNull { intakeByDate[it.key] }
        val globalMedianIntake = if (completeObservations.isNotEmpty()) {
            WeightSignalProcessor.medianFloat(completeObservations.map { it.calories.toFloat() }).toDouble()
        } else {
            null
        }
        val carbValues = completeObservations.mapNotNull { obs -> obs.carbsGrams.takeIf { it.isFinite() && it > 0f } }
        val medianCarbs = if (carbValues.size >= 5) WeightSignalProcessor.medianFloat(carbValues) else null
        val sodiumValues = completeObservations.mapNotNull { obs -> obs.sodiumMg.takeIf { it.isFinite() && it > 0f } }
        val medianSodium = if (sodiumValues.size >= 5) WeightSignalProcessor.medianFloat(sodiumValues) else null

        val goalChangeDates = goalHistory.mapNotNull { runCatching { LocalDate.parse(it.effectiveDateIso) }.getOrNull() }
        val startWeighIn = weighInByDate[firstDate] ?: validWeighIns.first { !it.date.isBefore(firstDate) }.weightKg
        val startPriorTdee = (computeBmr(profile.sex, profile.age, profile.heightCm, startWeighIn) *
            profile.activityLevel.multiplier).toDouble()
        val gamma = hallMassEnergyCoeffKcalPerKg(profile.activityLevel.multiplier)
        val qDailyTdee = (WEEKLY_PROCESS_NOISE_KCAL / sqrt(7.0)).pow(2)
        val rBase = scaleVolatilityKg.coerceIn(0.22, 1.6).pow(2)

        // Attempt warm-start from persisted 2D Kalman snapshot (only when recent & positive-definite)
        var stateW = startWeighIn.toDouble()
        var stateE = startPriorTdee
        var p00 = max(0.35, scaleVolatilityKg).pow(2)
        var p01 = 0.0
        var p11 = max(180.0, startPriorTdee * 0.10).pow(2)
        val parsedWarmStart = parseWarmStart(warmStartSnapshot, firstDate)
        if (parsedWarmStart != null) {
            val (snap, gapDays) = parsedWarmStart
            stateW = snap.weightKg.coerceIn(30.0, 300.0)
            stateE = snap.tdeeKcal.coerceIn(1050.0, 5600.0)
            p00 = snap.p00 + gapDays * 0.06
            p01 = snap.p01
            p11 = snap.p11 + gapDays * qDailyTdee
            val maxCov = 0.98 * sqrt(p00 * p11)
            p01 = p01.coerceIn(-maxCov, maxCov)
        }

        val actualFirstWeighInDate = validWeighIns.first().date
        var updatesCount = 0
        var totalCompleteSeen = 0
        var innovBiasEwma = 0.0
        var consecutiveSameSign = 0
        var lastInnovSign = 0
        var adaptiveQMultiplier = 1.0
        val history = ArrayList<TdeeHistoryPoint>(18)
        var lastHistoryDate = firstDate

        history.add(
            TdeeHistoryPoint(
                dateIso = firstDate.toString(),
                estimatedTdeeKcal = stateE.roundToInt(),
                uncertaintyKcal = (sqrt(p11) * CREDIBLE_Z_80).roundToInt().coerceIn(75, 360),
                priorTdeeKcal = startPriorTdee.roundToInt(),
                rollingIntakeAvgKcal = null,
            ),
        )

        var d = firstDate.plusDays(1)
        while (!d.isAfter(today)) {
            val intakeDay = d.minusDays(1)
            val validity = dayValidityByDate[intakeDay]
            val obs = intakeByDate[intakeDay]
            val isCompleteDay = validity == DayIntakeValidity.COMPLETE && obs != null

            val intakeKcal: Double
            val tefShiftKcal: Double
            val sigmaIntake: Double
            if (isCompleteDay) {
                intakeKcal = obs.calories.toDouble()
                tefShiftKcal = if (obs.proteinGrams.isFinite() && obs.proteinGrams > 0f && intakeKcal > 100.0) {
                    val proteinShare = (4.0 * obs.proteinGrams / intakeKcal).coerceIn(0.05, 0.50)
                    (0.15 * (proteinShare - 0.18) * intakeKcal).coerceIn(-45.0, 60.0)
                } else {
                    0.0
                }
                sigmaIntake = max(65.0, 0.075 * intakeKcal)
                totalCompleteSeen++
            } else {
                intakeKcal = globalMedianIntake ?: stateE
                tefShiftKcal = 0.0
                val isWeekend = intakeDay.dayOfWeek == DayOfWeek.SATURDAY || intakeDay.dayOfWeek == DayOfWeek.SUNDAY
                sigmaIntake = if (isWeekend) max(520.0, 0.30 * stateE) else max(450.0, 0.26 * stateE)
            }

            // 1. Daily state-space predict step (d-1 -> d)
            val expectedBalance = intakeKcal - stateE - tefShiftKcal
            val isInitialPhase = ChronoUnit.DAYS.between(actualFirstWeighInDate, d) in 0L..6L
            val rho = smoothTissueEnergyDensity(
                sex = profile.sex,
                age = profile.age,
                heightCm = profile.heightCm,
                weightKg = stateW.toFloat().coerceIn(35f, 250f),
                dailyBalanceKcal = expectedBalance,
                isInitialPhase = isInitialPhase,
            )
            val deltaW = expectedBalance / rho
            val currPriorTdee = (computeBmr(profile.sex, profile.age, profile.heightCm, stateW.toFloat()) *
                profile.activityLevel.multiplier).toDouble()
            val lowerClamp = max(1050.0, currPriorTdee * 0.58)
            val upperClamp = min(5600.0, currPriorTdee * 1.52)

            val wPred = (stateW + deltaW).coerceIn(30.0, 300.0)
            val ePred = (stateE + gamma * deltaW).coerceIn(lowerClamp, upperClamp)

            val f01 = -1.0 / rho
            val f11 = 1.0 - (gamma / rho)
            val q00 = (sigmaIntake / rho).pow(2) + 0.035.pow(2)

            // P^- = F * P * F^T + Q
            val fp00 = p00 + f01 * p01
            val fp01 = p01 + f01 * p11
            val fp11 = f11 * p11

            val effectiveQDailyTdee = qDailyTdee * adaptiveQMultiplier
            val maxAdaptiveVar = priorSd.pow(2)
            val rawP11Pred = fp11 * f11 + effectiveQDailyTdee
            val p00Pred = (fp00 + fp01 * f01 + q00).coerceAtLeast(MIN_WEIGHT_VAR_KG2)
            val p01Pred = fp01 * f11
            val p11Pred = (if (adaptiveQMultiplier > 1.0) min(rawP11Pred, max(p11, maxAdaptiveVar)) else rawP11Pred)
                .coerceAtLeast(MIN_POSTERIOR_SD_KCAL.pow(2))

            stateW = wPred
            stateE = ePred
            p00 = p00Pred
            p01 = p01Pred
            p11 = p11Pred

            // 2. Measurement update when a valid raw non-outlier weigh-in exists on day d
            val rawW = weighInByDate[d]
            if (rawW != null) {
                var rObs = rBase
                if (isCompleteDay) {
                    if (medianCarbs != null && obs.carbsGrams.isFinite() && obs.carbsGrams > 0f && abs(obs.carbsGrams - medianCarbs) > 80f) {
                        rObs += 0.35.pow(2)
                    }
                    if (medianSodium != null && obs.sodiumMg.isFinite() && obs.sodiumMg > max(3200f, medianSodium + 1000f)) {
                        rObs += 0.40.pow(2)
                    }
                }
                if (goalChangeDates.any { gc -> ChronoUnit.DAYS.between(gc, d) in 0L..4L }) {
                    rObs += 0.45.pow(2)
                }

                val nu = rawW.toDouble() - wPred
                val innovSd = sqrt(p00Pred + rObs)
                val huberThreshold = 2.2 * innovSd
                // Linear Huber inflation (NOT squared Cauchy) so real +500 kcal activity shifts adapt cleanly
                val rEff = if (abs(nu) > huberThreshold && huberThreshold > 1e-4) {
                    rObs * (abs(nu) / huberThreshold)
                } else {
                    rObs
                }

                val recentComplete14 = countCompleteDaysInWindow(dayValidityByDate, d.minusDays(14), d.minusDays(1))
                val allowEnergyUpdate = totalCompleteSeen >= 4 && recentComplete14 >= 4

                val zInnov = (nu / innovSd).coerceIn(-3.0, 3.0)
                if (abs(nu) >= 0.04) {
                    val sign = if (nu > 0.0) 1 else -1
                    if (sign == lastInnovSign) {
                        consecutiveSameSign++
                    } else {
                        consecutiveSameSign = 1
                        lastInnovSign = sign
                    }
                } else {
                    consecutiveSameSign = (consecutiveSameSign - 1).coerceAtLeast(0)
                }
                innovBiasEwma = 0.75 * innovBiasEwma + 0.25 * zInnov
                adaptiveQMultiplier = if (allowEnergyUpdate && recentComplete14 >= 12 && consecutiveSameSign >= 4 && abs(innovBiasEwma) >= 0.22) {
                    val excess = ((abs(innovBiasEwma) - 0.20) / 0.20).coerceIn(0.0, 2.5)
                    1.0 + 7.0 * excess
                } else {
                    1.0 + (adaptiveQMultiplier - 1.0) * 0.5
                }

                val sEff = p00Pred + rEff
                val k0 = p00Pred / sEff
                val k1 = if (allowEnergyUpdate) p01Pred / sEff else 0.0

                stateW = (wPred + k0 * nu).coerceIn(30.0, 300.0)
                stateE = (ePred + k1 * nu).coerceIn(lowerClamp, upperClamp)

                // Joseph-form covariance update guarantees symmetry & positive semi-definiteness
                val a00 = 1.0 - k0
                val a10 = -k1
                val t00 = a00 * p00Pred
                val t01 = a00 * p01Pred
                val t10 = a10 * p00Pred + p01Pred
                val t11 = a10 * p01Pred + p11Pred

                p00 = (t00 * a00 + k0 * rEff * k0).coerceAtLeast(MIN_WEIGHT_VAR_KG2)
                p11 = (t10 * a10 + t11 + k1 * rEff * k1).coerceAtLeast(MIN_POSTERIOR_SD_KCAL.pow(2))
                val maxCov = 0.98 * sqrt(p00 * p11)
                p01 = (t00 * a10 + t01 + k0 * rEff * k1).coerceIn(-maxCov, maxCov)

                if (k1 != 0.0) {
                    updatesCount++
                }
            }

            // Sample history weekly (plus final trend date if >= 3 days past last sample)
            val daysSinceSample = ChronoUnit.DAYS.between(lastHistoryDate, d)
            val isWeeklySample = daysSinceSample >= 7L && !d.isAfter(lastDate)
            val isFinalSample = d == lastDate && daysSinceSample >= 3L
            if (isWeeklySample || isFinalSample) {
                val rollingIntake = computeTrailingCompleteIntakeAvg(
                    intakeByDate = intakeByDate,
                    dayValidityByDate = dayValidityByDate,
                    startDate = d.minusDays(14),
                    endDate = minOf(d.minusDays(1), intakeEnd),
                )
                history.add(
                    TdeeHistoryPoint(
                        dateIso = d.toString(),
                        estimatedTdeeKcal = stateE.roundToInt(),
                        uncertaintyKcal = (sqrt(p11) * CREDIBLE_Z_80).roundToInt().coerceIn(75, 360),
                        priorTdeeKcal = currPriorTdee.roundToInt(),
                        rollingIntakeAvgKcal = rollingIntake,
                    ),
                )
                lastHistoryDate = d
            }

            d = d.plusDays(1)
        }

        if (updatesCount == 0) {
            val uncalibratedUncertainty = (((priorSd * CREDIBLE_Z_80) + 5.0) / 10.0).toInt() * 10
            return KalmanTdeeResult(
                estimatedTdeeKcal = priorTdeeAtCurrent,
                uncertaintyKcal = uncalibratedUncertainty.coerceIn(90, 360),
                posteriorSd = priorSd,
                finalWeightKg = stateW.toFloat(),
                updatesCount = 0,
                history = listOf(history.first()),
                finalStateJson = null,
            )
        }

        val finalSd = sqrt(p11)
        val roundedTdee = (((stateE + 5.0) / 10.0).toInt() * 10).coerceIn(1100, 5500)
        val roundedUncertainty = ((((finalSd * CREDIBLE_Z_80) + 5.0) / 10.0).toInt() * 10).coerceIn(70, 360)
        if (history.isNotEmpty()) {
            val lastIdx = history.lastIndex
            history[lastIdx] = history[lastIdx].copy(
                estimatedTdeeKcal = roundedTdee,
                uncertaintyKcal = roundedUncertainty,
            )
        }

        val serializedState = runCatching {
            snapshotJson.encodeToString(
                Kalman2DStateSnapshot(
                    dateIso = today.toString(),
                    weightKg = stateW,
                    tdeeKcal = stateE,
                    p00 = p00,
                    p01 = p01,
                    p11 = p11,
                ),
            )
        }.getOrNull()

        return KalmanTdeeResult(
            estimatedTdeeKcal = roundedTdee,
            uncertaintyKcal = roundedUncertainty,
            posteriorSd = finalSd,
            finalWeightKg = stateW.toFloat(),
            updatesCount = updatesCount,
            history = history,
            finalStateJson = serializedState,
        )
    }

    /**
     * Smooth C-infinity Forbes (C = 10.4 kg) / Hall effective tissue energy density (kcal/kg)
     * across energy balance `dE = intake - tdee`, eliminating the jump discontinuity at dW = 0.
     */
    fun smoothTissueEnergyDensity(
        sex: BiologicalSex,
        age: Int,
        heightCm: Int,
        weightKg: Float,
        dailyBalanceKcal: Double,
        isInitialPhase: Boolean = false,
    ): Double {
        val rhoLoss = estimateTissueEnergyDensityKcalPerKg(sex, age, heightCm, weightKg, isLoss = true, isInitialPhase = isInitialPhase)
        val rhoGain = estimateTissueEnergyDensityKcalPerKg(sex, age, heightCm, weightKg, isLoss = false, isInitialPhase = isInitialPhase)
        val clampedBalance = (dailyBalanceKcal / 150.0).coerceIn(-30.0, 30.0)
        val gainWeight = 1.0 / (1.0 + exp(-clampedBalance))
        return rhoLoss * (1.0 - gainWeight) + rhoGain * gainWeight
    }

    /**
     * Forbes (C = 10.4 kg) / Hall-grounded effective tissue energy density (kcal/kg) including
     * synthesis cost on tissue deposition during surplus.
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
            val fatFraction = (estFatMassKg / (estFatMassKg + 10.4)).coerceIn(0.45, 0.88)
            fatFraction * 9400.0 + (1.0 - fatFraction) * 1800.0
        } else {
            val fatFraction = (estFatMassKg / (estFatMassKg + 11.5)).coerceIn(0.40, 0.78)
            fatFraction * 10800.0 + (1.0 - fatFraction) * 2800.0
        }

        val phaseAdjusted = if (isInitialPhase) baseDensity * 0.94 else baseDensity
        return if (isLoss) {
            phaseAdjusted.coerceIn(5600.0, 8600.0)
        } else {
            phaseAdjusted.coerceIn(6400.0, 9400.0)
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

    private fun parseWarmStart(
        record: MetabolismSnapshotRecord?,
        firstDate: LocalDate,
    ): Pair<Kalman2DStateSnapshot, Long>? {
        val raw = record?.kalmanStateJson?.takeIf { it.isNotBlank() } ?: return null
        val snap = runCatching { snapshotJson.decodeFromString<Kalman2DStateSnapshot>(raw) }.getOrNull() ?: return null
        val snapDate = runCatching { LocalDate.parse(snap.dateIso) }.getOrNull() ?: return null
        val gapDays = ChronoUnit.DAYS.between(snapDate, firstDate)
        if (gapDays !in 0L..14L) return null
        if (!snap.weightKg.isFinite() || !snap.tdeeKcal.isFinite() ||
            !snap.p00.isFinite() || !snap.p01.isFinite() || !snap.p11.isFinite()
        ) {
            return null
        }
        if (snap.p00 <= 0.0 || snap.p11 <= 0.0 || abs(snap.p01) >= sqrt(snap.p00 * snap.p11)) return null
        return snap to gapDays
    }

    private fun countCompleteDaysInWindow(
        dayValidityByDate: Map<LocalDate, DayIntakeValidity>,
        start: LocalDate,
        end: LocalDate,
    ): Int {
        var count = 0
        var c = start
        while (!c.isAfter(end)) {
            if (dayValidityByDate[c] == DayIntakeValidity.COMPLETE) count++
            c = c.plusDays(1)
        }
        return count
    }

    private fun computeTrailingCompleteIntakeAvg(
        intakeByDate: Map<LocalDate, DailyIntakeObservation>,
        dayValidityByDate: Map<LocalDate, DayIntakeValidity>,
        startDate: LocalDate,
        endDate: LocalDate,
    ): Int? {
        var sum = 0.0
        var count = 0
        var c = startDate
        while (!c.isAfter(endDate)) {
            if (dayValidityByDate[c] == DayIntakeValidity.COMPLETE) {
                val obs = intakeByDate[c]
                if (obs != null) {
                    sum += obs.calories
                    count++
                }
            }
            c = c.plusDays(1)
        }
        return if (count >= 3) (sum / count).roundToInt() else null
    }
}
