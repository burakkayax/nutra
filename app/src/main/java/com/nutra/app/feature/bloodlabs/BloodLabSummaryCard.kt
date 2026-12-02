package com.nutra.app.feature.bloodlabs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nutra.app.core.common.NutraFormatters
import com.nutra.app.core.designsystem.NutraButton
import com.nutra.app.core.designsystem.NutraButtonSize
import com.nutra.app.core.designsystem.NutraButtonStyle
import com.nutra.app.core.designsystem.NutraCard
import com.nutra.app.core.designsystem.NutraDivider
import com.nutra.app.core.designsystem.NutraDot
import com.nutra.app.core.designsystem.NutraIconButton
import com.nutra.app.core.designsystem.NutraTheme
import com.nutra.app.domain.bloodlab.BloodLabAnalysisResult
import com.nutra.app.domain.model.BloodLabStatus

/**
 * Compact Blood Labs card placed in a visually separate "Uzun vadeli sağlık" section
 * below the 7/14/30-day analytics cards. Collapses to a single-line dismissible CTA when empty.
 */
@Composable
fun BloodLabSummaryCard(
    analysis: BloodLabAnalysisResult,
    onOpenDetail: () -> Unit,
    onQuickAddSession: () -> Unit,
    onHideCard: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = NutraTheme.colors

    if (!analysis.hasAnyRecords) {
        NutraCard(
            onClick = onOpenDetail,
            modifier = modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = NutraTheme.spacing.card, vertical = 14.dp),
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
                        text = "Kan tahlilleri",
                        style = NutraTheme.typography.titleSmall,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "Ferritin, B12 ve D vitamini trendini takip et",
                        style = NutraTheme.typography.caption,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                NutraButton(
                    text = "Ekle",
                    onClick = onQuickAddSession,
                    style = NutraButtonStyle.Secondary,
                    size = NutraButtonSize.Small,
                    leadingIcon = Icons.Rounded.Add,
                )
                NutraIconButton(
                    icon = Icons.Rounded.Close,
                    contentDescription = "Kan tahlilleri kartını gizle",
                    onClick = onHideCard,
                    size = 36.dp,
                    containerColor = colors.surfaceMuted,
                    contentColor = colors.textTertiary,
                )
            }
        }
        return
    }

    val extraRecordedCount = analysis.recordedBiomarkers.count { !it.isCore }

    NutraCard(
        onClick = onOpenDetail,
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Kan tahlilleri",
                    style = NutraTheme.typography.titleMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val dateLabel = analysis.latestSessionDateIso?.let { "Son tahlil: ${NutraFormatters.formatFullDate(it)}" }
                    ?: "Tüm zamanlar"
                val extraSuffix = if (extraRecordedCount > 0) " · +$extraRecordedCount belirteç" else ""
                Text(
                    text = "$dateLabel$extraSuffix",
                    style = NutraTheme.typography.caption,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = "Kan tahlilleri detayı",
                tint = colors.textTertiary,
                modifier = Modifier.size(20.dp),
            )
        }

        NutraDivider()

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            analysis.coreSummaries.forEach { summary ->
                val latest = summary.latestPoint
                val dotColor = when (latest?.status) {
                    BloodLabStatus.IN_REF -> colors.accent
                    BloodLabStatus.BELOW_REF, BloodLabStatus.ABOVE_REF -> colors.warning
                    null -> colors.divider
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        NutraDot(color = dotColor, size = 7.dp)
                        Text(
                            text = summary.type.shortTitle,
                            style = NutraTheme.typography.caption,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = if (latest != null) {
                            NutraFormatters.formatBiomarkerValue(latest.displayValue)
                        } else {
                            "—"
                        },
                        style = NutraTheme.typography.numberSmall,
                        color = if (latest != null) colors.textPrimary else colors.textTertiary,
                        maxLines = 1,
                    )
                    Text(
                        text = latest?.displayUnit?.label ?: summary.type.canonicalUnit.label,
                        style = NutraTheme.typography.caption,
                        color = colors.textTertiary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
