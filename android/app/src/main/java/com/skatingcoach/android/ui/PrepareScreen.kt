@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package com.skatingcoach.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.skatingcoach.android.data.*
import kotlinx.coroutines.launch

internal fun CoachUiState.showGuestHint(): Boolean =
    accountScope == GUEST_DRAFT && !connected && destination == Destination.PREPARE &&
        draft == LocalDraft() && localRecoveries.isEmpty() && recoveryBody == null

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
    val structuredTarget = LayoutPreviewTarget(state.accountScope, state.draft, profile)
    val structuredClient = vm.connectedApi
    var showStructuredPreview by remember(structuredTarget, structuredClient) { mutableStateOf(false) }

    val cleanCatalog = remember(state.catalog) {
        state.catalog.filterNot { it.code.equals("1Eu", ignoreCase = true) }
    }
    val groupedSingles = remember(cleanCatalog) {
        cleanCatalog.groupBy { it.revolutions }.toSortedMap(compareByDescending { it })
    }
    val unlistedSingles = remember(cleanCatalog, state.draft.selectedSingles) {
        state.draft.selectedSingles - cleanCatalog.map { it.code }.toSet()
    }
    val leadFilters = remember(state.comboSuggestions) {
        val leads = state.comboSuggestions.mapNotNull { it.jumps.firstOrNull() }.distinct().take(6)
        listOf("全部") + leads
    }
    val activeLeadFilter = leadFilter.takeIf { it in leadFilters } ?: "全部"
    LaunchedEffect(leadFilters, state.comboSuggestionsLoading) {
        if (!state.comboSuggestionsLoading && leadFilter !in leadFilters) leadFilter = "全部"
    }
    val visibleSuggestions = remember(state.comboSuggestions, activeLeadFilter) {
        if (activeLeadFilter == "全部") {
            state.comboSuggestions.take(18)
        } else {
            state.comboSuggestions.filter { it.jumps.firstOrNull() == activeLeadFilter }.take(18)
        }
    }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Keep the draft accessible on first launch, including before connecting.
            if (!state.connected) {
                item(key = "offline-banner") {
                    BaikalGlassCard(
                        containerColor = ext.iceAccentSoft,
                        borderColor = ext.iceAccent.copy(alpha = 0.28f),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(Icons.Outlined.CloudOff, null, Modifier.size(18.dp), tint = ext.iceAccent)
                            Column(Modifier.weight(1f)) {
                                Text("离线草稿模式", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                Text(
                                    if (state.showGuestHint()) "可先勾选动作，连接服务后实时求解与算分。"
                                    else "草稿保存在本机，连接后可继续求解与算分。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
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

            // 1. Rule profile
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
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                profile.summary.ifBlank { "${profile.maxElements}跳 · 至多${profile.maxGroups}连跳 · 后${profile.bonusLastElements}跳×${profile.bonusMultiplier}" },
                                style = MaterialTheme.typography.bodySmall,
                                color = ext.iceAccent,
                                maxLines = 3,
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
                            Column(Modifier.weight(1f)) {
                                Text("可用单跳", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "已选 ${state.draft.selectedSingles.size} 项",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (state.draft.selectedSingles.isNotEmpty()) {
                                TextButton(
                                    onClick = vm::clearAllSingles,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                ) {
                                    Text("清空单跳", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        Text(
                            "选高周会补选低周。取消整组会移除该组及更高周的单跳，单独取消只影响该动作。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (state.singlesUndoCount > 0) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "已移除 ${state.singlesUndoCount} 项单跳",
                                    modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                TextButton(onClick = vm::undoSinglesRemoval) { Text("撤销") }
                            }
                        }
                        if (state.draft.globallyExcludedJumps.isNotEmpty()) {
                            Text("方案中全局禁用的动作（含连跳）", style = MaterialTheme.typography.labelLarge)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                state.draft.globallyExcludedJumps.forEach { code ->
                                    OutlinedButton(onClick = { vm.removeGlobalExclusion(code) }) {
                                        Text("解除 $code 禁用")
                                    }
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
                                            modifier = Modifier.size(48.dp).semantics {
                                                contentDescription = if (allSelected) "取消${rev}周及更高周单跳" else "全选${rev}周跳"
                                            },
                                        )
                                        val expandAction = if (expanded) "收起${rev}周跳" else "展开${rev}周跳"
                                        Row(
                                            Modifier.weight(1f)
                                                .clickable(role = Role.Button, onClickLabel = expandAction) {
                                                    expandedRev = if (expanded) -1 else rev
                                                }
                                                .heightIn(min = 48.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Box(Modifier.size(7.dp).clip(CircleShape).background(revColor))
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
                                            Spacer(Modifier.width(4.dp))
                                            Icon(
                                                if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                                contentDescription = null,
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
                                                    checked = chosen,
                                                    onCheckedChange = { vm.toggleSingle(jump.code) },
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
                                    if (expanded && selectedInGroup in 1 until jumps.size) {
                                        TextButton(onClick = { vm.clearFromGroup(rev) }) {
                                            Text("清除${rev}周及更高周单跳")
                                        }
                                    }
                                }
                            }
                        }

                        if (unlistedSingles.isNotEmpty()) {
                            Text("当前目录外的已选单跳", style = MaterialTheme.typography.labelLarge)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                unlistedSingles.forEach { code ->
                                    OutlinedButton(onClick = { vm.toggleSingle(code) }) { Text("移除 $code") }
                                }
                            }
                        }
                        if (state.draft.selectedSingles.size > unlistedSingles.size) {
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
                                onClick = { showComboSheet = true },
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
                                        checked = true,
                                        onCheckedChange = { vm.toggleCombination(combo) },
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
                                    val active = lead == activeLeadFilter
                                    Surface(
                                        selected = active,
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
                                        checked = selected,
                                        onCheckedChange = { vm.toggleCombination(suggestion.key) },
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
                                when {
                                    state.comboSuggestionsLoading -> "正在按当前选择更新候选…"
                                    state.draft.selectedSingles.isEmpty() -> "勾选单跳后可查看推荐，也可以直接添加自定义连跳。"
                                    else -> "当前选择暂无推荐连跳，可调整单跳或添加自定义连跳。"
                                },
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
                val notes = state.draft.situation.split('；')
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
                                val included = notes.any { it.trim() == tag }
                                Surface(
                                    checked = included,
                                    onCheckedChange = {
                                        val next = if (included) {
                                            notes.filterNot { it.trim() == tag }.joinToString("；")
                                        } else {
                                            if (state.draft.situation.isBlank()) tag else "${state.draft.situation}；$tag"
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

            item(key = "structured-preview") {
                SkatingCard {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("确定性编排试排", style = MaterialTheme.typography.titleMedium)
                        Text("仅使用已选动作与明确条件。试排不修改已保存方案或当前草稿。",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedButton(
                            onClick = { showStructuredPreview = true },
                            enabled = state.connected && structuredClient != null && state.busy == null &&
                                structuredTarget.actions.isNotEmpty() && structuredTarget.maxSlots > 0,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) { Text("按明确偏好试排") }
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
                                if (plan.body.elements.isNotEmpty()) Text(
                                    plan.body.elements.joinToString(" · ") { jumpNotation(it) },
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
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
                    onClick = { if (state.connected) vm.recommend(false) else onConnect() },
                    enabled = state.busy == null,
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    val actionLabel = when {
                        !state.connected -> "连接服务以生成编排"
                        state.runId != null -> "继续查看编排"
                        else -> "生成三档编排"
                    }
                    Text(actionLabel, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }

    if (showStructuredPreview && structuredClient != null && structuredTarget.isCurrent(state)) {
        StructuredLayoutDialog(
            target = structuredTarget, state = state, client = structuredClient,
            onDismiss = { showStructuredPreview = false },
            onAdopt = { result, index -> vm.adoptStructuredLayout(structuredTarget, result, index) },
            onSaveCopy = { result, index -> vm.saveStructuredLayoutCopy(structuredTarget, result, index, structuredClient) },
        )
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
    val query = input.trim().replace('＋', '+')
    val client = vm.connectedApi
    // Scope both requests to this input. Leaving the sheet cancels them and leaves plan recommendations intact.
    val matches by key(query, state.draft.selectedSingles, profile.id, client) {
        produceState<List<ComboSuggestion>?>(null) {
            if (query.isNotEmpty()) value = lookupComboSuggestions(client, state.draft.selectedSingles, profile.id, query)
        }
    }
    val isCombinationInput = '+' in query && !query.endsWith('+')
    val validation by key(query, profile, client) {
        produceState<ComboValidationResult?>(null) {
            if (isCombinationInput) value = validateCombination(client, query, profile)
        }
    }

    val leadOptions = remember(state.draft.selectedSingles, profile) {
        if (state.draft.selectedSingles.isEmpty()) listOf("3Lz", "3F", "3Lo", "3S", "3T", "2A")
        else LocalSkatingReference.selectedComboLeads(state.draft.selectedSingles, profile)
    }
    var leadPick by rememberSaveable(leadOptions) { mutableStateOf(leadOptions.firstOrNull().orEmpty()) }
    val allowEuler = leadPick.isNotEmpty() && !leadPick.startsWith("1") && profile.segment != "SP"
    var useEuler by rememberSaveable(allowEuler) { mutableStateOf(false) }
    val tailOptions = when {
        leadPick.isEmpty() -> emptyList()
        leadPick.startsWith("1") -> LocalSkatingReference.singleRotationTails(state.draft.selectedSingles)
        profile.segment == "SP" -> listOf("3T", "3Lo", "2T", "2Lo")
        useEuler -> listOf("3S", "3F", "2S", "2F")
        else -> listOf("3T", "3Lo", "2T", "2Lo", "2A+SEQ", "2T+2Lo")
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sheetScroll = rememberScrollState()
    val sheetScope = rememberCoroutineScope()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = { BottomSheetDefaults.DragHandle(color = ext.cardBorder) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(sheetScroll)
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
            if (isCombinationInput && validation == null) {
                Text("正在校验组合…", style = MaterialTheme.typography.bodySmall)
            }
            validation?.let { res ->
                Surface(
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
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
                                onClick = { vm.addCombination(targetKey) },
                                enabled = !already,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                shape = RoundedCornerShape(8.dp),
                            ) {
                                Text(if (already) "已添加" else "加入", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }

            // Matching suggestions when searching
            if (query.isNotEmpty() && matches.isNullOrEmpty()) {
                Text(
                    if (matches == null) "正在搜索候选…" else "暂无匹配候选，可输入完整组合校验。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!matches.isNullOrEmpty()) {
                Text("匹配候选", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    matches.orEmpty().take(12).forEach { s ->
                        val chosen = SelectionEditor.isCombinationSelected(state.draft.selectedCombinations, s.key)
                        Surface(
                            checked = chosen,
                            modifier = Modifier.semantics {
                                contentDescription = if (chosen) "移除匹配组合 ${s.key}" else "选入匹配组合 ${s.key}"
                            },
                            onCheckedChange = { vm.toggleCombination(s.key) },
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

            // Guided tap composer (zero typing required!)
            Text("快速拼装 · 选择首跳", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                leadOptions.forEach { lead ->
                    val active = lead == leadPick
                    Surface(
                        selected = active,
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

            if (allowEuler) {
                FilterChip(
                    selected = useEuler,
                    onClick = { useEuler = !useEuler },
                    label = { Text("中间加 1Eu 连接跳") },
                )
            }

            val composerHint = when {
                leadOptions.isEmpty() -> "当前短节目需要选择两周或更高周数的首跳。"
                tailOptions.isEmpty() -> "当前单跳缺少可接的一周 T 或 Lo，可直接输入完整组合。"
                else -> "点选组合进行校验，点已选组合可移除。"
            }
            Text(composerHint, style = MaterialTheme.typography.bodySmall)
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
                        selected = selected,
                        onClick = {
                            if (selected) {
                                vm.toggleCombination(composed)
                            } else {
                                input = composed
                                sheetScope.launch { sheetScroll.animateScrollTo(0) }
                            }
                        },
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


        }
    }
}
