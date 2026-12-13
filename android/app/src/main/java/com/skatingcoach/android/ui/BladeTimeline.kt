package com.skatingcoach.android.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.skatingcoach.android.data.ElementScore
import com.skatingcoach.android.data.PlanElement
import java.math.BigDecimal

/** Keep decimal times exact, including values immediately either side of a bonus threshold. */
internal fun planClock(seconds: Double?): String {
    if (seconds == null || !seconds.isFinite() || seconds < 0.0) return "待定"
    val (minutes, remainder) = BigDecimal.valueOf(seconds).divideAndRemainder(BigDecimal.valueOf(60))
    val value = remainder.stripTrailingZeros().toPlainString()
    return "${minutes.toBigInteger()}:" + (if (remainder < BigDecimal.TEN) "0" else "") + value
}

/** The saved plan is the baseline for this preview. Reordering alone never changes a clock. */
internal fun draftTimeChanges(saved: List<PlanElement>, current: List<PlanElement>): List<String> =
    current.mapIndexedNotNull { index, row ->
        if (row.id.isBlank() || current.count { it.id == row.id } != 1) return@mapIndexedNotNull null
        val before = saved.singleOrNull { it.id == row.id } ?: return@mapIndexedNotNull null
        val oldTime = planClock(before.plannedStartSeconds)
        val newTime = planClock(row.plannedStartSeconds)
        if (oldTime == newTime) return@mapIndexedNotNull null
        val code = if (row.jumps.isEmpty()) "待定" else jumpNotation(row)
        "第 ${index + 1} 跳 · $code\n$oldTime → $newTime"
    }

/** Unordered or incomplete clocks do not establish a continuous first/second half. */
internal fun hasOrderedClock(rows: List<PlanElement>): Boolean {
    var previous = 0.0
    for (row in rows) {
        val seconds = row.plannedStartSeconds ?: return false
        if (!seconds.isFinite() || seconds < previous) return false
        previous = seconds
    }
    return rows.isNotEmpty()
}

internal fun jumpPhase(timed: Boolean, ordered: Boolean, score: ElementScore?): String {
    if (!timed) return "试算"
    if (score?.bonusApplied == true) return "后半"
    if (!ordered || score?.bonusApplied == null) return "待核"
    return when (score.bonusStatus) {
        "FIRST_HALF" -> "前半"
        "SECOND_HALF_OVER_CAP" -> "后半"
        else -> "待核"
    }
}

// The first lazy item contains the scoreboard, never a jump or a draggable divider.
internal fun boardRowIndex(index: Int, size: Int): Int? = (index - 1).takeIf { it in 0 until size }

/** Invoke the same guarded move as a pointer drag. No action can alter the frozen prefix. */
internal fun Modifier.moveActions(
    rows: List<ProgramListRow>,
    index: Int,
    frozen: Int,
    move: (Int, Int) -> Boolean,
): Modifier = semantics {
    customActions = listOf(-1 to "上移一位", 1 to "下移一位").mapNotNull { (direction, label) ->
        val next = index + direction
        val neighbor = rows.getOrNull(next) ?: return@mapNotNull null
        if (rows[index] is ProgramListRow.JumpRow &&
            neighbor is ProgramListRow.JumpRow && neighbor.jumpIndex < frozen
        ) return@mapNotNull null
        CustomAccessibilityAction(label) { move(index, next) }
    }
}

/** Two continuous edges pass through each row. Shape is a redundant cue for the visible notation. */
internal fun Modifier.bladeEdge(
    columnWidth: Dp,
    color: Color,
    paper: Color,
    combo: Boolean,
    completed: Boolean,
    first: Boolean,
    last: Boolean,
): Modifier = drawWithCache {
    val x = columnWidth.toPx() + 15.dp.toPx()
    val y = size.height / 2f
    val unit = 1.dp.toPx()
    val center = Offset(x, y)
    val track = Path().apply {
        if (!first) {
            moveTo(x, 0f)
            cubicTo(x - 9 * unit, y * .42f, x - 7 * unit, y * .65f, x, y)
        } else moveTo(x, y)
        if (!last) cubicTo(x + 7 * unit, y * 1.35f, x + 9 * unit, y * 1.58f, x, size.height)
    }
    val inside = Path().apply {
        if (!first) {
            moveTo(x + 3 * unit, 0f)
            cubicTo(x - 5 * unit, y * .47f, x - 3 * unit, y * .74f, x + 2 * unit, y)
        } else moveTo(x + 2 * unit, y)
        if (!last) cubicTo(x + 10 * unit, y * 1.3f, x + 12 * unit, y * 1.6f, x + 3 * unit, size.height)
    }
    val diamond = Path().apply {
        moveTo(x, y - 7 * unit); lineTo(x + 7 * unit, y)
        lineTo(x, y + 7 * unit); lineTo(x - 7 * unit, y); close()
    }
    onDrawBehind {
        drawPath(track, color.copy(alpha = .58f), style = Stroke(1.35f * unit))
        drawPath(inside, color.copy(alpha = .27f), style = Stroke(unit))
        when {
            completed -> {
                drawCircle(color, 8 * unit, center)
                drawLine(paper, Offset(x - 4 * unit, y), Offset(x - unit, y + 3 * unit), 1.8f * unit, StrokeCap.Round)
                drawLine(paper, Offset(x - unit, y + 3 * unit), Offset(x + 4 * unit, y - 3 * unit), 1.8f * unit, StrokeCap.Round)
            }
            combo -> {
                drawPath(diamond, paper)
                drawPath(diamond, color, style = Stroke(2 * unit))
                drawCircle(color, 2.2f * unit, center)
            }
            else -> {
                drawCircle(paper, 5 * unit, center)
                drawCircle(color, 4.3f * unit, center, style = Stroke(2 * unit))
            }
        }
    }
}
