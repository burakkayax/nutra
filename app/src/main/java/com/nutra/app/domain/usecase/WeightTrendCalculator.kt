package com.nutra.app.domain.usecase

import com.nutra.app.domain.metabolism.WeightSignalProcessor
import com.nutra.app.domain.model.WeightEntry
import com.nutra.app.domain.model.WeightTrendPoint
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import javax.inject.Inject
import kotlin.math.ln
import kotlin.math.roundToInt

class WeightTrendCalculator @Inject constructor() {

    /**
     * Computes a time-aware Exponential Moving Average (default tau ≈ 7 days, sharing
     * [WeightSignalProcessor.timeAwareAlpha] with [com.nutra.app.domain.metabolism.AdaptiveMetabolismEngine])
     * over daily scale readings to filter out transient water retention / glycogen fluctuations.
     */
    fun calculateTrend(
        entries: List<WeightEntry>,
        smoothingFactor: Float = 0.25f,
        today: LocalDate = LocalDate.now(),
    ): List<WeightTrendPoint> {
        if (entries.isEmpty()) return emptyList()
        val safeAlpha = if (smoothingFactor.isFinite()) smoothingFactor.coerceIn(0.01f, 1f) else 0.25f
        val tauDays = when {
            kotlin.math.abs(safeAlpha - 0.25f) < 0.001f -> WeightSignalProcessor.WEIGHT_SMOOTHING_TAU_DAYS
            safeAlpha >= 0.999f -> 0.001
            else -> (-1.0 / ln(1.0 - safeAlpha.toDouble())).coerceIn(0.5, 60.0)
        }

        val cleaned = WeightSignalProcessor.cleanDailyWeights(entries, today)
        val valid = cleaned.filter { !it.isOutlier }
        if (valid.isEmpty()) return emptyList()

        if (safeAlpha >= 0.999f) {
            return valid.map { entry ->
                WeightTrendPoint(
                    dateIso = entry.date.toString(),
                    rawWeightKg = entry.weightKg,
                    emaTrendKg = (entry.weightKg * 10f).roundToInt() / 10f,
                    epochDay = entry.date.toEpochDay(),
                )
            }
        }

        val smoothed = WeightSignalProcessor.computeTimeAwareTrend(valid, tauDays = tauDays)
        return smoothed.map { point ->
            WeightTrendPoint(
                dateIso = point.date.toString(),
                rawWeightKg = point.rawWeightKg,
                emaTrendKg = (point.trendWeightKg * 10f).roundToInt() / 10f,
                epochDay = point.date.toEpochDay(),
            )
        }
    }
}
