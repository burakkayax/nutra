package com.nutra.app.feature.micronutrients

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nutra.app.core.common.NutraFormatters
import com.nutra.app.core.designsystem.NutraBadge
import com.nutra.app.core.designsystem.NutraButton
import com.nutra.app.core.designsystem.NutraButtonSize
import com.nutra.app.core.designsystem.NutraButtonStyle
import com.nutra.app.core.designsystem.NutraCard
import com.nutra.app.core.designsystem.NutraContentMaxWidth
import com.nutra.app.core.designsystem.NutraDialog
import com.nutra.app.core.designsystem.NutraDivider
import com.nutra.app.core.designsystem.NutraDot
import com.nutra.app.core.designsystem.NutraSectionHeader
import com.nutra.app.core.designsystem.NutraSegmentedControl
import com.nutra.app.core.designsystem.NutraSnackbarHost
import com.nutra.app.core.designsystem.NutraSnackbarTone
import com.nutra.app.core.designsystem.NutraStickyScreenHeader
import com.nutra.app.core.designsystem.NutraStickySubScreenHeaderTopReservedPadding
import com.nutra.app.core.designsystem.NutraTextField
import com.nutra.app.core.designsystem.NutraTheme
import com.nutra.app.core.designsystem.rememberAccessibleSnackbarTimeout
import com.nutra.app.core.designsystem.rememberHeaderCollapseFraction
import com.nutra.app.domain.micronutrient.MicronutrientIntakeStatus
import com.nutra.app.domain.micronutrient.MicronutrientRangeAnalysis
import com.nutra.app.domain.micronutrient.MicronutrientSummaryItem
import com.nutra.app.domain.model.MicronutrientType
import com.nutra.app.feature.analytics.AnalyticsRangeOption
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@Composable
fun MicronutrientDetailScreen(
    analysis: MicronutrientRangeAnalysis,
    selectedRange: AnalyticsRangeOption,
    activeSupplementCount: Int,
    onSelectRange: (AnalyticsRangeOption) -> Unit,
    onUpdateCustomGoal: (MicronutrientType, Float?) -> Unit,
    onOpenSupplementManager: () -> Unit,
    onNavigateBack: () -> Unit,
    feedbackMessage: String? = null,
    feedbackEventId: Long = 0L,
    onClearFeedback: () -> Unit = {},
) {
    val colors = NutraTheme.colors
    val listState = rememberLazyListState()
    val headerCollapseFraction = rememberHeaderCollapseFraction(listState)
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val defaultTopPadding = statusBarTop + NutraStickySubScreenHeaderTopReservedPadding
    var measuredHeaderHeight by remember { mutableStateOf(defaultTopPadding) }

    var expandedType by remember { mutableStateOf<MicronutrientType?>(null) }
    var editingGoalItem by remember { mutableStateOf<MicronutrientSummaryItem?>(null) }

    val snackbarTimeoutMs = rememberAccessibleSnackbarTimeout(baseTimeoutMillis = 2800L, hasAction = false)
    LaunchedEffect(feedbackEventId, feedbackMessage) {
        if (feedbackMessage != null) {
            delay(snackbarTimeoutMs)
            onClearFeedback()
        }
    }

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
                bottom = navBarBottom + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "range_selector") {
                NutraSegmentedControl(
                    items = remember { AnalyticsRangeOption.entries.toImmutableList() },
                    selectedItem = selectedRange,
                    onItemSelected = onSelectRange,
                    labelProvider = { it.title },
                )
            }

            item(key = "coverage_and_supplements") {
                val covPct = (analysis.overallCoverageRatio * 100f).roundToInt()
                NutraCard(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                                text = "Veri kapsaması",
                                style = NutraTheme.typography.titleSmall,
                                color = colors.textPrimary,
                            )
                            Text(
                                text = if (analysis.loggedMealDaysCount == 0) {
                                    "Bu aralıkta henüz öğün kaydı bulunmuyor"
                                } else {
                                    "Kayıtlı ${analysis.loggedMealDaysCount} günün kalori-ağırlıklı mikrobesin kapsaması"
                                },
                                style = NutraTheme.typography.caption,
                                color = colors.textSecondary,
                            )
                        }
                        if (analysis.loggedMealDaysCount > 0) {
                            NutraBadge(
                                text = "%$covPct",
                                color = if (analysis.isOverallLowConfidence) colors.warningText else colors.onAccentSoft,
                                container = if (analysis.isOverallLowConfidence) colors.warningSoft else colors.accentSoft,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            NutraDot(color = colors.accent, size = 7.dp)
                            Text("Besin", style = NutraTheme.typography.caption, color = colors.textSecondary)
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            NutraDot(color = colors.water, size = 7.dp)
                            Text("Takviye", style = NutraTheme.typography.caption, color = colors.textSecondary)
                        }
                    }

                    if (analysis.isOverallLowConfidence) {
                        Text(
                            text = "Markalı paketli ürünlerde ve özel besinlerde mikrobesin verisi eksik olabilir. Eksik değerler sıfır sayılmaz.",
                            style = NutraTheme.typography.caption,
                            color = colors.warningText,
                        )
                    }

                    if (analysis.hasGuardrailNotice) {
                        NutraDivider()
                        Text(
                            text = "Özel sağlık/gelişim gözetim modu aktif. Gösterilen hedefler genel referanslardır; kişisel ihtiyacın için hekim/diyetisyenine danış.",
                            style = NutraTheme.typography.caption,
                            color = colors.textSecondary,
                        )
                    }

                    NutraDivider()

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
                                text = "Günlük takviyeler",
                                style = NutraTheme.typography.label,
                                color = colors.textPrimary,
                            )
                            Text(
                                text = if (activeSupplementCount == 0) {
                                    "Kullandığın takviyeleri tanımlayıp ayrı katmanda izle"
                                } else {
                                    "$activeSupplementCount aktif takviye tanımlı"
                                },
                                style = NutraTheme.typography.caption,
                                color = colors.textSecondary,
                            )
                        }
                        NutraButton(
                            text = if (activeSupplementCount == 0) "Takviye ekle" else "Yönet",
                            onClick = onOpenSupplementManager,
                            style = NutraButtonStyle.Secondary,
                            size = NutraButtonSize.Small,
                        )
                    }
                }
            }

            item(key = "dietary_header") {
                NutraSectionHeader(
                    title = "Beslenme mikrobesinleri",
                    supportingText = "Günlük ortalama",
                )
            }

            items(
                items = analysis.dietaryItems,
                key = { "diet_${it.type.name}" },
            ) { item ->
                MicronutrientDetailRowCard(
                    item = item,
                    expanded = expandedType == item.type,
                    onToggleExpand = {
                        expandedType = if (expandedType == item.type) null else item.type
                    },
                    onEditGoal = { editingGoalItem = item },
                )
            }

            if (analysis.supplementOnlyItems.isNotEmpty()) {
                item(key = "supplement_only_header") {
                    NutraSectionHeader(
                        title = "Takviye kaynaklı takip",
                        supportingText = "Gıdadan değil takviyeden izlenir",
                    )
                }

                items(
                    items = analysis.supplementOnlyItems,
                    key = { "supp_${it.type.name}" },
                ) { item ->
                    MicronutrientDetailRowCard(
                        item = item,
                        expanded = expandedType == item.type,
                        onToggleExpand = {
                            expandedType = if (expandedType == item.type) null else item.type
                        },
                        onEditGoal = { editingGoalItem = item },
                    )
                }
            }
        }

        NutraStickyScreenHeader(
            title = "Mikrobesinler",
            eyebrow = "Besin kalitesi ve takviye kırılımı",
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
                .padding(horizontal = NutraTheme.spacing.screen, vertical = navBarBottom + 12.dp),
        )
    }

    val editing = editingGoalItem
    if (editing != null) {
        EditMicronutrientGoalDialog(
            item = editing,
            onDismiss = { editingGoalItem = null },
            onSave = { customVal ->
                onUpdateCustomGoal(editing.type, customVal)
                editingGoalItem = null
            },
        )
    }
}

@Composable
private fun MicronutrientDetailRowCard(
    item: MicronutrientSummaryItem,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onEditGoal: () -> Unit,
) {
    val colors = NutraTheme.colors
    val haptic = LocalHapticFeedback.current
    val reducedMotion = NutraTheme.reducedMotion
    val arrowRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = if (reducedMotion) snap() else tween(180),
        label = "microRowChevron",
    )

    val target = item.target.effectiveTarget.coerceAtLeast(0.01f)
    val foodFraction = (item.dailyAvgFromFood / target).coerceIn(0f, 1f)
    val totalFraction = (item.dailyAvgTotal / target).coerceIn(0f, 1f)

    val foodColor = when (item.status) {
        MicronutrientIntakeStatus.NO_DATA, MicronutrientIntakeStatus.LOW_CONFIDENCE -> colors.textTertiary.copy(alpha = 0.45f)
        MicronutrientIntakeStatus.ELEVATED_UPPER_LIMIT -> colors.warning
        MicronutrientIntakeStatus.LOW -> colors.warning
        MicronutrientIntakeStatus.ON_TRACK -> colors.accent
    }

    NutraCard(
        contentPadding = PaddingValues(0.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onToggleExpand()
                }
                .padding(NutraTheme.spacing.card),
            verticalArrangement = Arrangement.spacedBy(10.dp),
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
                        style = NutraTheme.typography.titleSmall,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (item.target.isUpperLimit) {
                        NutraBadge(text = "Üst sınır")
                    }
                    if (item.focusHint != null) {
                        NutraBadge(
                            text = "Odak",
                            color = colors.onAccentSoft,
                            container = colors.accentSoft,
                        )
                    }
                    if (item.target.isCustomized) {
                        NutraBadge(text = "Özel")
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "%${item.percentOfTarget}",
                        style = NutraTheme.typography.numberSmall,
                        color = when (item.status) {
                            MicronutrientIntakeStatus.ELEVATED_UPPER_LIMIT -> colors.warningText
                            MicronutrientIntakeStatus.LOW_CONFIDENCE, MicronutrientIntakeStatus.NO_DATA -> colors.textTertiary
                            else -> colors.textPrimary
                        },
                    )
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = null,
                        tint = colors.textTertiary,
                        modifier = Modifier
                            .size(18.dp)
                            .graphicsLayer { rotationZ = arrowRotation },
                    )
                }
            }

            LayeredMicronutrientBar(
                foodFraction = foodFraction,
                totalFraction = totalFraction,
                foodColor = foodColor,
                supplementColor = colors.water,
                trackColor = colors.surfaceMuted,
                height = 7.dp,
                contentDescription = "${item.type.title} %${item.percentOfTarget}",
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = buildString {
                        append(NutraFormatters.formatNutrientAmount(item.dailyAvgTotal, item.type.unit))
                        append(" / ")
                        append(NutraFormatters.formatNutrientAmount(target, item.type.unit))
                        if (item.hasSupplementContribution) {
                            append(" (Takviye +")
                            append(NutraFormatters.formatNutrientAmount(item.dailyAvgFromSupplements, item.type.unit))
                            append(")")
                        }
                    },
                    style = NutraTheme.typography.caption,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (item.type.trackInDiet) {
                    Text(
                        text = "Kapsama %${(item.coverageRatio * 100f).roundToInt()}",
                        style = NutraTheme.typography.caption,
                        color = if (item.isLowConfidence) colors.warningText else colors.textTertiary,
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = if (reducedMotion) EnterTransition.None else expandVertically(tween(180)) + fadeIn(tween(150)),
            exit = if (reducedMotion) ExitTransition.None else shrinkVertically(tween(150)) + fadeOut(tween(120)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = NutraTheme.spacing.card, end = NutraTheme.spacing.card, bottom = NutraTheme.spacing.card),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                NutraDivider()

                if (item.focusHint != null) {
                    Text(
                        text = "${item.focusHint.reasonLabel} (${NutraFormatters.formatFullDate(item.focusHint.measuredDateIso)}) — bilgilendirme amaçlı öne çıkarıldı.",
                        style = NutraTheme.typography.caption,
                        color = colors.onAccentSoft,
                    )
                }

                if (item.type.trackInDiet) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Besinlerden günlük ort.", style = NutraTheme.typography.caption, color = colors.textSecondary)
                        Text(
                            NutraFormatters.formatNutrientAmount(item.dailyAvgFromFood, item.type.unit),
                            style = NutraTheme.typography.labelSmall,
                            color = colors.textPrimary,
                        )
                    }
                }
                if (item.hasSupplementContribution || !item.type.trackInDiet) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Takviyelerden günlük ort.", style = NutraTheme.typography.caption, color = colors.textSecondary)
                        Text(
                            NutraFormatters.formatNutrientAmount(item.dailyAvgFromSupplements, item.type.unit),
                            style = NutraTheme.typography.labelSmall,
                            color = colors.water,
                        )
                    }
                }

                if (item.topContributors.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "En çok katkı sağlayan besinler",
                            style = NutraTheme.typography.labelSmall,
                            color = colors.textPrimary,
                        )
                        item.topContributors.forEach { contrib ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = contrib.foodName,
                                    style = NutraTheme.typography.caption,
                                    color = colors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = "%${contrib.sharePercent}",
                                    style = NutraTheme.typography.caption,
                                    color = colors.textPrimary,
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Referans: ${NutraFormatters.formatNutrientAmount(item.target.defaultTarget, item.type.unit)}/gün",
                        style = NutraTheme.typography.caption,
                        color = colors.textTertiary,
                    )
                    NutraButton(
                        text = "Hedefi düzenle",
                        onClick = onEditGoal,
                        style = NutraButtonStyle.Secondary,
                        size = NutraButtonSize.Small,
                        leadingIcon = Icons.Rounded.Edit,
                    )
                }
            }
        }
    }
}

@Composable
private fun EditMicronutrientGoalDialog(
    item: MicronutrientSummaryItem,
    onDismiss: () -> Unit,
    onSave: (Float?) -> Unit,
) {
    val colors = NutraTheme.colors
    var inputText by remember(item.type) {
        mutableStateOf(NutraFormatters.formatEditableNumber(item.target.effectiveTarget, maxDecimals = 1))
    }
    val parsed = NutraFormatters.parseLocalizedFloat(inputText)
    val isValid = parsed != null && parsed in item.type.minCustomGoal..item.type.maxCustomGoal

    NutraDialog(
        onDismissRequest = onDismiss,
        title = "${item.type.title} günlük hedefi",
        message = "Otomatik referans: ${NutraFormatters.formatNutrientAmount(item.target.defaultTarget, item.type.unit)} (${NutraFormatters.formatNutrientAmount(item.type.minCustomGoal, item.type.unit)} – ${NutraFormatters.formatNutrientAmount(item.type.maxCustomGoal, item.type.unit)} arası).",
        confirmText = "Kaydet",
        onConfirm = { if (isValid) onSave(parsed) },
        confirmEnabled = isValid,
        dismissText = "Vazgeç",
        onDismiss = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            NutraTextField(
                value = inputText,
                onValueChange = { inputText = NutraFormatters.sanitizeNumericInput(it, allowDecimal = true) },
                label = if (item.type.isUpperLimit) "Günlük üst sınır" else "Günlük hedef",
                suffix = item.type.unit,
                isError = inputText.isNotEmpty() && !isValid,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
            if (item.target.isCustomized) {
                NutraButton(
                    text = "Varsayılana sıfırla (${NutraFormatters.formatNutrientAmount(item.target.defaultTarget, item.type.unit)})",
                    onClick = { onSave(null) },
                    style = NutraButtonStyle.Secondary,
                    size = NutraButtonSize.Small,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (inputText.isNotEmpty() && !isValid) {
                Text(
                    text = "Geçerli aralık: ${NutraFormatters.formatNutrientAmount(item.type.minCustomGoal, item.type.unit)} – ${NutraFormatters.formatNutrientAmount(item.type.maxCustomGoal, item.type.unit)}",
                    style = NutraTheme.typography.caption,
                    color = colors.dangerText,
                )
            }
        }
    }
}
