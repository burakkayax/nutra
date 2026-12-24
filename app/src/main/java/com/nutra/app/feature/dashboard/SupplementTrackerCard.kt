package com.nutra.app.feature.dashboard

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nutra.app.core.common.NutraFormatters
import com.nutra.app.core.designsystem.NutraCard
import com.nutra.app.core.designsystem.NutraTheme
import com.nutra.app.domain.model.DailySupplementChecklistItem
import com.nutra.app.domain.model.SupplementDefinition
import kotlinx.collections.immutable.ImmutableList

/**
 * Compact 1-tap supplement check-in card rendered on DashboardScreen ONLY when the user
 * has at least one active supplement defined. Keeps Dashboard uncluttered for non-supplement users.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SupplementTrackerCard(
    items: ImmutableList<DailySupplementChecklistItem>,
    onToggleSupplement: (SupplementDefinition) -> Unit,
    onManageSupplements: () -> Unit,
    onSetSupplementDose: ((SupplementDefinition, Float) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    val colors = NutraTheme.colors
    val haptic = LocalHapticFeedback.current
    val takenCount = items.count { it.isTakenToday }

    NutraCard(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Takviyeler",
                    style = NutraTheme.typography.titleMedium,
                    color = colors.textPrimary,
                )
                Text(
                    text = "$takenCount / ${items.size} alındı · tek dokunuşla işaretle",
                    style = NutraTheme.typography.caption,
                    color = if (takenCount == items.size) colors.accent else colors.textSecondary,
                )
            }

            Box(
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(NutraTheme.shapes.pill)
                    .clickable(role = Role.Button, onClick = onManageSupplements)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Yönet",
                    style = NutraTheme.typography.labelSmall,
                    color = colors.textSecondary,
                )
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items.forEach { item ->
                val taken = item.isTakenToday
                val doseCount = item.doseCount.takeIf { it.isFinite() && it > 0f } ?: 1f
                val effectiveDose = if (taken) doseCount else 1f
                val dosePreview = item.definition.nutrients.take(2).joinToString(" · ") { n ->
                    val scaled = n.amount * effectiveDose
                    if (item.definition.nutrients.size == 1) {
                        NutraFormatters.formatNutrientAmount(scaled, n.type.unit)
                    } else {
                        "${n.type.shortTitle} ${NutraFormatters.formatNutrientAmount(scaled, n.type.unit)}"
                    }
                }
                val bg = if (taken) colors.accentSoft else colors.surfaceMuted
                val fg = if (taken) colors.onAccentSoft else colors.textPrimary
                val subFg = if (taken) colors.onAccentSoft.copy(alpha = 0.8f) else colors.textSecondary

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(NutraTheme.shapes.pill)
                            .background(bg)
                            .toggleable(
                                value = taken,
                                role = Role.Checkbox,
                                onValueChange = {
                                    haptic.performHapticFeedback(
                                        if (taken) HapticFeedbackType.TextHandleMove else HapticFeedbackType.Confirm,
                                    )
                                    onToggleSupplement(item.definition)
                                },
                            )
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (taken) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = fg,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Text(
                            text = item.definition.name,
                            style = NutraTheme.typography.labelSmall,
                            color = fg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (dosePreview.isNotBlank()) {
                            Text(
                                text = dosePreview,
                                style = NutraTheme.typography.caption,
                                color = subFg,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    if (taken && onSetSupplementDose != null) {
                        val nextDose = if (doseCount >= 1.9f) 1f else 2f
                        val label = "${NutraFormatters.formatMultiplier(doseCount)}x"
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .heightIn(min = 48.dp)
                                .clip(NutraTheme.shapes.pill)
                                .background(if (doseCount >= 1.9f) colors.ink else colors.surfaceMuted)
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = "${item.definition.name} dozunu ${NutraFormatters.formatMultiplier(nextDose)}x yap",
                                ) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSetSupplementDose(item.definition, nextDose)
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                style = NutraTheme.typography.labelSmall,
                                color = if (doseCount >= 1.9f) colors.onInk else colors.textPrimary,
                            )
                        }
                    }
                }
            }
        }
    }
}
