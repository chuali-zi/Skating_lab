@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package com.skatingcoach.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.skatingcoach.android.BuildConfig
import com.skatingcoach.android.data.*

internal fun RuleProfile.formatDeltaBv(delta: Double): String {
    val prefix = if (delta >= 0.0) "+" else ""
    return "$prefix${formatBv(delta)}"
}

internal fun planTimeText(seconds: Double?): String =
    seconds?.takeIf { it.isFinite() }?.let { java.math.BigDecimal.valueOf(it).stripTrailingZeros().toPlainString() }.orEmpty()

@Composable
internal fun revolutionColor(revolutions: Int): Color {
    val ext = SkatingThemeTokens.colors
    return when {
        revolutions >= 4 -> ext.rev4
        revolutions == 3 -> ext.rev3
        revolutions == 2 -> ext.rev2
        else -> ext.rev1
    }
}

internal fun leadRevolution(jumps: List<String>): Int =
    jumps.firstOrNull()?.firstOrNull()?.digitToIntOrNull() ?: 1

@Composable
internal fun SkatingCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    borderColor: Color = SkatingThemeTokens.colors.cardBorder,
    borderWidth: Dp = 1.dp,
    cornerRadius: Dp = 16.dp,
    shadowElevation: Dp = 0.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius)
    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            color = containerColor,
            border = BorderStroke(borderWidth, borderColor),
            shadowElevation = shadowElevation,
        ) {
            Column(content = content)
        }
    } else {
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            color = containerColor,
            border = BorderStroke(borderWidth, borderColor),
            shadowElevation = shadowElevation,
        ) {
            Column(content = content)
        }
    }
}

@Composable
internal fun SheetGrip() {
    // Keep Material's native dismiss semantics and a full-size grab area in both themes.
    BottomSheetDefaults.DragHandle(width = 56.dp, height = 5.dp, color = MaterialTheme.colorScheme.outline)
}

@Composable
internal fun IcePillSwitch(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ext = SkatingThemeTokens.colors
    BoxWithConstraints(modifier.fillMaxWidth().selectableGroup()) {
        val width = maxWidth / options.size
        val start by animateDpAsState(width * selectedIndex, tween(150), label = "selection")
        Row(Modifier.fillMaxWidth()) {
            options.forEachIndexed { index, label ->
                val selected = index == selectedIndex
                Box(
                    Modifier.weight(1f).heightIn(min = 48.dp)
                        .selectable(selected, role = Role.Tab) { onSelect(index) }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label, style = MaterialTheme.typography.titleMedium,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        color = if (selected) ext.iceAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Box(
            Modifier.align(Alignment.BottomStart).offset { IntOffset(start.roundToPx(), 0) }
                .width(width).padding(horizontal = 10.dp)
                .height(3.dp).background(ext.iceAccent, RoundedCornerShape(4.dp)),
        )
    }
}

@Composable
internal fun StatusPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        color = containerColor,
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelMedium.merge(TabularNumStyle),
            fontWeight = FontWeight.SemiBold,
            color = contentColor,
            maxLines = 1,
        )
    }
}

internal fun jumpNotation(element: PlanElement): String = if (element.jumps.isEmpty()) {
    "点此选择跳跃"
} else {
    val joined = element.jumps.joinToString("+")
    if (element.type.equals("SEQUENCE", ignoreCase = true) && !joined.endsWith("+SEQ")) "$joined+SEQ" else joined
}

@Composable
internal fun JumpCodeDisplay(
    element: PlanElement,
    modifier: Modifier = Modifier,
    muted: Boolean = false,
) {
    val label = jumpNotation(element)
    val accent = SkatingThemeTokens.colors.iceAccent
    Text(
        text = buildAnnotatedString {
            append(label)
            label.forEachIndexed { i, c ->
                if (c == '+') addStyle(SpanStyle(color = accent), i, i + 1)
            }
        },
        modifier = modifier,
        style = if (element.jumps.isEmpty()) MaterialTheme.typography.bodyMedium
            else MaterialTheme.typography.headlineMedium.merge(TabularNumStyle),
        fontWeight = FontWeight.Bold,
        color = if (muted || element.jumps.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant
            else MaterialTheme.colorScheme.onSurface,
    )
}

/**
 * 4-dimension structured ISU rule profile selector sheet (Season × Level × Discipline × Segment).
 */
@Composable
internal fun RuleProfilePickerSheet(
    profiles: List<RuleProfile>,
    activeProfile: RuleProfile,
    onSelect: (RuleProfile) -> Unit,
    onDismiss: () -> Unit,
    onGoToCustomRules: (() -> Unit)? = null,
) {
    val seasons = remember(profiles) { profiles.map { it.season }.filter { it.isNotBlank() }.distinct() }
    val levels = remember(profiles) { profiles.map { it.level }.filter { it.isNotBlank() }.distinct() }
    val disciplines = remember(profiles) { profiles.map { it.discipline }.filter { it.isNotBlank() }.distinct() }
    val segments = remember(profiles) {
        profiles.map { it.segment to it.segmentLabel.ifBlank { it.segment } }.filter { it.first.isNotBlank() }.distinct()
    }

    var season by remember(activeProfile.id) { mutableStateOf(activeProfile.season.ifBlank { seasons.firstOrNull().orEmpty() }) }
    var level by remember(activeProfile.id) { mutableStateOf(activeProfile.level.ifBlank { levels.firstOrNull().orEmpty() }) }
    var discipline by remember(activeProfile.id) { mutableStateOf(activeProfile.discipline.ifBlank { disciplines.firstOrNull().orEmpty() }) }
    var segment by remember(activeProfile.id) { mutableStateOf(activeProfile.segment.ifBlank { segments.firstOrNull()?.first.orEmpty() }) }

    val matched = remember(profiles, season, level, discipline, segment) {
        profiles.firstOrNull {
            it.season == season && it.level == level && it.discipline == discipline && it.segment == segment
        } ?: profiles.firstOrNull { it.season == season && it.segment == segment }
            ?: activeProfile
    }

    val ext = SkatingThemeTokens.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = { SheetGrip() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("选择赛季与比赛规则", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "同一赛季各 ISU 赛事适用相同技术规则，按下方维度切换即可自动匹配分值与后半程加成。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                DimensionRow("赛季", seasons, season) { season = it }
                DimensionRow("组别", levels, level) { level = it }
                DimensionRow("项目", disciplines, discipline) { discipline = it }
                DimensionRow(
                    label = "赛段",
                    options = segments.map { it.first },
                    selected = segment,
                    labelMapper = { code -> segments.firstOrNull { it.first == code }?.let { "${it.second} ($code)" } ?: code },
                ) { segment = it }

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = ext.iceAccentSoft,
                    border = BorderStroke(1.dp, ext.iceAccent.copy(alpha = 0.25f)),
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            matched.displayName.ifBlank { matched.shortLabel },
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Text(
                            matched.summary.ifBlank { "${matched.maxElements}跳 · 至多${matched.maxGroups}连跳 · 后${matched.bonusLastElements}跳×${matched.bonusMultiplier}" },
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.iceAccent,
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
            }

            HorizontalDivider(color = ext.cardBorder, thickness = 1.dp)
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (onGoToCustomRules != null) {
                    OutlinedButton(
                        onClick = { onDismiss(); onGoToCustomRules() },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("上传自定义规则")
                    }
                }
                Button(
                    onClick = { onSelect(matched); onDismiss() },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("应用此规则")
                }
            }
        }
    }
}

@Composable
private fun DimensionRow(
    label: String,
    options: List<String>,
    selected: String,
    labelMapper: (String) -> String = { it },
    onSelect: (String) -> Unit,
) {
    if (options.isEmpty()) return
    val ext = SkatingThemeTokens.colors
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            options.forEach { opt ->
                val active = opt == selected
                Surface(
                    onClick = { onSelect(opt) },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    shape = RoundedCornerShape(11.dp),
                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, if (active) MaterialTheme.colorScheme.primary else ext.cardBorder),
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp)) {
                        Text(
                            text = labelMapper(opt),
                            style = MaterialTheme.typography.labelLarge,
                            color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Tap-to-edit BottomSheet for editing a jump row on Plan / Recovery screen.
 * Keeps the main PPC list ultra-clean (zero inline TextFields) and hides optional
 * music timestamp under a collapsed "高级 · 合乐时间点（可选）" toggle.
 */
@Composable
internal fun JumpEditBottomSheet(
    element: PlanElement,
    index: Int,
    profile: RuleProfile,
    catalog: List<JumpOption>,
    selectedSingles: Set<String>,
    selectedCombinations: Set<String>,
    comboSuggestions: List<ComboSuggestion>,
    onSave: (jumps: String, plannedTimeSeconds: String) -> Unit,
    onDelete: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val initialText = remember(element.id, element.jumps, element.type) {
        val joined = element.jumps.joinToString("+")
        if (element.type.equals("SEQUENCE", ignoreCase = true) && joined.isNotBlank() && !joined.endsWith("+SEQ")) {
            "$joined+SEQ"
        } else joined
    }
    var jumpText by remember(element.id) { mutableStateOf(initialText) }
    var timeText by remember(element.id) { mutableStateOf(planTimeText(element.plannedStartSeconds)) }
    var showAdvancedTime by remember(element.id) { mutableStateOf(false) }
    var pickerTab by remember { mutableIntStateOf(if (element.jumps.size > 1) 1 else 0) }
    val ext = SkatingThemeTokens.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val quickCombos = remember(selectedCombinations, comboSuggestions, profile) {
        val combined = LinkedHashMap<String, Double?>()
        // Always prioritize user's selected combinations first, then fill up to 16 total chips.
        selectedCombinations.forEach { key ->
            val clean = key.removeSuffix("+SEQ").split('+').filter { it.isNotBlank() }
            combined[key] = profile.previewBv(clean)
        }
        comboSuggestions.forEach { s ->
            if (combined.size < 16) combined.putIfAbsent(s.key, profile.catalogBv(s.jumps.singleOrNull(), s.baseValue))
        }
        combined.entries.toList()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = { SheetGrip() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        "编辑第 ${index + 1} 跳",
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    if (onDelete != null) {
                        TextButton(
                            onClick = { onDelete(); onDismiss() },
                            modifier = Modifier.heightIn(min = 48.dp),
                            colors = ButtonDefaults.textButtonColors(contentColor = ext.rose),
                        ) {
                            Icon(Icons.Outlined.DeleteOutline, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("删除")
                        }
                    }
                }

                OutlinedTextField(
                    value = jumpText,
                    onValueChange = { jumpText = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("跳跃代码") },
                    textStyle = MaterialTheme.typography.headlineMedium.merge(TabularNumStyle),
                    placeholder = { Text("如 3Lz+3T、2A、3F+2A+SEQ") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    trailingIcon = {
                        if (jumpText.isNotBlank()) {
                            IconButton(onClick = { jumpText = "" }, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Outlined.Close, "清空", Modifier.size(18.dp))
                            }
                        }
                    },
                )

                val previewBv = remember(jumpText, profile) {
                    val parts = jumpText.trim().split('+').map(String::trim).filter { it.isNotBlank() && !it.equals("SEQ", true) }
                    profile.previewBv(parts)
                }
                if (previewBv != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Icons.Outlined.Calculate, null, Modifier.size(18.dp), tint = ext.iceAccent)
                        Text(
                            "基础分 BV ${profile.formatBv(previewBv)} · 未计加成或折减",
                            style = MaterialTheme.typography.labelMedium.merge(TabularNumStyle),
                            color = ext.iceAccent,
                        )
                    }
                }

                Surface(
                    onClick = { showAdvancedTime = !showAdvancedTime },
                    shape = RoundedCornerShape(12.dp),
                    color = if (showAdvancedTime) ext.iceAccentSoft else MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (LocalDensity.current.fontScale <= 1.15f) {
                            Icon(Icons.Outlined.Schedule, null, Modifier.size(19.dp), tint = ext.iceAccent)
                        }
                        Text(
                            "高级 · 合乐时间点（可选）",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            planClock(parsePlanTime(timeText)), style = MaterialTheme.typography.labelLarge.merge(TabularNumStyle),
                            color = ext.iceAccent, modifier = Modifier.widthIn(max = 76.dp),
                        )
                        Icon(
                            if (showAdvancedTime) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            contentDescription = if (showAdvancedTime) "收起时间" else "编辑时间",
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                AnimatedVisibility(visible = showAdvancedTime) {
                    val invalidTime = timeText.isNotBlank() && parsePlanTime(timeText) == null
                    OutlinedTextField(
                        value = timeText,
                        onValueChange = { timeText = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("合乐参考秒数") },
                        placeholder = { Text("留空即可") },
                        isError = invalidTime,
                        supportingText = if (invalidTime) {
                            { Text("请输入非负数字，例如 125") }
                        } else null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        textStyle = MaterialTheme.typography.titleLarge.merge(TabularNumStyle),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                    )
                }

                IcePillSwitch(
                    options = listOf("快选单跳", "快选连跳"),
                    selectedIndex = pickerTab,
                    onSelect = { pickerTab = it },
                )

                if (pickerTab == 0) {
                    val grouped = remember(catalog) {
                        catalog.filterNot { it.code.equals("1Eu", true) }
                            .groupBy { it.revolutions }
                            .toSortedMap(compareByDescending { it })
                    }
                    grouped.forEach { (rev, jumps) ->
                        val highlighted = jumps.any { it.code in selectedSingles }
                        if (rev == 3 || rev == 2 || highlighted) {
                            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(
                                    "${rev}周跳",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    jumps.forEach { j ->
                                        val active = jumpText.trim().equals(j.code, ignoreCase = true)
                                        val inRoster = selectedSingles.isEmpty() || j.code in selectedSingles
                                        Surface(
                                            onClick = { jumpText = j.code },
                                            modifier = Modifier.heightIn(min = 48.dp).semantics { selected = active },
                                            shape = RoundedCornerShape(10.dp),
                                            color = when {
                                                active -> MaterialTheme.colorScheme.primary
                                                inRoster -> MaterialTheme.colorScheme.surfaceVariant
                                                else -> Color.Transparent
                                            },
                                            border = BorderStroke(
                                                1.dp,
                                                if (active) MaterialTheme.colorScheme.primary else ext.cardBorder,
                                            ),
                                        ) {
                                            Row(
                                                Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                            ) {
                                                if (active) Icon(Icons.Outlined.Check, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onPrimary)
                                                Text(
                                                    j.code,
                                                    style = MaterialTheme.typography.labelLarge.merge(TabularNumStyle),
                                                    color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                                )
                                                profile.catalogBv(j.code, j.baseValue)?.let { bv ->
                                                    Text(
                                                        profile.formatBv(bv),
                                                        style = MaterialTheme.typography.labelSmall.merge(TabularNumStyle),
                                                        color = if (active) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    if (quickCombos.isEmpty()) {
                        Text(
                            "在「准备」页勾选单跳后，这里会自动展示常用合法连跳；也可以直接在上方输入框键入。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            quickCombos.forEach { (key, bv) ->
                                val active = jumpText.trim().equals(key, ignoreCase = true)
                                Surface(
                                    onClick = { jumpText = key },
                                    modifier = Modifier.heightIn(min = 48.dp).semantics { selected = active },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                                    border = BorderStroke(1.dp, if (active) MaterialTheme.colorScheme.primary else ext.cardBorder),
                                ) {
                                    Row(
                                        Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        if (active) Icon(Icons.Outlined.Check, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onPrimary)
                                        Text(
                                            key,
                                            style = MaterialTheme.typography.labelLarge.merge(TabularNumStyle),
                                            color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                        )
                                        bv?.let {
                                            Text(
                                                profile.formatBv(it),
                                                style = MaterialTheme.typography.labelSmall.merge(TabularNumStyle),
                                                color = if (active) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.8f) else ext.iceAccent,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(4.dp))
            }

            // Keep confirmation above both the navigation bar and the keyboard.
            HorizontalDivider(color = ext.cardBorder, thickness = 1.dp)
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                Button(
                    onClick = {
                        if (jumpText.isNotBlank()) {
                            onSave(jumpText.trim(), timeText.trim())
                            onDismiss()
                        }
                    },
                    enabled = jumpText.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("确认更新", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
internal fun ConnectionDialog(
    state: CoachUiState,
    onDismiss: () -> Unit,
    onConnect: (String, String) -> Unit,
) {
    var url by rememberSaveable { mutableStateOf(state.baseUrl) }
    var token by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.widthIn(max = 460.dp).fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column {
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth().background(Rink.board).padding(start = 18.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val compact = LocalDensity.current.fontScale > 1.1f
                        Text(
                            "连接 Skating Lab 服务", Modifier.weight(1f),
                            style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall,
                            color = Rink.ink,
                        )
                        SpiralArt(Modifier.size(if (compact) 76.dp else 105.dp, if (compact) 60.dp else 76.dp))
                    }
                    Column(Modifier.padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                        Text(
                            "同步赛季规则、跳跃编排和个人档案，在线核对 BV 与失误预案。",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedTextField(
                            value = url, onValueChange = { url = it }, modifier = Modifier.fillMaxWidth(),
                            label = { Text("服务地址") }, singleLine = true, shape = RoundedCornerShape(12.dp),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        )
                        OutlinedTextField(
                            value = token, onValueChange = { token = it }, modifier = Modifier.fillMaxWidth(),
                            label = { Text(if (BuildConfig.DEBUG) "访问凭据（调试版可留空）" else "访问凭据") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true, shape = RoundedCornerShape(12.dp),
                        )
                        if (BuildConfig.DEBUG) {
                            Text(
                                "本机调试可通过 adb reverse tcp:8080 tcp:8080 免凭据连接。",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text("取消") }
                    Button(
                        onClick = { onConnect(url, token) },
                        enabled = url.isNotBlank() && state.busy == null,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) { Text("连接") }
                }
            }
        }
    }
}
