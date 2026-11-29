package com.nutra.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nutra.app.core.designsystem.NutraIcons
import com.nutra.app.core.designsystem.NutraMotion
import com.nutra.app.core.designsystem.NutraTheme
import com.nutra.app.core.designsystem.rememberHoldHighlightAlpha
import kotlinx.coroutines.delay

enum class PrimaryDestination(val title: String) {
    DASHBOARD("Bugün"),
    ANALYTICS("İlerleme"),
    PROFILE("Profil");

    @Composable
    fun iconVector(selected: Boolean): ImageVector = when (this) {
        DASHBOARD -> if (selected) Icons.Rounded.Home else Icons.Outlined.Home
        ANALYTICS -> if (selected) NutraIcons.InsightsRounded else NutraIcons.InsightsOutlined
        PROFILE -> if (selected) Icons.Rounded.Person else Icons.Outlined.Person
    }
}

private class TabLifecycleOwner : LifecycleOwner {
    val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry
}

/**
 * Keeps visited tab UI state warm off-screen while pausing its Lifecycle to CREATED (stopping
 * collectAsStateWithLifecycle subscriptions & background recompositions) and skipping measure/layout,
 * focus, pointer input, and accessibility when hidden. When [isRevealedInBackground] is true (during
 * predictive back gestures or overlay transitions), the tab renders immediately behind the active surface.
 */
@Composable
internal fun TabSlotBox(
    isSelected: Boolean,
    modifier: Modifier = Modifier,
    isRevealedInBackground: Boolean = false,
    instantTransition: Boolean = false,
    zIndexOverride: Float? = null,
    content: @Composable () -> Unit,
) {
    val parentLifecycleOwner = LocalLifecycleOwner.current
    val isVisible = isSelected || isRevealedInBackground
    var allowHiddenCollection by remember { mutableStateOf(!isVisible) }
    LaunchedEffect(isVisible) {
        if (isVisible) {
            allowHiddenCollection = false
        } else {
            allowHiddenCollection = true
            delay(320L)
            allowHiddenCollection = false
        }
    }

    val desiredMaxState = when {
        isSelected -> Lifecycle.State.RESUMED
        isRevealedInBackground || allowHiddenCollection -> Lifecycle.State.STARTED
        else -> Lifecycle.State.CREATED
    }
    val tabLifecycleOwner = remember(parentLifecycleOwner) {
        TabLifecycleOwner().apply {
            val parentState = parentLifecycleOwner.lifecycle.currentState
            val initial = if (parentState.isAtLeast(desiredMaxState)) desiredMaxState else parentState
            if (initial != Lifecycle.State.INITIALIZED) {
                registry.currentState = initial
            }
        }
    }
    val latestIsSelected = rememberUpdatedState(isSelected)
    val latestIsRevealed = rememberUpdatedState(isRevealedInBackground)
    val latestDesiredMaxState = rememberUpdatedState(desiredMaxState)

    fun syncTabLifecycle(parentState: Lifecycle.State, maxState: Lifecycle.State) {
        val current = tabLifecycleOwner.registry.currentState
        if (current == Lifecycle.State.DESTROYED) return
        val target = if (parentState.isAtLeast(maxState)) maxState else parentState
        if (target == Lifecycle.State.INITIALIZED || current == target) return
        if (current == Lifecycle.State.INITIALIZED && target == Lifecycle.State.DESTROYED) return
        tabLifecycleOwner.registry.currentState = target
    }

    DisposableEffect(parentLifecycleOwner) {
        val observer = LifecycleEventObserver { source, _ ->
            syncTabLifecycle(source.lifecycle.currentState, latestDesiredMaxState.value)
        }
        syncTabLifecycle(parentLifecycleOwner.lifecycle.currentState, latestDesiredMaxState.value)
        parentLifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            parentLifecycleOwner.lifecycle.removeObserver(observer)
            if (tabLifecycleOwner.registry.currentState.isAtLeast(Lifecycle.State.CREATED)) {
                tabLifecycleOwner.registry.currentState = Lifecycle.State.DESTROYED
            }
        }
    }

    SideEffect {
        syncTabLifecycle(parentLifecycleOwner.lifecycle.currentState, desiredMaxState)
    }

    val alphaAnim = remember { Animatable(if (isVisible) 1f else 0f) }
    LaunchedEffect(isSelected, isRevealedInBackground, instantTransition) {
        val target = if (isSelected || isRevealedInBackground) 1f else 0f
        if (isRevealedInBackground || instantTransition) {
            alphaAnim.snapTo(target)
        } else if (alphaAnim.value != target) {
            alphaAnim.animateTo(target, tween(durationMillis = 150))
        }
    }

    val shouldLayoutState = remember {
        derivedStateOf { latestIsSelected.value || latestIsRevealed.value || alphaAnim.value > 0.01f }
    }

    val effectiveZIndex = zIndexOverride ?: if (isSelected) 1f else 0f

    val baseModifier = Modifier
        .fillMaxSize()
        .zIndex(effectiveZIndex)
        .focusProperties { canFocus = isSelected }
        .then(modifier)
        .graphicsLayer {
            alpha = if (latestIsRevealed.value) 1f else alphaAnim.value
        }
        .layout { measurable, constraints ->
            if (!shouldLayoutState.value) {
                layout(0, 0) {}
            } else {
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) {
                    placeable.place(0, 0)
                }
            }
        }
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (!latestIsSelected.value) {
                        event.changes.forEach { it.consume() }
                    }
                }
            }
        }

    CompositionLocalProvider(LocalLifecycleOwner provides tabLifecycleOwner) {
        Box(
            modifier = if (isSelected) {
                baseModifier
            } else {
                baseModifier.clearAndSetSemantics {}
            },
        ) {
            content()
        }
    }
}

/**
 * Centered floating pill bottom bar over a soft vertical fade scrim with a sliding active pill indicator.
 */
@Composable
internal fun NutraBottomBar(
    selectedTab: PrimaryDestination,
    onSelectTab: (PrimaryDestination) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = NutraTheme.colors
    val typography = NutraTheme.typography
    val layoutDirection = LocalLayoutDirection.current
    val shadowElevation = if (colors.isDark) 0.dp else 2.dp
    val shadowTint = colors.ink.copy(alpha = 0.28f)
    val borderStroke = remember(colors.isDark, colors.segmentThumb, colors.divider) {
        if (colors.isDark) {
            BorderStroke(1.dp, colors.segmentThumb.copy(alpha = 0.65f))
        } else {
            BorderStroke(1.dp, colors.divider.copy(alpha = 0.85f))
        }
    }
    val scrimBrush = remember(colors.background) {
        Brush.verticalGradient(
            0f to Color.Transparent,
            0.38f to colors.background.copy(alpha = 0.35f),
            0.75f to colors.background.copy(alpha = 0.82f),
            1f to colors.background.copy(alpha = 0.96f),
        )
    }
    val labelStyle = remember(typography.overline, typography.caption) {
        typography.overline.copy(letterSpacing = typography.caption.letterSpacing)
    }
    val activePillColor = if (colors.isDark) colors.segmentThumb.copy(alpha = 0.65f) else colors.surfaceMuted
    val holdHighlightBase = colors.ink.copy(alpha = if (colors.isDark) 0.12f else 0.07f)
    val reducedMotion = NutraTheme.reducedMotion
    val animatedIndexState = animateFloatAsState(
        targetValue = selectedTab.ordinal.toFloat(),
        animationSpec = if (reducedMotion) snap() else NutraMotion.NavPillSpring,
        label = "navPillIndex",
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(scrimBrush)
            .navigationBarsPadding()
            .padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        val pillShape = NutraTheme.shapes.pill
        Surface(
            modifier = Modifier
                .widthIn(max = 328.dp)
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .graphicsLayer {
                    if (shadowElevation > 0.dp) {
                        this.shadowElevation = shadowElevation.toPx()
                        this.shape = pillShape
                        this.ambientShadowColor = shadowTint
                        this.spotShadowColor = shadowTint
                    }
                },
            shape = pillShape,
            color = if (colors.isDark) colors.surfaceElevated else colors.surface,
            shadowElevation = 0.dp,
            border = borderStroke,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .padding(horizontal = 6.dp, vertical = 6.dp)
                    .drawBehind {
                        val count = PrimaryDestination.entries.size
                        val slotWidth = size.width / count.toFloat()
                        val visualIndex = if (layoutDirection == LayoutDirection.Rtl) {
                            (count - 1) - animatedIndexState.value
                        } else {
                            animatedIndexState.value
                        }
                        val corner = CornerRadius(size.height / 2f, size.height / 2f)
                        drawRoundRect(
                            color = activePillColor,
                            topLeft = Offset(visualIndex * slotWidth, 0f),
                            size = Size(slotWidth, size.height),
                            cornerRadius = corner,
                        )
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PrimaryDestination.entries.forEach { dest ->
                    NutraBottomBarItem(
                        destination = dest,
                        selected = dest == selectedTab,
                        selectedColor = colors.textPrimary,
                        unselectedColor = colors.textTertiary,
                        holdHighlightBase = holdHighlightBase,
                        labelStyle = labelStyle,
                        onSelect = onSelectTab,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun NutraBottomBarItem(
    destination: PrimaryDestination,
    selected: Boolean,
    selectedColor: Color,
    unselectedColor: Color,
    holdHighlightBase: Color,
    labelStyle: TextStyle,
    onSelect: (PrimaryDestination) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val holdAlphaState = rememberHoldHighlightAlpha(
        interactionSource = interactionSource,
        label = "navHoldAlpha",
    )
    val reducedMotion = NutraTheme.reducedMotion
    val tint by animateColorAsState(
        targetValue = if (selected) selectedColor else unselectedColor,
        animationSpec = if (reducedMotion) snap() else tween(180),
        label = "navTint",
    )
    val iconScaleState = animateFloatAsState(
        targetValue = if (selected && !reducedMotion) 1.06f else 1f,
        animationSpec = if (reducedMotion) snap() else NutraMotion.NavIconScaleSpring,
        label = "navIconScale",
    )
    Column(
        modifier = modifier
            .fillMaxHeight()
            .heightIn(min = 52.dp)
            .clip(NutraTheme.shapes.pill)
            .drawBehind {
                val a = holdAlphaState.value
                if (a > 0.005f) {
                    drawRect(holdHighlightBase.copy(alpha = holdHighlightBase.alpha * a))
                }
            }
            .selectable(
                selected = selected,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Tab,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onSelect(destination)
            }
            .padding(vertical = 6.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = destination.iconVector(selected),
            contentDescription = null,
            tint = tint,
            modifier = Modifier
                .size(22.dp)
                .graphicsLayer {
                    val s = iconScaleState.value
                    scaleX = s
                    scaleY = s
                },
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = destination.title,
            style = labelStyle,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
