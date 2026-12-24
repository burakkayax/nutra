package com.nutra.app.feature.analytics

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.nutra.app.core.common.NutraFormatters
import com.nutra.app.core.designsystem.NutraButtonSize
import com.nutra.app.core.designsystem.NutraDialog
import com.nutra.app.core.designsystem.NutraIcons
import com.nutra.app.core.designsystem.NutraMotion
import com.nutra.app.core.designsystem.NutraNumericInputDialog
import com.nutra.app.core.designsystem.NutraStepperButton
import com.nutra.app.core.designsystem.NutraTheme
import com.nutra.app.domain.usecase.BodyMetricBounds
import java.time.LocalDate
import kotlin.math.roundToInt

private val WEIGHT_QUICK_DELTAS = listOf(-1.0f, -0.5f, 0.5f, 1.0f)

@Composable
internal fun LogWeightDialog(
    initialWeight: Float,
    onDismiss: () -> Unit,
    onSave: (Float, String) -> Unit,
    todayIso: String = LocalDate.now().toString(),
) {
    val colors = NutraTheme.colors
    val haptic = LocalHapticFeedback.current
    val today = remember(todayIso) { runCatching { LocalDate.parse(todayIso) }.getOrDefault(LocalDate.now()) }
    var selectedDateIso by rememberSaveable(todayIso) { mutableStateOf(today.toString()) }
    val selectedDate = remember(selectedDateIso, today) {
        runCatching { LocalDate.parse(selectedDateIso) }.getOrDefault(today).let {
            if (it.isAfter(today)) today else it
        }
    }
    var weight by rememberSaveable(initialWeight) {
        mutableFloatStateOf(
            initialWeight.coerceIn(BodyMetricBounds.MIN_WEIGHT_KG, BodyMetricBounds.MAX_WEIGHT_KG),
        )
    }
    var showManualInput by rememberSaveable { mutableStateOf(false) }

    if (showManualInput) {
        NutraNumericInputDialog(
            title = "Tartı",
            initialValue = NutraFormatters.formatKg(weight),
            unit = "kg",
            rangeHint = "30,0 – 300,0 kg",
            minValue = BodyMetricBounds.MIN_WEIGHT_KG.toDouble(),
            maxValue = BodyMetricBounds.MAX_WEIGHT_KG.toDouble(),
            allowDecimal = true,
            onDismiss = { showManualInput = false },
            onConfirm = { entered ->
                weight = ((entered * 10.0).roundToInt()
                    .coerceIn(BodyMetricBounds.MIN_WEIGHT_TENTHS, BodyMetricBounds.MAX_WEIGHT_TENTHS)) / 10f
                showManualInput = false
            },
        )
        return
    }

    NutraDialog(
        onDismissRequest = onDismiss,
        title = "Tartı ekle",
        message = "Seçili gün için kilonu kaydederek trend eğrini güncel tut.",
        confirmText = "Kaydet",
        onConfirm = { onSave(weight, selectedDate.toString()) },
        dismissText = "Vazgeç",
        onDismiss = onDismiss,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NutraStepperButton(
                    icon = NutraIcons.Remove,
                    contentDescription = "Önceki gün",
                    onClick = { selectedDateIso = selectedDate.minusDays(1).toString() },
                    size = NutraButtonSize.Small.height,
                    containerColor = colors.surfaceMuted,
                )
                Surface(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        selectedDateIso = today.toString()
                    },
                    shape = NutraTheme.shapes.pill,
                    color = if (selectedDate == today) colors.ink else colors.surfaceMuted,
                    contentColor = if (selectedDate == today) colors.onInk else colors.textPrimary,
                    modifier = Modifier.weight(1f).heightIn(min = NutraButtonSize.Small.height),
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 6.dp)) {
                        Text(
                            text = if (selectedDate == today) "Bugün" else NutraFormatters.formatShortDate(selectedDate.toString(), today.toString()),
                            style = NutraTheme.typography.labelSmall,
                            maxLines = 1,
                        )
                    }
                }
                Surface(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        selectedDateIso = today.minusDays(1).toString()
                    },
                    shape = NutraTheme.shapes.pill,
                    color = if (selectedDate == today.minusDays(1)) colors.ink else colors.surfaceMuted,
                    contentColor = if (selectedDate == today.minusDays(1)) colors.onInk else colors.textPrimary,
                    modifier = Modifier.weight(0.7f).heightIn(min = NutraButtonSize.Small.height),
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 6.dp)) {
                        Text(text = "Dün", style = NutraTheme.typography.labelSmall, maxLines = 1)
                    }
                }
                NutraStepperButton(
                    icon = Icons.Rounded.Add,
                    contentDescription = "Sonraki gün",
                    onClick = {
                        val next = selectedDate.plusDays(1)
                        if (!next.isAfter(today)) selectedDateIso = next.toString()
                    },
                    enabled = selectedDate.isBefore(today),
                    size = NutraButtonSize.Small.height,
                    containerColor = colors.surfaceMuted,
                )
            }
            val reducedMotion = NutraTheme.reducedMotion
            val weightPillInteraction = remember { MutableInteractionSource() }
            val isWeightPillPressed by weightPillInteraction.collectIsPressedAsState()
            val weightPillScaleState = animateFloatAsState(
                targetValue = if (isWeightPillPressed && !reducedMotion) 0.97f else 1f,
                animationSpec = if (reducedMotion) snap() else NutraMotion.PressScaleSpring,
                label = "weightPillPressScale",
            )
            Surface(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    showManualInput = true
                },
                interactionSource = weightPillInteraction,
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .heightIn(min = NutraButtonSize.Small.height)
                    .graphicsLayer {
                        val s = weightPillScaleState.value
                        scaleX = s
                        scaleY = s
                    }
                    .semantics {
                        onClick(label = "Kilo değerini yaz") {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            showManualInput = true
                            true
                        }
                    },
                shape = NutraTheme.shapes.pill,
                color = colors.surfaceMuted,
                contentColor = colors.textPrimary,
            ) {
                Row(
                    modifier = Modifier
                        .defaultMinSize(minHeight = NutraButtonSize.Small.height)
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "${NutraFormatters.formatKg(weight)} kg",
                        style = NutraTheme.typography.numberLarge,
                    )
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WEIGHT_QUICK_DELTAS.forEach { delta ->
                    val prefix = if (delta > 0f) "+" else ""
                    val label = "$prefix${NutraFormatters.formatKg(delta)}"
                    val offsetInteraction = remember { MutableInteractionSource() }
                    val isOffsetPressed by offsetInteraction.collectIsPressedAsState()
                    val offsetScaleState = animateFloatAsState(
                        targetValue = if (isOffsetPressed && !reducedMotion) 0.97f else 1f,
                        animationSpec = if (reducedMotion) snap() else NutraMotion.PressScaleSpring,
                        label = "weightOffsetPressScale",
                    )
                    Surface(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            weight = (((weight + delta) * 10f).roundToInt() / 10f)
                                .coerceIn(BodyMetricBounds.MIN_WEIGHT_KG, BodyMetricBounds.MAX_WEIGHT_KG)
                        },
                        interactionSource = offsetInteraction,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = NutraButtonSize.Small.height)
                            .graphicsLayer {
                                val s = offsetScaleState.value
                                scaleX = s
                                scaleY = s
                            },
                        shape = NutraTheme.shapes.pill,
                        color = colors.surfaceMuted,
                        contentColor = colors.textPrimary,
                    ) {
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minHeight = NutraButtonSize.Small.height)
                                .padding(horizontal = 4.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                style = NutraTheme.typography.labelSmall,
                                maxLines = 1,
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
                NutraStepperButton(
                    icon = NutraIcons.Remove,
                    contentDescription = "0,1 kg azalt",
                    onClick = {
                        weight = (((weight - 0.1f) * 10f).roundToInt() / 10f)
                            .coerceIn(BodyMetricBounds.MIN_WEIGHT_KG, BodyMetricBounds.MAX_WEIGHT_KG)
                    },
                    size = NutraButtonSize.Small.height,
                    containerColor = colors.surfaceMuted,
                )
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 48.dp)
                        .clip(NutraTheme.shapes.pill)
                        .clickable(role = Role.Button, onClickLabel = "Kilo değerini yaz") {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            showManualInput = true
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "0,1 kg · dokunarak yaz",
                        style = NutraTheme.typography.caption,
                        color = colors.textSecondary,
                    )
                }
                NutraStepperButton(
                    icon = Icons.Rounded.Add,
                    contentDescription = "0,1 kg artır",
                    onClick = {
                        weight = (((weight + 0.1f) * 10f).roundToInt() / 10f)
                            .coerceIn(BodyMetricBounds.MIN_WEIGHT_KG, BodyMetricBounds.MAX_WEIGHT_KG)
                    },
                    size = NutraButtonSize.Small.height,
                    containerColor = colors.surfaceMuted,
                )
            }
        }
    }
}
