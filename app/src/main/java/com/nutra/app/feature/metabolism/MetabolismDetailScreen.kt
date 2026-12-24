package com.nutra.app.feature.metabolism

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nutra.app.core.common.NutraFormatters
import com.nutra.app.core.designsystem.NutraBadge
import com.nutra.app.core.designsystem.NutraButton
import com.nutra.app.core.designsystem.NutraButtonSize
import com.nutra.app.core.designsystem.NutraButtonStyle
import com.nutra.app.core.designsystem.NutraCard
import com.nutra.app.core.designsystem.NutraContentMaxWidth
import com.nutra.app.core.designsystem.NutraDivider
import com.nutra.app.core.designsystem.NutraLinearProgress
import com.nutra.app.core.designsystem.NutraSkeletonBar
import com.nutra.app.core.designsystem.NutraSnackbarHost
import com.nutra.app.core.designsystem.NutraSnackbarTone
import com.nutra.app.core.designsystem.NutraStickyScreenHeader
import com.nutra.app.core.designsystem.NutraStickySubScreenHeaderTopReservedPadding
import com.nutra.app.core.designsystem.NutraTheme
import com.nutra.app.core.designsystem.rememberAccessibleSnackbarTimeout
import com.nutra.app.core.designsystem.rememberHeaderCollapseFraction
import com.nutra.app.core.designsystem.rememberSkeletonPulseAlpha
import com.nutra.app.domain.metabolism.CalorieTargetProposal
import com.nutra.app.domain.metabolism.MetabolismAnalysisResult
import com.nutra.app.domain.metabolism.MetabolismGuardrailState
import com.nutra.app.domain.metabolism.TargetEtaRange
import com.nutra.app.domain.metabolism.WeightProjectionPoint
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * Calm-neutral summary card embedded inside AnalyticsScreen linking to [MetabolismDetailScreen].
 */
@Composable
fun MetabolismSummaryCard(
    analysis: MetabolismAnalysisResult,
    onOpenDetail: () -> Unit,
    onApproveProposal: (CalorieTargetProposal) -> Unit,
    onDismissProposal: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = NutraTheme.colors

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
                    text = "Adaptif Metabolizma",
                    style = NutraTheme.typography.titleMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "Tahmini günlük enerji harcaması",
                    style = NutraTheme.typography.caption,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = "Detaylı metabolizma analizi",
                tint = colors.textTertiary,
                modifier = Modifier.size(20.dp),
            )
        }

        // Hero TDEE value
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = NutraFormatters.formatInt(analysis.estimatedTdeeKcal),
                style = NutraTheme.typography.numberLarge,
                color = colors.textPrimary,
                modifier = Modifier.alignByBaseline(),
            )
            Text(
                text = "± ${NutraFormatters.formatInt(analysis.uncertaintyKcal)} kcal/gün",
                style = NutraTheme.typography.body,
                color = colors.textSecondary,
                modifier = Modifier.alignByBaseline(),
            )
        }

        NutraDivider()

        // Two essential sub-metrics: Weekly rate & Average intake
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val rateSign = if (analysis.weeklyWeightChangeKg > 0.04f) "+" else ""
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Haftalık hız",
                    style = NutraTheme.typography.caption,
                    color = colors.textSecondary,
                    maxLines = 1,
                )
                Text(
                    text = "$rateSign${NutraFormatters.formatKg(analysis.weeklyWeightChangeKg)} kg/hafta",
                    style = NutraTheme.typography.numberSmall,
                    color = colors.textPrimary,
                    maxLines = 1,
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Ort. alım (28 gün)",
                    style = NutraTheme.typography.caption,
                    color = colors.textSecondary,
                    maxLines = 1,
                )
                Text(
                    text = analysis.averageDailyIntakeLast28Kcal?.let { "${NutraFormatters.formatInt(it)} kcal/gün" } ?: "—",
                    style = NutraTheme.typography.numberSmall,
                    color = colors.textPrimary,
                    maxLines = 1,
                )
            }
        }

        // Optional compact calorie proposal banner
        val proposal = analysis.calorieProposal
        if (proposal != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(NutraTheme.shapes.md)
                    .background(colors.accentSoft)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "${proposal.title}: ${NutraFormatters.formatInt(proposal.currentGoals.calories)}\u00A0→\u00A0${NutraFormatters.formatInt(proposal.proposedGoals.calories)}\u00A0kcal",
                    style = NutraTheme.typography.labelSmall,
                    color = colors.onAccentSoft,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NutraButton(
                        text = "Hedefi güncelle",
                        onClick = { onApproveProposal(proposal) },
                        style = NutraButtonStyle.Primary,
                        size = NutraButtonSize.Small,
                        leadingIcon = Icons.Rounded.Check,
                        hapticFeedback = HapticFeedbackType.Confirm,
                        modifier = Modifier.weight(1f),
                    )
                    NutraButton(
                        text = "Kalsın",
                        onClick = onDismissProposal,
                        style = NutraButtonStyle.Surface,
                        size = NutraButtonSize.Small,
                    )
                }
            }
        }
    }
}

@Composable
fun MetabolismDetailScreen(
    analysis: MetabolismAnalysisResult,
    onNavigateBack: () -> Unit,
    onApproveProposal: (CalorieTargetProposal) -> Unit,
    onDismissProposal: () -> Unit,
    onSimulateWhatIf: ((Int) -> Pair<ImmutableList<WeightProjectionPoint>, TargetEtaRange?>?)? = null,
    feedbackMessage: String? = null,
    feedbackEventId: Long = 0L,
    onClearFeedback: () -> Unit = {},
) {
    val colors = NutraTheme.colors
    val snackbarTimeoutMs = rememberAccessibleSnackbarTimeout(baseTimeoutMillis = 2800L, hasAction = false)

    LaunchedEffect(feedbackEventId, feedbackMessage) {
        if (feedbackMessage != null) {
            delay(snackbarTimeoutMs)
            onClearFeedback()
        }
    }

    val listState = rememberLazyListState()
    val headerCollapseFraction = rememberHeaderCollapseFraction(listState)
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val defaultTopPadding = statusBarTop + NutraStickySubScreenHeaderTopReservedPadding
    var measuredHeaderHeight by remember { mutableStateOf(defaultTopPadding) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .widthIn(max = NutraContentMaxWidth)
                .fillMaxSize(),
            contentPadding = PaddingValues(
                start = NutraTheme.spacing.screen,
                end = NutraTheme.spacing.screen,
                top = maxOf(defaultTopPadding, measuredHeaderHeight + 8.dp),
                bottom = navBarBottom + 36.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(NutraTheme.spacing.lg),
        ) {
                // 1. Guardrail notice if active
                if (analysis.guardrailState != MetabolismGuardrailState.NORMAL_ADULT && analysis.guardrailNotice != null) {
                    item(key = "guardrail_banner", contentType = "guardrail") {
                        NutraCard(
                            color = colors.surfaceMuted,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "Koruyucu gözlem modu aktif",
                                style = NutraTheme.typography.titleSmall,
                                color = colors.textPrimary,
                            )
                            Text(
                                text = analysis.guardrailNotice,
                                style = NutraTheme.typography.bodySmall,
                                color = colors.textSecondary,
                            )
                        }
                    }
                }

                // 2. Hero TDEE & Uncertainty Overview
                item(key = "hero_tdee", contentType = "hero_tdee") {
                    NutraCard(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Tahmini harcama (TDEE)",
                                style = NutraTheme.typography.titleSmall,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            NutraBadge(
                                text = "${analysis.dataQuality.level.title} · %${analysis.confidenceScore}",
                                color = if (analysis.confidenceScore >= 55) colors.onAccentSoft else colors.textSecondary,
                                container = if (analysis.confidenceScore >= 55) colors.accentSoft else colors.surfaceMuted,
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = NutraFormatters.formatInt(analysis.estimatedTdeeKcal),
                                style = NutraTheme.typography.numberHero,
                                color = colors.textPrimary,
                                modifier = Modifier.alignByBaseline(),
                            )
                            Text(
                                text = "± ${NutraFormatters.formatInt(analysis.uncertaintyKcal)} kcal/gün",
                                style = NutraTheme.typography.body,
                                color = colors.textSecondary,
                                modifier = Modifier.alignByBaseline(),
                            )
                        }

                        NutraLinearProgress(
                            progress = analysis.confidenceScore / 100f,
                            color = if (analysis.confidenceScore >= 55) colors.accent else colors.warning,
                            height = 6.dp,
                        )

                        Text(
                            text = analysis.plainSummary,
                            style = NutraTheme.typography.bodySmall,
                            color = colors.textSecondary,
                        )

                        NutraDivider()

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CompactStatColumn("Başlangıç (BMR)", "${NutraFormatters.formatInt(analysis.priorBmrKcal)} kcal", Modifier.weight(1f))
                            CompactStatColumn("Formül TDEE", "${NutraFormatters.formatInt(analysis.priorTdeeKcal)} kcal", Modifier.weight(1f))
                            val delta = analysis.tdeeDeltaFromPriorKcal
                            val sign = if (delta > 0) "+" else ""
                            CompactStatColumn("Kalibrasyon", "$sign${NutraFormatters.formatInt(delta)} kcal", Modifier.weight(1f))
                        }
                    }
                }

                // 3. Approval-gated Calorie Target Proposal
                val proposal = analysis.calorieProposal
                if (proposal != null) {
                    item(key = "calorie_proposal", contentType = "proposal") {
                        NutraCard(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(
                                text = proposal.title,
                                style = NutraTheme.typography.titleSmall,
                                color = colors.textPrimary,
                            )
                            Text(
                                text = proposal.rationale,
                                style = NutraTheme.typography.bodySmall,
                                color = colors.textSecondary,
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(NutraTheme.shapes.md)
                                    .background(colors.surfaceMuted)
                                    .padding(16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text("Mevcut hedef", style = NutraTheme.typography.caption, color = colors.textTertiary)
                                    Text(
                                        text = "${NutraFormatters.formatInt(proposal.currentGoals.calories)} kcal",
                                        style = NutraTheme.typography.numberMedium,
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                    )
                                    Text(
                                        text = NutraFormatters.formatMacroSummary(
                                            proposal.currentGoals.proteinGrams,
                                            proposal.currentGoals.carbsGrams,
                                            proposal.currentGoals.fatGrams,
                                        ),
                                        style = NutraTheme.typography.caption,
                                        color = colors.textTertiary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Column(
                                    modifier = Modifier.weight(1f),
                                    horizontalAlignment = Alignment.End,
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text("Önerilen hedef", style = NutraTheme.typography.caption, color = colors.onAccentSoft)
                                    Text(
                                        text = "${NutraFormatters.formatInt(proposal.proposedGoals.calories)} kcal",
                                        style = NutraTheme.typography.numberMedium,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                    )
                                    Text(
                                        text = NutraFormatters.formatMacroSummary(
                                            proposal.proposedGoals.proteinGrams,
                                            proposal.proposedGoals.carbsGrams,
                                            proposal.proposedGoals.fatGrams,
                                        ),
                                        style = NutraTheme.typography.caption,
                                        color = colors.textSecondary,
                                        textAlign = TextAlign.End,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            proposal.safetyNote?.let { note ->
                                Text(
                                    text = note,
                                    style = NutraTheme.typography.caption,
                                    color = colors.warningText,
                                )
                            }
                            Text(
                                text = proposal.uncertaintyNote,
                                style = NutraTheme.typography.caption,
                                color = colors.textTertiary,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                NutraButton(
                                    text = "Hedefi güncelle",
                                    onClick = { onApproveProposal(proposal) },
                                    style = NutraButtonStyle.Primary,
                                    size = NutraButtonSize.Medium,
                                    leadingIcon = Icons.Rounded.Check,
                                    hapticFeedback = HapticFeedbackType.Confirm,
                                    modifier = Modifier.weight(1f),
                                )
                                NutraButton(
                                    text = "Kalsın",
                                    onClick = onDismissProposal,
                                    style = NutraButtonStyle.Surface,
                                    size = NutraButtonSize.Medium,
                                )
                            }
                        }
                    }
                }

                // 4. Interactive TDEE & Calorie Intake Over Time Chart
                item(key = "tdee_history_chart", contentType = "tdee_chart") {
                    TdeeHistoryChartCard(
                        history = analysis.tdeeHistory,
                        todayIso = analysis.analysisDateIso,
                    )
                }

                // 5. Non-Linear Dynamic Weight Projection Fan Chart
                item(key = "weight_projection_chart", contentType = "projection_chart") {
                    DynamicWeightProjectionCard(
                        analysis = analysis,
                        onSimulateWhatIf = onSimulateWhatIf,
                    )
                }

                // 6. Multi-Hypothesis Plateau Diagnostics Card
                item(key = "plateau_card", contentType = "plateau") {
                    NutraCard(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Plato ve durağanlık analizi",
                                style = NutraTheme.typography.titleSmall,
                                color = colors.textPrimary,
                            )
                            if (analysis.plateauAssessment.isStalled) {
                                NutraBadge(
                                    text = "${analysis.plateauAssessment.stallDurationDays} gün",
                                    color = if (analysis.plateauAssessment.recommendsWaiting) colors.warningText else colors.onAccentSoft,
                                    container = if (analysis.plateauAssessment.recommendsWaiting) colors.warningSoft else colors.accentSoft,
                                )
                            }
                        }
                        Text(
                            text = analysis.plateauAssessment.headline,
                            style = NutraTheme.typography.label,
                            color = colors.textPrimary,
                        )
                        Text(
                            text = analysis.plateauAssessment.explanation,
                            style = NutraTheme.typography.bodySmall,
                            color = colors.textSecondary,
                        )
                        analysis.plateauAssessment.actionSuggestion?.let { suggestion ->
                            Text(
                                text = suggestion,
                                style = NutraTheme.typography.caption,
                                color = colors.textPrimary,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(NutraTheme.shapes.sm)
                                    .background(colors.surfaceMuted)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                            )
                        }
                        if (analysis.plateauAssessment.isStalled && analysis.plateauAssessment.factors.isNotEmpty()) {
                            NutraDivider()
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                analysis.plateauAssessment.factors.forEach { factor ->
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Text(
                                                text = factor.type.title,
                                                style = NutraTheme.typography.labelSmall,
                                                color = colors.textPrimary,
                                                modifier = Modifier.weight(1f).padding(end = 8.dp),
                                            )
                                            Text(
                                                text = "%${(factor.likelihoodScore * 100f).roundToInt()}",
                                                style = NutraTheme.typography.caption,
                                                color = colors.textSecondary,
                                            )
                                        }
                                        NutraLinearProgress(
                                            progress = factor.likelihoodScore,
                                            color = if (factor.likelihoodScore >= 0.7f) colors.warning else colors.textTertiary,
                                            height = 4.dp,
                                        )
                                        Text(
                                            text = factor.explanation,
                                            style = NutraTheme.typography.caption,
                                            color = colors.textSecondary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 7. Data Quality & Reliability Transparency Card
                item(key = "data_quality_card", contentType = "data_quality") {
                    val dq = analysis.dataQuality
                    NutraCard(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = "Veri kalitesi ve güvenilirlik",
                            style = NutraTheme.typography.titleSmall,
                            color = colors.textPrimary,
                        )
                        Text(
                            text = dq.summaryMessage,
                            style = NutraTheme.typography.bodySmall,
                            color = colors.textSecondary,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(NutraTheme.shapes.sm)
                                .background(colors.surfaceMuted)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CompactStatColumn("Tam gün (28g)", "${dq.completeIntakeDaysLast28} gün", Modifier.weight(1f))
                            CompactStatColumn("Tartı / hafta", "${NutraFormatters.formatKg(dq.weighInsPerWeek)}x", Modifier.weight(1f))
                            CompactStatColumn("Oynaklık", "±${NutraFormatters.formatKg(analysis.scaleVolatilityKg)} kg", Modifier.weight(1f))
                        }
                        if (analysis.weekdayAvgIntakeKcal != null && analysis.weekendAvgIntakeKcal != null) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(NutraTheme.shapes.sm)
                                    .background(colors.surfaceMuted)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                CompactStatColumn(
                                    "Hafta içi ort.",
                                    "${NutraFormatters.formatInt(analysis.weekdayAvgIntakeKcal)} kcal",
                                    Modifier.weight(1f),
                                )
                                CompactStatColumn(
                                    "Hafta sonu ort.",
                                    "${NutraFormatters.formatInt(analysis.weekendAvgIntakeKcal)} kcal",
                                    Modifier.weight(1f),
                                )
                            }
                        }
                        dq.improvementTip?.let { tip ->
                            Text(
                                text = tip,
                                style = NutraTheme.typography.caption,
                                color = colors.textTertiary,
                            )
                        }
                    }
                }

                item(key = "medical_disclaimer", contentType = "disclaimer") {
                    Text(
                        text = "Not: Bu analiz yalnızca kendi kayıtlarına dayanan tahmini bir enerji dengesi modelidir; tıbbi tanı veya tedavi yerine geçmez.",
                        style = NutraTheme.typography.caption,
                        color = colors.textTertiary,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
        }

        NutraStickyScreenHeader(
            title = "Adaptif Metabolizma",
            eyebrow = "TDEE, kilo projeksiyonu ve plato analizi",
            collapseFractionState = headerCollapseFraction,
            onNavigateBack = onNavigateBack,
            onHeaderHeightMeasured = { measuredHeaderHeight = it },
            modifier = Modifier.align(Alignment.TopCenter),
        )

        NutraSnackbarHost(
            visible = feedbackMessage != null,
            message = feedbackMessage.orEmpty(),
            tone = NutraSnackbarTone.Success,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = NutraTheme.spacing.screen, vertical = 14.dp),
        )
    }
}

@Composable
fun MetabolismDetailLoadingScreen(
    onNavigateBack: () -> Unit,
) {
    val colors = NutraTheme.colors
    val collapseState = remember { mutableFloatStateOf(0f) }
    val pulseAlpha = rememberSkeletonPulseAlpha("metabolismLoadingPulse")
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .widthIn(max = NutraContentMaxWidth)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(
                    start = NutraTheme.spacing.screen,
                    end = NutraTheme.spacing.screen,
                    top = statusBarTop + NutraStickySubScreenHeaderTopReservedPadding + 8.dp,
                    bottom = 36.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(NutraTheme.spacing.lg),
        ) {
            NutraCard(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                NutraSkeletonBar(pulseAlpha, Modifier.fillMaxWidth(0.45f).height(14.dp))
                NutraSkeletonBar(pulseAlpha, Modifier.fillMaxWidth(0.60f).height(34.dp), shape = NutraTheme.shapes.sm)
                NutraSkeletonBar(pulseAlpha, Modifier.fillMaxWidth().height(6.dp))
                NutraSkeletonBar(pulseAlpha, Modifier.fillMaxWidth(0.85f).height(14.dp))
            }
            repeat(2) {
                NutraCard(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    NutraSkeletonBar(pulseAlpha, Modifier.fillMaxWidth(0.50f).height(14.dp))
                    NutraSkeletonBar(pulseAlpha, Modifier.fillMaxWidth().height(168.dp), shape = NutraTheme.shapes.sm)
                }
            }
        }
        NutraStickyScreenHeader(
            title = "Adaptif Metabolizma",
            eyebrow = "Metabolizma verileri hazırlanıyor...",
            collapseFractionState = collapseState,
            onNavigateBack = onNavigateBack,
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}

@Composable
private fun CompactStatColumn(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    val colors = NutraTheme.colors
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = NutraTheme.typography.caption,
            color = colors.textTertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = value,
            style = NutraTheme.typography.label,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
