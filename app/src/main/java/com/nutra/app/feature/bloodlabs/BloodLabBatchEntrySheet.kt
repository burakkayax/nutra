package com.nutra.app.feature.bloodlabs

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.material3.minimumInteractiveComponentSize
import com.nutra.app.core.common.NutraFormatters
import com.nutra.app.core.designsystem.NutraBottomActionBar
import com.nutra.app.core.designsystem.NutraButton
import com.nutra.app.core.designsystem.NutraButtonSize
import com.nutra.app.core.designsystem.NutraButtonStyle
import com.nutra.app.core.designsystem.NutraCard
import com.nutra.app.core.designsystem.NutraChip
import com.nutra.app.core.designsystem.NutraDivider
import com.nutra.app.core.designsystem.NutraModalSheet
import com.nutra.app.core.designsystem.NutraSegmentedControl
import com.nutra.app.core.designsystem.NutraTextField
import com.nutra.app.core.designsystem.NutraTheme
import com.nutra.app.domain.bloodlab.BloodLabReferencePolicy
import com.nutra.app.domain.model.BiomarkerType
import com.nutra.app.domain.model.BiomarkerUnit
import com.nutra.app.domain.model.BloodLabEntryDraft
import com.nutra.app.domain.model.BloodLabSessionWithMeasurements
import com.nutra.app.domain.model.FastingState
import kotlinx.collections.immutable.toImmutableList
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private data class BiomarkerInputRowState(
    val valueText: String = "",
    val unit: BiomarkerUnit,
    val showCustomRef: Boolean = false,
    val customMinText: String = "",
    val customMaxText: String = "",
)

private val TR_INPUT_DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")

internal fun parseTurkishOrIsoDate(raw: String): LocalDate? {
    val clean = raw.trim()
    if (clean.isBlank()) return null
    return runCatching { LocalDate.parse(clean) }.getOrNull()
        ?: runCatching { LocalDate.parse(clean, TR_INPUT_DATE_FORMAT) }.getOrNull()
}

/**
 * Fast batch manual entry modal sheet allowing users to log multiple blood biomarkers
 * under a single lab date with unit conversion and optional custom lab reference ranges.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun BloodLabBatchEntrySheet(
    existingSession: BloodLabSessionWithMeasurements?,
    referencePolicy: BloodLabReferencePolicy,
    onDismiss: () -> Unit,
    onSave: (
        dateIso: String,
        labName: String?,
        note: String?,
        entries: List<BloodLabEntryDraft>,
        existingSession: BloodLabSessionWithMeasurements?,
        fastingState: FastingState,
    ) -> Unit,
) {
    val colors = NutraTheme.colors
    val today = remember { LocalDate.now() }

    var dateText by rememberSaveable(existingSession?.session?.id) {
        val initialDate = existingSession?.session?.dateIso
            ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?: today
        mutableStateOf(initialDate.format(TR_INPUT_DATE_FORMAT))
    }
    var labName by rememberSaveable(existingSession?.session?.id) { mutableStateOf(existingSession?.session?.labName.orEmpty()) }
    var note by rememberSaveable(existingSession?.session?.id) { mutableStateOf(existingSession?.session?.note.orEmpty()) }
    var fastingStateName by rememberSaveable(existingSession?.session?.id) {
        mutableStateOf((existingSession?.session?.fastingState ?: FastingState.UNSPECIFIED).name)
    }
    val fastingState = FastingState.BY_NAME[fastingStateName] ?: FastingState.UNSPECIFIED

    val activeTypes = remember(existingSession) {
        val initial = LinkedHashSet<BiomarkerType>().apply {
            addAll(BiomarkerType.CORE_TYPES)
            existingSession?.measurements?.forEach { add(it.biomarkerType) }
        }
        mutableStateOf(initial.toList())
    }

    val rowStates = remember(existingSession) {
        mutableStateMapOf<BiomarkerType, BiomarkerInputRowState>().apply {
            val existingByType = existingSession?.measurements?.associateBy { it.biomarkerType }.orEmpty()
            for (type in BiomarkerType.entries) {
                val m = existingByType[type]
                if (m != null) {
                    val unit = m.displayUnit
                    val dispVal = referencePolicy.fromCanonical(type, m.canonicalValue, unit)
                    val dispMin = m.customRefMinCanonical?.let { referencePolicy.fromCanonical(type, it, unit) }
                    val dispMax = m.customRefMaxCanonical?.let { referencePolicy.fromCanonical(type, it, unit) }
                    put(
                        type,
                        BiomarkerInputRowState(
                            valueText = NutraFormatters.formatEditableNumber(dispVal, maxDecimals = 2),
                            unit = unit,
                            showCustomRef = dispMin != null && dispMax != null,
                            customMinText = dispMin?.let { NutraFormatters.formatEditableNumber(it, maxDecimals = 2) }.orEmpty(),
                            customMaxText = dispMax?.let { NutraFormatters.formatEditableNumber(it, maxDecimals = 2) }.orEmpty(),
                        ),
                    )
                } else {
                    put(type, BiomarkerInputRowState(unit = type.canonicalUnit))
                }
            }
        }
    }

    val parsedDate = parseTurkishOrIsoDate(dateText)
    val isDateValid = parsedDate != null && !parsedDate.isAfter(today)

    val validDrafts = activeTypes.value.mapNotNull { type ->
        val row = rowStates[type] ?: return@mapNotNull null
        val rawVal = NutraFormatters.parseLocalizedFloat(row.valueText) ?: return@mapNotNull null
        if (rawVal <= 0f) return@mapNotNull null
        val customMin = if (row.showCustomRef) NutraFormatters.parseLocalizedFloat(row.customMinText) else null
        val customMax = if (row.showCustomRef) NutraFormatters.parseLocalizedFloat(row.customMaxText) else null
        BloodLabEntryDraft(
            biomarkerType = type,
            rawValue = rawVal,
            unit = row.unit,
            customRefMinInUnit = customMin,
            customRefMaxInUnit = customMax,
        )
    }
    val canSave = isDateValid && validDrafts.isNotEmpty()

    NutraModalSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 620.dp)
                .imePadding(),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = NutraTheme.spacing.screen),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = if (existingSession == null) "Kan tahlili ekle" else "Kan tahlilini düzenle",
                        style = NutraTheme.typography.titleMedium,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = "Tek tarih altında istediğin kadar tahlil değerini doldurabilirsin. Boş bırakılan alanlar kaydedilmez.",
                        style = NutraTheme.typography.caption,
                        color = colors.textSecondary,
                    )
                }

                // Date input + quick date pills
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    NutraTextField(
                        value = dateText,
                        onValueChange = { dateText = it.take(10) },
                        label = "Tahlil tarihi (GG.AA.YYYY)",
                        placeholder = today.format(TR_INPUT_DATE_FORMAT),
                        isError = !isDateValid,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            "Bugün" to today,
                            "Dün" to today.minusDays(1),
                            "1 Hafta Önce" to today.minusWeeks(1),
                        ).forEach { (label, d) ->
                            val formatted = d.format(TR_INPUT_DATE_FORMAT)
                            NutraChip(
                                text = label,
                                selected = dateText == formatted,
                                onClick = { dateText = formatted },
                            )
                        }
                    }
                    if (!isDateValid) {
                        Text(
                            text = "Geçerli ve bugünden ileri olmayan bir tarih gir (örn. ${today.format(TR_INPUT_DATE_FORMAT)}).",
                            style = NutraTheme.typography.caption,
                            color = colors.dangerText,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NutraTextField(
                        value = labName,
                        onValueChange = { labName = it.take(80) },
                        label = "Laboratuvar (isteğe bağlı)",
                        placeholder = "Örn: e-Nabız",
                        compact = true,
                        modifier = Modifier.weight(1f),
                    )
                    NutraTextField(
                        value = note,
                        onValueChange = { note = it.take(120) },
                        label = "Not (isteğe bağlı)",
                        placeholder = "Açlık vb.",
                        compact = true,
                        modifier = Modifier.weight(1f),
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Açlık durumu",
                        style = NutraTheme.typography.labelSmall,
                        color = colors.textSecondary,
                    )
                    NutraSegmentedControl(
                        items = remember { FastingState.entries.toImmutableList() },
                        selectedItem = fastingState,
                        onItemSelected = { fastingStateName = it.name },
                        labelProvider = { state ->
                            when (state) {
                                FastingState.UNSPECIFIED -> "Belirtilmedi"
                                FastingState.FASTING -> "Açlık"
                                FastingState.NON_FASTING -> "Tokluk"
                            }
                        },
                    )
                }

                NutraDivider()

                // Active biomarker rows
                activeTypes.value.forEach { type ->
                    val row = rowStates[type] ?: BiomarkerInputRowState(unit = type.canonicalUnit)
                    val parsedRaw = NutraFormatters.parseLocalizedFloat(row.valueText)?.takeIf { it > 0f }
                    val canonicalPreview = parsedRaw?.let { referencePolicy.toCanonical(type, it, row.unit) }
                    val isOutOfPlausible = canonicalPreview != null &&
                        (canonicalPreview < type.minPlausibleCanonical || canonicalPreview > type.maxPlausibleCanonical)
                    NutraCard(
                        color = colors.surfaceMuted,
                        shape = NutraTheme.shapes.md,
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = type.title,
                                style = NutraTheme.typography.label,
                                color = colors.textPrimary,
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (type.supportedUnits.size > 1) {
                                    type.supportedUnits.forEach { u ->
                                        val selected = row.unit == u
                                        Text(
                                            text = u.label,
                                            style = NutraTheme.typography.labelSmall,
                                            color = if (selected) colors.onInk else colors.textSecondary,
                                            modifier = Modifier
                                                .minimumInteractiveComponentSize()
                                                .heightIn(min = 48.dp)
                                                .clip(NutraTheme.shapes.pill)
                                                .background(if (selected) colors.ink else colors.surface)
                                                .clickable(role = Role.RadioButton) {
                                                    rowStates[type] = row.copy(unit = u)
                                                }
                                                .padding(horizontal = 10.dp, vertical = 12.dp),
                                        )
                                    }
                                }
                                if (!type.isCore) {
                                    Text(
                                        text = "Kaldır",
                                        style = NutraTheme.typography.caption,
                                        color = colors.textTertiary,
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .heightIn(min = 48.dp)
                                            .clip(NutraTheme.shapes.pill)
                                            .clickable(role = Role.Button) {
                                                activeTypes.value = activeTypes.value.filterNot { it == type }
                                                rowStates[type] = row.copy(valueText = "")
                                            }
                                            .padding(horizontal = 8.dp, vertical = 12.dp),
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            NutraTextField(
                                value = row.valueText,
                                onValueChange = { next ->
                                    rowStates[type] = row.copy(
                                        valueText = NutraFormatters.sanitizeNumericInput(next, allowDecimal = true),
                                    )
                                },
                                placeholder = "Değer",
                                suffix = row.unit.label,
                                isError = isOutOfPlausible,
                                compact = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = if (row.showCustomRef) "Ref. gizle" else "Rapor ref.",
                                style = NutraTheme.typography.caption,
                                color = colors.textSecondary,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .heightIn(min = 48.dp)
                                    .clip(NutraTheme.shapes.pill)
                                    .background(colors.surface)
                                    .clickable(role = Role.Button) {
                                        rowStates[type] = row.copy(showCustomRef = !row.showCustomRef)
                                    }
                                    .padding(horizontal = 12.dp, vertical = 12.dp),
                            )
                        }

                        if (canonicalPreview != null && row.unit != type.canonicalUnit) {
                            Text(
                                text = "≈ ${NutraFormatters.formatBiomarkerValue(canonicalPreview)} ${type.canonicalUnit.label} (standart birim)",
                                style = NutraTheme.typography.caption,
                                color = colors.textSecondary,
                            )
                        }

                        if (isOutOfPlausible) {
                            Text(
                                text = "Beklenen aralığın dışında görünüyor (${NutraFormatters.formatBiomarkerValue(type.minPlausibleCanonical)}–${NutraFormatters.formatBiomarkerValue(type.maxPlausibleCanonical)} ${type.canonicalUnit.label}); birimi ve ondalık ayracı kontrol et.",
                                style = NutraTheme.typography.caption,
                                color = colors.warningText,
                            )
                        }

                        val reducedMotion = NutraTheme.reducedMotion
                        AnimatedVisibility(
                            visible = row.showCustomRef,
                            enter = if (reducedMotion) EnterTransition.None else expandVertically(tween(180)) + fadeIn(tween(140)),
                            exit = if (reducedMotion) ExitTransition.None else shrinkVertically(tween(140)) + fadeOut(tween(100)),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                NutraTextField(
                                    value = row.customMinText,
                                    onValueChange = { next ->
                                        rowStates[type] = row.copy(
                                            customMinText = NutraFormatters.sanitizeNumericInput(next, allowDecimal = true),
                                        )
                                    },
                                    label = "Alt sınır",
                                    suffix = row.unit.label,
                                    compact = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    modifier = Modifier.weight(1f),
                                )
                                NutraTextField(
                                    value = row.customMaxText,
                                    onValueChange = { next ->
                                        rowStates[type] = row.copy(
                                            customMaxText = NutraFormatters.sanitizeNumericInput(next, allowDecimal = true),
                                        )
                                    },
                                    label = "Üst sınır",
                                    suffix = row.unit.label,
                                    compact = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }

                // Extended biomarker picker
                val remainingTypes = BiomarkerType.EXTENDED_TYPES.filter { it !in activeTypes.value }
                if (remainingTypes.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Diğer değerleri ekle",
                            style = NutraTheme.typography.labelSmall,
                            color = colors.textSecondary,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            remainingTypes.forEach { t ->
                                NutraChip(
                                    text = t.shortTitle,
                                    selected = false,
                                    leadingIcon = Icons.Rounded.Add,
                                    onClick = { activeTypes.value = activeTypes.value + t },
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))
            }

            NutraDivider()
            NutraBottomActionBar(includeNavigationInsets = true) {
                NutraButton(
                    text = if (validDrafts.isNotEmpty()) {
                        "Kaydet (${validDrafts.size} değer)"
                    } else {
                        "En az bir değer gir"
                    },
                    onClick = {
                        val date = parsedDate ?: return@NutraButton
                        onSave(
                            date.toString(),
                            labName.trim().takeIf { it.isNotEmpty() },
                            note.trim().takeIf { it.isNotEmpty() },
                            validDrafts,
                            existingSession,
                            fastingState,
                        )
                    },
                    enabled = canSave,
                    leadingIcon = if (canSave) Icons.Rounded.Check else null,
                    style = NutraButtonStyle.Primary,
                    size = NutraButtonSize.Medium,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
