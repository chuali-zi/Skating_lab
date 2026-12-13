package com.skatingcoach.android.ui

import android.app.ActivityManager
import android.app.UiModeManager
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skatingcoach.android.R
import com.skatingcoach.android.data.LocalDraft

internal fun CoachUiState.showWelcome(): Boolean =
    accountScope == GUEST_DRAFT && !connected && destination == Destination.PREPARE &&
        draft == LocalDraft() && localRecoveries.isEmpty() && recoveryBody == null

@Composable
internal fun solidRink(): Boolean {
    val context = LocalContext.current
    return context.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true ||
        (Build.VERSION.SDK_INT >= 34 && (context.getSystemService(UiModeManager::class.java)?.contrast ?: 0f) > 0f)
}

/** The inside and outside edges of a figure eight. Decorative, never a measured skating path. */
@Composable
internal fun BladeMark(modifier: Modifier, ink: Color = MaterialTheme.colorScheme.primary) {
    val edge = SkatingThemeTokens.colors.iceAccent
    Canvas(modifier) {
        val scale = minOf(size.width / 44, size.height / 40)
        withTransform({ scale(scale, scale, Offset.Zero) }) {
            val stroke = Stroke(2.8f, cap = StrokeCap.Round)
            drawPath(Path().apply {
                moveTo(4f, 30f)
                cubicTo(3f, 16f, 33f, 1f, 39f, 5f)
                cubicTo(44f, 10f, 24f, 23f, 11f, 19f)
                cubicTo(1f, 16f, 17f, 12f, 25f, 20f)
                cubicTo(39f, 34f, 8f, 39f, 4f, 30f)
            }, ink, style = stroke)
            drawPath(Path().apply {
                moveTo(10f, 38f)
                cubicTo(18f, 40f, 32f, 36f, 38f, 28f)
            }, edge, style = Stroke(1.8f, cap = StrokeCap.Round))
            drawCircle(edge, 2.4f, Offset(40f, 24f))
        }
    }
}

/** No remote loading. A curved cut keeps all copy off bright ice. */
@Composable
internal fun IcePanorama(modifier: Modifier, paper: Color, solid: Boolean = solidRink()) {
    Box(modifier.background(Rink.board)) {
        if (solid) {
            SpiralArt(Modifier.fillMaxSize().padding(bottom = 20.dp, top = 6.dp))
        } else {
            Image(painterResource(R.drawable.baikal_winter), null, Modifier.matchParentSize(),
                contentScale = ContentScale.Crop, alignment = Alignment.Center)
            Box(Modifier.matchParentSize().background(Color(0x14005574)))
        }
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            val sheet = Path().apply {
                moveTo(0f, h * .93f)
                cubicTo(w * .47f, h * 1.02f, w * .80f, h * .84f, w, h * .77f)
                lineTo(w, h)
                lineTo(0f, h)
                close()
            }
            drawPath(sheet, paper)
            if (!solid) {
                val line = Path().apply {
                    moveTo(0f, h * .77f)
                    cubicTo(.15f*w, .65f*h, .66f*w, .62f*h, .60f*w, .77f*h)
                    cubicTo(.55f*w, .91f*h, .14f*w, .93f*h, .28f*w, .79f*h)
                    cubicTo(.42f*w, .64f*h, .78f*w, .71f*h, w, .56f*h)
                }
                drawPath(line, Color(0x82075C80), style = Stroke(1.dp.toPx()))
                val secondEdge = 3.dp.toPx()
                withTransform({ translate(0f, secondEdge) }) {
                    drawPath(line, Color(0xE6FFFFFF), style = Stroke(1.3.dp.toPx()))
                }
            }
        }
    }
}

@Composable
internal fun WelcomePage(onConnect: () -> Unit, onOffline: () -> Unit, enabled: Boolean) {
    val paper = MaterialTheme.colorScheme.surface
    BoxWithConstraints(Modifier.fillMaxSize().background(paper)) {
        val height = maxHeight
        // Let the rink give up space before either action goes below the fold.
        val largeType = LocalDensity.current.fontScale > 1.15f
        val compact = height < 630.dp
        val pictureShare = when {
            compact && largeType -> .29f
            compact || largeType -> .37f
            else -> .46f
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = height)) {
            Row(Modifier.padding(horizontal = 23.dp).heightIn(min = if (compact) 54.dp else 64.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BladeMark(Modifier.size(32.dp))
                Text("花滑编排台", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            }
            IcePanorama(Modifier.fillMaxWidth().height((height * pictureShare).coerceIn(135.dp, 410.dp)), paper)
            Column(Modifier.padding(horizontal = 25.dp)) {
                Text("从第一跳开始", Modifier.semantics { heading() },
                    style = MaterialTheme.typography.displaySmall.copy(fontSize = 31.sp, lineHeight = 42.sp))
                Spacer(Modifier.height(9.dp))
                Text("让起跳对准乐句。\n连跳没接上，试试在哪一跳补回来。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
            }
            Spacer(Modifier.weight(1f))
            Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 22.dp, bottom = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Button(onClick = onConnect, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    shape = RoundedCornerShape(16.dp), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp)) {
                    Text("登录并开始", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.size(21.dp))
                }
                Spacer(Modifier.height(5.dp))
                TextButton(onClick = onOffline, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Outlined.Edit, null, Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("离线编辑", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

/** Static, blurred winter photo behind the ink; no live blur or redraw while dragging. */
@Composable
internal fun ProgramCover(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val solid = solidRink()
    val large = LocalDensity.current.fontScale > 1.15f
    val fraction = when { solid -> 1f; large -> .72f; else -> .60f }
    Box(modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Rink.board)) {
        if (!solid) {
            Box(Modifier.matchParentSize(), contentAlignment = Alignment.CenterEnd) {
                Image(painterResource(R.drawable.baikal_winter_frost), null, Modifier.matchParentSize(),
                    contentScale = ContentScale.Crop)
                Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                    0f to Rink.board.copy(alpha = .92f),
                    fraction to Rink.board.copy(alpha = .78f),
                    1f to Rink.board.copy(alpha = .28f)
                )))
                Image(painterResource(R.drawable.baikal_winter), null,
                    Modifier.fillMaxHeight().fillMaxWidth(1.08f - fraction),
                    contentScale = ContentScale.Crop, alignment = Alignment.Center)
                Canvas(Modifier.matchParentSize()) {
                    val w = size.width
                    val h = size.height
                    val cut = w * fraction
                    val edge = Path().apply {
                        moveTo(0f, 0f)
                        lineTo(cut + .12f * w, 0f)
                        cubicTo(cut + .02f * w, .24f * h, cut + .05f * w, .79f * h, cut, h)
                        lineTo(0f, h)
                        close()
                    }
                    drawPath(edge, Rink.board.copy(alpha = .34f))
                    val trace = Path().apply {
                        moveTo(cut - .10f * w, h)
                        cubicTo(cut + .065f * w, .90f*h, cut - .04f*w, .28f*h, cut + .19f*w, 0f)
                    }
                    drawPath(trace, Rink.ice.copy(.7f), style = Stroke(1.dp.toPx()))
                }
            }
        }
        androidx.compose.runtime.CompositionLocalProvider(LocalContentColor provides Rink.ink) {
            Column(Modifier.fillMaxWidth(fraction).padding(start = 16.dp, end = 12.dp), content = content)
        }
    }
}
