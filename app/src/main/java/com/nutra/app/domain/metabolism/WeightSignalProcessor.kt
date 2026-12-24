package com.nutra.app.domain.metabolism

import com.nutra.app.domain.model.WeightEntry
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

internal data class CleanedWeightEntry(
    val date: LocalDate,
    val weightKg: Float,
    val isOutlier: Boolean,
)

internal data class SmoothedWeighIn(
    val date: LocalDate,
    val rawWeightKg: Float,
    val trendWeightKg: Float,
)

/**
 * Shared weight time-series signal processor handling daily deduplication,
 * typo/outlier rejection, continuous-time EMA smoothing, linear interpolation,
 * detrended MAD scale volatility, and OLS weekly trend velocity.
 */
internal object WeightSignalProcessor {

    const val WEIGHT_SMOOTHING_TAU_DAYS = 7.0
    private const val OUTLIER_JUMP_KG = 4.0f

    fun timeAwareAlpha(dtDays: Double, tauDays: Double = WEIGHT_SMOOTHING_TAU_DAYS): Double {
        val safeDt = dtDays.coerceAtLeast(1.0)
        val raw = 1.0 - exp(-safeDt / tauDays)
        val maxAlpha = if (safeDt > 14.0) 0.98 else 0.86
        return raw.coerceIn(0.14, maxAlpha)
    }

    fun cleanDailyWeights(entries: List<WeightEntry>, today: LocalDate): List<CleanedWeightEntry> {
        if (entries.isEmpty()) return emptyList()
        val latestByDate = LinkedHashMap<LocalDate, WeightEntry>(entries.size.coerceAtMost(256))
        for (entry in entries) {
            if (!entry.weightKg.isFinite() || entry.weightKg < 30f || entry.weightKg > 300f) continue
            val d = runCatching { LocalDate.parse(entry.dateIso) }.getOrNull() ?: continue
            if (d.isAfter(today)) continue
            val existing = latestByDate[d]
            if (existing == null ||
                entry.timestampMillis > existing.timestampMillis ||
                (entry.timestampMillis == existing.timestampMillis && entry.id > existing.id)
            ) {
                latestByDate[d] = entry
            }
        }
        val sorted = latestByDate.entries.sortedBy { it.key }
        val result = ArrayList<CleanedWeightEntry>(sorted.size)
        val recentValid = ArrayList<Float>(7)
        var lastValidDate: LocalDate? = null

        for (i in sorted.indices) {
            val date = sorted[i].key
            val weight = sorted[i].value.weightKg
            var isOutlier = false
            if (recentValid.isEmpty() && sorted.size >= 3 && i == 0) {
                // Guard against a typo on the very first weigh-in when subsequent readings clearly agree
                val d1 = sorted[1].key
                val w1 = sorted[1].value.weightKg
                val d2 = sorted[2].key
                val w2 = sorted[2].value.weightKg
                val span01 = ChronoUnit.DAYS.between(date, d1).coerceAtLeast(1L)
                val span12 = ChronoUnit.DAYS.between(d1, d2).coerceAtLeast(1L)
                val maxJump01 = OUTLIER_JUMP_KG + (span01 * 0.35f).coerceAtMost(6f)
                val maxJump12 = OUTLIER_JUMP_KG + (span12 * 0.35f).coerceAtMost(6f)
                if (abs(weight - w1) > maxJump01 && abs(w1 - w2) <= maxJump12) {
                    isOutlier = true
                }
            } else if (recentValid.isNotEmpty()) {
                val medianRef = medianFloat(recentValid)
                val prevDate = lastValidDate ?: sorted.getOrNull(i - 1)?.key
                val daysSincePrev = if (prevDate != null) ChronoUnit.DAYS.between(prevDate, date).coerceAtLeast(1L) else 1L
                val diffFromRef = abs(weight - medianRef)
                // Scale plausible jump for long tracking breaks (> 14 days) so returning users are not rejected as outliers
                val gapAllowance = if (daysSincePrev > 14L) {
                    (daysSincePrev * 0.28f).coerceAtMost(18f)
                } else {
                    (daysSincePrev * 0.35f).coerceAtMost(6f)
                }
                val maxPlausibleJump = OUTLIER_JUMP_KG + gapAllowance
                if (diffFromRef > maxPlausibleJump) {
                    // Check if next weigh-in confirms a sustained shift or reverts back (typo)
                    val nextWeight = sorted.getOrNull(i + 1)?.value?.weightKg
                    if (nextWeight == null || abs(nextWeight - medianRef) < abs(nextWeight - weight)) {
                        isOutlier = true
                    }
                }
            }
            result.add(CleanedWeightEntry(date = date, weightKg = weight, isOutlier = isOutlier))
            if (!isOutlier) {
                lastValidDate = date
                recentValid.add(weight)
                if (recentValid.size > 5) recentValid.removeAt(0)
            }
        }
        return result
    }

    fun computeTimeAwareTrend(
        validWeighIns: List<CleanedWeightEntry>,
        tauDays: Double = WEIGHT_SMOOTHING_TAU_DAYS,
    ): List<SmoothedWeighIn> {
        if (validWeighIns.isEmpty()) return emptyList()
        val out = ArrayList<SmoothedWeighIn>(validWeighIns.size)
        var trend = validWeighIns[0].weightKg.toDouble()
        out.add(SmoothedWeighIn(validWeighIns[0].date, validWeighIns[0].weightKg, trend.toFloat()))
        for (i in 1 until validWeighIns.size) {
            val prev = validWeighIns[i - 1]
            val curr = validWeighIns[i]
            val dt = ChronoUnit.DAYS.between(prev.date, curr.date).coerceAtLeast(1L).toDouble()
            val alpha = timeAwareAlpha(dt, tauDays)
            trend = alpha * curr.weightKg + (1.0 - alpha) * trend
            out.add(SmoothedWeighIn(curr.date, curr.weightKg, trend.toFloat()))
        }
        return out
    }

    fun interpolateDailyTrend(
        smoothed: List<SmoothedWeighIn>,
        minDate: LocalDate,
        maxDate: LocalDate,
    ): Map<LocalDate, Float> {
        if (smoothed.isEmpty()) return emptyMap()
        val map = LinkedHashMap<LocalDate, Float>()
        if (smoothed.size == 1) {
            val only = smoothed[0]
            if (!only.date.isBefore(minDate) && !only.date.isAfter(maxDate)) {
                map[only.date] = only.trendWeightKg
            }
            return map
        }
        for (i in 0 until smoothed.lastIndex) {
            val a = smoothed[i]
            val b = smoothed[i + 1]
            val span = ChronoUnit.DAYS.between(a.date, b.date).coerceAtLeast(1L)
            for (offset in 0L until span) {
                val d = a.date.plusDays(offset)
                if (!d.isBefore(minDate) && !d.isAfter(maxDate)) {
                    val frac = offset.toFloat() / span.toFloat()
                    map[d] = a.trendWeightKg + (b.trendWeightKg - a.trendWeightKg) * frac
                }
            }
        }
        val last = smoothed.last()
        if (!last.date.isBefore(minDate) && !last.date.isAfter(maxDate)) {
            map[last.date] = last.trendWeightKg
        }
        return map
    }

    fun computeScaleVolatility(smoothed: List<SmoothedWeighIn>): Double {
        if (smoothed.size < 4) return 0.45
        val recent = smoothed.takeLast(28)
        // Use detrended successive-difference MAD estimator so steady weight loss/gain slope
        // does not bias daily scale noise upward due to EMA lag.
        val shortDiffs = ArrayList<Float>(recent.size)
        for (i in 1 until recent.size) {
            val dt = ChronoUnit.DAYS.between(recent[i - 1].date, recent[i].date)
            if (dt in 1L..4L) {
                shortDiffs.add(recent[i].rawWeightKg - recent[i - 1].rawWeightKg)
            }
        }
        if (shortDiffs.size >= 3) {
            val medDiff = medianFloat(shortDiffs)
            val absDeviations = shortDiffs.map { abs(it - medDiff) }
            val mad = medianFloat(absDeviations).toDouble()
            // For white noise w_t, Var(w_t - w_{t-1}) = 2 * sigma^2 => sigma ≈ 1.4826 * MAD / sqrt(2)
            return ((mad * 1.4826) / sqrt(2.0)).coerceIn(0.22, 1.8)
        }
        // Fallback for sparse weigh-ins: centered residual MAD
        val residuals = recent.map { it.rawWeightKg - it.trendWeightKg }
        val medRes = medianFloat(residuals)
        val absCentered = residuals.map { abs(it - medRes) }
        val mad = medianFloat(absCentered).toDouble()
        return (mad * 1.4826).coerceIn(0.22, 1.8)
    }

    fun computeRecentWeeklyRate(
        smoothed: List<SmoothedWeighIn>,
        dailyTrendByDate: Map<LocalDate, Float>,
        today: LocalDate,
    ): Float {
        if (smoothed.size < 2) return 0f
        val endDate = minOf(smoothed.last().date, today)
        val startDate = maxOf(smoothed.first().date, endDate.minusDays(21))
        return computeWindowWeeklyRate(dailyTrendByDate, startDate, endDate)
    }

    fun computeWindowWeeklyRate(
        dailyTrendByDate: Map<LocalDate, Float>,
        startDate: LocalDate,
        endDate: LocalDate,
    ): Float {
        val span = ChronoUnit.DAYS.between(startDate, endDate).toInt()
        if (span < 3) return 0f

        var n = 0
        var sumX = 0.0
        var sumY = 0.0
        var sumXX = 0.0
        var sumXY = 0.0
        var d = startDate
        var idx = 0
        while (!d.isAfter(endDate)) {
            val y = dailyTrendByDate[d]
            if (y != null) {
                val x = idx.toDouble()
                sumX += x
                sumY += y
                sumXX += x * x
                sumXY += x * y
                n++
            }
            idx++
            d = d.plusDays(1)
        }
        if (n < 3) return 0f
        val denom = n * sumXX - sumX * sumX
        if (abs(denom) < 1e-6) return 0f
        val slopePerDay = (n * sumXY - sumX * sumY) / denom
        return (slopePerDay * 7.0).toFloat().coerceIn(-3.0f, 3.0f)
    }

    fun medianFloat(values: List<Float>): Float {
        if (values.isEmpty()) return 0f
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2f
    }
}
