package com.nutra.app.domain.metabolism

import com.nutra.app.domain.model.BiologicalSex
import com.nutra.app.domain.model.GoalHistoryEntry
import com.nutra.app.domain.model.MetabolismSnapshotRecord
import com.nutra.app.domain.model.UserProfile
import com.nutra.app.domain.model.WeightEntry
import com.nutra.app.domain.usecase.NutritionCalculatorUseCase
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import java.time.LocalDate
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Offline, scientifically grounded adaptive metabolism and weight-management facade.
 *
 * Delegates specialized analytical stages to cohesive collaborators:
 * - [WeightSignalProcessor]: daily dedup, outlier rejection, time-aware EMA, MAD volatility & OLS velocity.
 * - [IntakeQualityAnalyzer]: meal logging completeness, OMAD-friendly checks & weekday/weekend breakdown.
 * - [KalmanTdeeEstimator]: 2D daily state-space Kalman filter for latent weight & TDEE with linear Huber gating.
 * - [PlateauDiagnosticEvaluator]: O(W) backward OLS stall detector & normalized 5-hypothesis evaluation.
 * - [CalorieProposalAndProjectionPolicy]: clinical guardrails, calorie proposals & PAL-Hall/Forbes projection.
 */
open class AdaptiveMetabolismEngine @Inject constructor(
    private val nutritionCalculator: NutritionCalculatorUseCase,
) {

    companion object {
        const val MIN_ADULT_AGE = 18
        const val FEMALE_MIN_CALORIES = 1200
        const val MALE_MIN_CALORIES = 1500
        const val MAX_SINGLE_STEP_KCAL = 150
        const val MIN_MEANINGFUL_PROPOSAL_DELTA_KCAL = 60
        const val PROPOSAL_COOLDOWN_DAYS = 7L
        const val LOOKBACK_DAYS = 90L
        const val WINDOW_DAYS = 28L
    }

    open fun analyze(
        profile: UserProfile,
        intakeObservations: List<DailyIntakeObservation>,
        weightEntries: List<WeightEntry>,
        goalHistory: List<GoalHistoryEntry> = emptyList(),
        today: LocalDate = LocalDate.now(),
        warmStartSnapshot: MetabolismSnapshotRecord? = null,
    ): MetabolismAnalysisResult {
        val guardrailState = resolveGuardrailState(profile)
        val guardrailNotice = buildGuardrailNotice(guardrailState, profile.age)

        val cleanedWeights = WeightSignalProcessor.cleanDailyWeights(weightEntries, today)
        val validWeighIns = cleanedWeights.filter { !it.isOutlier }
        val ignoredOutlierCount = cleanedWeights.count { it.isOutlier }

        val currentRawWeight = validWeighIns.lastOrNull()?.weightKg
        val safeProfileWeight = (if (profile.currentWeightKg.isFinite()) profile.currentWeightKg else 75f).coerceIn(35f, 250f)
        val safeTargetWeight = (if (profile.targetWeightKg.isFinite()) profile.targetWeightKg else safeProfileWeight).coerceIn(35f, 250f)

        val lookbackStart = today.minusDays(LOOKBACK_DAYS - 1)
        val smoothedWeighIns = WeightSignalProcessor.computeTimeAwareTrend(validWeighIns)
        val dailyTrendByDate = WeightSignalProcessor.interpolateDailyTrend(smoothedWeighIns, lookbackStart, today)
        val trendWeightRef = smoothedWeighIns.lastOrNull()?.trendWeightKg ?: safeProfileWeight
        val scaleVolatilityKg = WeightSignalProcessor.computeScaleVolatility(smoothedWeighIns)
        val weeklyRateKg = WeightSignalProcessor.computeRecentWeeklyRate(smoothedWeighIns, dailyTrendByDate, today)

        // Anchor prior BMR/TDEE on trend weight (never noisy single-day raw scale fluctuations)
        val priorBmr = computeMifflinBmr(
            sex = profile.sex,
            age = profile.age,
            heightCm = profile.heightCm,
            weightKg = trendWeightRef,
        )
        val priorTdee = (priorBmr * profile.activityLevel.multiplier).roundToInt().coerceIn(1100, 5200)

        val intakeSummary = IntakeQualityAnalyzer.analyze(
            intakeObservations = intakeObservations,
            validWeighIns = validWeighIns,
            ignoredOutlierCount = ignoredOutlierCount,
            priorTdee = priorTdee,
            today = today,
        )

        val kalmanResult = KalmanTdeeEstimator.estimate(
            profile = profile,
            priorTdeeAtCurrent = priorTdee,
            validWeighIns = validWeighIns,
            intakeByDate = intakeSummary.intakeByDate,
            dayValidityByDate = intakeSummary.dayValidityByDate,
            scaleVolatilityKg = scaleVolatilityKg,
            goalHistory = goalHistory,
            today = today,
            computeBmr = ::computeMifflinBmr,
            warmStartSnapshot = warmStartSnapshot,
        )

        val currentTrendWeightKg = if (kalmanResult.updatesCount >= 2 && validWeighIns.size >= 2) {
            kalmanResult.finalWeightKg.coerceIn(30f, 300f)
        } else {
            trendWeightRef
        }
        val estimatedTdee = kalmanResult.estimatedTdeeKcal
        val uncertaintyKcal = kalmanResult.uncertaintyKcal
        val tdeeDeltaFromPrior = estimatedTdee - priorTdee
        val confidenceScore = KalmanTdeeEstimator.computeConfidenceScore(
            priorSd = max(180.0, priorTdee * 0.10),
            posteriorSd = kalmanResult.posteriorSd,
            dataQuality = intakeSummary.dataQuality,
            kalmanUpdatesCount = kalmanResult.updatesCount,
        )
        val isCalibrated = kalmanResult.updatesCount >= 3 &&
            intakeSummary.dataQuality.level != DataQualityLevel.INSUFFICIENT

        val plateauAssessment = PlateauDiagnosticEvaluator.evaluate(
            profile = profile,
            targetWeightKg = safeTargetWeight,
            dailyTrendByDate = dailyTrendByDate,
            smoothedWeighIns = smoothedWeighIns,
            intakeByDate = intakeSummary.intakeByDate,
            dayValidityByDate = intakeSummary.dayValidityByDate,
            scaleVolatilityKg = scaleVolatilityKg,
            dataQuality = intakeSummary.dataQuality,
            avgIntake28 = intakeSummary.avgIntake28,
            currentTrendWeightKg = currentTrendWeightKg,
            today = today,
            goalHistory = goalHistory,
        )

        val calorieProposal = CalorieProposalAndProjectionPolicy.buildCalorieTargetProposal(
            nutritionCalculator = nutritionCalculator,
            profile = profile,
            guardrailState = guardrailState,
            priorBmr = priorBmr,
            estimatedTdee = estimatedTdee,
            uncertaintyKcal = uncertaintyKcal,
            confidenceScore = confidenceScore,
            isCalibrated = isCalibrated,
            targetWeightKg = safeTargetWeight,
            dataQuality = intakeSummary.dataQuality,
            plateau = plateauAssessment,
            currentTrendWeightKg = currentTrendWeightKg,
            weeklyRateKg = weeklyRateKg,
            today = today,
            goalHistory = goalHistory,
        )

        val projectionIntake = CalorieProposalAndProjectionPolicy.resolveProjectionIntake(
            profile = profile,
            avgIntake28 = intakeSummary.avgIntake28,
            avgIntake14 = intakeSummary.avgIntake14,
            completeIntakeCount14 = intakeSummary.completeIntakeCount14,
            dataQuality = intakeSummary.dataQuality,
        )
        val (projectionCurve, targetEta) = CalorieProposalAndProjectionPolicy.projectDynamicWeight(
            profile = profile,
            targetWeightKg = safeTargetWeight,
            startWeightKg = currentTrendWeightKg,
            estimatedTdee = estimatedTdee,
            uncertaintyKcal = uncertaintyKcal,
            projectedIntakeKcal = projectionIntake,
            dataQuality = intakeSummary.dataQuality,
            today = today,
        )
        val recentObservedPace = if (intakeSummary.completeIntakeCount14 >= 5 && intakeSummary.avgIntake14 != null) {
            intakeSummary.avgIntake14
        } else {
            intakeSummary.avgIntake28
        }
        val paceProjectionCurve = if (
            recentObservedPace != null &&
            intakeSummary.dataQuality.level != DataQualityLevel.INSUFFICIENT &&
            abs(recentObservedPace - profile.goals.calories) >= 80
        ) {
            CalorieProposalAndProjectionPolicy.projectDynamicWeight(
                profile = profile,
                targetWeightKg = safeTargetWeight,
                startWeightKg = currentTrendWeightKg,
                estimatedTdee = estimatedTdee,
                uncertaintyKcal = uncertaintyKcal,
                projectedIntakeKcal = recentObservedPace,
                dataQuality = intakeSummary.dataQuality,
                today = today,
            ).first.toImmutableList()
        } else {
            persistentListOf()
        }

        val plainSummary = CalorieProposalAndProjectionPolicy.buildPlainSummary(
            guardrailState = guardrailState,
            dataQuality = intakeSummary.dataQuality,
            priorTdee = priorTdee,
            estimatedTdee = estimatedTdee,
            uncertaintyKcal = uncertaintyKcal,
            weeklyRateKg = weeklyRateKg,
            isCalibrated = isCalibrated,
            goalType = profile.goalType,
        )

        return MetabolismAnalysisResult(
            analysisDateIso = today.toString(),
            guardrailState = guardrailState,
            guardrailNotice = guardrailNotice,
            priorBmrKcal = priorBmr.roundToInt(),
            priorTdeeKcal = priorTdee,
            estimatedTdeeKcal = estimatedTdee,
            uncertaintyKcal = uncertaintyKcal,
            tdeeDeltaFromPriorKcal = tdeeDeltaFromPrior,
            confidenceScore = confidenceScore,
            isAdaptiveCalibrated = isCalibrated,
            currentRawWeightKg = currentRawWeight,
            currentTrendWeightKg = round1(currentTrendWeightKg),
            weeklyWeightChangeKg = round2(weeklyRateKg),
            scaleVolatilityKg = round2(scaleVolatilityKg.toFloat()),
            averageDailyIntakeLast28Kcal = intakeSummary.avgIntake28,
            averageDailyIntakeLast14Kcal = intakeSummary.avgIntake14,
            activeDailyCalorieGoal = profile.goals.calories,
            targetWeightKg = safeTargetWeight,
            dataQuality = intakeSummary.dataQuality,
            tdeeHistory = kalmanResult.history.toImmutableList(),
            projectionCurve = projectionCurve.toImmutableList(),
            targetEta = targetEta,
            plateauAssessment = plateauAssessment,
            calorieProposal = calorieProposal,
            plainSummary = plainSummary,
            weekdayAvgIntakeKcal = intakeSummary.weekdayAvgIntakeKcal,
            weekendAvgIntakeKcal = intakeSummary.weekendAvgIntakeKcal,
            paceProjectionCurve = paceProjectionCurve,
            warmStartStateJson = kalmanResult.finalStateJson,
        )
    }

    /**
     * Interactive "What-If" simulator projecting weight trajectory and ETA for any hypothetical daily intake.
     */
    fun simulateWhatIfProjection(
        profile: UserProfile,
        analysis: MetabolismAnalysisResult,
        customDailyCalories: Int,
        today: LocalDate = LocalDate.now(),
    ): Pair<List<WeightProjectionPoint>, TargetEtaRange?> {
        val safeCalories = customDailyCalories.coerceIn(1000, 6000)
        return CalorieProposalAndProjectionPolicy.projectDynamicWeight(
            profile = profile,
            targetWeightKg = analysis.targetWeightKg,
            startWeightKg = analysis.currentTrendWeightKg,
            estimatedTdee = analysis.estimatedTdeeKcal,
            uncertaintyKcal = analysis.uncertaintyKcal,
            projectedIntakeKcal = safeCalories,
            dataQuality = analysis.dataQuality,
            today = today,
        )
    }

    fun computeMifflinBmr(
        sex: BiologicalSex,
        age: Int,
        heightCm: Int,
        weightKg: Float,
    ): Float = nutritionCalculator.computeMifflinBmr(
        sex = sex,
        age = age,
        heightCm = heightCm,
        weightKg = weightKg,
    )

    internal fun estimateTissueEnergyDensityKcalPerKg(
        sex: BiologicalSex,
        age: Int,
        heightCm: Int,
        weightKg: Float,
        isLoss: Boolean,
        isInitialPhase: Boolean,
    ): Double = KalmanTdeeEstimator.estimateTissueEnergyDensityKcalPerKg(
        sex = sex,
        age = age,
        heightCm = heightCm,
        weightKg = weightKg,
        isLoss = isLoss,
        isInitialPhase = isInitialPhase,
    )

    private fun resolveGuardrailState(profile: UserProfile): MetabolismGuardrailState = when {
        profile.age < MIN_ADULT_AGE -> MetabolismGuardrailState.ADOLESCENT_PROTECTED
        profile.dietaryProfile.specialHealthGuardrail -> MetabolismGuardrailState.SPECIAL_HEALTH_PROTECTED
        else -> MetabolismGuardrailState.NORMAL_ADULT
    }

    private fun buildGuardrailNotice(state: MetabolismGuardrailState, age: Int): String? = when (state) {
        MetabolismGuardrailState.NORMAL_ADULT -> null
        MetabolismGuardrailState.ADOLESCENT_PROTECTED ->
            "Profil yaşın ($age) gelişim dönemi içinde olduğu için standart yetişkin kalori azaltma algoritması devre dışı bırakıldı. Sağlıklı büyüme ve beslenme planı için hekim veya diyetisyen desteği önerilir."
        MetabolismGuardrailState.SPECIAL_HEALTH_PROTECTED ->
            "Özel sağlık / gözetim modu aktif olduğu için otomatik kalori kesintisi önerileri kapalı tutulur. Bu ekran yalnızca gözlem ve trend takibi sunar."
    }

    private fun round1(v: Float): Float = (v * 10f).roundToInt() / 10f
    private fun round2(v: Float): Float = (v * 100f).roundToInt() / 100f
}
