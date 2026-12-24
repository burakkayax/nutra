package com.nutra.app.domain.bloodlab

import androidx.compose.runtime.Immutable
import com.nutra.app.core.database.MealLogFoodMicroRow
import com.nutra.app.domain.micronutrient.MicronutrientFocusHint
import com.nutra.app.domain.model.BiomarkerType
import com.nutra.app.domain.model.BiomarkerUnit
import com.nutra.app.domain.model.BloodLabMeasurement
import com.nutra.app.domain.model.BloodLabRangeOption
import com.nutra.app.domain.model.BloodLabSessionWithMeasurements
import com.nutra.app.domain.model.BloodLabStatus
import com.nutra.app.domain.model.FastingState
import com.nutra.app.domain.model.MicronutrientType
import com.nutra.app.domain.model.SupplementDefinition
import com.nutra.app.domain.model.SupplementLogEntry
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
import kotlin.math.roundToInt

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
    val severity: BloodLabSeverity = BloodLabSeverity.NORMAL,
    val fastingState: FastingState = FastingState.UNSPECIFIED,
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
    val fastingContextNote: String? = null,
    val preLabNutritionCorrelation: String? = null,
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
    val aboveRefLimitHints: ImmutableMap<MicronutrientType, MicronutrientFocusHint> = persistentMapOf(),
    val supplementConflictWarnings: ImmutableList<String> = persistentListOf(),
    val absorptionInteractionTips: ImmutableList<String> = persistentListOf(),
) {
    val hasAnyRecords: Boolean
        get() = totalSessionCount > 0 && recordedBiomarkers.isNotEmpty()
}

/**
 * Computes longitudinal biomarker series, range filters (6 Ay / 1 Yıl / Tümü),
 * neutral reference status, severity grading, fasting context, pre-lab nutrition correlation,
 * supplement conflict/absorption cautions, and soft 6-month focus hints for dietary micronutrients.
 */
@Singleton
class BloodLabAnalyticsEngine @Inject constructor(
    private val referencePolicy: BloodLabReferencePolicy,
) {
    companion object {
        const val SOFT_FOCUS_LOOKBACK_DAYS: Long = 180L
        const val PRE_LAB_CORRELATION_WINDOW_DAYS: Long = 90L
    }

    fun analyze(
        sessions: List<BloodLabSessionWithMeasurements>,
        profile: UserProfile,
        rangeOption: BloodLabRangeOption = BloodLabRangeOption.YEAR_1,
        today: LocalDate = LocalDate.now(),
        activeSupplements: List<SupplementDefinition> = emptyList(),
        preLabMealRows: List<MealLogFoodMicroRow> = emptyList(),
        preLabSupplementLogs: List<SupplementLogEntry> = emptyList(),
    ): BloodLabAnalysisResult {
        val sortedSessions = sessions.sortedWith(
            compareByDescending<BloodLabSessionWithMeasurements> { it.session.dateIso }
                .thenByDescending { it.session.createdAtMillis },
        )
        val latestDateIso = sortedSessions.firstOrNull()?.session?.dateIso

        val fastingBySessionId = HashMap<Long, FastingState>(sessions.size)
        val measurementsByType = HashMap<BiomarkerType, MutableList<BloodLabMeasurement>>()
        for (bundle in sessions) {
            fastingBySessionId[bundle.session.id] = bundle.session.fastingState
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
                val severity = referencePolicy.classifySeverity(m.canonicalValue, ref)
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
                    severity = severity,
                    fastingState = fastingBySessionId[m.sessionId] ?: FastingState.UNSPECIFIED,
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
            val fastingNote = resolveFastingContextNote(type, latest?.fastingState)
            val preLabCorrelation = if (latest != null && (preLabMealRows.isNotEmpty() || preLabSupplementLogs.isNotEmpty())) {
                computePreLabCorrelation(
                    type = type,
                    labDateIso = latest.dateIso,
                    mealRows = preLabMealRows,
                    supplementLogs = preLabSupplementLogs,
                )
            } else {
                null
            }

            summaries[type] = BloodLabBiomarkerSummary(
                type = type,
                latestPoint = latest,
                deltaFromPreviousCanonical = delta,
                allPoints = allPoints.toImmutableList(),
                pointsInSelectedRange = inRange.toImmutableList(),
                activeReferenceRangeCanonical = activeRange,
                preferredDisplayUnit = preferredUnit,
                fastingContextNote = fastingNote,
                preLabNutritionCorrelation = preLabCorrelation,
            )
        }

        val softFocusHints = resolveSoftFocusHints(summaries, today)
        val aboveRefHints = resolveAboveRefLimitHints(summaries, today)
        val conflictWarnings = resolveSupplementConflictWarnings(aboveRefHints, activeSupplements)
        val absorptionTips = resolveAbsorptionInteractionTips(softFocusHints, activeSupplements)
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
            aboveRefLimitHints = aboveRefHints.toImmutableMap(),
            supplementConflictWarnings = conflictWarnings.toImmutableList(),
            absorptionInteractionTips = absorptionTips.toImmutableList(),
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

    fun resolveAboveRefLimitHints(
        summariesByType: Map<BiomarkerType, BloodLabBiomarkerSummary>,
        today: LocalDate = LocalDate.now(),
    ): Map<MicronutrientType, MicronutrientFocusHint> {
        val hints = LinkedHashMap<MicronutrientType, MicronutrientFocusHint>()
        val orderedTypes = BiomarkerType.CORE_TYPES + BiomarkerType.EXTENDED_TYPES
        for (type in orderedTypes) {
            if (type.relatedDietaryNutrients.isEmpty()) continue
            val latest = summariesByType[type]?.latestPoint ?: continue
            if (latest.status != BloodLabStatus.ABOVE_REF) continue
            val measuredDate = runCatching { LocalDate.parse(latest.dateIso) }.getOrNull() ?: continue
            val ageDays = ChronoUnit.DAYS.between(measuredDate, today)
            if (ageDays < 0L || ageDays > SOFT_FOCUS_LOOKBACK_DAYS) continue

            for (nutrient in type.relatedDietaryNutrients) {
                if (nutrient !in hints) {
                    hints[nutrient] = MicronutrientFocusHint(
                        nutrient = nutrient,
                        sourceBiomarker = type,
                        measuredDateIso = latest.dateIso,
                        reasonLabel = "Son ${type.shortTitle} tahlili referans üstü",
                    )
                }
            }
        }
        return hints
    }

    private fun resolveFastingContextNote(
        type: BiomarkerType,
        fastingState: FastingState?,
    ): String? {
        if (fastingState != FastingState.NON_FASTING) return null
        return when (type) {
            BiomarkerType.SERUM_IRON -> "Tokluk ölçümü serum demir değerini geçici olarak etkileyebilir."
            BiomarkerType.CALCIUM, BiomarkerType.MAGNESIUM ->
                "Tokluk durumu ${type.shortTitle} ölçümünde hafif dalgalanmaya yol açabilir."
            else -> null
        }
    }

    private fun resolveSupplementConflictWarnings(
        aboveRefHints: Map<MicronutrientType, MicronutrientFocusHint>,
        activeSupplements: List<SupplementDefinition>,
    ): List<String> {
        if (aboveRefHints.isEmpty() || activeSupplements.isEmpty()) return emptyList()
        val warnings = ArrayList<String>(4)
        for (supp in activeSupplements) {
            if (!supp.isActive) continue
            for (n in supp.nutrients) {
                val hint = aboveRefHints[n.type] ?: continue
                warnings.add(
                    "Son ${hint.sourceBiomarker.shortTitle} tahlilin referans üstü iken aktif '${supp.name}' takviyesi ${n.type.shortTitle} içeriyor — hekiminle gözden geçir.",
                )
            }
        }
        return warnings.distinct()
    }

    private fun resolveAbsorptionInteractionTips(
        softFocusHints: Map<MicronutrientType, MicronutrientFocusHint>,
        activeSupplements: List<SupplementDefinition>,
    ): List<String> {
        val activeNutrients = HashSet<MicronutrientType>(softFocusHints.keys)
        for (supp in activeSupplements) {
            if (!supp.isActive) continue
            for (n in supp.nutrients) activeNutrients.add(n.type)
        }
        val tips = ArrayList<String>(4)
        if (MicronutrientType.IRON in activeNutrients) {
            tips.add("Demir emilimini desteklemek için C vitaminiyle birlikte tüket; çay, kahve ve kalsiyumdan yaklaşık 2 saat ayır.")
        }
        if (MicronutrientType.VITAMIN_D in activeNutrients) {
            tips.add("D vitamini yağda çözündüğü için sağlıklı yağ içeren bir öğünle daha iyi emilir.")
        }
        if (MicronutrientType.CALCIUM in activeNutrients && MicronutrientType.ZINC in activeNutrients) {
            tips.add("Yüksek doz kalsiyum ve çinko takviyelerini farklı öğünlere bölmek emilim yarışını azaltır.")
        }
        return tips
    }

    private fun computePreLabCorrelation(
        type: BiomarkerType,
        labDateIso: String,
        mealRows: List<MealLogFoodMicroRow>,
        supplementLogs: List<SupplementLogEntry>,
    ): String? {
        val primaryNutrient = type.relatedDietaryNutrients.firstOrNull() ?: return null
        val labDate = runCatching { LocalDate.parse(labDateIso) }.getOrNull() ?: return null
        val startIso = labDate.minusDays(PRE_LAB_CORRELATION_WINDOW_DAYS).toString()
        val endIso = labDate.minusDays(1).toString()

        val foodDates = HashSet<String>()
        var nutrientTotal = 0.0
        for (row in mealRows) {
            if (row.dateIso !in startIso..endIso) continue
            val per100 = when (primaryNutrient) {
                MicronutrientType.IRON -> row.ironMgPer100g
                MicronutrientType.VITAMIN_B12 -> row.vitaminB12McgPer100g
                MicronutrientType.CALCIUM -> row.calciumMgPer100g
                MicronutrientType.POTASSIUM -> row.potassiumMgPer100g
                MicronutrientType.MAGNESIUM -> row.magnesiumMgPer100g
                MicronutrientType.ZINC -> row.zincMgPer100g
                MicronutrientType.VITAMIN_C -> row.vitaminCMgPer100g
                else -> null
            } ?: continue
            if (per100.isFinite() && per100 >= 0f && row.totalGrams.isFinite() && row.totalGrams > 0f) {
                foodDates.add(row.dateIso)
                nutrientTotal += (per100.toDouble() * row.totalGrams.toDouble()) / 100.0
            }
        }
        val suppDays = supplementLogs.asSequence()
            .filter { it.dateIso in startIso..endIso && it.nutrients.any { n -> n.type == primaryNutrient && n.amount > 0f } }
            .map { it.dateIso }
            .distinct()
            .count()

        if (foodDates.isEmpty() && suppDays == 0) return null
        val parts = ArrayList<String>(2)
        if (foodDates.isNotEmpty()) {
            val avg = (nutrientTotal / foodDates.size).roundToInt()
            parts.add("besin ort. ~$avg ${primaryNutrient.unit}/gün (${foodDates.size} gün)")
        }
        if (suppDays > 0) {
            parts.add("$suppDays gün takviye")
        }
        return "Tahlil öncesi 90g (${primaryNutrient.shortTitle}): ${parts.joinToString(" · ")}"
    }
}
