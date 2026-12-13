package com.skatingcoach.android.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.abs

@Composable
internal fun JumpTimeBoard(
    clock: JumpClock, enabled: Boolean, total: String?, onEdit: (Int) -> Unit,
    onCommit: (JumpClock, Int, Double) -> Boolean, modifier: Modifier = Modifier,
) {
    val solid = solidRink()
    val ext = SkatingThemeTokens.colors
    val palette = MaterialTheme.colorScheme
    val mark = clock.half
    val boundary = when {
        mark == null -> "分界待核"
        mark.inclusive -> planClock(mark.seconds) + " 起后半"
        else -> planClock(mark.seconds) + " 后进入后半"
    }
    var active by remember(clock, enabled) { mutableStateOf<Int?>(null) }
    var seconds by remember(clock, enabled) { mutableStateOf<Double?>(null) }
    Column(modifier.padding(horizontal = 12.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                val shown = seconds?.let { java.math.BigDecimal.valueOf(it).stripTrailingZeros().toPlainString() }
                Text(if (shown == null) "合乐时间" else "$shown 秒", style = MaterialTheme.typography.titleLarge.merge(TabularNumStyle),
                    color = if (shown == null) palette.onSurface else ext.iceAccent, fontWeight = FontWeight.Bold)
                Text(if (active == null) "左右拖动 · 松手确认" else "上划取消 · 松手确认",
                    style = MaterialTheme.typography.labelMedium, color = palette.onSurfaceVariant)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(boundary, style = MaterialTheme.typography.labelLarge.merge(TabularNumStyle), color = ext.amber)
                Text(if (active != null) "预览 · 未计分" else if (total != null) "$total BV" else "BV 待核",
                    style = MaterialTheme.typography.labelLarge.merge(TabularNumStyle), color = palette.onSurface)
            }
        }
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(18.dp)),
        ) {
            itemsIndexed(clock.rows, key = { index, el -> "$index-${el.id}" }) { index, row ->
                val window = clock.window(index)
                val frozen = index < clock.frozen
                val title = jumpNotation(row).ifBlank { "待填写" }
                val label = "第${index + 1}跳 $title"
                var preview by remember(clock, enabled) { mutableStateOf<Double?>(null) }
                val value = preview ?: row.plannedStartSeconds
                val phase = when {
                    frozen -> "锁定"
                    value == null -> "未定"
                    preview != null && value == window?.first -> (mark?.phase(value) ?: "待核") + " · 下限"
                    preview != null && value == window?.last -> (mark?.phase(value) ?: "待核") + " · 上限"
                    else -> mark?.phase(value) ?: "待核"
                }
                val paper = when {
                    frozen -> ext.frozenBg
                    preview != null -> ext.iceAccentSoft
                    else -> palette.surface
                }
                Column(Modifier.fillMaxWidth().background(paper)) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .then(if (frozen) Modifier else Modifier.clickable(enabled = enabled, onClickLabel = "精确编辑$label") { onEdit(index) })
                            .padding(horizontal = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text((index + 1).toString().padStart(2, '0'), style = MaterialTheme.typography.labelMedium.merge(TabularNumStyle), color = palette.onSurfaceVariant)
                        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, color = palette.onSurface, fontWeight = FontWeight.Bold)
                        if (phase != null) {
                            Text(phase, style = MaterialTheme.typography.labelMedium,
                                color = if (frozen) ext.amber else palette.onSurfaceVariant)
                        }
                        Text(planClock(value), style = MaterialTheme.typography.titleMedium.merge(TabularNumStyle),
                            color = if (preview == null) palette.onSurface else ext.iceAccent, fontWeight = FontWeight.Bold)
                        Icon(if (frozen) Icons.Outlined.Lock else Icons.Outlined.Edit, if (frozen) "已完成锁定" else null,
                            Modifier.size(16.dp), tint = if (frozen) ext.amber else ext.iceAccent)
                    }
                    if (!frozen && window != null && window.first < window.last) {
                        ClockRail(clock, label, window, enabled && (active == null || active == index),
                            preview, solid, onPreview = {
                                seconds = it
                                preview = it
                                active = if (it != null) index else null
                            }, onCommit = { onCommit(clock, index, it) })
                    } else if (!frozen) {
                        Text(if (window == null) "前后时间冲突，点按跳跃调整" else "前后时间相同，点按跳跃确认",
                            Modifier.padding(start = 14.dp, bottom = 10.dp), style = MaterialTheme.typography.bodySmall, color = ext.amber)
                    }
                    if (index < clock.rows.lastIndex) HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = ext.cardBorder)
                }
            }
            item {
                JumpSpacing(clock, active, seconds)
                Text("粗线内可调，空心表示未定。点跳跃可输入秒数。",
                    Modifier.padding(horizontal = 10.dp, vertical = 6.dp), color = palette.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun ClockRail(
    clock: JumpClock, label: String, range: ClockWindow, enabled: Boolean,
    preview: Double?, solid: Boolean, onPreview: (Double?) -> Unit, onCommit: (Double) -> Boolean,
) {
    val ext = SkatingThemeTokens.colors
    val palette = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val currentPreview by rememberUpdatedState(onPreview)
    val currentCommit by rememberUpdatedState(onCommit)
    val second = preview ?: range.start
    val selected = preview != null
    var focused by remember { mutableStateOf(false) }
    val lift by animateFloatAsState(if (selected) 1f else 0f, tween(90), label = "clockGrip")
    val spokenTime = when {
        !selected && range.current == null -> "未定"
        else -> planClock(second) + (clock.half?.let { "，${it.phase(second)}" } ?: "")
    }
    val description = spokenTime + "，可调 ${planClock(range.first)} 至 ${planClock(range.last)}"
    fun step(delta: Double) = enabled && !selected && onCommit(range.constrain(range.start + delta))
    Canvas(
        Modifier.fillMaxWidth().height(48.dp)
            .then(if (focused) Modifier.border(2.dp, ext.iceAccent, RoundedCornerShape(10.dp)) else Modifier)
            .semantics {
                contentDescription = "调节${label}时间"
                stateDescription = description
                progressBarRangeInfo = ProgressBarRangeInfo(second.toFloat(), range.first.toFloat()..range.last.toFloat())
                if (!enabled) disabled()
                else {
                    setProgress { value ->
                        !selected && value.isFinite() && onCommit(range.constrain(value.toDouble()))
                    }
                    customActions = listOf(
                        CustomAccessibilityAction("提前一秒") { step(-1.0) },
                        CustomAccessibilityAction("推迟一秒") { step(1.0) },
                    )
                }
            }
            .onFocusChanged { focused = it.isFocused }
            .onKeyEvent { event ->
                val delta = when (event.key) {
                    Key.DirectionLeft -> -1.0
                    Key.DirectionRight -> 1.0
                    else -> return@onKeyEvent false
                }
                if (event.type == KeyEventType.KeyUp) step(delta)
                true
            }
            .focusable(enabled)
            .pointerInput(clock, label, enabled) {
                if (!enabled) return@pointerInput
                val inset = 24.dp.toPx()
                val span = (size.width - 2 * inset).coerceAtLeast(1f)
                val grip = inset + (range.start / clock.scale).toFloat() * span
                val slop = viewConfiguration.touchSlop
                // Don't take vertical gestures from the enclosing LazyColumn. A tap never sets a time.
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val grabbed = abs(down.position.x - grip) <= inset
                    var dragging = false
                    var candidate: Double? = null
                    try {
                        if (grabbed) currentPreview(range.start)
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.changes.size != 1) break
                            val change = event.changes.single()
                            if (change.id != down.id || change.isConsumed) break
                            val offset = change.position - down.position
                            if (offset.y < -48.dp.toPx() || offset.y > 72.dp.toPx()) break
                            if (!change.pressed) {
                                if (dragging) {
                                    change.consume()
                                    val x = if (grabbed) grip + offset.x else change.position.x
                                    currentCommit(range.drag((x - inset) / span * clock.scale))
                                }
                                break
                            }
                            if (!dragging) {
                                if (abs(offset.y) > slop && abs(offset.y) > abs(offset.x)) break
                                if (abs(offset.x) <= slop) continue
                                dragging = true
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                            change.consume()
                            val x = if (grabbed) grip + offset.x else change.position.x
                            val time = range.drag((x - inset) / span * clock.scale)
                            if (time != candidate) {
                                val half = clock.half
                                if (time == range.first || time == range.last ||
                                    half?.phase(time) != half?.phase(candidate ?: range.start)) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                candidate = time
                                currentPreview(time)
                            }
                        }
                    } finally {
                        if (grabbed || dragging) currentPreview(null)
                    }
                }
            },
    ) {
        val inset = 24.dp.toPx()
        val width = size.width - 2 * inset
        val y = size.height * .43f
        fun point(t: Double) = Offset(inset + width * (t / clock.scale).toFloat(), y)
        // Thin marks show elapsed time. Only the thick interval is draggable.
        drawLine(ext.frozenBorder, point(0.0), point(clock.scale), 2.dp.toPx(), StrokeCap.Round)
        for (tick in 0..24) {
            val major = tick % 6 == 0
            val h = if (major) 5.dp.toPx() else 2.dp.toPx()
            val mid = point(clock.scale * (tick / 24.0))
            drawLine(if (major) palette.onSurfaceVariant else ext.frozenBorder, mid - Offset(0f, h),
                mid + Offset(0f, h), 1.dp.toPx())
        }
        drawLine(ext.iceAccent, point(range.first), point(range.last), 4.dp.toPx(), StrokeCap.Round)
        clock.half?.let {
            val mid = point(it.seconds)
            val d = Offset(0f, 14.dp.toPx())
            drawLine(ext.amber, mid - d, mid + d, 2.dp.toPx(), StrokeCap.Round)
        }

        // One small frosted grip, no render effects or blur on the screen behind it.
        val thumb = point(second)
        val radius = (12f + 2f * lift).dp.toPx()
        val halfWidth = (16f + 3f * lift).dp.toPx()
        val origin = thumb - Offset(halfWidth, radius)
        val rect = Size(halfWidth * 2, radius * 2)
        val corners = CornerRadius(radius)
        val filled = range.current != null || selected
        val ink = if (filled) Rink.board else ext.iceAccent
        if (!solid) {
            val pad = (2f + 3f * lift).dp.toPx()
            drawRoundRect(ext.iceAccent.copy(.12f + lift * .12f), origin - Offset(pad, pad) + Offset(0f, 1.dp.toPx()),
                Size(rect.width + 2 * pad, rect.height + 2 * pad), CornerRadius(radius + pad))
        }
        val glass = when {
            !filled -> palette.surface
            solid -> Rink.ice
            else -> Color(0xE2BAEDFF)
        }
        drawRoundRect(glass, origin, rect, corners)
        drawRoundRect(ext.iceAccent, origin, rect, corners, style = Stroke(if (selected || solid) 2.dp.toPx() else 1.5.dp.toPx()))
        if (filled && !solid) {
            val glint = thumb - Offset(0f, radius - 3.dp.toPx())
            val span = Offset(halfWidth - radius + 1.dp.toPx(), 0f)
            drawLine(Color.White, glint - span, glint + span, 1.5.dp.toPx(), StrokeCap.Round)
        }
        for (i in -1..1 step 2) {
            val center = thumb + Offset((i * 2.4f).dp.toPx(), 0f)
            val d = Offset(0f, 4.dp.toPx())
            drawLine(ink, center - d, center + d, 2.dp.toPx(), StrokeCap.Round)
        }
    }
}
