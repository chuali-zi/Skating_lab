package com.skatingcoach.android.ui

import android.animation.ValueAnimator
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.skatingcoach.android.R
import kotlin.math.cos
import kotlin.math.sin

/**
 * A low-contrast night rink: the existing winter texture under a procedural aurora
 * and slow, continuous blade trails. No content, touch target or accessibility
 * node is animated; phase is read only in the drawing pass.
 */
@Composable
internal fun BoxScope.BaikalWorkspaceBackdrop() {
    val phase = if (ValueAnimator.areAnimatorsEnabled()) {
        rememberInfiniteTransition(label = "Aurora rink").animateFloat(
            initialValue = 0f, targetValue = (2 * Math.PI).toFloat(),
            animationSpec = infiniteRepeatable(tween(16000, easing = LinearEasing)),
            label = "Slow ice light",
        )
    } else remember { mutableFloatStateOf(0f) }
    Box(Modifier.matchParentSize().background(Color(0xFF071323))) {
        Image(
            painter = painterResource(R.drawable.baikal_winter_frost),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alpha = 0.37f,
            modifier = Modifier.matchParentSize(),
        )
        Canvas(Modifier.matchParentSize()) {
            val t = phase.value
            val w = size.width
            val h = size.height
            val a = sin(t)
            val b = cos(t)
            drawRect(Brush.verticalGradient(listOf(Color(0xE4071429), Color(0x95132642), Color(0xEE050E20))))
            drawRect(Brush.radialGradient(
                colors = listOf(Color(0x6334D8C9), Color(0x2830A9E1), Color.Transparent),
                center = Offset(w * (0.25f + 0.15f * a), h * (0.60f + 0.10f * b)),
                radius = w * 0.87f,
            ))
            drawRect(Brush.radialGradient(
                colors = listOf(Color(0x554A64DF), Color(0x1C5F62DF), Color.Transparent),
                center = Offset(w * (0.83f - 0.12f * a), h * (0.22f + 0.07f * b)),
                radius = w * 0.76f,
            ))
            // Fine paired arcs inspired by skate traces (not a trajectory or a score).
            for (i in 0..3) {
                val gap = i * h * 0.023f
                val trail = Path().apply {
                    moveTo(-w * 0.15f, h * 0.86f + gap)
                    cubicTo(w * 0.17f, h * (0.47f + 0.022f * a) + gap,
                        w * 0.61f, h * (0.95f + 0.018f * b) + gap,
                        w * 1.13f, h * 0.51f + gap)
                }
                drawPath(trail, Color(0xFF7DEDE7).copy(alpha = 0.065f + i * 0.012f),
                    style = Stroke(width = if (i == 1) 2.dp.toPx() else 0.7.dp.toPx(), cap = StrokeCap.Round))
            }
            for (i in 0..17) {
                val x = w * ((i * 0.173f + 0.12f) % 1f)
                val y = h * ((i * 0.237f + 0.47f) % 1f) + h * 0.012f * sin(t + i)
                drawCircle(Color(0xFF9DEFFF).copy(alpha = 0.10f + 0.04f * cos(t + i)),
                    radius = (if (i % 4 == 0) 1.5.dp else 0.65.dp).toPx(), center = Offset(x, y))
            }
        }
    }
}

@Composable
internal fun BaikalGlassCard(
    containerColor: Color,
    borderColor: Color,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(19.dp))) {
        Image(
            painter = painterResource(R.drawable.baikal_winter),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.matchParentSize(),
        )
        Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
            listOf(Color(0xFF10233E), Color(0xC71A4760), Color(0xD2192E55))
        )))
        SkatingCard(
            containerColor = containerColor.copy(alpha = 0.84f),
            borderColor = borderColor,
            cornerRadius = 19.dp,
            onClick = onClick,
            content = content,
        )
    }
}
