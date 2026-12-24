package com.nutra.app.domain.metabolism

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.max
import kotlin.math.roundToInt

internal data class IntakeQualitySummary(
    val intakeByDate: Map<LocalDate, DailyIntakeObservation>,
    val dayValidityByDate: Map<LocalDate, DayIntakeValidity>,
    val avgIntake28: Int?,
    val avgIntake14: Int?,
    val completeIntakeCount14: Int,
    val weekdayAvgIntakeKcal: Int?,
    val weekendAvgIntakeKcal: Int?,
    val dataQuality: DataQualityReport,
)

/**
 * Evaluates daily meal-log completeness, detects partial/outlier logging days,
 * and constructs the [DataQualityReport] used by the adaptive TDEE and plateau engines.
 */
internal object IntakeQualityAnalyzer {

    fun analyze(
        intakeObservations: List<DailyIntakeObservation>,
        validWeighIns: List<CleanedWeightEntry>,
        ignoredOutlierCount: Int,
        priorTdee: Int,
        today: LocalDate,
        lookbackDays: Long = AdaptiveMetabolismEngine.LOOKBACK_DAYS,
        windowDays: Long = AdaptiveMetabolismEngine.WINDOW_DAYS,
    ): IntakeQualitySummary {
        val intakeByDate = HashMap<LocalDate, DailyIntakeObservation>(intakeObservations.size.coerceAtLeast(16))
        for (obs in intakeObservations) {
            val d = runCatching { LocalDate.parse(obs.dateIso) }.getOrNull() ?: continue
            if (!d.isAfter(today)) {
                intakeByDate[d] = obs
            }
        }

        // Classify completed days (up to yesterday so today's partial intake never skews TDEE)
        val yesterday = today.minusDays(1)
        val lookbackStart = today.minusDays(lookbackDays - 1)
        val window28Start = yesterday.minusDays(windowDays - 1)
        val window14Start = yesterday.minusDays(13)

        val dayValidityByDate = HashMap<LocalDate, DayIntakeValidity>(96)
        var loggedIntakeLast28 = 0
        var completeIntakeLast28 = 0
        var suspectedIncompleteLast28 = 0
        var completeCalSum28 = 0L
        var completeCalSum14 = 0L
        var completeCalCount14 = 0
        var weekdayCalSum = 0L
        var weekdayCount = 0
        var weekendCalSum = 0L
        var weekendCount = 0

        var cursor = lookbackStart
        while (!cursor.isAfter(yesterday)) {
            val obs = intakeByDate[cursor]
            val validity = classifyIntakeDay(obs, priorTdee)
            dayValidityByDate[cursor] = validity
            if (!cursor.isBefore(window28Start)) {
                if (obs != null && obs.calories > 0) loggedIntakeLast28++
                if (validity == DayIntakeValidity.COMPLETE && obs != null) {
                    completeIntakeLast28++
                    completeCalSum28 += obs.calories
                    val isWeekend = cursor.dayOfWeek == DayOfWeek.SATURDAY || cursor.dayOfWeek == DayOfWeek.SUNDAY
                    if (isWeekend) {
                        weekendCalSum += obs.calories
                        weekendCount++
                    } else {
                        weekdayCalSum += obs.calories
                        weekdayCount++
                    }
                    if (!cursor.isBefore(window14Start)) {
                        completeCalSum14 += obs.calories
                        completeCalCount14++
                    }
                } else if (validity == DayIntakeValidity.SUSPECTED_INCOMPLETE) {
                    suspectedIncompleteLast28++
                }
            }
            cursor = cursor.plusDays(1)
        }

        val avgIntake28 = if (completeIntakeLast28 > 0) {
            (completeCalSum28.toDouble() / completeIntakeLast28).roundToInt()
        } else {
            null
        }
        val avgIntake14 = if (completeCalCount14 > 0) {
            (completeCalSum14.toDouble() / completeCalCount14).roundToInt()
        } else {
            null
        }
        val weekdayAvg = if (weekdayCount >= 3) (weekdayCalSum.toDouble() / weekdayCount).roundToInt() else null
        val weekendAvg = if (weekendCount >= 2) (weekendCalSum.toDouble() / weekendCount).roundToInt() else null

        val weighInsLast28 = validWeighIns.count { !it.date.isBefore(today.minusDays(27)) && !it.date.isAfter(today) }
        val spanDays = computeEffectiveSpanDays(validWeighIns, intakeByDate, dayValidityByDate, today)
        val effectiveWindowDays = spanDays.coerceIn(1, 28)
        val intakeCompleteness = (completeIntakeLast28.toFloat() / effectiveWindowDays.toFloat()).coerceIn(0f, 1f)
        val weighInsPerWeek = (weighInsLast28.toFloat() / (effectiveWindowDays / 7f).coerceAtLeast(1f)).coerceAtMost(7f)

        val dataQuality = buildDataQualityReport(
            spanDays = spanDays,
            loggedIntakeLast28 = loggedIntakeLast28,
            completeIntakeLast28 = completeIntakeLast28,
            suspectedIncompleteLast28 = suspectedIncompleteLast28,
            weighInCountLast28 = weighInsLast28,
            totalValidWeighIns = validWeighIns.size,
            intakeCompleteness = intakeCompleteness,
            weighInsPerWeek = weighInsPerWeek,
            ignoredOutliers = ignoredOutlierCount,
        )

        return IntakeQualitySummary(
            intakeByDate = intakeByDate,
            dayValidityByDate = dayValidityByDate,
            avgIntake28 = avgIntake28,
            avgIntake14 = avgIntake14,
            completeIntakeCount14 = completeCalCount14,
            weekdayAvgIntakeKcal = weekdayAvg,
            weekendAvgIntakeKcal = weekendAvg,
            dataQuality = dataQuality,
        )
    }

    private fun classifyIntakeDay(obs: DailyIntakeObservation?, priorTdee: Int): DayIntakeValidity {
        if (obs == null || obs.calories <= 0) return DayIntakeValidity.UNLOGGED
        val extremeHigh = max(6500, (priorTdee * 2.6f).roundToInt())
        if (obs.calories > extremeHigh) return DayIntakeValidity.EXTREME_OUTLIER
        // Regardless of mealTypeCount, unrealistically tiny calorie days are suspected incomplete
        val hardIncompleteFloor = max(500, (priorTdee * 0.35f).roundToInt())
        if (obs.calories < hardIncompleteFloor) {
            return DayIntakeValidity.SUSPECTED_INCOMPLETE
        }
        // OMAD-friendly single-meal rule: multi-item substantial meals (e.g., 1500+ kcal) count as COMPLETE
        val singleMealFloor = max(850, (priorTdee * 0.48f).roundToInt())
        val omadItemFloor = max(750, (priorTdee * 0.42f).roundToInt())
        if (obs.mealTypeCount <= 1 && obs.calories < singleMealFloor && !(obs.itemCount >= 3 && obs.calories >= omadItemFloor)) {
            return DayIntakeValidity.SUSPECTED_INCOMPLETE
        }
        return DayIntakeValidity.COMPLETE
    }

    private fun computeEffectiveSpanDays(
        validWeighIns: List<CleanedWeightEntry>,
        intakeByDate: Map<LocalDate, DailyIntakeObservation>,
        validityByDate: Map<LocalDate, DayIntakeValidity>,
        today: LocalDate,
    ): Int {
        val earliestWeight = validWeighIns.firstOrNull()?.date
        val earliestCompleteIntake = validityByDate.entries
            .filter { it.value == DayIntakeValidity.COMPLETE && (intakeByDate[it.key]?.calories ?: 0) > 0 }
            .minOfOrNull { it.key }
        val latestWeight = validWeighIns.lastOrNull()?.date
        if (earliestWeight == null || earliestCompleteIntake == null || latestWeight == null) return 0
        val overlapStart = maxOf(earliestWeight, earliestCompleteIntake)
        val overlapEnd = minOf(latestWeight, today)
        if (overlapEnd.isBefore(overlapStart)) return 0
        return (ChronoUnit.DAYS.between(overlapStart, overlapEnd).toInt() + 1).coerceAtLeast(1)
    }

    private fun buildDataQualityReport(
        spanDays: Int,
        loggedIntakeLast28: Int,
        completeIntakeLast28: Int,
        suspectedIncompleteLast28: Int,
        weighInCountLast28: Int,
        totalValidWeighIns: Int,
        intakeCompleteness: Float,
        weighInsPerWeek: Float,
        ignoredOutliers: Int,
    ): DataQualityReport {
        val level = when {
            spanDays < 10 || completeIntakeLast28 < 7 || weighInCountLast28 < 4 -> DataQualityLevel.INSUFFICIENT
            spanDays < 14 || completeIntakeLast28 < 12 || weighInCountLast28 < 6 || intakeCompleteness < 0.60f -> DataQualityLevel.LOW
            spanDays >= 24 && completeIntakeLast28 >= 20 && weighInCountLast28 >= 10 && intakeCompleteness >= 0.80f -> DataQualityLevel.HIGH
            else -> DataQualityLevel.MODERATE
        }

        val summary = when (level) {
            DataQualityLevel.INSUFFICIENT ->
                "Kişiselleştirilmiş enerji tahmini için henüz yeterli veri birikmedi. Başlangıç formülü kullanılıyor."
            DataQualityLevel.LOW ->
                "İlk veriler değerlendiriliyor ancak kayıt süresi veya düzeni henüz sınırlı; belirsizlik aralığı geniş."
            DataQualityLevel.MODERATE ->
                "Son kayıtların metabolizmanı kalibre etmek için yeterli; düzenli kayıt sürdükçe güven aralığı daralır."
            DataQualityLevel.HIGH ->
                "Düzenli öğün ve tartı kayıtları sayesinde adaptif enerji tahmininin güvenilirliği yüksek."
        }

        val tip = when {
            weighInCountLast28 < 6 ->
                "Haftada en az 3 sabah tartısı eklemek su dalgalanmalarını ayrıştırmaya yardımcı olur."
            intakeCompleteness < 0.75f || suspectedIncompleteLast28 >= 3 ->
                "Eksik veya tek öğünlü günler belirsizliği artırır; ana öğünleri düzenli kaydetmeye çalış."
            spanDays < 21 ->
                "En az 3 haftalık veri biriktiğinde kişisel enerji harcaman çok daha netleşir."
            ignoredOutliers > 0 ->
                "$ignoredOutliers adet olağandışı tartı sıçraması analizde gürültü olarak filtrelendi."
            else -> null
        }

        return DataQualityReport(
            level = level,
            spanDays = spanDays,
            loggedIntakeDaysLast28 = loggedIntakeLast28,
            completeIntakeDaysLast28 = completeIntakeLast28,
            suspectedIncompleteDaysLast28 = suspectedIncompleteLast28,
            weighInCountLast28 = weighInCountLast28,
            totalValidWeighIns = totalValidWeighIns,
            intakeCompletenessRatio = intakeCompleteness,
            weighInsPerWeek = (weighInsPerWeek * 10f).roundToInt() / 10f,
            ignoredOutlierWeighIns = ignoredOutliers,
            summaryMessage = summary,
            improvementTip = tip,
        )
    }
}
