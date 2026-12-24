package com.nutra.app.feature.intelligence

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nutra.app.core.common.NutraFormatters
import com.nutra.app.core.designsystem.NutraBadge
import com.nutra.app.core.designsystem.NutraButton
import com.nutra.app.core.designsystem.NutraButtonSize
import com.nutra.app.core.designsystem.NutraButtonStyle
import com.nutra.app.core.designsystem.NutraCard
import com.nutra.app.core.designsystem.NutraDivider
import com.nutra.app.core.designsystem.NutraDot
import com.nutra.app.core.designsystem.NutraTheme
import com.nutra.app.domain.intelligence.HabitMaturity
import com.nutra.app.domain.intelligence.MealRecommendation
import com.nutra.app.domain.intelligence.RecommendedFoodPortion
import com.nutra.app.domain.model.MealType
import com.nutra.app.domain.model.ServingUnitLabels
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Compact, calm contextual card displayed on DashboardScreen linking to Nutra Intelligence.
 */
@Composable
fun DashboardIntelligenceCard(
    cardState: DashboardIntelligenceCardState,
    onOpenStudio: (MealType) -> Unit,
    modifier: Modifier = Modifier,
    onRequestMealPage: (MealType) -> Unit = {},
    onQuickLogRecommendation: ((MealRecommendation) -> Unit)? = null,
) {
    val pages = cardState.mealPages
    if (pages.isEmpty()) return
    val colors = NutraTheme.colors
    val defaultPageIndex = remember(cardState.defaultMealType, pages) {
        pages.indexOfFirst { it.mealType == cardState.defaultMealType }.coerceAtLeast(0)
    }
    val pagerState = rememberPagerState(initialPage = defaultPageIndex) { pages.size }

    val reducedMotion = NutraTheme.reducedMotion
    LaunchedEffect(cardState.defaultMealType, pages.size, reducedMotion) {
        val targetIdx = pages.indexOfFirst { it.mealType == cardState.defaultMealType }
        if (targetIdx >= 0 && targetIdx != pagerState.currentPage && !pagerState.isScrollInProgress) {
            if (reducedMotion) {
                pagerState.scrollToPage(targetIdx)
            } else {
                pagerState.animateScrollToPage(targetIdx)
            }
        }
    }

    val currentMealType = pages.getOrNull(pagerState.currentPage)?.mealType ?: cardState.defaultMealType
    LaunchedEffect(currentMealType) {
        onRequestMealPage(currentMealType)
    }
    val subtitleText = when (cardState.maturity) {
        HabitMaturity.NONE -> "Hedeflerine göre dengeli öğün önerileri"
        HabitMaturity.EARLY -> "Alışkanlıklarını öğrenmeye başladık"
        HabitMaturity.ESTABLISHED -> "Alışkanlıklarına göre kişiselleştirildi"
    }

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
                modifier = Modifier.weight(1f).padding(end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Önerilen öğünler",
                    style = NutraTheme.typography.titleSmall,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitleText,
                    style = NutraTheme.typography.caption,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (pages.size > 1) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    pages.indices.forEach { idx ->
                        val isSelected = idx == pagerState.currentPage
                        NutraDot(
                            color = if (isSelected) colors.accent else colors.controlBorder,
                            size = if (isSelected) 7.dp else 5.dp,
                        )
                    }
                }
            }
        }

        HorizontalPager(
            state = pagerState,
            pageSpacing = 10.dp,
            verticalAlignment = Alignment.Top,
            modifier = Modifier.fillMaxWidth(),
        ) { pageIndex ->
            val page = pages[pageIndex]
            val topRec = page.topRecommendation
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(NutraTheme.shapes.md)
                    .background(colors.surfaceMuted)
                    .clickable { onOpenStudio(page.mealType) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = page.mealType.title,
                        style = NutraTheme.typography.labelSmall,
                        color = colors.onAccentSoft,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (topRec != null) {
                                "${NutraFormatters.formatInt(topRec.totalCalories)} kcal · ${NutraFormatters.formatInt(topRec.totalProtein.roundToInt())} g P"
                            } else {
                                "~${NutraFormatters.formatInt(page.targetCalories)} kcal hedef"
                            },
                            style = NutraTheme.typography.caption,
                            color = colors.textSecondary,
                            maxLines = 1,
                        )
                        if (topRec != null) {
                            NutraBadge(
                                text = "%${topRec.fitScore}",
                                color = colors.onAccentSoft,
                                container = colors.accentSoft,
                            )
                        }
                    }
                }

                NutraDivider()

                if (topRec != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        topRec.items.forEach { portion ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = portion.food.name,
                                    style = NutraTheme.typography.body,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                                )
                                Text(
                                    text = formatDashboardPortionQuantity(portion),
                                    style = NutraTheme.typography.caption,
                                    color = colors.textSecondary,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                } else {
                    Text(
                        text = "${page.mealType.title} önerisi hazırlanıyor…",
                        style = NutraTheme.typography.caption,
                        color = colors.textTertiary,
                        maxLines = 1,
                    )
                }
            }
        }

        val currentTopRec = pages.getOrNull(pagerState.currentPage)?.topRecommendation
        if (currentTopRec != null && onQuickLogRecommendation != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NutraButton(
                    text = "Ekle",
                    onClick = { onQuickLogRecommendation(currentTopRec) },
                    style = NutraButtonStyle.Primary,
                    size = NutraButtonSize.Small,
                    leadingIcon = Icons.Rounded.Add,
                    hapticFeedback = HapticFeedbackType.Confirm,
                    modifier = Modifier.weight(0.45f),
                )
                NutraButton(
                    text = "Önerileri gör",
                    onClick = { onOpenStudio(currentMealType) },
                    style = NutraButtonStyle.Secondary,
                    size = NutraButtonSize.Small,
                    trailingIcon = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    modifier = Modifier.weight(0.55f),
                )
            }
        } else {
            NutraButton(
                text = "Önerileri gör",
                onClick = { onOpenStudio(currentMealType) },
                style = NutraButtonStyle.Secondary,
                size = NutraButtonSize.Small,
                trailingIcon = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private fun formatDashboardPortionQuantity(portion: RecommendedFoodPortion): String {
    val suffix = portion.food.displayUnitSuffix
    val cleanLabel = portion.unitLabel.trim()
    val grams = portion.totalGrams.roundToInt()
    return when {
        ServingUnitLabels.isRawUnitLabel(cleanLabel) -> "$grams $suffix"
        abs(portion.multiplier - 1f) < 0.01f && cleanLabel.startsWith("1 ") ->
            "$cleanLabel ($grams $suffix)"
        cleanLabel.startsWith("1 ") ->
            "${NutraFormatters.formatMultiplier(portion.multiplier)} ${cleanLabel.removePrefix("1 ")} ($grams $suffix)"
        else ->
            "${NutraFormatters.formatMultiplier(portion.multiplier)}x $cleanLabel ($grams $suffix)"
    }
}
