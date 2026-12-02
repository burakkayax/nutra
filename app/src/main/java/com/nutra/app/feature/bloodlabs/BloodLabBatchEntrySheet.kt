package com.nutra.app.feature.bloodlabs

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.nutra.app.core.common.NutraFormatters
import com.nutra.app.core.designsystem.NutraBottomActionBar
import com.nutra.app.core.designsystem.NutraButton
import com.nutra.app.core.designsystem.NutraButtonSize
import com.nutra.app.core.designsystem.NutraButtonStyle
import com.nutra.app.core.designsystem.NutraCard
import com.nutra.app.core.designsystem.NutraChip
import com.nutra.app.core.designsystem.NutraDivider
import com.nutra.app.core.designsystem.NutraModalSheet
import com.nutra.app.core.designsystem.NutraTextField
import com.nutra.app.core.designsystem.NutraTheme
import com.nutra.app.domain.bloodlab.BloodLabReferencePolicy
import com.nutra.app.domain.model.BiomarkerType
import com.nutra.app.domain.model.BiomarkerUnit
import com.nutra.app.domain.model.BloodLabEntryDraft
import com.nutra.app.domain.model.BloodLabSessionWithMeasurements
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
    ) -> Unit,
) {
    val colors = NutraTheme.colors
    val today = remember { LocalDate.now() }

    var dateText by remember(existingSession) {
        val initialDate = existingSession?.session?.dateIso
            ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?: today
        mutableStateOf(initialDate.format(TR_INPUT_DATE_FORMAT))
    }
    var labName by remember(existingSession) { mutableStateOf(existingSession?.session?.labName.orEmpty()) }
    var note by remember(existingSession) { mutableStateOf(existingSession?.session?.note.orEmpty()) }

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
                            valueText = NutraFormatters.formatMacroGrams(dispVal),
                            unit = unit,
                            showCustomRef = dispMin != null && dispMax != null,
                            customMinText = dispMin?.let { NutraFormatters.formatMacroGrams(it) }.orEmpty(),
                            customMaxText = dispMax?.let { NutraFormatters.formatMacroGrams(it) }.orEmpty(),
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

                NutraDivider()

                // Active biomarker rows
                activeTypes.value.forEach { type ->
                    val row = rowStates[type] ?: BiomarkerInputRowState(unit = type.canonicalUnit)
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
                                                .clip(NutraTheme.shapes.pill)
                                                .background(if (selected) colors.ink else colors.surface)
                                                .clickable(role = Role.RadioButton) {
                                                    rowStates[type] = row.copy(unit = u)
                                                }
                                                .padding(horizontal = 8.dp, vertical = 4.dp),
                                        )
                                    }
                                }
                                if (!type.isCore) {
                                    Text(
                                        text = "Kaldır",
                                        style = NutraTheme.typography.caption,
                                        color = colors.textTertiary,
                                        modifier = Modifier
                                            .clickable {
                                                activeTypes.value = activeTypes.value.filterNot { it == type }
                                                rowStates[type] = row.copy(valueText = "")
                                            }
                                            .padding(horizontal = 4.dp, vertical = 2.dp),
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
                                compact = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = if (row.showCustomRef) "Ref. gizle" else "Rapor ref.",
                                style = NutraTheme.typography.caption,
                                color = colors.textSecondary,
                                modifier = Modifier
                                    .clip(NutraTheme.shapes.pill)
                                    .background(colors.surface)
                                    .clickable {
                                        rowStates[type] = row.copy(showCustomRef = !row.showCustomRef)
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                            )
                        }

                        AnimatedVisibility(visible = row.showCustomRef) {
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
