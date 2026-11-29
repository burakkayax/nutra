package com.nutra.app.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Shared chart stroke effects, Fritsch-Carlson monotone cubic spline path builder,
 * and unified legend item primitive shared across Analytics and Metabolism charts.
 */
object NutraChartPrimitives {
    val TargetDashEffect: PathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))
    val CursorDashEffect: PathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))

    fun buildMonotoneCubicPath(points: List<Offset>): Path = Path().apply {
        val n = points.size
        if (n == 0) return@apply
        moveTo(points[0].x, points[0].y)
        if (n == 1) return@apply
        if (n == 2) {
            lineTo(points[1].x, points[1].y)
            return@apply
        }

        val dx = FloatArray(n - 1)
        val slopes = FloatArray(n - 1)
        for (i in 0 until n - 1) {
            val step = points[i + 1].x - points[i].x
            dx[i] = step
            slopes[i] = if (step > 0.001f) (points[i + 1].y - points[i].y) / step else 0f
        }

        val m = FloatArray(n)
        m[0] = slopes[0]
        m[n - 1] = slopes[n - 2]
        for (i in 1 until n - 1) {
            m[i] = if (slopes[i - 1] * slopes[i] <= 0f) {
                0f
            } else {
                (slopes[i - 1] + slopes[i]) * 0.5f
            }
        }

        for (i in 0 until n - 1) {
            val d = slopes[i]
            if (abs(d) < 1e-6f) {
                m[i] = 0f
                m[i + 1] = 0f
            } else {
                val a = m[i] / d
                val b = m[i + 1] / d
                val mag = a * a + b * b
                if (mag > 9f) {
                    val tau = 3f / sqrt(mag)
                    m[i] = tau * a * d
                    m[i + 1] = tau * b * d
                }
            }
        }

        for (i in 0 until n - 1) {
            val h = dx[i] / 3f
            val p0 = points[i]
            val p1 = points[i + 1]
            cubicTo(
                p0.x + h,
                p0.y + m[i] * h,
                p1.x - h,
                p1.y - m[i + 1] * h,
                p1.x,
                p1.y,
            )
        }
    }
}

@Composable
fun NutraChartLegendItem(
    color: Color,
    text: String,
    isDashed: Boolean = false,
    isDot: Boolean = false,
    textColor: Color = NutraTheme.colors.textTertiary,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        when {
            isDot -> {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(color),
                )
            }
            isDashed -> {
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    Box(
                        modifier = Modifier
                            .width(5.dp)
                            .height(2.dp)
                            .clip(NutraTheme.shapes.pill)
                            .background(color),
                    )
                    Box(
                        modifier = Modifier
                            .width(5.dp)
                            .height(2.dp)
                            .clip(NutraTheme.shapes.pill)
                            .background(color),
                    )
                }
            }
            else -> {
                Box(
                    modifier = Modifier
                        .width(12.dp)
                        .height(2.5.dp)
                        .clip(NutraTheme.shapes.pill)
                        .background(color),
                )
            }
        }
        Text(
            text = text,
            style = NutraTheme.typography.caption,
            color = textColor,
        )
    }
}
