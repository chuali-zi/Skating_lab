package com.skatingcoach.android.ui

import android.app.ActivityManager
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.skatingcoach.android.R
import kotlin.math.abs

@Composable
internal fun JumpTimeBoard(
    clock: JumpClock, enabled: Boolean, total: String?, onEdit: (Int) -> Unit,
    onCommit: (JumpClock, Int, Double) -> Boolean, modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val solid = context.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true ||
        (android.os.Build.VERSION.SDK_INT >= 34 && (context.getSystemService(android.app.UiModeManager::class.java)?.contrast ?: 0f) > 0f)
    val mark = clock.half
    val boundary = when {
        mark == null -> "分界待核"
        mark.inclusive -> planClock(mark.seconds) + " 起后半"
        else -> planClock(mark.seconds) + " 后进入后半"
    }
    var active by remember(clock, enabled) { mutableStateOf<Int?>(null) }
    var seconds by remember(clock, enabled) { mutableStateOf<Double?>(null) }
    Box(modifier.background(Rink.board)) {
        if (!solid) {
            Image(painterResource(R.drawable.arena), null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(
                Color(0xB805243C), Color(0x66042642), Color(0xBE062743),
            ))))
        }
        Column {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    val shown = seconds?.let { java.math.BigDecimal.valueOf(it).stripTrailingZeros().toPlainString() }
                    Text(if (shown == null) "合乐时间" else "$shown 秒", style = MaterialTheme.typography.titleLarge.copy(
                        shadow = Shadow(Color.Black, Offset(0f, 1f), 5f)), fontWeight = FontWeight.Bold, color = Color.White)
                    Text(if (active == null) "左右拖动 · 松手确认" else "上划取消 · 松手确认",
                        style = MaterialTheme.typography.labelMedium.copy(shadow = Shadow(Color.Black, Offset.Zero, 5f)),
                        color = Color.White)
                }
                Column(
                    Modifier.background(Rink.board.copy(alpha = if (solid) 1f else .91f), RoundedCornerShape(14.dp))
                        .border(1.dp, Rink.secondary.copy(.55f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.End,
                ) {
                    Text(boundary, style = MaterialTheme.typography.labelLarge.merge(TabularNumStyle), color = Rink.ice)
                    Text(if (active != null) "预览 · 未计分" else if (total != null) "$total BV" else "BV 待核",
                        style = MaterialTheme.typography.labelMedium.merge(TabularNumStyle), color = Rink.ink)
                }
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp)
                    .background(if (solid) Rink.board else Color(0xDF062640), RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                    .border(1.dp, Rink.secondary.copy(.55f), RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)),
                contentPadding = PaddingValues(vertical = 6.dp),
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
                    Column(Modifier.fillMaxWidth().background(if (preview == null) Color.Transparent else Rink.inset)) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .then(if (frozen) Modifier else Modifier.clickable(enabled = enabled, onClickLabel = "精确编辑$label") { onEdit(index) })
                                .padding(horizontal = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text((index + 1).toString().padStart(2, '0'), style = MaterialTheme.typography.labelMedium.merge(TabularNumStyle), color = Rink.secondary)
                            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = Rink.ink, fontWeight = FontWeight.Bold)
                            Text(phase, style = MaterialTheme.typography.labelMedium, color = if (frozen) Rink.amber else Rink.secondary)
                            Text(planClock(value), style = MaterialTheme.typography.titleMedium.merge(TabularNumStyle),
                                color = if (preview == null) Rink.ink else Rink.ice, fontWeight = FontWeight.Bold)
                            Icon(if (frozen) Icons.Outlined.Lock else Icons.Outlined.Edit, if (frozen) "已完成锁定" else null,
                                Modifier.size(16.dp), tint = if (frozen) Rink.amber else Rink.ice)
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
                                Modifier.padding(start = 14.dp, bottom = 10.dp), style = MaterialTheme.typography.bodySmall, color = Rink.amber)
                        }
                        if (index < clock.rows.lastIndex) HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = Rink.secondary.copy(.23f))
                    }
                }
                item {
                    Text("刻度 0:00 – ${planClock(clock.scale)} · 亮线为可调范围，空心为未定。点跳跃可精确输入秒数。",
                        Modifier.padding(14.dp), color = Rink.secondary, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun ClockRail(
    clock: JumpClock, label: String, range: ClockWindow, enabled: Boolean,
    preview: Double?, solid: Boolean, onPreview: (Double?) -> Unit, onCommit: (Double) -> Boolean,
) {
    val haptics = LocalHapticFeedback.current
    val currentPreview by rememberUpdatedState(onPreview)
    val currentCommit by rememberUpdatedState(onCommit)
    val second = preview ?: range.start
    val selected = preview != null
    var focused by remember { mutableStateOf(false) }
    val lift by animateFloatAsState(if (selected) 1f else 0f, tween(90), label = "clockGrip")
    val description = (if (range.current == null && !selected) "未定" else planClock(second)) +
        "，可调 ${planClock(range.first)} 至 ${planClock(range.last)}"
    fun step(delta: Double) = enabled && !selected && onCommit(range.constrain(range.start + delta))
    Canvas(
        Modifier.fillMaxWidth().height(48.dp)
            .then(if (focused) Modifier.border(2.dp, Rink.ice, RoundedCornerShape(10.dp)) else Modifier)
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
        drawLine(Rink.secondary.copy(.38f), point(0.0), point(clock.scale), 2.dp.toPx(), StrokeCap.Round)
        for (tick in 0..24) {
            val h = if (tick % 6 == 0) 5.dp.toPx() else 2.dp.toPx()
            val mid = point(clock.scale * (tick / 24.0))
            drawLine(Rink.secondary.copy(.55f), mid - Offset(0f, h), mid + Offset(0f, h), 1.dp.toPx())
        }
        drawLine(Rink.ice, point(range.first), point(range.last), 4.dp.toPx(), StrokeCap.Round)
        clock.half?.let {
            val mid = point(it.seconds)
            val d = Offset(0f, 12.dp.toPx())
            drawLine(Rink.amber, mid - d, mid + d, 2.dp.toPx(), StrokeCap.Round)
        }
        val thumb = point(second)
        val radius = (12f + 3f * lift).dp.toPx()
        if (lift > 0) drawCircle(Rink.ice.copy(.25f * lift), radius + 6.dp.toPx(), thumb)
        drawCircle(Rink.board, radius + 1.dp.toPx(), thumb)
        if (range.current != null || selected) {
            if (solid) drawCircle(Rink.ink, radius, thumb)
            else drawCircle(Brush.linearGradient(listOf(Color.White, Rink.ice.copy(.9f), Color(0xFF64ACD8)),
                thumb - Offset(0f, radius), thumb + Offset(0f, radius)), radius, thumb)
        }
        drawCircle(Color.White, radius, thumb, style = Stroke(1.5.dp.toPx()))
        for (i in -1..1 step 2) {
            val center = thumb + Offset((i * 2.4f).dp.toPx(), 0f)
            val d = Offset(0f, 4.dp.toPx())
            drawLine(if (range.current == null && !selected) Rink.ice else Rink.board, center - d, center + d,
                2.dp.toPx(), StrokeCap.Round)
        }
    }
}
