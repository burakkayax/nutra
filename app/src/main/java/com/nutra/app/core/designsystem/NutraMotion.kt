package com.nutra.app.core.designsystem

import androidx.compose.animation.core.spring

/**
 * Shared spring motion specs across interactive pills, cards, and navigation bars
 * so tactile press feedback feels consistent across every screen.
 */
object NutraMotion {
    val PressScaleSpring = spring<Float>(dampingRatio = 0.78f, stiffness = 700f)
    val NavPillSpring = spring<Float>(dampingRatio = 0.85f, stiffness = 420f)
    val NavIconScaleSpring = spring<Float>(dampingRatio = 0.72f, stiffness = 500f)
}
