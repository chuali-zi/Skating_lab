package com.skatingcoach.android.ui

import android.animation.ValueAnimator
import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.skatingcoach.android.R
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay

/**
 * Cached night-rink layers: only the isolated graphics transforms move.
 * Quiet intervals between drifts keep accessibility and input responsive and
 * avoid spending every frame on decorative redraws.
 */
@Composable
internal fun BoxScope.BaikalWorkspaceBackdrop() {
    val phase = remember { Animatable(0f) }
    val animate = ValueAnimator.areAnimatorsEnabled()
    LaunchedEffect(animate) {
        phase.snapTo(0f)
        if (animate) {
            var step = 0
            while (true) {
                delay(2400)
                step += 1
                phase.animateTo(step * (Math.PI / 2).toFloat(), tween(1600, easing = FastOutSlowInEasing))
                if (step == 4) {
                    step = 0
                    // Zero and 2π render exactly the same visual position.
                    phase.snapTo(0f)
                }
            }
        }
    }
    Box(Modifier.matchParentSize().clipToBounds().background(Color(0xFF071323))) {
        Image(
            painter = painterResource(R.drawable.baikal_winter_frost),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alpha = 0.37f,
            modifier = Modifier.matchParentSize(),
        )
        Box(Modifier.matchParentSize().background(
            Brush.verticalGradient(listOf(Color(0xE4071429), Color(0x95132642), Color(0xEE050E20)))
        ))
        Box(Modifier.matchParentSize().graphicsLayer {
            scaleX = 1.18f
            scaleY = 1.18f
            translationX = size.width * 0.075f * sin(phase.value)
            translationY = size.height * 0.055f * cos(phase.value)
        }.drawWithCache {
            val w = size.width
            val h = size.height
            val glow = Brush.radialGradient(
                colors = listOf(Color(0x6334D8C9), Color(0x2830A9E1), Color.Transparent),
                center = Offset(w * 0.25f, h * 0.60f),
                radius = w * 0.87f,
            )
            val trails = (0..3).map { i ->
                val gap = i * h * 0.023f
                Path().apply {
                    moveTo(-w * 0.15f, h * 0.86f + gap)
                    cubicTo(w * 0.17f, h * 0.47f + gap,
                        w * 0.61f, h * 0.95f + gap,
                        w * 1.13f, h * 0.51f + gap)
                }
            }
            onDrawBehind {
                drawRect(glow)
                trails.forEachIndexed { i, trail ->
                    drawPath(trail, Color(0xFF7DEDE7).copy(alpha = 0.065f + i * 0.012f),
                        style = Stroke(width = if (i == 1) 2.dp.toPx() else 0.7.dp.toPx(), cap = StrokeCap.Round))
                }
            }
        })
        Box(Modifier.matchParentSize().graphicsLayer {
            scaleX = 1.18f
            scaleY = 1.18f
            translationX = -size.width * 0.065f * sin(phase.value)
            translationY = size.height * 0.05f * cos(phase.value)
        }.drawWithCache {
            val w = size.width
            val h = size.height
            val glow = Brush.radialGradient(
                colors = listOf(Color(0x554A64DF), Color(0x1C5F62DF), Color.Transparent),
                center = Offset(w * 0.83f, h * 0.22f),
                radius = w * 0.76f,
            )
            val points = (0..17).map { i ->
                Offset(w * ((i * 0.173f + 0.12f) % 1f), h * ((i * 0.237f + 0.47f) % 1f))
            }
            onDrawBehind {
                drawRect(glow)
                points.forEachIndexed { i, center ->
                    drawCircle(Color(0xFF9DEFFF).copy(alpha = 0.13f),
                        radius = (if (i % 4 == 0) 1.5.dp else 0.65.dp).toPx(), center = center)
                }
            }
        })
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
