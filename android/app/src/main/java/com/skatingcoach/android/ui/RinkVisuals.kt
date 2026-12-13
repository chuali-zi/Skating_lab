package com.skatingcoach.android.ui

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape

// Competition boards keep the same ink and ice contrast under either system theme.
internal object Rink {
    val board = Color(0xFF0C3152)
    val inset = Color(0xFF144365)
    val ink = Color(0xFFF5FBFF)
    val secondary = Color(0xFFC0DBEE)
    val ice = Color(0xFF85E6FF)
    val mint = Color(0xFF81EBD0)
    val amber = Color(0xFFFFCD87)
    val rose = Color(0xFFFFB1C3)
}

@Composable
internal fun RinkBoard(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = Rink.board,
        contentColor = Rink.ink,
    ) { Box(content = content) }
}

/** A free-leg spiral and two blade edges. Decorative vector, never a measured track. */
@Composable
internal fun SpiralArt(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val unit = minOf(size.width / 200f, size.height / 120f)
        withTransform({
            translate((size.width - 200f * unit) / 2f, (size.height - 120f * unit) / 2f)
            scale(unit, unit, Offset.Zero)
        }) {
            fun fill(ink: Color, shape: Path.() -> Unit) = drawPath(Path().apply(shape), ink)
            fun edge(ink: Color, weight: Float, shape: Path.() -> Unit) =
                drawPath(Path().apply(shape), ink, style = Stroke(weight, cap = StrokeCap.Round))
            val frost = Rink.ice
            val light = Rink.ink
            val mid = Color(0xFF49C6F3)
            // The low ellipse crosses the contact point of the right blade.
            edge(mid.copy(alpha = .48f), 1.2f) {
                moveTo(17f, 82f)
                cubicTo(58f, 75f, 180f, 71f, 186f, 85f)
                cubicTo(195f, 107f, 20f, 123f, 8f, 106f)
                cubicTo(-2f, 91f, 73f, 91f, 115f, 105f)
            }
            edge(frost, 1.9f) {
                moveTo(32f, 115f)
                cubicTo(99f, 119f, 196f, 98f, 177f, 84f)
                cubicTo(167f, 76f, 95f, 81f, 52f, 90f)
            }
            edge(mid.copy(alpha = .55f), 1.2f) {
                moveTo(8f, 60f)
                cubicTo(34f, 69f, 120f, 75f, 184f, 42f)
            }
            // Back arm and free leg.
            fill(frost) {
                moveTo(132f, 34f)
                cubicTo(113f, 35f, 107f, 20f, 87f, 16f)
                lineTo(76f, 10f)
                quadraticTo(77f, 14f, 84f, 16f)
                lineTo(79f, 17f)
                quadraticTo(93f, 20f, 104f, 30f)
                quadraticTo(123f, 45f, 132f, 39f)
                close()
            }
            fill(light) {
                moveTo(102f, 48f)
                cubicTo(88f, 41f, 78f, 43f, 61f, 37f)
                cubicTo(55f, 33f, 33f, 31f, 24f, 27f)
                lineTo(25f, 32f)
                cubicTo(34f, 37f, 47f, 41f, 59f, 43f)
                cubicTo(80f, 50f, 88f, 56f, 99f, 56f)
                close()
            }
            fill(frost) {
                moveTo(28f, 27f); lineTo(16f, 22f); lineTo(13f, 24f)
                lineTo(17f, 35f); lineTo(22f, 31f); lineTo(27f, 34f); close()
            }
            edge(light, 1.8f) {
                moveTo(10f, 18f); quadraticTo(9f, 28f, 17f, 39f)
                moveTo(12f, 25f); lineTo(15f, 25f); moveTo(15f, 34f); lineTo(19f, 32f)
            }
            // Support leg, boot and blade.
            fill(light) {
                moveTo(95f, 53f)
                cubicTo(100f, 63f, 114f, 70f, 111f, 74f)
                cubicTo(106f, 79f, 103f, 92f, 99f, 96f)
                lineTo(105f, 97f)
                cubicTo(117f, 82f, 119f, 78f, 120f, 72f)
                quadraticTo(116f, 59f, 106f, 49f)
                close()
            }
            fill(frost) {
                moveTo(99f, 92f); lineTo(107f, 94f); lineTo(107f, 98f)
                quadraticTo(110f, 100f, 118f, 100f)
                lineTo(119f, 102f); lineTo(97f, 104f); close()
            }
            edge(light, 1.8f) {
                moveTo(94f, 107f); quadraticTo(116f, 106f, 122f, 102f)
                moveTo(101f, 103f); lineTo(101f, 106f); moveTo(113f, 102f); lineTo(113f, 104f)
            }
            // Leotard, flowing hem and reaching hand.
            fill(mid) {
                moveTo(92f, 43f)
                cubicTo(104f, 45f, 113f, 35f, 126f, 32f)
                lineTo(136f, 38f)
                cubicTo(136f, 46f, 119f, 45f, 110f, 55f)
                quadraticTo(93f, 69f, 65f, 56f)
                quadraticTo(82f, 56f, 92f, 43f)
                close()
            }
            fill(frost) {
                moveTo(75f, 53f)
                cubicTo(95f, 46f, 100f, 44f, 114f, 39f)
                quadraticTo(95f, 55f, 75f, 53f)
                moveTo(121f, 34f)
                quadraticTo(130f, 37f, 139f, 29f)
                lineTo(143f, 31f); lineTo(135f, 39f); close()
            }
            fill(light) {
                moveTo(127f, 36f)
                cubicTo(148f, 34f, 162f, 25f, 180f, 15f)
                lineTo(192f, 10f); lineTo(186f, 15f); lineTo(190f, 15f)
                cubicTo(168f, 22f, 159f, 40f, 131f, 41f)
                close()
            }
            drawCircle(light, 7.6f, Offset(143f, 23.5f))
            drawCircle(frost, 4f, Offset(135.5f, 18f))
            edge(mid, 1.4f) {
                moveTo(135f, 26f); quadraticTo(140f, 24f, 142f, 16f)
            }
        }
    }
}

/** Incoming page only. Outgoing editors never compose or launch another evaluation. */
@Composable
internal fun DestinationFrame(destination: Destination, content: @Composable () -> Unit) {
    var previous by remember { mutableIntStateOf(destination.ordinal) }
    val offset = remember { Animatable(0f) }
    LaunchedEffect(destination) {
        val direction = destination.ordinal.compareTo(previous)
        previous = destination.ordinal
        if (direction != 0 && ValueAnimator.areAnimatorsEnabled()) {
            offset.snapTo(direction * 16f)
            offset.animateTo(0f, tween(160))
        } else offset.snapTo(0f)
    }
    Box(
        Modifier.widthIn(max = 720.dp).fillMaxSize()
            .graphicsLayer { translationX = offset.value * density },
        contentAlignment = Alignment.TopCenter,
    ) { content() }
}
