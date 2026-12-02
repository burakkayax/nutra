package com.nutra.app.domain.bloodlab

import androidx.compose.runtime.Immutable
import com.nutra.app.domain.micronutrient.MicronutrientFocusHint
import com.nutra.app.domain.model.BiomarkerType
import com.nutra.app.domain.model.BiomarkerUnit
import com.nutra.app.domain.model.BloodLabMeasurement
import com.nutra.app.domain.model.BloodLabRangeOption
import com.nutra.app.domain.model.BloodLabSessionWithMeasurements
import com.nutra.app.domain.model.BloodLabStatus
import com.nutra.app.domain.model.MicronutrientType
import com.nutra.app.domain.model.UserProfile
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import javax.inject.Inject
import javax.inject.Singleton

@Immutable
data class BloodLabChartPoint(
    val measurementId: Long,
    val sessionId: Long,
    val dateIso: String,
    val epochDay: Long,
    val canonicalValue: Float,
    val displayValue: Float,
    val displayUnit: BiomarkerUnit,
    val status: BloodLabStatus,
    val referenceRangeCanonical: BiomarkerReferenceRange,
)

@Immutable
data class BloodLabBiomarkerSummary(
    val type: BiomarkerType,
    val latestPoint: BloodLabChartPoint?,
    val deltaFromPreviousCanonical: Float?,
    val allPoints: ImmutableList<BloodLabChartPoint>,
    val pointsInSelectedRange: ImmutableList<BloodLabChartPoint>,
    val activeReferenceRangeCanonical: BiomarkerReferenceRange,
    val preferredDisplayUnit: BiomarkerUnit,
) {
    val hasData: Boolean
        get() = latestPoint != null
}

@Immutable
data class BloodLabAnalysisResult(
    val rangeOption: BloodLabRangeOption,
    val latestSessionDateIso: String?,
    val totalSessionCount: Int,
    val summariesByType: ImmutableMap<BiomarkerType, BloodLabBiomarkerSummary>,
    val recordedBiomarkers: ImmutableList<BiomarkerType>,
    val coreSummaries: ImmutableList<BloodLabBiomarkerSummary>,
    val sessionsNewestFirst: ImmutableList<BloodLabSessionWithMeasurements>,
    val softFocusHints: ImmutableMap<MicronutrientType, MicronutrientFocusHint>,
) {
    val hasAnyRecords: Boolean
        get() = totalSessionCount > 0 && recordedBiomarkers.isNotEmpty()
}

/**
 * Computes longitudinal biomarker series, range filters (6 Ay / 1 Yıl / Tümü),
 * neutral reference status, and soft 6-month focus hints for dietary micronutrients.
 */
@Singleton
class BloodLabAnalyticsEngine @Inject constructor(
    private val referencePolicy: BloodLabReferencePolicy,
) {
    companion object {
        const val SOFT_FOCUS_LOOKBACK_DAYS: Long = 180L
    }

    fun analyze(
        sessions: List<BloodLabSessionWithMeasurements>,
        profile: UserProfile,
        rangeOption: BloodLabRangeOption = BloodLabRangeOption.YEAR_1,
        today: LocalDate = LocalDate.now(),
    ): BloodLabAnalysisResult {
        val sortedSessions = sessions.sortedWith(
            compareByDescending<BloodLabSessionWithMeasurements> { it.session.dateIso }
                .thenByDescending { it.session.createdAtMillis },
        )
        val latestDateIso = sortedSessions.firstOrNull()?.session?.dateIso

        val measurementsByType = HashMap<BiomarkerType, MutableList<BloodLabMeasurement>>()
        for (bundle in sessions) {
            for (m in bundle.measurements) {
                measurementsByType.getOrPut(m.biomarkerType) { ArrayList() }.add(m)
            }
        }

        val rangeCutoffDate = rangeOption.months?.let { today.minusMonths(it) }
        val summaries = LinkedHashMap<BiomarkerType, BloodLabBiomarkerSummary>(BiomarkerType.entries.size)
        val recordedTypes = ArrayList<BiomarkerType>()

        for (type in BiomarkerType.entries) {
            val rawList = measurementsByType[type].orEmpty()
                .sortedWith(compareBy<BloodLabMeasurement> { it.dateIso }.thenBy { it.timestampMillis })

            val preferredUnit = rawList.lastOrNull()?.displayUnit ?: type.canonicalUnit
            val allPoints = rawList.mapNotNull { m ->
                val parsedDate = runCatching { LocalDate.parse(m.dateIso) }.getOrNull() ?: return@mapNotNull null
                val ref = referencePolicy.resolveRangeCanonical(
                    type = type,
                    profile = profile,
                    customMinCanonical = m.customRefMinCanonical,
                    customMaxCanonical = m.customRefMaxCanonical,
                )
                val status = referencePolicy.classifyStatus(m.canonicalValue, ref)
                val displayVal = referencePolicy.fromCanonical(type, m.canonicalValue, preferredUnit)
                BloodLabChartPoint(
                    measurementId = m.id,
                    sessionId = m.sessionId,
                    dateIso = m.dateIso,
                    epochDay = parsedDate.toEpochDay(),
                    canonicalValue = m.canonicalValue,
                    displayValue = displayVal,
                    displayUnit = preferredUnit,
                    status = status,
                    referenceRangeCanonical = ref,
                )
            }

            if (allPoints.isNotEmpty()) {
                recordedTypes.add(type)
            }

            val inRange = if (rangeCutoffDate == null) {
                allPoints
            } else {
                val cutoffEpoch = rangeCutoffDate.toEpochDay()
                allPoints.filter { it.epochDay >= cutoffEpoch }
            }

            val latest = allPoints.lastOrNull()
            val prev = if (allPoints.size >= 2) allPoints[allPoints.size - 2] else null
            val delta = if (latest != null && prev != null) latest.canonicalValue - prev.canonicalValue else null
            val activeRange = latest?.referenceRangeCanonical
                ?: referencePolicy.defaultRangeCanonical(type, profile.sex, profile.age)

            summaries[type] = BloodLabBiomarkerSummary(
                type = type,
                latestPoint = latest,
                deltaFromPreviousCanonical = delta,
                allPoints = allPoints.toImmutableList(),
                pointsInSelectedRange = inRange.toImmutableList(),
                activeReferenceRangeCanonical = activeRange,
                preferredDisplayUnit = preferredUnit,
            )
        }

        val softFocusHints = resolveSoftFocusHints(summaries, today)
        val coreSummaries = BiomarkerType.CORE_TYPES.map { summaries.getValue(it) }.toImmutableList()

        return BloodLabAnalysisResult(
            rangeOption = rangeOption,
            latestSessionDateIso = latestDateIso,
            totalSessionCount = sessions.size,
            summariesByType = summaries.toImmutableMap(),
            recordedBiomarkers = recordedTypes.toImmutableList(),
            coreSummaries = coreSummaries,
            sessionsNewestFirst = sortedSessions.toImmutableList(),
            softFocusHints = softFocusHints.toImmutableMap(),
        )
    }

    /**
     * Produces non-diagnostic soft UI focus hints when a biomarker's most recent lab result
     * within the last 180 days is below its reference band.
     */
    fun resolveSoftFocusHints(
        summariesByType: Map<BiomarkerType, BloodLabBiomarkerSummary>,
        today: LocalDate = LocalDate.now(),
    ): Map<MicronutrientType, MicronutrientFocusHint> {
        val hints = LinkedHashMap<MicronutrientType, MicronutrientFocusHint>()
        // Prioritize core biomarkers first so Ferritin takes precedence over Serum Iron/Hemoglobin for IRON
        val orderedTypes = BiomarkerType.CORE_TYPES + BiomarkerType.EXTENDED_TYPES
        for (type in orderedTypes) {
            if (type.relatedDietaryNutrients.isEmpty()) continue
            val latest = summariesByType[type]?.latestPoint ?: continue
            if (latest.status != BloodLabStatus.BELOW_REF) continue
            val measuredDate = runCatching { LocalDate.parse(latest.dateIso) }.getOrNull() ?: continue
            val ageDays = ChronoUnit.DAYS.between(measuredDate, today)
            if (ageDays < 0L || ageDays > SOFT_FOCUS_LOOKBACK_DAYS) continue

            for (nutrient in type.relatedDietaryNutrients) {
                if (nutrient !in hints) {
                    hints[nutrient] = MicronutrientFocusHint(
                        nutrient = nutrient,
                        sourceBiomarker = type,
                        measuredDateIso = latest.dateIso,
                        reasonLabel = "Son ${type.shortTitle} tahlili referans altı",
                    )
                }
            }
        }
        return hints
    }
}
