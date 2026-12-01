@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package com.skatingcoach.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.skatingcoach.android.data.*

@Composable
internal fun PrepareScreen(
    state: CoachUiState,
    vm: CoachViewModel,
    onConnect: () -> Unit,
    onOpenRulePicker: () -> Unit,
) {
    val ext = SkatingThemeTokens.colors
    val profile = state.activeRuleProfile
    var expandedRev by rememberSaveable { mutableIntStateOf(3) }
    var leadFilter by rememberSaveable { mutableStateOf("全部") }
    var showComboSheet by rememberSaveable { mutableStateOf(false) }

    val cleanCatalog = remember(state.catalog) {
        state.catalog.filterNot { it.code.equals("1Eu", ignoreCase = true) }
    }
    val groupedSingles = remember(cleanCatalog) {
        cleanCatalog.groupBy { it.revolutions }.toSortedMap(compareByDescending { it })
    }
    val leadFilters = remember(state.comboSuggestions) {
        val leads = state.comboSuggestions.mapNotNull { it.jumps.firstOrNull() }.distinct().take(6)
        listOf("全部") + leads
    }
    val visibleSuggestions = remember(state.comboSuggestions, leadFilter) {
        if (leadFilter == "全部" || leadFilter !in leadFilters) {
            state.comboSuggestions.take(18)
        } else {
            state.comboSuggestions.filter { it.jumps.firstOrNull() == leadFilter }.take(18)
        }
    }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Disconnected subtle inline banner
            if (!state.connected) {
                item(key = "offline-banner") {
                    SkatingCard(
                        containerColor = ext.iceAccentSoft,
                        borderColor = ext.iceAccent.copy(alpha = 0.28f),
                        cornerRadius = 14.dp,
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(Icons.Outlined.CloudOff, null, Modifier.size(18.dp), tint = ext.iceAccent)
                            Column(Modifier.weight(1f)) {
                                Text("离线草稿模式", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                Text("可先勾选动作，连接服务后实时求解与算分。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            FilledTonalButton(
                                onClick = onConnect,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Text("连接", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }

            // 1. Single-line Rule Profile strip (replaces 7 redundant competition chips!)
            item(key = "rule-strip") {
                SkatingCard(
                    onClick = onOpenRulePicker,
                    cornerRadius = 14.dp,
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = ext.iceAccentSoft,
                            modifier = Modifier.size(36.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Outlined.EmojiEvents, null, Modifier.size(18.dp), tint = ext.iceAccent)
                            }
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                profile.displayName.ifBlank { profile.shortLabel },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                profile.summary.ifBlank { "${profile.maxElements}跳 · 至多${profile.maxGroups}连跳 · 后${profile.bonusLastElements}跳×${profile.bonusMultiplier}" },
                                style = MaterialTheme.typography.bodySmall,
                                color = ext.iceAccent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                        ) {
                            Row(
                                Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("切换", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
                                Icon(Icons.Outlined.KeyboardArrowDown, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }

            // 2. Unified Singles Jump Matrix Card (no 1Eu, clean grouped summary, fixed lower-rev auto-link)
            item(key = "singles-card") {
                SkatingCard {
                    Column(
                        Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column {
                                Text("可用单跳", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "选高周自动带出对应低周 · 已选 ${state.draft.selectedSingles.size} 项",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (state.draft.selectedSingles.isNotEmpty()) {
                                TextButton(
                                    onClick = vm::clearAllSingles,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                ) {
                                    Text("清空", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }

                        // Revolution groups cleanly contained inside the single card
                        groupedSingles.forEach { (rev, jumps) ->
                            val selectedInGroup = jumps.count { it.code in state.draft.selectedSingles }
                            val allSelected = jumps.isNotEmpty() && selectedInGroup == jumps.size
                            val expanded = expandedRev == rev
                            val revColor = revolutionColor(rev)

                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (expanded) MaterialTheme.colorScheme.surfaceContainerLow else Color.Transparent,
                                border = BorderStroke(
                                    1.dp,
                                    if (expanded) ext.cardBorder else ext.cardBorder.copy(alpha = 0.6f),
                                ),
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        val triState = when {
                                            allSelected -> ToggleableState.On
                                            selectedInGroup > 0 -> ToggleableState.Indeterminate
                                            else -> ToggleableState.Off
                                        }
                                        TriStateCheckbox(
                                            state = triState,
                                            onClick = { vm.toggleGroup(rev) },
                                            modifier = Modifier.size(36.dp),
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Box(
                                            Modifier.size(7.dp).clip(CircleShape).background(revColor)
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            "${rev}周跳",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.weight(1f),
                                        )
                                        StatusPill(
                                            text = "$selectedInGroup/${jumps.size}",
                                            containerColor = if (selectedInGroup > 0) ext.iceAccentSoft else MaterialTheme.colorScheme.surfaceVariant,
                                            contentColor = if (selectedInGroup > 0) ext.iceAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        IconButton(
                                            onClick = { expandedRev = if (expanded) -1 else rev },
                                            modifier = Modifier.size(36.dp),
                                        ) {
                                            Icon(
                                                if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                                contentDescription = "展开${rev}周跳",
                                                modifier = Modifier.size(18.dp),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }

                                    AnimatedVisibility(visible = expanded) {
                                        FlowRow(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            jumps.forEach { jump ->
                                                val chosen = jump.code in state.draft.selectedSingles
                                                Surface(
                                                    onClick = { vm.toggleSingle(jump.code) },
                                                    shape = RoundedCornerShape(10.dp),
                                                    color = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                                                    border = BorderStroke(
                                                        1.dp,
                                                        if (chosen) MaterialTheme.colorScheme.primary else ext.cardBorder,
                                                    ),
                                                ) {
                                                    Row(
                                                        Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                    ) {
                                                        Text(
                                                            jump.code,
                                                            style = MaterialTheme.typography.labelLarge.merge(TabularNumStyle),
                                                            fontWeight = FontWeight.Bold,
                                                            color = if (chosen) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                                        )
                                                        Text(
                                                            jump.label,
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = if (chosen) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.82f) else MaterialTheme.colorScheme.onSurfaceVariant,
                                                        )
                                                        profile.catalogBv(jump.code, jump.baseValue)?.let { bv ->
                                                            Text(
                                                                profile.formatBv(bv),
                                                                style = MaterialTheme.typography.labelSmall.merge(TabularNumStyle),
                                                                color = if (chosen) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.72f) else ext.iceAccent,
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Compact ordered summary grouped by revolution (never unsorted chaos!)
                        if (state.draft.selectedSingles.isNotEmpty()) {
                            val summaryText = remember(state.draft.selectedSingles, groupedSingles) {
                                groupedSingles.entries.mapNotNull { (rev, jumps) ->
                                    val chosen = jumps.filter { it.code in state.draft.selectedSingles }
                                    when {
                                        chosen.isEmpty() -> null
                                        chosen.size == jumps.size -> "${rev}周全选"
                                        else -> "${rev}周: ${chosen.joinToString(" ") { it.code }}"
                                    }
                                }.joinToString(" · ")
                            }
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                            ) {
                                Text(
                                    text = summaryText,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp),
                                    style = MaterialTheme.typography.bodySmall.merge(TabularNumStyle),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            // 3. Dynamic Combinations & Sequences Builder Card
            item(key = "combos-card") {
                SkatingCard {
                    Column(
                        Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("可用连跳与连续跳", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    if (state.draft.selectedCombinations.isEmpty() && profile.segment == "CUSTOM") "按已选单跳动态推荐"
                                    else if (state.draft.selectedCombinations.isEmpty()) "按已选单跳动态推荐，附基础分 BV"
                                    else "已选 ${state.draft.selectedCombinations.size} 组 · 点按增删",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            FilledTonalButton(
                                onClick = {
                                    vm.clearComboValidation()
                                    showComboSheet = true
                                },
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Icon(Icons.Outlined.Add, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(3.dp))
                                Text("自定义/校验", style = MaterialTheme.typography.labelMedium)
                            }
                        }

                        // Selected combos pills with BV
                        if (state.draft.selectedCombinations.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                state.draft.selectedCombinations.forEach { combo ->
                                    val bv = remember(combo, profile) {
                                        val parts = combo.removeSuffix("+SEQ").split('+').filter { it.isNotBlank() }
                                        profile.previewBv(parts)
                                    }
                                    Surface(
                                        onClick = { vm.toggleCombination(combo) },
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.primary,
                                    ) {
                                        Row(
                                            Modifier.padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            Text(
                                                combo,
                                                style = MaterialTheme.typography.labelLarge.merge(TabularNumStyle),
                                                color = MaterialTheme.colorScheme.onPrimary,
                                            )
                                            bv?.let {
                                                Text(
                                                    profile.formatBv(it),
                                                    style = MaterialTheme.typography.labelSmall.merge(TabularNumStyle),
                                                    color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.78f),
                                                )
                                            }
                                            Icon(
                                                Icons.Outlined.Close,
                                                contentDescription = "移除 $combo",
                                                modifier = Modifier.size(14.dp),
                                                tint = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Lead-jump filter strip + dynamic suggestions
                        if (state.comboSuggestions.isNotEmpty()) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                leadFilters.forEach { lead ->
                                    val active = lead == leadFilter
                                    Surface(
                                        onClick = { leadFilter = lead },
                                        shape = RoundedCornerShape(999.dp),
                                        color = if (active) ext.iceAccentSoft else MaterialTheme.colorScheme.surfaceVariant,
                                    ) {
                                        Text(
                                            text = if (lead == "全部") "推荐连跳" else "${lead} 开头",
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                            style = MaterialTheme.typography.labelMedium.merge(TabularNumStyle),
                                            color = if (active) ext.iceAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                visibleSuggestions.forEach { suggestion ->
                                    val selected = SelectionEditor.isCombinationSelected(state.draft.selectedCombinations, suggestion.key)
                                    Surface(
                                        onClick = { vm.toggleCombination(suggestion.key) },
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (selected) ext.iceAccentSoft else MaterialTheme.colorScheme.surfaceContainerLow,
                                        border = BorderStroke(
                                            1.dp,
                                            if (selected) ext.iceAccent else ext.cardBorder,
                                        ),
                                    ) {
                                        Row(
                                            Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            Text(
                                                suggestion.key,
                                                style = MaterialTheme.typography.labelMedium.merge(TabularNumStyle),
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (selected) ext.iceAccent else MaterialTheme.colorScheme.onSurface,
                                            )
                                            profile.catalogBv(suggestion.jumps.singleOrNull(), suggestion.baseValue)?.let { bv ->
                                                Text(
                                                    profile.formatBv(bv),
                                                    style = MaterialTheme.typography.labelSmall.merge(TabularNumStyle),
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            Text(
                                "勾选 2 周或 3 周单跳后，会自动推荐所有合法的二连跳、1Eu 三连跳与 +2A+SEQ 连续跳。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // 4. Compact optional preference & fatigue note card
            item(key = "prefs-card") {
                val quickNotes = listOf("后半程易疲劳", "连跳求稳", "开场放 2A", "不排 3Lo 连跳")
                SkatingCard {
                    Column(
                        Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("状态与编排偏好（可选）", style = MaterialTheme.typography.titleMedium)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            quickNotes.forEach { tag ->
                                val included = state.draft.situation.contains(tag)
                                Surface(
                                    onClick = {
                                        val next = if (included) {
                                            state.draft.situation.replace(tag, "").replace("；；", "；").trim('；', ' ')
                                        } else {
                                            listOf(state.draft.situation.trim(), tag).filter { it.isNotBlank() }.joinToString("；")
                                        }
                                        vm.updateSituation(next)
                                    },
                                    shape = RoundedCornerShape(999.dp),
                                    color = if (included) ext.iceAccentSoft else MaterialTheme.colorScheme.surfaceVariant,
                                ) {
                                    Text(
                                        text = tag,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (included) ext.iceAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        OutlinedTextField(
                            value = state.draft.situation,
                            onValueChange = vm::updateSituation,
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 2,
                            maxLines = 4,
                            placeholder = { Text("例如：3Lz+3T 很稳，110 秒后体力偏紧", style = MaterialTheme.typography.bodySmall) },
                            shape = RoundedCornerShape(12.dp),
                        )
                    }
                }
            }

            // 5. Saved plans strip
            if (state.plans.isNotEmpty()) {
                item(key = "saved-header") {
                    Text(
                        "已保存方案",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp, start = 2.dp),
                    )
                }
                items(state.plans, key = { it.id }) { plan ->
                    SkatingCard(
                        onClick = { vm.openPlan(plan) },
                        cornerRadius = 12.dp,
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            StatusPill(
                                text = if (plan.kind == "RECOVERY") "预案" else "主方案",
                                containerColor = if (plan.kind == "RECOVERY") ext.amberSoft else ext.iceAccentSoft,
                                contentColor = if (plan.kind == "RECOVERY") ext.amber else ext.iceAccent,
                            )
                            Column(Modifier.weight(1f)) {
                                Text(plan.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${plan.body.elements.size} 跳 · 版本 ${plan.revision}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Icon(Icons.Outlined.ChevronRight, "打开", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(4.dp)) }
        }

        // Clean Pinned Footer CTA (zero collision with bottom bar or keyboard)
        Surface(
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, ext.cardBorder),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = vm::newPlan,
                    modifier = Modifier.height(48.dp),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp),
                ) {
                    Text("空白编写", style = MaterialTheme.typography.labelLarge)
                }
                Button(
                    onClick = { vm.recommend(false) },
                    enabled = state.busy == null,
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (state.runId == null) "生成三档编排" else "继续查看编排", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }

    if (showComboSheet) {
        ComboBuilderBottomSheet(
            state = state,
            vm = vm,
            onDismiss = { showComboSheet = false },
        )
    }
}

@Composable
private fun ComboBuilderBottomSheet(
    state: CoachUiState,
    vm: CoachViewModel,
    onDismiss: () -> Unit,
) {
    val ext = SkatingThemeTokens.colors
    val profile = state.activeRuleProfile
    var input by rememberSaveable { mutableStateOf("") }
    var leadPick by remember { mutableStateOf(state.draft.selectedSingles.firstOrNull { it.startsWith("3") } ?: "3Lz") }
    var useEuler by remember { mutableStateOf(false) }

    LaunchedEffect(input) {
        vm.validateCombination(input)
        vm.refreshComboSuggestions(input)
    }

    val leadOptions = remember(state.draft.selectedSingles, profile) {
        val fromSelected = state.draft.selectedSingles
            .filter { (it.firstOrNull()?.digitToIntOrNull() ?: 1) >= 2 }
            .sortedByDescending { profile.catalogBv(it, LocalSkatingReference.baseValueOf(it)) ?: 0.0 }
        fromSelected.ifEmpty { listOf("3Lz", "3F", "3Lo", "3S", "3T", "2A") }
    }
    val tailOptions = remember(useEuler) {
        if (useEuler) listOf("3S", "3F", "2S", "2F")
        else listOf("3T", "3Lo", "2T", "2Lo", "2A+SEQ", "2T+2Lo")
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = {
            vm.refreshComboSuggestions("")
            onDismiss()
        },
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = ext.cardBorder) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("拼装或校验连跳", style = MaterialTheme.typography.headlineSmall)

            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("输入或搜索连跳 / 连续跳") },
                placeholder = { Text("例如 3Lo+3T、3F+1Eu+3S、3Lz+2A+SEQ") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                trailingIcon = {
                    if (input.isNotBlank()) {
                        IconButton(onClick = { input = "" }) {
                            Icon(Icons.Outlined.Close, "清空", Modifier.size(18.dp))
                        }
                    }
                },
            )

            // Live ISU validation & BV feedback banner!
            state.comboValidation?.let { res ->
                Surface(
                    shape = RoundedCornerShape(11.dp),
                    color = if (res.valid) ext.validGreenSoft else ext.roseSoft,
                    border = BorderStroke(1.dp, (if (res.valid) ext.validGreen else ext.rose).copy(alpha = 0.35f)),
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            if (res.valid) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = if (res.valid) ext.validGreen else ext.rose,
                        )
                        Text(
                            (if (profile.segment == "CUSTOM") res.message.substringBefore(" · BV ") else res.message)
                                .ifBlank { if (res.valid) "合法连跳" else "当前组合不符合 ISU 规则" },
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall.merge(TabularNumStyle),
                            color = if (res.valid) ext.validGreen else ext.rose,
                        )
                        if (res.valid) {
                            val targetKey = res.normalizedKey.ifBlank { input.trim() }
                            val already = SelectionEditor.isCombinationSelected(state.draft.selectedCombinations, targetKey)
                            FilledTonalButton(
                                onClick = {
                                    if (!already) vm.toggleCombination(targetKey)
                                    input = ""
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                shape = RoundedCornerShape(8.dp),
                            ) {
                                Text(if (already) "已添加" else "加入", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }

            // Guided tap composer (zero typing required!)
            Text("快速点选拼装", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                leadOptions.forEach { lead ->
                    val active = lead == leadPick
                    Surface(
                        onClick = { leadPick = lead },
                        shape = RoundedCornerShape(9.dp),
                        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Text(
                            lead,
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.labelLarge.merge(TabularNumStyle),
                            color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = useEuler,
                    onClick = { useEuler = !useEuler },
                    label = { Text("中间加 1Eu 连接跳") },
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                tailOptions.forEach { tail ->
                    val composed = if (useEuler) "$leadPick+1Eu+$tail" else "$leadPick+$tail"
                    val bv = profile.previewBv(
                        composed.removeSuffix("+SEQ").split('+').filter { it.isNotBlank() },
                    )
                    val selected = SelectionEditor.isCombinationSelected(state.draft.selectedCombinations, composed)
                    Surface(
                        onClick = { vm.toggleCombination(composed) },
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.primary else ext.cardBorder),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Text(
                                composed,
                                style = MaterialTheme.typography.labelMedium.merge(TabularNumStyle),
                                color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            )
                            bv?.let {
                                Text(
                                    profile.formatBv(it),
                                    style = MaterialTheme.typography.labelSmall.merge(TabularNumStyle),
                                    color = if (selected) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.8f) else ext.iceAccent,
                                )
                            }
                        }
                    }
                }
            }

            // Matching suggestions when searching
            if (input.isNotBlank() && state.comboSuggestions.isNotEmpty()) {
                Text("匹配候选", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    state.comboSuggestions.take(12).forEach { s ->
                        val chosen = SelectionEditor.isCombinationSelected(state.draft.selectedCombinations, s.key)
                        Surface(
                            onClick = { vm.toggleCombination(s.key) },
                            shape = RoundedCornerShape(10.dp),
                            color = if (chosen) ext.iceAccentSoft else MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, if (chosen) ext.iceAccent else ext.cardBorder),
                        ) {
                            Row(
                                Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(s.key, style = MaterialTheme.typography.labelMedium.merge(TabularNumStyle))
                                profile.catalogBv(s.jumps.singleOrNull(), s.baseValue)?.let { bv ->
                                    Text(profile.formatBv(bv), style = MaterialTheme.typography.labelSmall.merge(TabularNumStyle), color = ext.iceAccent)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
