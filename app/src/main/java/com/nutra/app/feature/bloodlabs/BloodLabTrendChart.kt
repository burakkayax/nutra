package com.nutra.app.feature.bloodlabs

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.nutra.app.core.common.NutraFormatters
import com.nutra.app.core.designsystem.NutraBadge
import com.nutra.app.core.designsystem.NutraChartLegendItem
import com.nutra.app.core.designsystem.NutraChartPrimitives
import com.nutra.app.core.designsystem.NutraTheme
import com.nutra.app.core.designsystem.nutraChartScrub
import com.nutra.app.domain.bloodlab.BloodLabBiomarkerSummary
import com.nutra.app.domain.bloodlab.BloodLabReferencePolicy
import com.nutra.app.domain.model.BloodLabStatus
import kotlin.math.abs

/**
 * Interactive biomarker trend chart with translucent reference band and scrub inspection.
 * Gracefully renders a horizontal reference-band gauge when only a single measurement is recorded.
 */
@Composable
internal fun BloodLabTrendChart(
    summary: BloodLabBiomarkerSummary,
    referencePolicy: BloodLabReferencePolicy,
    modifier: Modifier = Modifier,
) {
    val colors = NutraTheme.colors
    val points = summary.pointsInSelectedRange
    val displayUnit = summary.preferredDisplayUnit
    val refRange = summary.activeReferenceRangeCanonical
    val refMinDisp = referencePolicy.fromCanonical(summary.type, refRange.minCanonical, displayUnit)
    val refMaxDisp = referencePolicy.fromCanonical(summary.type, refRange.maxCanonical, displayUnit)

    val scrubbedIndexState = remember(summary.type, points.size) { mutableStateOf<Int?>(null) }
    val activePoint = scrubbedIndexState.value?.let { points.getOrNull(it) } ?: points.lastOrNull()

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (activePoint != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = NutraFormatters.formatBiomarkerValue(activePoint.displayValue),
                            style = NutraTheme.typography.numberLarge,
                            color = colors.textPrimary,
                            modifier = Modifier.alignByBaseline(),
                        )
                        Text(
                            text = displayUnit.label,
                            style = NutraTheme.typography.body,
                            color = colors.textSecondary,
                            modifier = Modifier.alignByBaseline(),
                        )
                    }
                    Text(
                        text = NutraFormatters.formatFullDate(activePoint.dateIso),
                        style = NutraTheme.typography.caption,
                        color = colors.textSecondary,
                    )
                }

                NutraBadge(
                    text = activePoint.status.label,
                    color = when (activePoint.status) {
                        BloodLabStatus.IN_REF -> colors.onAccentSoft
                        BloodLabStatus.BELOW_REF, BloodLabStatus.ABOVE_REF -> colors.warningText
                    },
                    container = when (activePoint.status) {
                        BloodLabStatus.IN_REF -> colors.accentSoft
                        BloodLabStatus.BELOW_REF, BloodLabStatus.ABOVE_REF -> colors.warningSoft
                    },
                )
            }
        }

        if (points.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(120.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Seçili zaman aralığında ${summary.type.title} kaydı yok.",
                    style = NutraTheme.typography.bodySmall,
                    color = colors.textSecondary,
                )
            }
        } else if (points.size == 1) {
            SingleMeasurementReferenceGauge(
                value = points[0].displayValue,
                refMin = refMinDisp,
                refMax = refMaxDisp,
                status = points[0].status,
            )
        } else {
            val minEpoch = points.first().epochDay
            val maxEpoch = points.last().epochDay
            val epochSpan = (maxEpoch - minEpoch).coerceAtLeast(1L).toFloat()

            val dataMin = points.minOf { it.displayValue }
            val dataMax = points.maxOf { it.displayValue }
            val rawMin = minOf(dataMin, refMinDisp)
            val rawMax = maxOf(dataMax, refMaxDisp)
            val pad = ((rawMax - rawMin) * 0.16f).coerceAtLeast(1f)
            val yMin = (rawMin - pad).coerceAtLeast(0f)
            val yMax = rawMax + pad
            val ySpan = (yMax - yMin).coerceAtLeast(0.01f)

            val padH = 16.dp
            val padV = 16.dp

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(176.dp)
                    .nutraChartScrub(
                        scrubbedIndexState = scrubbedIndexState,
                        resolveIndex = { touchX, widthPx ->
                            val usableW = (widthPx - 32f).coerceAtLeast(1f)
                            var bestIdx = 0
                            var bestDist = Float.MAX_VALUE
                            for (i in points.indices) {
                                val xFrac = if (maxEpoch == minEpoch) {
                                    i.toFloat() / (points.size - 1).coerceAtLeast(1)
                                } else {
                                    (points[i].epochDay - minEpoch) / epochSpan
                                }
                                val px = 16f + xFrac * usableW
                                val dist = abs(touchX - px)
                                if (dist < bestDist) {
                                    bestDist = dist
                                    bestIdx = i
                                }
                            }
                            bestIdx
                        },
                        onScrub = { scrubbedIndexState.value = it },
                    ),
            ) {
                val left = padH.toPx()
                val right = size.width - padH.toPx()
                val top = padV.toPx()
                val bottom = size.height - padV.toPx()
                val plotW = (right - left).coerceAtLeast(1f)
                val plotH = (bottom - top).coerceAtLeast(1f)

                fun yFor(v: Float): Float = bottom - ((v - yMin) / ySpan).coerceIn(0f, 1f) * plotH
                fun xFor(index: Int): Float {
                    val xFrac = if (maxEpoch == minEpoch) {
                        index.toFloat() / (points.size - 1).coerceAtLeast(1)
                    } else {
                        (points[index].epochDay - minEpoch) / epochSpan
                    }
                    return left + xFrac * plotW
                }

                // Translucent reference band
                val refTopY = yFor(refMaxDisp)
                val refBottomY = yFor(refMinDisp)
                drawRoundRect(
                    color = colors.accent.copy(alpha = if (colors.isDark) 0.14f else 0.10f),
                    topLeft = Offset(left, refTopY),
                    size = Size(plotW, (refBottomY - refTopY).coerceAtLeast(2f)),
                    cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                )

                // Dashed reference boundaries
                drawLine(
                    color = colors.accent.copy(alpha = 0.40f),
                    start = Offset(left, refTopY),
                    end = Offset(right, refTopY),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = NutraChartPrimitives.TargetDashEffect,
                )
                drawLine(
                    color = colors.accent.copy(alpha = 0.40f),
                    start = Offset(left, refBottomY),
                    end = Offset(right, refBottomY),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = NutraChartPrimitives.TargetDashEffect,
                )

                val offsets = points.indices.map { i -> Offset(xFor(i), yFor(points[i].displayValue)) }
                val path = NutraChartPrimitives.buildMonotoneCubicPath(offsets)
                drawPath(
                    path = path,
                    color = colors.ink,
                    style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round),
                )

                // Scrub cursor line
                val scrubbedIdx = scrubbedIndexState.value
                if (scrubbedIdx != null && scrubbedIdx in offsets.indices) {
                    val pt = offsets[scrubbedIdx]
                    drawLine(
                        color = colors.textTertiary.copy(alpha = 0.5f),
                        start = Offset(pt.x, top),
                        end = Offset(pt.x, bottom),
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = NutraChartPrimitives.CursorDashEffect,
                    )
                }

                // Data dots
                offsets.forEachIndexed { idx, offset ->
                    val isSelected = idx == (scrubbedIdx ?: offsets.lastIndex)
                    val ptColor = if (points[idx].status == BloodLabStatus.IN_REF) colors.accent else colors.warning
                    drawCircle(
                        color = colors.surface,
                        radius = if (isSelected) 6.5.dp.toPx() else 4.5.dp.toPx(),
                        center = offset,
                    )
                    drawCircle(
                        color = ptColor,
                        radius = if (isSelected) 4.8.dp.toPx() else 3.2.dp.toPx(),
                        center = offset,
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NutraChartLegendItem(
                color = colors.accent,
                text = "${if (refRange.isCustomLabRange) "Rapor" else "Genel"} referans: ${NutraFormatters.formatBiomarkerValue(refMinDisp)} – ${NutraFormatters.formatBiomarkerValue(refMaxDisp)} ${displayUnit.label}",
                isDashed = true,
            )
            if (points.size >= 2) {
                Text(
                    text = "${points.size} ölçüm",
                    style = NutraTheme.typography.caption,
                    color = colors.textTertiary,
                )
            }
        }
    }
}

@Composable
private fun SingleMeasurementReferenceGauge(
    value: Float,
    refMin: Float,
    refMax: Float,
    status: BloodLabStatus,
) {
    val colors = NutraTheme.colors
    val lowBound = minOf(value, refMin) * 0.7f
    val highBound = maxOf(value, refMax) * 1.25f
    val span = (highBound - lowBound).coerceAtLeast(1f)
    val refStartFrac = ((refMin - lowBound) / span).coerceIn(0.05f, 0.90f)
    val refEndFrac = ((refMax - lowBound) / span).coerceIn(refStartFrac + 0.05f, 0.95f)
    val valFrac = ((value - lowBound) / span).coerceIn(0.02f, 0.98f)
    val dotColor = if (status == BloodLabStatus.IN_REF) colors.accent else colors.warning

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp),
        ) {
            val barH = 10.dp.toPx()
            val yTop = (size.height - barH) / 2f
            val r = CornerRadius(barH / 2f, barH / 2f)
            drawRoundRect(
                color = colors.surfaceMuted,
                topLeft = Offset(0f, yTop),
                size = Size(size.width, barH),
                cornerRadius = r,
            )
            drawRoundRect(
                color = colors.accent.copy(alpha = if (colors.isDark) 0.28f else 0.22f),
                topLeft = Offset(size.width * refStartFrac, yTop),
                size = Size(size.width * (refEndFrac - refStartFrac), barH),
                cornerRadius = r,
            )
            val cx = size.width * valFrac
            val cy = size.height / 2f
            drawCircle(color = colors.surface, radius = 9.dp.toPx(), center = Offset(cx, cy))
            drawCircle(color = dotColor, radius = 6.5.dp.toPx(), center = Offset(cx, cy))
        }
        Text(
            text = "İkinci tahlil eklendiğinde zaman içi trend eğrisi oluşur.",
            style = NutraTheme.typography.caption,
            color = colors.textTertiary,
        )
    }
}
