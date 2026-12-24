package com.nutra.app.feature.metabolism

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.nutra.app.core.common.NutraFormatters
import com.nutra.app.core.designsystem.NutraButton
import com.nutra.app.core.designsystem.NutraButtonSize
import com.nutra.app.core.designsystem.NutraButtonStyle
import com.nutra.app.core.designsystem.NutraCard
import com.nutra.app.core.designsystem.NutraChartLegendItem
import com.nutra.app.core.designsystem.NutraChartPrimitives
import com.nutra.app.core.designsystem.NutraDot
import com.nutra.app.core.designsystem.NutraTheme
import com.nutra.app.core.designsystem.nutraChartScrub
import com.nutra.app.domain.metabolism.MetabolismAnalysisResult
import com.nutra.app.domain.metabolism.TargetEtaRange
import com.nutra.app.domain.metabolism.TdeeHistoryPoint
import com.nutra.app.domain.metabolism.WeightProjectionPoint
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

internal fun metabolismChartIndexForX(
    x: Float,
    widthPx: Int,
    padXPx: Float,
    pointCount: Int,
): Int {
    if (pointCount <= 1) return 0
    val usableWidth = (widthPx.toFloat() - padXPx * 2f).coerceAtLeast(1f)
    val frac = ((x - padXPx) / usableWidth).coerceIn(0f, 1f)
    return (frac * (pointCount - 1)).roundToInt().coerceIn(0, pointCount - 1)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TdeeHistoryChartCard(
    history: ImmutableList<TdeeHistoryPoint>,
    todayIso: String,
) {
    val colors = NutraTheme.colors
    val scrubbedIndexState = remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(history.size) {
        val current = scrubbedIndexState.value
        if (current != null && current !in history.indices) {
            scrubbedIndexState.value = null
        }
    }

    NutraCard(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TdeeHistoryHeader(
            history = history,
            todayIso = todayIso,
            scrubbedIndexState = scrubbedIndexState,
            onReset = { scrubbedIndexState.value = null },
        )

        if (history.size < 2) {
            Text(
                text = "En az 2 haftalık düzenli öğün ve tartı verisi biriktiğinde zaman içindeki TDEE değişim eğrisi çizilir.",
                style = NutraTheme.typography.bodySmall,
                color = colors.textSecondary,
            )
            return@NutraCard
        }

        val (minY, maxY) = remember(history) {
            val vals = buildList {
                history.forEach { pt ->
                    add(pt.estimatedTdeeKcal - pt.uncertaintyKcal)
                    add(pt.estimatedTdeeKcal + pt.uncertaintyKcal)
                    add(pt.priorTdeeKcal)
                    pt.rollingIntakeAvgKcal?.let { add(it) }
                }
            }
            val rawLo = (vals.minOrNull() ?: 1400).toFloat()
            val rawHi = (vals.maxOrNull() ?: 2800).toFloat()
            val center = (rawLo + rawHi) / 2f
            val halfSpan = maxOf((rawHi - rawLo) / 2f + 120f, 200f)
            (center - halfSpan) to (center + halfSpan)
        }

        TdeeHistoryChartCanvas(
            history = history,
            todayIso = todayIso,
            minY = minY,
            maxY = maxY,
            scrubbedIndexState = scrubbedIndexState,
            onScrub = { scrubbedIndexState.value = it },
        )

        Box(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = NutraFormatters.formatShortDate(history.first().dateIso, todayIso),
                style = NutraTheme.typography.caption,
                color = colors.textTertiary,
                modifier = Modifier.align(Alignment.CenterStart),
            )
            Text(
                text = "${NutraFormatters.formatInt(minY.roundToInt())} – ${NutraFormatters.formatInt(maxY.roundToInt())} kcal",
                style = NutraTheme.typography.caption,
                color = colors.textTertiary,
                modifier = Modifier.align(Alignment.Center),
            )
            Text(
                text = NutraFormatters.formatShortDate(history.last().dateIso, todayIso),
                style = NutraTheme.typography.caption,
                color = colors.textTertiary,
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            NutraChartLegendItem(color = colors.accent, text = "Adaptif TDEE", isDot = true, textColor = colors.textSecondary)
            NutraChartLegendItem(color = colors.ink, text = "Ort. alım (14 gün)", isDot = true, textColor = colors.textSecondary)
            NutraChartLegendItem(color = colors.textTertiary, text = "Formül", isDot = true, textColor = colors.textSecondary)
        }
    }
}

@Composable
private fun TdeeHistoryHeader(
    history: ImmutableList<TdeeHistoryPoint>,
    todayIso: String,
    scrubbedIndexState: State<Int?>,
    onReset: () -> Unit,
) {
    val colors = NutraTheme.colors
    val scrubbedIndex = scrubbedIndexState.value
    val activePoint = scrubbedIndex?.let { history.getOrNull(it) } ?: history.lastOrNull()

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "TDEE ve alım geçmişi",
                style = NutraTheme.typography.titleSmall,
                color = colors.textPrimary,
            )
            Text(
                text = if (scrubbedIndex != null && activePoint != null) {
                    "${NutraFormatters.formatShortDate(activePoint.dateIso, todayIso)} · Seçili nokta"
                } else {
                    "Zaman içinde tahmini TDEE ve 14 günlük alım"
                },
                style = NutraTheme.typography.caption,
                color = if (scrubbedIndex != null) colors.onAccentSoft else colors.textSecondary,
            )
            if (activePoint != null) {
                Text(
                    text = "${NutraFormatters.formatInt(activePoint.estimatedTdeeKcal)} ± ${NutraFormatters.formatInt(activePoint.uncertaintyKcal)} kcal",
                    style = NutraTheme.typography.numberMedium,
                    color = colors.textPrimary,
                )
                activePoint.rollingIntakeAvgKcal?.let { intake ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        NutraDot(color = colors.ink, size = 6.dp)
                        Text(
                            text = "14 gün ort. alım: ${NutraFormatters.formatInt(intake)} kcal",
                            style = NutraTheme.typography.caption,
                            color = colors.textSecondary,
                        )
                    }
                }
            }
        }
        if (scrubbedIndex != null) {
            NutraButton(
                text = "Son",
                onClick = onReset,
                style = NutraButtonStyle.Secondary,
                size = NutraButtonSize.Small,
                leadingIcon = Icons.Rounded.Refresh,
            )
        }
    }
}

@Composable
private fun TdeeHistoryChartCanvas(
    history: ImmutableList<TdeeHistoryPoint>,
    todayIso: String,
    minY: Float,
    maxY: Float,
    scrubbedIndexState: State<Int?>,
    onScrub: (Int?) -> Unit,
) {
    val colors = NutraTheme.colors
    val padXPx = with(LocalDensity.current) { 10.dp.toPx() }
    val epochDays = remember(history) {
        history.mapIndexed { idx, pt ->
            runCatching { LocalDate.parse(pt.dateIso).toEpochDay() }.getOrDefault(idx.toLong())
        }
    }
    val minEpoch = epochDays.firstOrNull() ?: 0L
    val epochSpan = ((epochDays.lastOrNull() ?: 0L) - minEpoch).coerceAtLeast(0L)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(168.dp)
            .semantics {
                val activeIdx = scrubbedIndexState.value ?: history.lastIndex
                val pt = history.getOrNull(activeIdx)
                contentDescription = if (pt != null) {
                    "TDEE geçmişi grafiği. ${NutraFormatters.formatShortDate(pt.dateIso, todayIso)}: ${pt.estimatedTdeeKcal} artı eksi ${pt.uncertaintyKcal} kilokalori."
                } else {
                    "TDEE geçmişi grafiği"
                }
                customActions = buildList {
                    if (activeIdx > 0) {
                        add(CustomAccessibilityAction("Önceki noktayı incele") { onScrub(activeIdx - 1); true })
                    }
                    if (activeIdx < history.lastIndex) {
                        add(CustomAccessibilityAction("Sonraki noktayı incele") { onScrub(activeIdx + 1); true })
                    }
                    if (scrubbedIndexState.value != null) {
                        add(CustomAccessibilityAction("Son kayda dön") { onScrub(null); true })
                    }
                }
            }
            .nutraChartScrub(
                scrubbedIndexState = scrubbedIndexState,
                resolveIndex = { touchX, widthPx ->
                    if (history.isEmpty()) {
                        null
                    } else if (epochSpan == 0L) {
                        metabolismChartIndexForX(touchX, widthPx, padXPx, history.size)
                    } else {
                        val usableW = (widthPx - padXPx * 2f).coerceAtLeast(1f)
                        epochDays.indices.minByOrNull { i ->
                            val frac = (epochDays[i] - minEpoch).toFloat() / epochSpan.toFloat()
                            val px = padXPx + usableW * frac
                            abs(px - touchX)
                        }
                    }
                },
                onScrub = onScrub,
            )
            .drawWithCache {
                val padX = 10.dp.toPx()
                val padY = 10.dp.toPx()
                val w = (size.width - padX * 2f).coerceAtLeast(1f)
                val h = (size.height - padY * 2f).coerceAtLeast(1f)
                val range = (maxY - minY).coerceAtLeast(200f)

                fun xFor(i: Int): Float = if (epochSpan > 0L) {
                    padX + w * ((epochDays[i] - minEpoch).toFloat() / epochSpan.toFloat())
                } else {
                    padX + w * (i.toFloat() / (history.size - 1).coerceAtLeast(1))
                }
                fun yFor(v: Float): Float = padY + h * (1f - ((v - minY) / range).coerceIn(0f, 1f))

                val bandPath = Path().apply {
                    history.forEachIndexed { i, pt ->
                        val x = xFor(i)
                        val y = yFor((pt.estimatedTdeeKcal + pt.uncertaintyKcal).toFloat())
                        if (i == 0) moveTo(x, y) else lineTo(x, y)
                    }
                    for (i in history.lastIndex downTo 0) {
                        val pt = history[i]
                        lineTo(xFor(i), yFor((pt.estimatedTdeeKcal - pt.uncertaintyKcal).toFloat()))
                    }
                    close()
                }
                val tdeePath = Path().apply {
                    history.forEachIndexed { i, pt ->
                        val x = xFor(i)
                        val y = yFor(pt.estimatedTdeeKcal.toFloat())
                        if (i == 0) moveTo(x, y) else lineTo(x, y)
                    }
                }
                val priorPath = Path().apply {
                    history.forEachIndexed { i, pt ->
                        val x = xFor(i)
                        val y = yFor(pt.priorTdeeKcal.toFloat())
                        if (i == 0) moveTo(x, y) else lineTo(x, y)
                    }
                }
                val intakePoints = history.mapIndexedNotNull { i, pt ->
                    pt.rollingIntakeAvgKcal?.let { Offset(xFor(i), yFor(it.toFloat())) }
                }
                val intakePath = Path().apply {
                    intakePoints.forEachIndexed { idx, offset ->
                        if (idx == 0) moveTo(offset.x, offset.y) else lineTo(offset.x, offset.y)
                    }
                }
                val bandColor = colors.accent.copy(alpha = 0.14f)
                val intakeLineColor = colors.ink.copy(alpha = 0.78f)
                val lineStroke = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                val intakeStroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                val priorStroke = Stroke(
                    width = 1.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                    pathEffect = NutraChartPrimitives.TargetDashEffect,
                )
                val dashStroke = 1.dp.toPx()

                onDrawBehind {
                    drawPath(bandPath, color = bandColor)
                    if (history.size >= 2) {
                        drawPath(priorPath, color = colors.textTertiary.copy(alpha = 0.45f), style = priorStroke)
                    } else if (history.size == 1) {
                        val priorY = yFor(history.last().priorTdeeKcal.toFloat())
                        drawLine(
                            color = colors.textTertiary.copy(alpha = 0.45f),
                            start = Offset(padX, priorY),
                            end = Offset(size.width - padX, priorY),
                            strokeWidth = dashStroke,
                            pathEffect = NutraChartPrimitives.TargetDashEffect,
                        )
                    }
                    drawPath(tdeePath, color = colors.accent, style = lineStroke)
                    if (intakePoints.size >= 2) {
                        drawPath(intakePath, color = intakeLineColor, style = intakeStroke)
                    }
                    intakePoints.forEach { pt ->
                        drawCircle(color = intakeLineColor, radius = 3.5.dp.toPx(), center = pt)
                    }
                    val activeIdx = scrubbedIndexState.value
                    if (activeIdx != null && activeIdx in history.indices) {
                        val cx = xFor(activeIdx)
                        val cy = yFor(history[activeIdx].estimatedTdeeKcal.toFloat())
                        drawLine(
                            color = colors.controlBorder,
                            start = Offset(cx, padY),
                            end = Offset(cx, size.height - padY),
                            strokeWidth = dashStroke,
                            pathEffect = NutraChartPrimitives.CursorDashEffect,
                        )
                        drawCircle(color = colors.surface, radius = 6.dp.toPx(), center = Offset(cx, cy))
                        drawCircle(color = colors.accent, radius = 4.dp.toPx(), center = Offset(cx, cy))
                    }
                }
            },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DynamicWeightProjectionCard(
    analysis: MetabolismAnalysisResult,
    onSimulateWhatIf: ((Int) -> Pair<ImmutableList<WeightProjectionPoint>, TargetEtaRange?>?)? = null,
) {
    val colors = NutraTheme.colors
    val baseCalories = analysis.activeDailyCalorieGoal.coerceIn(1200, 5000)
    val sliderMin = max(1200, baseCalories - 600)
    val sliderMax = (baseCalories + 600).coerceAtLeast(sliderMin + 200)
    var whatIfCalories by remember(baseCalories) { mutableIntStateOf(baseCalories) }
    val isWhatIfActive = onSimulateWhatIf != null && abs(whatIfCalories - baseCalories) >= 25
    val simulatedPair = remember(isWhatIfActive, whatIfCalories, analysis.estimatedTdeeKcal, analysis.currentTrendWeightKg, analysis.targetWeightKg) {
        if (isWhatIfActive) onSimulateWhatIf.invoke(whatIfCalories) else null
    }
    val curve = simulatedPair?.first ?: analysis.projectionCurve
    val displayedEta = if (isWhatIfActive) simulatedPair?.second else analysis.targetEta
    val paceCurve = if (isWhatIfActive) persistentListOf() else analysis.paceProjectionCurve

    val scrubbedIndexState = remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(curve.size) {
        val current = scrubbedIndexState.value
        if (current != null && current !in curve.indices) {
            scrubbedIndexState.value = null
        }
    }

    NutraCard(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ProjectionChartHeader(
            analysis = analysis,
            curve = curve,
            isWhatIfActive = isWhatIfActive,
            whatIfCalories = whatIfCalories,
            scrubbedIndexState = scrubbedIndexState,
            onReset = { scrubbedIndexState.value = null },
        )

        if (curve.size >= 2) {
            val targetWeight = analysis.targetWeightKg
            val (minY, maxY) = remember(curve, paceCurve, targetWeight) {
                val vals = buildList {
                    curve.forEach {
                        add(it.expectedKg)
                        add(it.optimisticKg)
                        add(it.conservativeKg)
                    }
                    paceCurve.forEach { add(it.expectedKg) }
                    if (abs(targetWeight - curve.first().expectedKg) <= 20f) add(targetWeight)
                }
                val lo = (vals.minOrNull() ?: 60f)
                val hi = (vals.maxOrNull() ?: 80f)
                val pad = ((hi - lo).coerceAtLeast(1.5f)) * 0.16f
                (lo - pad) to (hi + pad)
            }

            ProjectionChartCanvas(
                curve = curve,
                paceCurve = paceCurve,
                todayIso = analysis.analysisDateIso,
                targetWeight = targetWeight,
                minY = minY,
                maxY = maxY,
                scrubbedIndexState = scrubbedIndexState,
                onScrub = { scrubbedIndexState.value = it },
            )

            Box(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Bugün",
                    style = NutraTheme.typography.caption,
                    color = colors.textTertiary,
                    modifier = Modifier.align(Alignment.CenterStart),
                )
                Text(
                    text = "${NutraFormatters.formatKg(minY)} – ${NutraFormatters.formatKg(maxY)} kg",
                    style = NutraTheme.typography.caption,
                    color = colors.textTertiary,
                    modifier = Modifier.align(Alignment.Center),
                )
                Text(
                    text = "${curve.last().weekOffset}. hafta",
                    style = NutraTheme.typography.caption,
                    color = colors.textTertiary,
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                NutraChartLegendItem(
                    color = colors.ink,
                    text = if (isWhatIfActive) "Simülasyon (${NutraFormatters.formatInt(whatIfCalories)} kcal)" else "Hedef / beklenen",
                    isDot = true,
                    textColor = colors.textSecondary,
                )
                if (paceCurve.size >= 2) {
                    NutraChartLegendItem(
                        color = colors.warning,
                        text = "Son 14g tempo",
                        isDot = true,
                        textColor = colors.textSecondary,
                    )
                }
                NutraChartLegendItem(color = colors.ink.copy(alpha = 0.25f), text = "Belirsizlik bandı", isDot = true, textColor = colors.textSecondary)
                NutraChartLegendItem(color = colors.accent, text = "Hedef kilo", isDot = true, textColor = colors.textSecondary)
            }
        }

        if (onSimulateWhatIf != null && analysis.projectionCurve.size >= 2) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Ya böyle devam edersem? · ${NutraFormatters.formatInt(whatIfCalories)} kcal/gün",
                        style = NutraTheme.typography.labelSmall,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                    )
                    if (isWhatIfActive) {
                        NutraButton(
                            text = "Varsayılan",
                            onClick = { whatIfCalories = baseCalories },
                            style = NutraButtonStyle.Secondary,
                            size = NutraButtonSize.Small,
                        )
                    }
                }
                Slider(
                    value = whatIfCalories.toFloat(),
                    onValueChange = { raw ->
                        whatIfCalories = ((raw / 50f).roundToInt() * 50).coerceIn(sliderMin, sliderMax)
                    },
                    valueRange = sliderMin.toFloat()..sliderMax.toFloat(),
                    colors = SliderDefaults.colors(
                        thumbColor = colors.accent,
                        activeTrackColor = colors.accent,
                        inactiveTrackColor = colors.surfaceMuted,
                    ),
                )
            }
        }

        displayedEta?.let { eta ->
            Text(
                text = eta.summaryText,
                style = NutraTheme.typography.bodySmall,
                color = colors.textSecondary,
            )
        }
        Text(
            text = "Kilo değişimi doğrusal ilerlemez; vücut ağırlığı değiştikçe günlük enerji ihtiyacı da kademeli olarak uyum sağlar. Taralı alan belirsizlik aralığını gösterir.",
            style = NutraTheme.typography.caption,
            color = colors.textTertiary,
        )
    }
}

@Composable
private fun ProjectionChartHeader(
    analysis: MetabolismAnalysisResult,
    curve: ImmutableList<WeightProjectionPoint>,
    isWhatIfActive: Boolean,
    whatIfCalories: Int,
    scrubbedIndexState: State<Int?>,
    onReset: () -> Unit,
) {
    val colors = NutraTheme.colors
    val scrubbedIndex = scrubbedIndexState.value
    val activePoint: WeightProjectionPoint? = scrubbedIndex?.let { curve.getOrNull(it) } ?: curve.lastOrNull()
    val referenceToday = remember(analysis.analysisDateIso) {
        runCatching { LocalDate.parse(analysis.analysisDateIso) }.getOrElse { LocalDate.now() }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "Kilo projeksiyonu (16 hafta)",
                style = NutraTheme.typography.titleSmall,
                color = colors.textPrimary,
            )
            Text(
                text = when {
                    scrubbedIndex != null && activePoint != null ->
                        "${activePoint.weekOffset}. hafta (${NutraFormatters.formatShortDateWithYearIfNeeded(activePoint.dateIso, referenceToday)})"
                    isWhatIfActive ->
                        "What-If senaryosu: ${NutraFormatters.formatInt(whatIfCalories)} kcal/gün"
                    else ->
                        "Doğrusal olmayan dinamik seyir"
                },
                style = NutraTheme.typography.caption,
                color = if (scrubbedIndex != null || isWhatIfActive) colors.onAccentSoft else colors.textSecondary,
            )
            if (activePoint != null) {
                val low = minOf(activePoint.optimisticKg, activePoint.conservativeKg)
                val high = maxOf(activePoint.optimisticKg, activePoint.conservativeKg)
                Text(
                    text = "${NutraFormatters.formatKg(activePoint.expectedKg)} kg (${NutraFormatters.formatKg(low)}–${NutraFormatters.formatKg(high)} kg)",
                    style = NutraTheme.typography.numberSmall,
                    color = colors.textPrimary,
                )
            }
        }
        if (scrubbedIndex != null) {
            NutraButton(
                text = "Özet",
                onClick = onReset,
                style = NutraButtonStyle.Secondary,
                size = NutraButtonSize.Small,
                leadingIcon = Icons.Rounded.Refresh,
            )
        }
    }
}

@Composable
private fun ProjectionChartCanvas(
    curve: ImmutableList<WeightProjectionPoint>,
    paceCurve: ImmutableList<WeightProjectionPoint>,
    todayIso: String,
    targetWeight: Float,
    minY: Float,
    maxY: Float,
    scrubbedIndexState: State<Int?>,
    onScrub: (Int?) -> Unit,
) {
    val colors = NutraTheme.colors
    val padXPx = with(LocalDensity.current) { 10.dp.toPx() }
    val referenceToday = remember(todayIso) {
        runCatching { LocalDate.parse(todayIso) }.getOrElse { LocalDate.now() }
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(168.dp)
            .semantics {
                val activeIdx = scrubbedIndexState.value ?: curve.lastIndex
                val pt = curve.getOrNull(activeIdx)
                contentDescription = if (pt != null) {
                    "Kilo projeksiyonu grafiği. ${pt.weekOffset}. hafta (${NutraFormatters.formatShortDateWithYearIfNeeded(pt.dateIso, referenceToday)}): beklenen ${NutraFormatters.formatKg(pt.expectedKg)} kilogram."
                } else {
                    "Kilo projeksiyonu grafiği"
                }
                customActions = buildList {
                    if (activeIdx > 0) {
                        add(CustomAccessibilityAction("Önceki haftayı incele") { onScrub(activeIdx - 1); true })
                    }
                    if (activeIdx < curve.lastIndex) {
                        add(CustomAccessibilityAction("Sonraki haftayı incele") { onScrub(activeIdx + 1); true })
                    }
                    if (scrubbedIndexState.value != null) {
                        add(CustomAccessibilityAction("Özete dön") { onScrub(null); true })
                    }
                }
            }
            .nutraChartScrub(
                scrubbedIndexState = scrubbedIndexState,
                resolveIndex = { touchX, widthPx ->
                    if (curve.isEmpty()) null else metabolismChartIndexForX(touchX, widthPx, padXPx, curve.size)
                },
                onScrub = onScrub,
            )
            .drawWithCache {
                val padX = 10.dp.toPx()
                val padY = 10.dp.toPx()
                val w = (size.width - padX * 2f).coerceAtLeast(1f)
                val h = (size.height - padY * 2f).coerceAtLeast(1f)
                val range = (maxY - minY).coerceAtLeast(1f)

                fun xFor(i: Int): Float = padX + w * (i.toFloat() / (curve.size - 1).coerceAtLeast(1))
                fun yFor(kg: Float): Float = padY + h * (1f - ((kg - minY) / range).coerceIn(0f, 1f))

                val fanPath = Path().apply {
                    curve.forEachIndexed { i, pt ->
                        val hi = maxOf(pt.optimisticKg, pt.conservativeKg)
                        if (i == 0) moveTo(xFor(i), yFor(hi)) else lineTo(xFor(i), yFor(hi))
                    }
                    for (i in curve.lastIndex downTo 0) {
                        val lo = minOf(curve[i].optimisticKg, curve[i].conservativeKg)
                        lineTo(xFor(i), yFor(lo))
                    }
                    close()
                }
                val expectedPath = Path().apply {
                    curve.forEachIndexed { i, pt ->
                        if (i == 0) moveTo(xFor(i), yFor(pt.expectedKg)) else lineTo(xFor(i), yFor(pt.expectedKg))
                    }
                }
                val pacePath = if (paceCurve.size >= 2) {
                    Path().apply {
                        paceCurve.forEachIndexed { i, pt ->
                            val x = padX + w * (i.toFloat() / (paceCurve.size - 1).coerceAtLeast(1))
                            if (i == 0) moveTo(x, yFor(pt.expectedKg)) else lineTo(x, yFor(pt.expectedKg))
                        }
                    }
                } else {
                    null
                }
                val targetY = yFor(targetWeight)
                val showTarget = targetWeight in minY..maxY
                val projectionColor = colors.ink
                val paceColor = colors.warning
                val strokeStyle = Stroke(
                    width = 2.5.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                    pathEffect = NutraChartPrimitives.TargetDashEffect,
                )
                val paceStroke = Stroke(
                    width = 2.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                )

                onDrawBehind {
                    drawPath(fanPath, color = projectionColor.copy(alpha = 0.11f))
                    if (showTarget) {
                        drawLine(
                            color = colors.accent.copy(alpha = 0.65f),
                            start = Offset(padX, targetY),
                            end = Offset(size.width - padX, targetY),
                            strokeWidth = 1.2.dp.toPx(),
                            pathEffect = NutraChartPrimitives.TargetDashEffect,
                        )
                    }
                    pacePath?.let { p ->
                        drawPath(p, color = paceColor, style = paceStroke)
                    }
                    drawPath(expectedPath, color = projectionColor, style = strokeStyle)
                    val idx = scrubbedIndexState.value
                    if (idx != null && idx in curve.indices) {
                        val cx = xFor(idx)
                        val cy = yFor(curve[idx].expectedKg)
                        drawLine(
                            color = colors.controlBorder,
                            start = Offset(cx, padY),
                            end = Offset(cx, size.height - padY),
                            strokeWidth = 1.dp.toPx(),
                            pathEffect = NutraChartPrimitives.CursorDashEffect,
                        )
                        drawCircle(color = colors.surface, radius = 6.dp.toPx(), center = Offset(cx, cy))
                        drawCircle(color = projectionColor, radius = 4.dp.toPx(), center = Offset(cx, cy))
                    }
                }
            },
    )
}
