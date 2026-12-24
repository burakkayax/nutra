package com.nutra.app.feature.bloodlabs

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nutra.app.core.common.NutraFormatters
import com.nutra.app.core.designsystem.NutraButton
import com.nutra.app.core.designsystem.NutraButtonSize
import com.nutra.app.core.designsystem.NutraButtonStyle
import com.nutra.app.core.designsystem.NutraCard
import com.nutra.app.core.designsystem.NutraChip
import com.nutra.app.core.designsystem.NutraContentMaxWidth
import com.nutra.app.core.designsystem.NutraDialog
import com.nutra.app.core.designsystem.NutraDivider
import com.nutra.app.core.designsystem.NutraEmptyState
import com.nutra.app.core.designsystem.NutraIcons
import com.nutra.app.core.designsystem.NutraSectionHeader
import com.nutra.app.core.designsystem.NutraSegmentedControl
import com.nutra.app.core.designsystem.NutraSnackbarHost
import com.nutra.app.core.designsystem.NutraSnackbarTone
import com.nutra.app.core.designsystem.NutraStickyScreenHeader
import com.nutra.app.core.designsystem.NutraStickySubScreenHeaderTopReservedPadding
import com.nutra.app.core.designsystem.NutraTheme
import com.nutra.app.core.designsystem.rememberAccessibleSnackbarTimeout
import com.nutra.app.core.designsystem.rememberHeaderCollapseFraction
import com.nutra.app.domain.bloodlab.BloodLabAnalysisResult
import com.nutra.app.domain.bloodlab.BloodLabReferencePolicy
import com.nutra.app.domain.micronutrient.MicronutrientRangeAnalysis
import com.nutra.app.domain.model.BiomarkerType
import com.nutra.app.domain.model.BloodLabEntryDraft
import com.nutra.app.domain.model.BloodLabRangeOption
import com.nutra.app.domain.model.BloodLabSessionWithMeasurements
import com.nutra.app.domain.model.FastingState
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BloodLabDetailScreen(
    analysis: BloodLabAnalysisResult,
    dietaryContext: MicronutrientRangeAnalysis?,
    selectedRange: BloodLabRangeOption,
    selectedBiomarker: BiomarkerType,
    openBatchSheetInitially: Boolean = false,
    onSelectRange: (BloodLabRangeOption) -> Unit,
    onSelectBiomarker: (BiomarkerType) -> Unit,
    onSaveSession: (
        dateIso: String,
        labName: String?,
        note: String?,
        entries: List<BloodLabEntryDraft>,
        existingSession: BloodLabSessionWithMeasurements?,
        fastingState: FastingState,
    ) -> Unit,
    onDeleteSession: (BloodLabSessionWithMeasurements) -> Unit,
    onNavigateBack: () -> Unit,
    onBatchSheetDismissed: () -> Unit = {},
    feedbackMessage: String? = null,
    feedbackEventId: Long = 0L,
    onClearFeedback: () -> Unit = {},
) {
    val colors = NutraTheme.colors
    val referencePolicy = remember { BloodLabReferencePolicy() }
    val listState = rememberLazyListState()
    val headerCollapseFraction = rememberHeaderCollapseFraction(listState)
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val defaultTopPadding = statusBarTop + NutraStickySubScreenHeaderTopReservedPadding
    var measuredHeaderHeight by remember { mutableStateOf(defaultTopPadding) }

    var showBatchSheet by remember(openBatchSheetInitially) { mutableStateOf(openBatchSheetInitially) }
    var editingSession by remember { mutableStateOf<BloodLabSessionWithMeasurements?>(null) }
    var deletingSession by remember { mutableStateOf<BloodLabSessionWithMeasurements?>(null) }

    val snackbarTimeoutMs = rememberAccessibleSnackbarTimeout(baseTimeoutMillis = 2800L, hasAction = false)
    LaunchedEffect(feedbackEventId, feedbackMessage) {
        if (feedbackMessage != null) {
            delay(snackbarTimeoutMs)
            onClearFeedback()
        }
    }

    val displayedBiomarkers = remember(analysis.recordedBiomarkers) {
        val list = LinkedHashSet<BiomarkerType>()
        list.addAll(BiomarkerType.CORE_TYPES)
        list.addAll(analysis.recordedBiomarkers)
        list.toList()
    }
    val activeBiomarker = if (selectedBiomarker in displayedBiomarkers) {
        selectedBiomarker
    } else {
        displayedBiomarkers.first()
    }
    val activeSummary = analysis.summariesByType[activeBiomarker]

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
            item(key = "add_button_and_range") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    NutraButton(
                        text = "Yeni kan tahlili ekle",
                        onClick = {
                            editingSession = null
                            showBatchSheet = true
                        },
                        style = NutraButtonStyle.Primary,
                        size = NutraButtonSize.Medium,
                        leadingIcon = Icons.Rounded.Add,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    if (analysis.hasAnyRecords) {
                        NutraSegmentedControl(
                            items = remember { BloodLabRangeOption.entries.toImmutableList() },
                            selectedItem = selectedRange,
                            onItemSelected = onSelectRange,
                            labelProvider = { it.title },
                        )
                    }
                }
            }

            if (!analysis.hasAnyRecords) {
                item(key = "empty_state") {
                    NutraCard {
                        NutraEmptyState(
                            icon = NutraIcons.InsightsOutlined,
                            title = "Henüz kan tahlili kaydı yok",
                            message = "Ferritin, B12, 25-OH D Vitamini ve diğer değerlerini tek tarih altında ekleyip uzun vadeli değişimini izleyebilirsin.",
                        )
                    }
                }
            } else {
                item(key = "biomarker_chips") {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        displayedBiomarkers.forEach { type ->
                            NutraChip(
                                text = type.shortTitle,
                                selected = type == activeBiomarker,
                                onClick = { onSelectBiomarker(type) },
                            )
                        }
                    }
                }

                if (activeSummary != null) {
                    item(key = "trend_chart_card") {
                        NutraCard(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                text = activeSummary.type.title,
                                style = NutraTheme.typography.titleMedium,
                                color = colors.textPrimary,
                            )
                            BloodLabTrendChart(
                                summary = activeSummary,
                                referencePolicy = referencePolicy,
                            )
                        }
                    }

                    // Soft dietary / supplement context card (non-diagnostic awareness)
                    val relatedNutrients = activeSummary.type.relatedDietaryNutrients
                    if (relatedNutrients.isNotEmpty() && dietaryContext != null && dietaryContext.hasAnyData) {
                        val allMicroItems = (dietaryContext.dietaryItems + dietaryContext.supplementOnlyItems)
                            .associateBy { it.type }
                        val matching = relatedNutrients.mapNotNull { allMicroItems[it] }
                        if (matching.isNotEmpty()) {
                            item(key = "dietary_context_card") {
                                NutraCard(
                                    color = colors.surfaceMuted,
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "İlişkili günlük beslenme / takviye bağlamı (son ${dietaryContext.rangeDays} gün)",
                                        style = NutraTheme.typography.labelSmall,
                                        color = colors.textPrimary,
                                    )
                                    matching.forEach { m ->
                                        val amountText = NutraFormatters.formatNutrientAmount(m.dailyAvgTotal, m.type.unit)
                                        val targetText = NutraFormatters.formatNutrientAmount(m.target.effectiveTarget, m.type.unit)
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Text(m.type.title, style = NutraTheme.typography.caption, color = colors.textSecondary)
                                            Text(
                                                text = "$amountText / $targetText (%${m.percentOfTarget})",
                                                style = NutraTheme.typography.caption,
                                                color = colors.textPrimary,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "sessions_header") {
                    NutraSectionHeader(
                        title = "Tahlil geçmişi",
                        supportingText = "${analysis.totalSessionCount} kayıt",
                    )
                }

                items(
                    items = analysis.sessionsNewestFirst,
                    key = { "lab_session_${it.session.id}" },
                ) { bundle ->
                    BloodLabSessionHistoryCard(
                        bundle = bundle,
                        referencePolicy = referencePolicy,
                        onEdit = {
                            editingSession = bundle
                            showBatchSheet = true
                        },
                        onDelete = { deletingSession = bundle },
                    )
                }
            }

            item(key = "clinical_disclaimer") {
                Text(
                    text = "Bu ekran yalnızca kişisel takip amaçlıdır; tıbbi tanı, tedavi veya takviye dozu önerisi yerine geçmez. Referans aralıkları laboratuvara göre değişebilir; değerlendirme için hekimine danış.",
                    style = NutraTheme.typography.caption,
                    color = colors.textTertiary,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }

        NutraStickyScreenHeader(
            title = "Kan tahlilleri",
            eyebrow = "Uzun vadeli biyobelirteç takibi",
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

    if (showBatchSheet) {
        BloodLabBatchEntrySheet(
            existingSession = editingSession,
            referencePolicy = referencePolicy,
            onDismiss = {
                showBatchSheet = false
                onBatchSheetDismissed()
            },
            onSave = { dateIso, labName, note, entries, existing, fastingState ->
                onSaveSession(dateIso, labName, note, entries, existing, fastingState)
                showBatchSheet = false
                onBatchSheetDismissed()
            },
        )
    }

    val pendingDelete = deletingSession
    if (pendingDelete != null) {
        NutraDialog(
            onDismissRequest = { deletingSession = null },
            title = "Tahlil kaydı silinsin mi?",
            message = "${NutraFormatters.formatFullDate(pendingDelete.session.dateIso)} tarihli tahlil ve içindeki ${pendingDelete.measurements.size} ölçüm silinecek.",
            confirmText = "Sil",
            onConfirm = {
                onDeleteSession(pendingDelete)
                deletingSession = null
            },
            dismissText = "Vazgeç",
            onDismiss = { deletingSession = null },
            destructive = true,
        )
    }
}

@Composable
private fun BloodLabSessionHistoryCard(
    bundle: BloodLabSessionWithMeasurements,
    referencePolicy: BloodLabReferencePolicy,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = NutraTheme.colors
    NutraCard(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                    text = NutraFormatters.formatFullDate(bundle.session.dateIso),
                    style = NutraTheme.typography.titleSmall,
                    color = colors.textPrimary,
                )
                val meta = listOfNotNull(
                    bundle.session.labName,
                    bundle.session.fastingState.takeIf { it != FastingState.UNSPECIFIED }?.title,
                    bundle.session.note,
                ).joinToString(" · ")
                if (meta.isNotBlank()) {
                    Text(
                        text = meta,
                        style = NutraTheme.typography.caption,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                text = "${bundle.measurements.size} değer",
                style = NutraTheme.typography.caption,
                color = colors.textTertiary,
            )
        }

        NutraDivider()

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            bundle.measurements.forEach { m ->
                val dispVal = referencePolicy.fromCanonical(m.biomarkerType, m.canonicalValue, m.displayUnit)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = m.biomarkerType.title,
                        style = NutraTheme.typography.caption,
                        color = colors.textSecondary,
                    )
                    Text(
                        text = "${NutraFormatters.formatBiomarkerValue(dispVal)} ${m.displayUnit.label}",
                        style = NutraTheme.typography.labelSmall,
                        color = colors.textPrimary,
                    )
                }
            }
        }

        NutraDivider()

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            NutraButton(
                text = "Düzenle",
                onClick = onEdit,
                style = NutraButtonStyle.Secondary,
                size = NutraButtonSize.Small,
                leadingIcon = Icons.Rounded.Edit,
                modifier = Modifier.weight(1f),
            )
            NutraButton(
                text = "Sil",
                onClick = onDelete,
                style = NutraButtonStyle.Destructive,
                size = NutraButtonSize.Small,
                leadingIcon = Icons.Rounded.Delete,
            )
        }
    }
}
