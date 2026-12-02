package com.nutra.app.feature.micronutrients

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nutra.app.core.common.NutraFormatters
import com.nutra.app.core.designsystem.NutraBadge
import com.nutra.app.core.designsystem.NutraCard
import com.nutra.app.core.designsystem.NutraDivider
import com.nutra.app.core.designsystem.NutraTheme
import com.nutra.app.domain.micronutrient.MicronutrientIntakeStatus
import com.nutra.app.domain.micronutrient.MicronutrientRangeAnalysis
import com.nutra.app.domain.micronutrient.MicronutrientSummaryItem
import kotlin.math.roundToInt

/**
 * Calm-neutral summary card embedded inside AnalyticsScreen linking to [MicronutrientDetailScreen].
 */
@Composable
fun MicronutrientSummaryCard(
    analysis: MicronutrientRangeAnalysis,
    onOpenDetail: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = NutraTheme.colors
    val coveragePercent = (analysis.overallCoverageRatio * 100f).roundToInt()

    NutraCard(
        onClick = onOpenDetail,
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Besin kalitesi & mikrobesinler",
                    style = NutraTheme.typography.titleMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = when {
                        !analysis.hasAnyData -> "Öğün veya takviye eklediğinde özet oluşur"
                        analysis.isOverallLowConfidence -> "Paketli/özel besin yoğunluğu nedeniyle düşük kapsama"
                        else -> "Günlük ortalama (${analysis.loggedMealDaysCount} kayıtlı gün)"
                    },
                    style = NutraTheme.typography.caption,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (analysis.loggedMealDaysCount > 0) {
                NutraBadge(
                    text = if (analysis.isOverallLowConfidence) "Düşük %$coveragePercent" else "%$coveragePercent kapsama",
                    color = if (analysis.isOverallLowConfidence) colors.warningText else colors.textSecondary,
                    container = if (analysis.isOverallLowConfidence) colors.warningSoft else colors.surfaceMuted,
                )
            }

            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = "Mikrobesin detayları",
                tint = colors.textTertiary,
                modifier = Modifier.size(20.dp),
            )
        }

        if (analysis.hasAnyData) {
            NutraDivider()

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                analysis.summaryHighlights.forEach { item ->
                    CompactMicronutrientRow(item = item)
                }
            }

            if (analysis.isOverallLowConfidence) {
                Text(
                    text = "Kapsama %60 altında; eksik besin değerleri sıfır sayılmaz, gerçek alım daha yüksek olabilir.",
                    style = NutraTheme.typography.caption,
                    color = colors.textTertiary,
                )
            }
        }
    }
}

@Composable
private fun CompactMicronutrientRow(
    item: MicronutrientSummaryItem,
) {
    val colors = NutraTheme.colors
    val target = item.target.effectiveTarget.coerceAtLeast(0.01f)
    val foodFraction = (item.dailyAvgFromFood / target).coerceIn(0f, 1f)
    val totalFraction = (item.dailyAvgTotal / target).coerceIn(0f, 1f)

    val foodColor = when (item.status) {
        MicronutrientIntakeStatus.NO_DATA, MicronutrientIntakeStatus.LOW_CONFIDENCE -> colors.textTertiary.copy(alpha = 0.45f)
        MicronutrientIntakeStatus.ELEVATED_UPPER_LIMIT -> colors.warning
        MicronutrientIntakeStatus.LOW -> colors.warning
        MicronutrientIntakeStatus.ON_TRACK -> colors.accent
    }
    val supplementColor = colors.water

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = item.type.title,
                    style = NutraTheme.typography.labelSmall,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.focusHint != null) {
                    NutraBadge(
                        text = "Odak",
                        color = colors.onAccentSoft,
                        container = colors.accentSoft,
                    )
                } else if (item.isLowConfidence && !item.hasSupplementContribution) {
                    Text(
                        text = "(%${(item.coverageRatio * 100f).roundToInt()})",
                        style = NutraTheme.typography.caption,
                        color = colors.textTertiary,
                    )
                }
            }

            Text(
                text = "${NutraFormatters.formatNutrientAmount(item.dailyAvgTotal, item.type.unit)} / ${NutraFormatters.formatNutrientAmount(target, item.type.unit)}",
                style = NutraTheme.typography.caption,
                color = if (item.status == MicronutrientIntakeStatus.ELEVATED_UPPER_LIMIT) colors.warningText else colors.textSecondary,
                maxLines = 1,
            )
        }

        LayeredMicronutrientBar(
            foodFraction = foodFraction,
            totalFraction = totalFraction,
            foodColor = foodColor,
            supplementColor = supplementColor,
            trackColor = colors.surfaceMuted,
            height = 6.dp,
            contentDescription = "${item.type.title} %${item.percentOfTarget}",
        )
    }
}

@Composable
internal fun LayeredMicronutrientBar(
    foodFraction: Float,
    totalFraction: Float,
    foodColor: Color,
    supplementColor: Color,
    trackColor: Color,
    height: Dp = 7.dp,
    contentDescription: String = "",
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .semantics { this.contentDescription = contentDescription },
    ) {
        val radius = CornerRadius(size.height / 2f, size.height / 2f)
        drawRoundRect(
            color = trackColor,
            topLeft = Offset.Zero,
            size = size,
            cornerRadius = radius,
        )
        val clampedTotal = totalFraction.coerceIn(0f, 1f)
        val clampedFood = foodFraction.coerceIn(0f, clampedTotal)
        if (clampedTotal > 0f && clampedTotal > clampedFood) {
            drawRoundRect(
                color = supplementColor,
                topLeft = Offset.Zero,
                size = Size(size.width * clampedTotal, size.height),
                cornerRadius = radius,
            )
        }
        if (clampedFood > 0f) {
            drawRoundRect(
                color = foodColor,
                topLeft = Offset.Zero,
                size = Size(size.width * clampedFood, size.height),
                cornerRadius = radius,
            )
        }
    }
}
