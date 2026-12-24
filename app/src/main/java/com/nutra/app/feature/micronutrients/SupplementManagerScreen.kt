package com.nutra.app.feature.micronutrients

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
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
import com.nutra.app.core.designsystem.NutraIconButton
import com.nutra.app.core.designsystem.NutraSectionHeader
import com.nutra.app.core.designsystem.NutraSnackbarHost
import com.nutra.app.core.designsystem.NutraSnackbarTone
import com.nutra.app.core.designsystem.NutraStickyScreenHeader
import com.nutra.app.core.designsystem.NutraStickySubScreenHeaderTopReservedPadding
import com.nutra.app.core.designsystem.NutraSwitch
import com.nutra.app.core.designsystem.NutraTextField
import com.nutra.app.core.designsystem.NutraTheme
import com.nutra.app.core.designsystem.rememberAccessibleSnackbarTimeout
import com.nutra.app.core.designsystem.rememberHeaderCollapseFraction
import com.nutra.app.domain.model.MicronutrientType
import com.nutra.app.domain.model.SupplementDefinition
import com.nutra.app.domain.model.SupplementNutrientAmount
import com.nutra.app.domain.usecase.TurkishTextNormalizer
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.delay

private data class SupplementPreset(
    val label: String,
    val name: String,
    val nutrients: List<SupplementNutrientAmount>,
)

private val QUICK_SUPPLEMENT_PRESETS = listOf(
    SupplementPreset("Magnezyum 200 mg", "Magnezyum", listOf(SupplementNutrientAmount(MicronutrientType.MAGNESIUM, 200f))),
    SupplementPreset("D3 2000 IU", "D3 Vitamini", listOf(SupplementNutrientAmount(MicronutrientType.VITAMIN_D, 2000f))),
    SupplementPreset("B12 1000 mcg", "B12 Vitamini", listOf(SupplementNutrientAmount(MicronutrientType.VITAMIN_B12, 1000f))),
    SupplementPreset("Çinko 15 mg", "Çinko", listOf(SupplementNutrientAmount(MicronutrientType.ZINC, 15f))),
    SupplementPreset("Demir 40 mg", "Demir", listOf(SupplementNutrientAmount(MicronutrientType.IRON, 40f))),
    SupplementPreset("C Vit. 500 mg", "C Vitamini", listOf(SupplementNutrientAmount(MicronutrientType.VITAMIN_C, 500f))),
    SupplementPreset(
        "ZMA (Mg + Zn)",
        "ZMA",
        listOf(
            SupplementNutrientAmount(MicronutrientType.MAGNESIUM, 200f),
            SupplementNutrientAmount(MicronutrientType.ZINC, 15f),
        ),
    ),
    SupplementPreset(
        "Multivitamin",
        "Multivitamin",
        listOf(
            SupplementNutrientAmount(MicronutrientType.VITAMIN_C, 80f),
            SupplementNutrientAmount(MicronutrientType.VITAMIN_D, 400f),
            SupplementNutrientAmount(MicronutrientType.VITAMIN_B12, 2.5f),
            SupplementNutrientAmount(MicronutrientType.MAGNESIUM, 100f),
            SupplementNutrientAmount(MicronutrientType.ZINC, 10f),
            SupplementNutrientAmount(MicronutrientType.IRON, 14f),
        ),
    ),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SupplementManagerScreen(
    definitions: ImmutableList<SupplementDefinition>,
    onSaveDefinition: (name: String, nutrients: List<SupplementNutrientAmount>, existing: SupplementDefinition?) -> Unit,
    onToggleActive: (SupplementDefinition, Boolean) -> Unit,
    onDeleteDefinition: (SupplementDefinition) -> Unit,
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

    var showEditorDialog by remember { mutableStateOf(false) }
    var editingDef by remember { mutableStateOf<SupplementDefinition?>(null) }
    var deletingDef by remember { mutableStateOf<SupplementDefinition?>(null) }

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
            item(key = "quick_presets") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    NutraSectionHeader(
                        title = "Hızlı ekle",
                        supportingText = "Tekli veya çoklu içerik",
                    )
                    NutraCard(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = "Aktif en az 1 takviyen olduğunda Bugün ekranında tek dokunuşlu check-in kartı görünür.",
                            style = NutraTheme.typography.caption,
                            color = colors.textSecondary,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val existingNames = remember(definitions) {
                                definitions.map { TurkishTextNormalizer.normalize(it.name) }.toSet()
                            }
                            QUICK_SUPPLEMENT_PRESETS.forEach { preset ->
                                val alreadyExists = TurkishTextNormalizer.normalize(preset.name) in existingNames
                                NutraChip(
                                    text = preset.label,
                                    selected = alreadyExists,
                                    leadingIcon = if (alreadyExists) Icons.Rounded.Check else Icons.Rounded.Add,
                                    onClick = {
                                        if (!alreadyExists) {
                                            onSaveDefinition(preset.name, preset.nutrients, null)
                                        }
                                    },
                                )
                            }
                        }
                        NutraButton(
                            text = "Özel takviye oluştur",
                            onClick = {
                                editingDef = null
                                showEditorDialog = true
                            },
                            style = NutraButtonStyle.Primary,
                            size = NutraButtonSize.Medium,
                            leadingIcon = Icons.Rounded.Add,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            if (definitions.isNotEmpty()) {
                item(key = "defined_header") {
                    NutraSectionHeader(
                        title = "Tanımlı takviyeler",
                        supportingText = "${definitions.count { it.isActive }} aktif",
                    )
                }

                items(
                    items = definitions,
                    key = { "supp_def_${it.id}" },
                ) { def ->
                    val contentsText = def.nutrients.joinToString(" · ") { n ->
                        "${n.type.shortTitle} ${NutraFormatters.formatNutrientAmount(n.amount, n.type.unit)}"
                    }
                    NutraCard(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = def.name,
                                    style = NutraTheme.typography.titleSmall,
                                    color = if (def.isActive) colors.textPrimary else colors.textTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = contentsText,
                                    style = NutraTheme.typography.caption,
                                    color = colors.textSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            NutraSwitch(
                                checked = def.isActive,
                                onCheckedChange = { active -> onToggleActive(def, active) },
                            )
                        }
                        NutraDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            NutraButton(
                                text = "Düzenle",
                                onClick = {
                                    editingDef = def
                                    showEditorDialog = true
                                },
                                style = NutraButtonStyle.Secondary,
                                size = NutraButtonSize.Small,
                                leadingIcon = Icons.Rounded.Edit,
                                modifier = Modifier.weight(1f),
                            )
                            NutraButton(
                                text = "Sil",
                                onClick = { deletingDef = def },
                                style = NutraButtonStyle.Destructive,
                                size = NutraButtonSize.Small,
                                leadingIcon = Icons.Rounded.Delete,
                            )
                        }
                    }
                }
            }
        }

        NutraStickyScreenHeader(
            title = "Takviyelerim",
            eyebrow = "Günlük check-in listesi",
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

    if (showEditorDialog) {
        SupplementEditorDialog(
            initial = editingDef,
            onDismiss = { showEditorDialog = false },
            onSave = { name, nutrients ->
                onSaveDefinition(name, nutrients, editingDef)
                showEditorDialog = false
            },
        )
    }

    val pendingDelete = deletingDef
    if (pendingDelete != null) {
        NutraDialog(
            onDismissRequest = { deletingDef = null },
            title = "${pendingDelete.name} silinsin mi?",
            message = "Takviye günlük listeden kaldırılır; geçmişte işaretlediğin gün kayıtları korunur.",
            confirmText = "Sil",
            onConfirm = {
                onDeleteDefinition(pendingDelete)
                deletingDef = null
            },
            dismissText = "Vazgeç",
            onDismiss = { deletingDef = null },
            destructive = true,
        )
    }
}

private data class NutrientDraftRow(
    val type: MicronutrientType,
    val amountText: String,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SupplementEditorDialog(
    initial: SupplementDefinition?,
    onDismiss: () -> Unit,
    onSave: (name: String, nutrients: List<SupplementNutrientAmount>) -> Unit,
) {
    val colors = NutraTheme.colors
    var name by rememberSaveable(initial?.id) { mutableStateOf(initial?.name.orEmpty()) }
    val rows = remember(initial) {
        mutableStateListOf<NutrientDraftRow>().apply {
            if (initial != null && initial.nutrients.isNotEmpty()) {
                initial.nutrients.forEach { n ->
                    add(NutrientDraftRow(n.type, NutraFormatters.formatEditableNumber(n.amount, maxDecimals = 2)))
                }
            } else {
                add(NutrientDraftRow(MicronutrientType.MAGNESIUM, "200"))
            }
        }
    }

    val rowValidationErrors = rows.map { row ->
        val trimmed = row.amountText.trim()
        if (trimmed.isEmpty()) {
            true
        } else {
            val amt = NutraFormatters.parseLocalizedFloat(trimmed)
            amt == null || amt <= 0f || amt > row.type.maxSupplementDose
        }
    }
    val hasInvalidRow = rowValidationErrors.any { it }
    val parsedNutrients = rows.mapIndexedNotNull { idx, row ->
        if (rowValidationErrors[idx]) return@mapIndexedNotNull null
        val amt = NutraFormatters.parseLocalizedFloat(row.amountText) ?: return@mapIndexedNotNull null
        SupplementNutrientAmount(row.type, amt)
    }
    val canSave = name.trim().isNotBlank() && parsedNutrients.isNotEmpty() && !hasInvalidRow
    val usedTypes = rows.map { it.type }.toSet()
    val availableTypes = MicronutrientType.SUPPLEMENT_METRICS.filter { it !in usedTypes }

    NutraDialog(
        onDismissRequest = onDismiss,
        title = if (initial == null) "Yeni takviye" else "Takviyeyi düzenle",
        confirmText = "Kaydet",
        onConfirm = { if (canSave) onSave(name.trim(), parsedNutrients) },
        confirmEnabled = canSave,
        dismissText = "Vazgeç",
        onDismiss = onDismiss,
    ) {
        Column(
            modifier = Modifier
                .heightIn(max = 420.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            NutraTextField(
                value = name,
                onValueChange = { name = it },
                label = "Takviye adı",
                placeholder = "Örn: Magnezyum Sitrat veya ZMA",
            )

            Text(
                text = "İçerik (1 porsiyon / tablet dozu)",
                style = NutraTheme.typography.labelSmall,
                color = colors.textSecondary,
            )

            rows.forEachIndexed { idx, row ->
                val isRowInvalid = row.amountText.isNotBlank() && rowValidationErrors[idx]
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        NutraTextField(
                            value = row.amountText,
                            onValueChange = { next ->
                                rows[idx] = row.copy(amountText = NutraFormatters.sanitizeNumericInput(next, allowDecimal = true))
                            },
                            label = row.type.title,
                            suffix = row.type.unit,
                            compact = true,
                            isError = isRowInvalid,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f),
                        )
                        if (rows.size > 1) {
                            NutraIconButton(
                                icon = Icons.Rounded.Close,
                                contentDescription = "${row.type.title} kaldır",
                                onClick = { rows.removeAt(idx) },
                                size = 40.dp,
                            )
                        }
                    }
                    if (row.type == MicronutrientType.VITAMIN_D) {
                        Text(
                            text = "1 µg = 40 IU (örn. 25 µg = 1.000 IU)",
                            style = NutraTheme.typography.caption,
                            color = colors.textTertiary,
                        )
                    }
                    if (isRowInvalid) {
                        Text(
                            text = "Geçerli aralık: 0 – ${NutraFormatters.formatNutrientAmount(row.type.maxSupplementDose, row.type.unit)}",
                            style = NutraTheme.typography.caption,
                            color = colors.dangerText,
                        )
                    }
                }
            }

            if (availableTypes.isNotEmpty()) {
                Text(
                    text = "İçerik ekle (çoklu takviye için)",
                    style = NutraTheme.typography.caption,
                    color = colors.textTertiary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    availableTypes.forEach { t ->
                        NutraChip(
                            text = t.shortTitle,
                            selected = false,
                            leadingIcon = Icons.Rounded.Add,
                            onClick = { rows.add(NutrientDraftRow(t, "")) },
                        )
                    }
                }
            }
        }
    }
}
