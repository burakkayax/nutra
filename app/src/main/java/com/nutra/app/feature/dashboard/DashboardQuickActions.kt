package com.nutra.app.feature.dashboard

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
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nutra.app.core.common.NutraFormatters
import com.nutra.app.core.designsystem.NutraBadge
import com.nutra.app.core.designsystem.NutraBottomActionBar
import com.nutra.app.core.designsystem.NutraButton
import com.nutra.app.core.designsystem.NutraButtonSize
import com.nutra.app.core.designsystem.NutraButtonStyle
import com.nutra.app.core.designsystem.NutraCard
import com.nutra.app.core.designsystem.NutraChip
import com.nutra.app.core.designsystem.NutraDialog
import com.nutra.app.core.designsystem.NutraDivider
import com.nutra.app.core.designsystem.NutraEmptyState
import com.nutra.app.core.designsystem.NutraIconButton
import com.nutra.app.core.designsystem.NutraIcons
import com.nutra.app.core.designsystem.NutraModalSheet
import com.nutra.app.core.designsystem.NutraSegmentedControl
import com.nutra.app.core.designsystem.NutraTextField
import com.nutra.app.core.designsystem.NutraTheme
import com.nutra.app.domain.intelligence.CustomPortionOptimizationResult
import com.nutra.app.domain.model.FoodItem
import com.nutra.app.domain.model.MealType
import com.nutra.app.domain.model.SavedMealTemplate
import com.nutra.app.domain.model.ServingUnitLabels
import com.nutra.app.feature.logging.OptionalMicronutrientsSection
import kotlin.math.roundToInt
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

@Composable
internal fun DashboardQuickActionsStrip(
    templateCount: Int,
    customFoodCount: Int,
    onOpenTemplates: () -> Unit,
    onOpenQuickCalories: () -> Unit,
    onOpenCopyYesterday: () -> Unit,
    onOpenCustomFoods: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "qa_templates") {
            NutraChip(
                text = if (templateCount > 0) "Kayıtlı öğünler ($templateCount)" else "Kayıtlı öğünler",
                selected = false,
                leadingIcon = Icons.Rounded.Star,
                onClick = onOpenTemplates,
            )
        }
        item(key = "qa_quick_cal") {
            NutraChip(
                text = "Hızlı kalori",
                selected = false,
                leadingIcon = Icons.Rounded.Add,
                onClick = onOpenQuickCalories,
            )
        }
        item(key = "qa_copy_yesterday") {
            NutraChip(
                text = "Dünü kopyala",
                selected = false,
                leadingIcon = Icons.Rounded.DateRange,
                onClick = onOpenCopyYesterday,
            )
        }
        item(key = "qa_custom_foods") {
            NutraChip(
                text = if (customFoodCount > 0) "Özel besinlerim ($customFoodCount)" else "Özel besinlerim",
                selected = false,
                leadingIcon = NutraIcons.Restaurant,
                onClick = onOpenCustomFoods,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun SavedMealTemplatesSheet(
    templates: ImmutableList<SavedMealTemplate>,
    onDismiss: () -> Unit,
    onPreviewBalanced: (SavedMealTemplate, MealType) -> CustomPortionOptimizationResult,
    onLogTemplate: (SavedMealTemplate, MealType, Boolean) -> Unit,
    onDeleteTemplate: (Long) -> Unit,
) {
    val colors = NutraTheme.colors
    var previewTemplateId by remember { mutableStateOf<Long?>(null) }
    var previewResult by remember { mutableStateOf<CustomPortionOptimizationResult?>(null) }
    var targetMealById by remember { mutableStateOf<Map<Long, MealType>>(emptyMap()) }
    var pendingDelete by remember { mutableStateOf<SavedMealTemplate?>(null) }

    NutraModalSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 600.dp)
                .padding(bottom = 16.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = NutraTheme.spacing.screen),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "Kayıtlı öğün şablonları",
                    style = NutraTheme.typography.titleMedium,
                    color = colors.textPrimary,
                )
                Text(
                    text = "Tek dokunuşla ekle veya kalan makrolarına göre gramajları dengele.",
                    style = NutraTheme.typography.caption,
                    color = colors.textSecondary,
                )
            }
            Spacer(Modifier.height(12.dp))

            if (templates.isEmpty()) {
                NutraEmptyState(
                    icon = Icons.Rounded.Star,
                    title = "Henüz kayıtlı öğün yok",
                    message = "Bir öğünü genişletip altındaki \"Şablon kaydet\" seçeneğine dokunarak buraya ekleyebilirsin.",
                )
            } else {
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = NutraTheme.spacing.screen),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    templates.forEach { template ->
                        val selectedMeal = targetMealById[template.id] ?: template.defaultMealType
                        val totalP = template.items.sumOf { it.proteinGrams.toDouble() }.toFloat()
                        val totalC = template.items.sumOf { it.carbsGrams.toDouble() }.toFloat()
                        val totalF = template.items.sumOf { it.fatGrams.toDouble() }.toFloat()
                        val isBalancedOpen = previewTemplateId == template.id && previewResult != null

                        NutraCard(
                            color = colors.surfaceMuted,
                            shape = NutraTheme.shapes.md,
                            contentPadding = PaddingValues(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.Top,
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = template.name,
                                        style = NutraTheme.typography.titleSmall,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${NutraFormatters.formatInt(template.totalCalories)} kcal · ${NutraFormatters.formatMacroSummary(totalP, totalC, totalF)}",
                                        style = NutraTheme.typography.caption,
                                        color = colors.textSecondary,
                                    )
                                }
                                NutraIconButton(
                                    icon = Icons.Rounded.Delete,
                                    contentDescription = "${template.name} şablonunu sil",
                                    onClick = { pendingDelete = template },
                                    size = 40.dp,
                                    iconSize = 18.dp,
                                    containerColor = colors.surface,
                                    contentColor = colors.dangerText,
                                )
                            }

                            Text(
                                text = template.items.joinToString(" · ") { it.foodName },
                                style = NutraTheme.typography.caption,
                                color = colors.textTertiary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                MealType.entries.forEach { meal ->
                                    NutraChip(
                                        text = when (meal) {
                                            MealType.BREAKFAST -> "Kahvaltı"
                                            MealType.LUNCH -> "Öğle"
                                            MealType.DINNER -> "Akşam"
                                            MealType.SNACK -> "Ara"
                                        },
                                        selected = selectedMeal == meal,
                                        onClick = {
                                            targetMealById = targetMealById + (template.id to meal)
                                            if (previewTemplateId == template.id) {
                                                previewResult = onPreviewBalanced(template, meal)
                                            }
                                        },
                                    )
                                }
                            }

                            NutraButton(
                                text = "Kalan makroma göre gramajları ayarla",
                                onClick = {
                                    if (previewTemplateId == template.id) {
                                        previewTemplateId = null
                                        previewResult = null
                                    } else {
                                        previewTemplateId = template.id
                                        previewResult = onPreviewBalanced(template, selectedMeal)
                                    }
                                },
                                style = NutraButtonStyle.Secondary,
                                size = NutraButtonSize.Small,
                                leadingIcon = NutraIcons.InsightsRounded,
                                modifier = Modifier.fillMaxWidth(),
                            )

                            val reducedMotion = NutraTheme.reducedMotion
                            AnimatedVisibility(
                                visible = isBalancedOpen,
                                enter = if (reducedMotion) EnterTransition.None else expandVertically(tween(180)) + fadeIn(tween(140)),
                                exit = if (reducedMotion) ExitTransition.None else shrinkVertically(tween(140)) + fadeOut(tween(100)),
                            ) {
                                val res = previewResult
                                if (res != null) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(NutraTheme.shapes.sm)
                                            .background(colors.surface)
                                            .padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = "${NutraFormatters.formatInt(res.totalCalories)} kcal · ${NutraFormatters.formatMacroSummary(res.totalProtein, res.totalCarbs, res.totalFat)}",
                                                style = NutraTheme.typography.labelSmall,
                                                color = colors.textPrimary,
                                                modifier = Modifier.weight(1f).padding(end = 8.dp),
                                            )
                                            NutraBadge(
                                                text = "%${res.fitScore}",
                                                color = colors.onAccentSoft,
                                                container = colors.accentSoft,
                                            )
                                        }
                                        res.items.forEach { portion ->
                                            val suffix = portion.food.displayUnitSuffix
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                            ) {
                                                Text(
                                                    text = portion.food.name,
                                                    style = NutraTheme.typography.caption,
                                                    color = colors.textPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                                                )
                                                Text(
                                                    text = "${portion.totalGrams.roundToInt()} $suffix · ${portion.calories} kcal",
                                                    style = NutraTheme.typography.caption,
                                                    color = colors.textSecondary,
                                                )
                                            }
                                        }
                                        Text(
                                            text = res.note,
                                            style = NutraTheme.typography.caption,
                                            color = colors.textTertiary,
                                        )
                                        NutraButton(
                                            text = "Dengeli olarak ekle",
                                            onClick = {
                                                onLogTemplate(template, selectedMeal, true)
                                                onDismiss()
                                            },
                                            style = NutraButtonStyle.Primary,
                                            size = NutraButtonSize.Small,
                                            leadingIcon = Icons.Rounded.Add,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                }
                            }

                            NutraButton(
                                text = "Kayıtlı porsiyonla ekle",
                                onClick = {
                                    onLogTemplate(template, selectedMeal, false)
                                    onDismiss()
                                },
                                style = NutraButtonStyle.Primary,
                                size = NutraButtonSize.Small,
                                leadingIcon = Icons.Rounded.Add,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }

    pendingDelete?.let { tpl ->
        NutraDialog(
            onDismissRequest = { pendingDelete = null },
            title = "Şablon silinsin mi?",
            message = "\"${tpl.name}\" kayıtlı öğün şablonu kaldırılacak.",
            confirmText = "Sil",
            onConfirm = {
                onDeleteTemplate(tpl.id)
                if (previewTemplateId == tpl.id) {
                    previewTemplateId = null
                    previewResult = null
                }
                pendingDelete = null
            },
            dismissText = "Vazgeç",
            onDismiss = { pendingDelete = null },
            destructive = true,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuickCalorieDialog(
    defaultMealType: MealType,
    onDismiss: () -> Unit,
    onConfirm: (mealType: MealType, label: String, calories: Int, protein: Float, carbs: Float, fat: Float) -> Unit,
) {
    var mealType by remember { mutableStateOf(defaultMealType) }
    var label by remember { mutableStateOf("") }
    var caloriesText by remember { mutableStateOf("") }
    var proteinText by remember { mutableStateOf("") }
    var carbsText by remember { mutableStateOf("") }
    var fatText by remember { mutableStateOf("") }
    val calories = caloriesText.trim().toIntOrNull()
    val canSave = calories != null && calories in 1..10_000

    NutraDialog(
        onDismissRequest = onDismiss,
        title = "Hızlı kalori ekle",
        message = "Dışarıda yediğin veya etiketi olmayan bir öğünü hızlıca kaydet.",
        confirmText = "Ekle",
        confirmEnabled = canSave,
        onConfirm = {
            val safeCal = calories ?: return@NutraDialog
            onConfirm(
                mealType,
                label.trim().ifBlank { "Hızlı kalori" },
                safeCal,
                NutraFormatters.parseLocalizedFloat(proteinText) ?: 0f,
                NutraFormatters.parseLocalizedFloat(carbsText) ?: 0f,
                NutraFormatters.parseLocalizedFloat(fatText) ?: 0f,
            )
            onDismiss()
        },
        dismissText = "Vazgeç",
        onDismiss = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MealType.entries.forEach { meal ->
                    NutraChip(
                        text = when (meal) {
                            MealType.BREAKFAST -> "Kahvaltı"
                            MealType.LUNCH -> "Öğle"
                            MealType.DINNER -> "Akşam"
                            MealType.SNACK -> "Ara"
                        },
                        selected = mealType == meal,
                        onClick = { mealType = meal },
                    )
                }
            }
            NutraTextField(
                value = label,
                onValueChange = { label = it.take(60) },
                label = "Açıklama (isteğe bağlı)",
                placeholder = "Örn: Dışarıda öğle yemeği",
                compact = true,
            )
            NutraTextField(
                value = caloriesText,
                onValueChange = { caloriesText = NutraFormatters.sanitizeNumericInput(it, allowDecimal = false) },
                label = "Kalori",
                placeholder = "450",
                suffix = "kcal",
                compact = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NutraTextField(
                    value = proteinText,
                    onValueChange = { proteinText = NutraFormatters.sanitizeNumericInput(it, allowDecimal = true) },
                    label = "P",
                    placeholder = "0",
                    suffix = "g",
                    compact = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
                NutraTextField(
                    value = carbsText,
                    onValueChange = { carbsText = NutraFormatters.sanitizeNumericInput(it, allowDecimal = true) },
                    label = "K",
                    placeholder = "0",
                    suffix = "g",
                    compact = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
                NutraTextField(
                    value = fatText,
                    onValueChange = { fatText = NutraFormatters.sanitizeNumericInput(it, allowDecimal = true) },
                    label = "Y",
                    placeholder = "0",
                    suffix = "g",
                    compact = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
internal fun SaveMealTemplateDialog(
    mealType: MealType,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember(mealType) { mutableStateOf("${mealType.title} şablonu") }
    NutraDialog(
        onDismissRequest = onDismiss,
        title = "Şablon kaydet",
        message = "${mealType.title} öğünündeki tüm besinler şablon olarak kaydedilecek.",
        confirmText = "Kaydet",
        confirmEnabled = name.trim().isNotBlank(),
        onConfirm = {
            onConfirm(name.trim())
            onDismiss()
        },
        dismissText = "Vazgeç",
        onDismiss = onDismiss,
    ) {
        NutraTextField(
            value = name,
            onValueChange = { name = it.take(60) },
            label = "Şablon adı",
            placeholder = "Örn: Spor sonrası öğün",
        )
    }
}

@Composable
internal fun CopyYesterdayDialog(
    onDismiss: () -> Unit,
    onCopyAll: () -> Unit,
    onCopyMeal: (MealType) -> Unit,
) {
    NutraDialog(
        onDismissRequest = onDismiss,
        title = "Dünü kopyala",
        message = "Önceki günün tamamını veya tek bir öğünü seçili güne kopyala.",
        confirmText = null,
        dismissText = "Kapat",
        onDismiss = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            NutraButton(
                text = "Tüm günü kopyala",
                onClick = {
                    onCopyAll()
                    onDismiss()
                },
                style = NutraButtonStyle.Primary,
                size = NutraButtonSize.Medium,
                leadingIcon = Icons.Rounded.DateRange,
                modifier = Modifier.fillMaxWidth(),
            )
            MealType.entries.forEach { meal ->
                NutraButton(
                    text = "${meal.title} kopyala",
                    onClick = {
                        onCopyMeal(meal)
                        onDismiss()
                    },
                    style = NutraButtonStyle.Secondary,
                    size = NutraButtonSize.Small,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CustomFoodsManagerSheet(
    customFoods: ImmutableList<FoodItem>,
    onDismiss: () -> Unit,
    onUpdateCustomFood: (Long, CustomFoodDraft) -> String?,
    onDeleteCustomFood: (Long) -> Unit,
) {
    val colors = NutraTheme.colors
    var editingFood by remember { mutableStateOf<FoodItem?>(null) }
    var deletingFood by remember { mutableStateOf<FoodItem?>(null) }

    NutraModalSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 580.dp)
                .padding(bottom = 16.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = NutraTheme.spacing.screen),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "Özel besinlerim",
                    style = NutraTheme.typography.titleMedium,
                    color = colors.textPrimary,
                )
                Text(
                    text = "Oluşturduğun besinleri düzenleyebilir veya silebilirsin.",
                    style = NutraTheme.typography.caption,
                    color = colors.textSecondary,
                )
            }
            Spacer(Modifier.height(12.dp))

            if (customFoods.isEmpty()) {
                NutraEmptyState(
                    icon = NutraIcons.Restaurant,
                    title = "Henüz özel besin yok",
                    message = "Besin ekleme ekranındaki + butonundan kendi tariflerini veya paketli ürünlerini ekleyebilirsin.",
                )
            } else {
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = NutraTheme.spacing.screen),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    customFoods.forEach { food ->
                        val cal = food.caloriesForGrams(food.defaultUnitGrams)
                        NutraCard(
                            color = colors.surfaceMuted,
                            shape = NutraTheme.shapes.md,
                            contentPadding = PaddingValues(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = food.name,
                                        style = NutraTheme.typography.titleSmall,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${food.defaultUnitLabel} (${food.defaultUnitGrams.roundToInt()} ${food.displayUnitSuffix}) · ${NutraFormatters.formatInt(cal)} kcal",
                                        style = NutraTheme.typography.caption,
                                        color = colors.textSecondary,
                                    )
                                }
                                NutraIconButton(
                                    icon = Icons.Rounded.Edit,
                                    contentDescription = "${food.name} düzenle",
                                    onClick = { editingFood = food },
                                    size = 40.dp,
                                    iconSize = 18.dp,
                                    containerColor = colors.surface,
                                )
                                NutraIconButton(
                                    icon = Icons.Rounded.Delete,
                                    contentDescription = "${food.name} sil",
                                    onClick = { deletingFood = food },
                                    size = 40.dp,
                                    iconSize = 18.dp,
                                    containerColor = colors.surface,
                                    contentColor = colors.dangerText,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }

    editingFood?.let { food ->
        EditCustomFoodSheet(
            food = food,
            onDismiss = { editingFood = null },
            onSave = { draft ->
                val error = onUpdateCustomFood(food.id, draft)
                if (error == null) editingFood = null
                error
            },
        )
    }

    deletingFood?.let { food ->
        NutraDialog(
            onDismissRequest = { deletingFood = null },
            title = "${food.name} silinsin mi?",
            message = "Geçmiş öğün kayıtlarındaki değerler korunur; yalnızca özel besin listeden kaldırılır.",
            confirmText = "Sil",
            onConfirm = {
                onDeleteCustomFood(food.id)
                deletingFood = null
            },
            dismissText = "Vazgeç",
            onDismiss = { deletingFood = null },
            destructive = true,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditCustomFoodSheet(
    food: FoodItem,
    onDismiss: () -> Unit,
    onSave: (CustomFoodDraft) -> String?,
) {
    val colors = NutraTheme.colors
    var draft by remember(food.id) {
        val g = food.defaultUnitGrams.takeIf { it > 0f } ?: 100f
        fun microPerServing(per100: Float?): String =
            per100?.let { NutraFormatters.formatEditableNumber((it * g) / 100f, maxDecimals = 2) }.orEmpty()
        mutableStateOf(
            CustomFoodDraft(
                name = food.name,
                unitLabel = food.defaultUnitLabel,
                unitGrams = NutraFormatters.formatEditableNumber(g, maxDecimals = 1),
                baseUnit = ServingUnitLabels.normalizedBaseUnit(food.baseUnit),
                calories = food.caloriesForGrams(g).toString(),
                protein = NutraFormatters.formatEditableNumber(food.proteinForGrams(g), maxDecimals = 1),
                carbs = NutraFormatters.formatEditableNumber(food.carbsForGrams(g), maxDecimals = 1),
                fat = NutraFormatters.formatEditableNumber(food.fatForGrams(g), maxDecimals = 1),
                fiber = microPerServing(food.fiberPer100g),
                sodiumMg = microPerServing(food.sodiumMgPer100g),
                calciumMg = microPerServing(food.calciumMgPer100g),
                potassiumMg = microPerServing(food.potassiumMgPer100g),
                ironMg = microPerServing(food.ironMgPer100g),
                vitaminCMg = microPerServing(food.vitaminCMgPer100g),
                magnesiumMg = microPerServing(food.magnesiumMgPer100g),
                zincMg = microPerServing(food.zincMgPer100g),
                vitaminB12Mcg = microPerServing(food.vitaminB12McgPer100g),
            ),
        )
    }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    NutraModalSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 600.dp)
                .imePadding(),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = NutraTheme.spacing.screen),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Özel besini düzenle",
                    style = NutraTheme.typography.titleMedium,
                    color = colors.textPrimary,
                )
                NutraTextField(
                    value = draft.name,
                    onValueChange = { draft = draft.copy(name = it); errorMessage = null },
                    label = "Besin adı",
                )
                NutraSegmentedControl(
                    items = remember { persistentListOf("g", "ml") },
                    selectedItem = ServingUnitLabels.normalizedBaseUnit(draft.baseUnit),
                    onItemSelected = { draft = draft.copy(baseUnit = it) },
                    labelProvider = { if (it == "ml") "Sıvı (ml)" else "Katı (g)" },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NutraTextField(
                        value = draft.unitLabel,
                        onValueChange = { draft = draft.copy(unitLabel = it) },
                        label = "Porsiyon adı",
                        compact = true,
                        modifier = Modifier.weight(1.2f),
                    )
                    NutraTextField(
                        value = draft.unitGrams,
                        onValueChange = {
                            draft = draft.copy(unitGrams = NutraFormatters.sanitizeNumericInput(it, allowDecimal = true))
                            errorMessage = null
                        },
                        label = "Miktar",
                        suffix = ServingUnitLabels.normalizedBaseUnit(draft.baseUnit),
                        compact = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(0.8f),
                    )
                }
                NutraTextField(
                    value = draft.calories,
                    onValueChange = {
                        draft = draft.copy(calories = NutraFormatters.sanitizeNumericInput(it, allowDecimal = false))
                        errorMessage = null
                    },
                    label = "Kalori (1 porsiyon)",
                    suffix = "kcal",
                    compact = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NutraTextField(
                        value = draft.protein,
                        onValueChange = { draft = draft.copy(protein = NutraFormatters.sanitizeNumericInput(it, allowDecimal = true)) },
                        label = "Protein",
                        suffix = "g",
                        compact = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f),
                    )
                    NutraTextField(
                        value = draft.carbs,
                        onValueChange = { draft = draft.copy(carbs = NutraFormatters.sanitizeNumericInput(it, allowDecimal = true)) },
                        label = "Karb.",
                        suffix = "g",
                        compact = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f),
                    )
                    NutraTextField(
                        value = draft.fat,
                        onValueChange = { draft = draft.copy(fat = NutraFormatters.sanitizeNumericInput(it, allowDecimal = true)) },
                        label = "Yağ",
                        suffix = "g",
                        compact = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f),
                    )
                }
                OptionalMicronutrientsSection(
                    draft = draft,
                    onDraftChange = { draft = it },
                )
                if (errorMessage != null) {
                    Text(
                        text = errorMessage.orEmpty(),
                        style = NutraTheme.typography.caption,
                        color = colors.dangerText,
                    )
                }
                Spacer(Modifier.height(8.dp))
            }
            NutraDivider()
            NutraBottomActionBar(includeNavigationInsets = true) {
                NutraButton(
                    text = "Değişiklikleri kaydet",
                    onClick = { errorMessage = onSave(draft) },
                    style = NutraButtonStyle.Primary,
                    size = NutraButtonSize.Medium,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
