package com.nutra.app.feature.metabolism

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.nutra.app.domain.metabolism.TdeeHistoryPoint
import com.nutra.app.domain.metabolism.WeightProjectionPoint
import kotlinx.collections.immutable.ImmutableList
import java.time.LocalDate
import kotlin.math.abs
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
                    if (history.isEmpty()) null else metabolismChartIndexForX(touchX, widthPx, padXPx, history.size)
                },
                onScrub = onScrub,
            )
            .drawWithCache {
                val padX = 10.dp.toPx()
                val padY = 10.dp.toPx()
                val w = (size.width - padX * 2f).coerceAtLeast(1f)
                val h = (size.height - padY * 2f).coerceAtLeast(1f)
                val range = (maxY - minY).coerceAtLeast(200f)

                fun xFor(i: Int): Float = padX + w * (i.toFloat() / (history.size - 1).coerceAtLeast(1))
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
                val intakePoints = history.mapIndexedNotNull { i, pt ->
                    pt.rollingIntakeAvgKcal?.let { Offset(xFor(i), yFor(it.toFloat())) }
                }
                val intakePath = Path().apply {
                    intakePoints.forEachIndexed { idx, offset ->
                        if (idx == 0) moveTo(offset.x, offset.y) else lineTo(offset.x, offset.y)
                    }
                }
                val priorY = yFor(history.last().priorTdeeKcal.toFloat())
                val bandColor = colors.accent.copy(alpha = 0.14f)
                val intakeLineColor = colors.ink.copy(alpha = 0.78f)
                val lineStroke = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                val intakeStroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                val dashStroke = 1.dp.toPx()

                onDrawBehind {
                    drawPath(bandPath, color = bandColor)
                    drawLine(
                        color = colors.textTertiary.copy(alpha = 0.45f),
                        start = Offset(padX, priorY),
                        end = Offset(size.width - padX, priorY),
                        strokeWidth = dashStroke,
                        pathEffect = NutraChartPrimitives.TargetDashEffect,
                    )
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
) {
    val colors = NutraTheme.colors
    val curve = analysis.projectionCurve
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
            scrubbedIndexState = scrubbedIndexState,
            onReset = { scrubbedIndexState.value = null },
        )

        if (curve.size >= 2) {
            val targetWeight = analysis.targetWeightKg
            val (minY, maxY) = remember(curve, targetWeight) {
                val vals = buildList {
                    curve.forEach {
                        add(it.expectedKg)
                        add(it.optimisticKg)
                        add(it.conservativeKg)
                    }
                    if (abs(targetWeight - curve.first().expectedKg) <= 20f) add(targetWeight)
                }
                val lo = (vals.minOrNull() ?: 60f)
                val hi = (vals.maxOrNull() ?: 80f)
                val pad = ((hi - lo).coerceAtLeast(1.5f)) * 0.16f
                (lo - pad) to (hi + pad)
            }

            ProjectionChartCanvas(
                curve = curve,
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
                NutraChartLegendItem(color = colors.ink, text = "Beklenen seyir", isDot = true, textColor = colors.textSecondary)
                NutraChartLegendItem(color = colors.ink.copy(alpha = 0.25f), text = "Belirsizlik bandı", isDot = true, textColor = colors.textSecondary)
                NutraChartLegendItem(color = colors.accent, text = "Hedef kilo", isDot = true, textColor = colors.textSecondary)
            }
        }

        analysis.targetEta?.let { eta ->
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
    scrubbedIndexState: State<Int?>,
    onReset: () -> Unit,
) {
    val colors = NutraTheme.colors
    val curve = analysis.projectionCurve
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
                text = if (scrubbedIndex != null && activePoint != null) {
                    "${activePoint.weekOffset}. hafta (${NutraFormatters.formatShortDateWithYearIfNeeded(activePoint.dateIso, referenceToday)})"
                } else {
                    "Doğrusal olmayan dinamik seyir"
                },
                style = NutraTheme.typography.caption,
                color = if (scrubbedIndex != null) colors.onAccentSoft else colors.textSecondary,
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
                val targetY = yFor(targetWeight)
                val showTarget = targetWeight in minY..maxY
                val projectionColor = colors.ink
                val strokeStyle = Stroke(
                    width = 2.5.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                    pathEffect = NutraChartPrimitives.TargetDashEffect,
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
