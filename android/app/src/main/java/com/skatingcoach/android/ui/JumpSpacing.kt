package com.skatingcoach.android.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.dp
import java.math.BigDecimal

/** A rehearsal aid only. Missing, reversed or simultaneous starts never imply a positive gap. */
internal fun jumpSpacing(times: List<Double?>): String {
    val filled = times.map { it?.takeIf { t -> t.isFinite() && t >= 0.0 } }
    val missing = filled.count { it == null }
    if (missing > 0) return "还有 $missing 跳未定时"
    if (filled.size < 2) return "已标记 ${filled.size} 跳"
    val gaps = filled.filterNotNull().map(BigDecimal::valueOf).zipWithNext { a, b -> b - a }
    val reversed = gaps.indexOfFirst { it.signum() < 0 }
    if (reversed >= 0) return "第 ${reversed + 2} 跳早于上一跳"
    val shortest = gaps.minOrNull()!!
    if (shortest.signum() == 0) return "相邻两跳时间相同"
    val caption = if (gaps.size == 1) "两跳相隔" else "最短间隔"
    return "$caption ${shortest.stripTrailingZeros().toPlainString()} 秒"
}

/** The x coordinate alone measures time. A second line evokes a pair of blade edges. */
@Composable
internal fun JumpSpacing(
    clock: JumpClock,
    previewIndex: Int? = null,
    previewTime: Double? = null,
    onOpen: (() -> Unit)? = null,
) {
    val times = clock.rows.mapIndexed { index, row ->
        if (index == previewIndex) previewTime else row.plannedStartSeconds
    }
    val ext = SkatingThemeTokens.colors
    val ink = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val paper = MaterialTheme.colorScheme.background
    val shown = times.any { it != null && it.isFinite() && it >= 0 }
    Column(
        Modifier.fillMaxWidth().padding(top = 6.dp)
            .then(if (onOpen == null) Modifier else Modifier.clickable(onClickLabel = "打开逐跳调时", onClick = onOpen))
            .padding(horizontal = 10.dp, vertical = 10.dp),
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("起跳分布", style = MaterialTheme.typography.titleSmall, color = ink)
            Text(jumpSpacing(times), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall.merge(TabularNumStyle),
                color = if (previewIndex != null) ext.iceAccent else muted, textAlign = androidx.compose.ui.text.style.TextAlign.End)
            if (onOpen != null) Icon(Icons.Outlined.ChevronRight, null, Modifier.size(18.dp), tint = ext.iceAccent)
        }
        if (shown && clock.scale.isFinite() && clock.scale > 0) {
            Canvas(Modifier.fillMaxWidth().height(46.dp).padding(horizontal = 9.dp)) {
                fun point(fraction: Float) = Offset(size.width * fraction,
                    size.height * (.5f + .16f * kotlin.math.sin(fraction * 2f * Math.PI.toFloat())))
                val path = Path().apply {
                    moveTo(0f, point(0f).y)
                    for (i in 1..60) point(i / 60f).let { lineTo(it.x, it.y) }
                }
                drawPath(path, ext.iceAccent, style = Stroke(1.7.dp.toPx(), cap = StrokeCap.Round))
                val edgeGap = 4.dp.toPx()
                withTransform({ translate(0f, edgeGap) }) {
                    drawPath(path, ext.iceAccent.copy(.45f), style = Stroke(1.dp.toPx(), cap = StrokeCap.Round))
                }
                clock.half?.let { half ->
                    val mid = point((half.seconds / clock.scale).toFloat())
                    val h = Offset(0f, 12.dp.toPx())
                    drawLine(ext.amber, mid - h, mid + h, 2.dp.toPx(), StrokeCap.Round)
                }
                times.forEachIndexed { index, time ->
                    if (time == null || !time.isFinite() || time < 0) return@forEachIndexed
                    val at = point((time / clock.scale).toFloat())
                    val frozen = index < clock.frozen
                    val combo = clock.rows[index].jumps.size > 1
                    val color = if (frozen) ext.amber else ext.iceAccent
                    val r = if (index == previewIndex) 8.dp.toPx() else 6.dp.toPx()
                    if (combo) {
                        val shape = Path().apply {
                            moveTo(at.x, at.y - r)
                            lineTo(at.x + r, at.y)
                            lineTo(at.x, at.y + r)
                            lineTo(at.x - r, at.y)
                            close()
                        }
                        drawPath(shape, color)
                    } else drawCircle(color, r, at)
                    if (!frozen) drawCircle(paper, r * .48f, at)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("0:00", style = MaterialTheme.typography.labelMedium.merge(TabularNumStyle), color = muted)
                clock.half?.let { half ->
                    Text("半程 ${planClock(half.seconds)}", style = MaterialTheme.typography.labelMedium.merge(TabularNumStyle), color = ext.amber)
                }
                Text("刻度至 ${planClock(clock.scale)}", style = MaterialTheme.typography.labelMedium.merge(TabularNumStyle), color = muted)
            }
        }
    }
}
