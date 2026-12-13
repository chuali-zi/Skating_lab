@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package com.skatingcoach.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.skatingcoach.android.data.MemoryItem

@Composable
internal fun MemoryScreen(
    state: CoachUiState,
    vm: CoachViewModel,
    onOpenConnection: () -> Unit,
) {
    val ext = SkatingThemeTokens.colors
    var categoryFilter by rememberSaveable { mutableStateOf("全部") }
    var showAddSheet by rememberSaveable { mutableStateOf(false) }
    var editing by remember { mutableStateOf<MemoryItem?>(null) }
    var forgetting by remember { mutableStateOf<MemoryItem?>(null) }
    var corrected by rememberSaveable { mutableStateOf("") }

    val categories = listOf("全部", "能力", "体能", "偏好", "目标")
    val filteredMemories = remember(state.memories, categoryFilter) {
        state.memories.asReversed().filter { item ->
            categoryFilter == "全部" || friendlyMemoryCategory(item.kind) == categoryFilter
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "athlete-header") {
            RinkBoard {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Icons.Outlined.IceSkating, null, Modifier.size(26.dp), tint = Rink.ice)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                state.displayName.ifBlank { "花滑选手档案" },
                                style = MaterialTheme.typography.headlineSmall,
                            )
                            Text(state.activeRuleProfile.shortLabel, style = MaterialTheme.typography.labelMedium, color = Rink.secondary)
                        }
                        Surface(
                            onClick = onOpenConnection, shape = RoundedCornerShape(12.dp),
                            color = Rink.inset, contentColor = Rink.ice,
                        ) {
                            Row(
                                Modifier.heightIn(min = 48.dp).padding(horizontal = 11.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(if (state.connected) Icons.Outlined.Settings else Icons.Outlined.CloudOff, "服务设置", Modifier.size(18.dp))
                                Text(if (state.connected) "服务" else "连接", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                    HorizontalDivider(color = Rink.secondary.copy(alpha = .3f))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        listOf("选手记录" to state.memories.size, "已存方案" to state.plans.size).forEach { (label, count) ->
                            Column(Modifier.weight(1f)) {
                                Text(label, style = MaterialTheme.typography.labelMedium, color = Rink.secondary)
                                Text(count.toString(), style = MaterialTheme.typography.headlineMedium.merge(TabularNumStyle))
                            }
                        }
                    }
                }
            }
        }

        if (state.accountScope != GUEST_DRAFT) {
            item(key = "logout") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                    Text("退出后隐藏此账号在本机的编排和预案。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (state.connected) {
                            TextButton(onClick = vm::editOffline, modifier = Modifier.heightIn(min = 48.dp), enabled = state.busy == null) {
                                Icon(Icons.Outlined.CloudOff, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("离线编辑")
                            }
                        }
                        TextButton(onClick = vm::logout, modifier = Modifier.heightIn(min = 48.dp), enabled = state.busy == null) {
                            Text("退出账号")
                        }
                    }
                    HorizontalDivider(color = ext.cardBorder)
                }
            }
        }

        // Category pills + Add memory action
        item(key = "category-bar") {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    categories.forEach { cat ->
                        val active = cat == categoryFilter
                        Surface(
                            onClick = { categoryFilter = cat },
                            modifier = Modifier.semantics { selected = active },
                            shape = RoundedCornerShape(999.dp),
                            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, if (active) MaterialTheme.colorScheme.primary else ext.cardBorder),
                        ) {
                            Box(Modifier.defaultMinSize(minWidth = 52.dp, minHeight = 48.dp), contentAlignment = Alignment.Center) {
                                Text(
                                    cat, modifier = Modifier.padding(horizontal = 10.dp),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                    color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.width(8.dp))
                FilledTonalIconButton(
                    onClick = { showAddSheet = true },
                    enabled = state.connected && state.busy == null,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(Icons.Outlined.Add, "补充档案", Modifier.size(18.dp))
                }
            }
        }

        if (filteredMemories.isEmpty()) {
            item {
                SkatingCard {
                    Column(
                        Modifier.fillMaxWidth().padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Icons.Outlined.EditNote, null, Modifier.size(30.dp), tint = ext.iceAccent)
                        Text("暂无对应能力画像", style = MaterialTheme.typography.titleLarge)
                        Text(
                            if (state.connected) "点 + 记录哪组连跳最稳、后半程何时容易疲劳。之后可以修改或忘记。"
                            else "连接服务后，可以记录跳跃稳定性、后半程体能和编排偏好。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else {
            items(filteredMemories, key = { it.id }) { item ->
                val catLabel = friendlyMemoryCategory(item.kind)
                val dateLabel = formatFriendlyDate(item.observedAt)
                SkatingCard(cornerRadius = 13.dp) {
                    Column(Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            StatusPill(catLabel, ext.iceAccentSoft, ext.iceAccent)
                            Text(
                                listOfNotNull(
                                    friendlySourceLabel(item.evidenceKind),
                                    dateLabel.takeIf { it.isNotBlank() },
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Text(item.statement, style = MaterialTheme.typography.bodyLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(
                                onClick = { vm.readMemorySource(item.id) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            ) { Text("来源", style = MaterialTheme.typography.labelMedium) }
                            TextButton(
                                onClick = { editing = item; corrected = item.statement },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            ) { Text("纠正", style = MaterialTheme.typography.labelMedium) }
                            TextButton(
                                onClick = { forgetting = item },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            ) { Text("忘记", style = MaterialTheme.typography.labelMedium, color = ext.rose) }
                        }
                    }
                }
            }
        }
    }

    if (showAddSheet) {
        var newStatement by rememberSaveable { mutableStateOf("") }
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showAddSheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
            dragHandle = { BottomSheetDefaults.DragHandle(color = ext.cardBorder) },
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("补充选手画像", style = MaterialTheme.typography.headlineSmall)
                OutlinedTextField(
                    value = newStatement,
                    onValueChange = { newStatement = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                    label = { Text("长期能力、体能或偏好描述") },
                    placeholder = { Text("例如：3Lz+3T 稳定；自由滑后半程更偏好稳健单跳。") },
                    shape = RoundedCornerShape(12.dp),
                )
                Button(
                    onClick = {
                        val submitted = newStatement
                        vm.addMemory(submitted.trim()) { if (newStatement == submitted) showAddSheet = false }
                    },
                    enabled = newStatement.isNotBlank() && state.busy == null,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                ) { Text("保存至档案", fontWeight = FontWeight.SemiBold) }
            }
        }
    }

    editing?.let { item ->
        AlertDialog(
            onDismissRequest = { editing = null },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = { Text("纠正这条记录", style = MaterialTheme.typography.headlineSmall) },
            text = {
                OutlinedTextField(
                    value = corrected,
                    onValueChange = { corrected = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                    label = { Text("更新后的表述") },
                    shape = RoundedCornerShape(12.dp),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val submitted = corrected
                        vm.correctMemory(item, submitted.trim()) { if (corrected == submitted && editing?.id == item.id) editing = null }
                    },
                    enabled = corrected.isNotBlank() && state.busy == null,
                    shape = RoundedCornerShape(10.dp),
                ) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("取消") } },
        )
    }

    forgetting?.let { item ->
        AlertDialog(
            onDismissRequest = { forgetting = null },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = { Text("停止使用这条档案？", style = MaterialTheme.typography.headlineSmall) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(item.statement, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                    Text("后续编排将不再参考此记录。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = {
                TextButton(onClick = { vm.forgetMemory(item); forgetting = null }) {
                    Text("忘记", color = ext.rose)
                }
            },
            dismissButton = { TextButton(onClick = { forgetting = null }) { Text("取消") } },
        )
    }
}

internal fun friendlyMemoryCategory(kind: String): String = when (kind.lowercase()) {
    "capability", "jump_capability", "skill" -> "能力"
    "state", "fatigue", "injury", "condition" -> "体能"
    "preference", "style" -> "偏好"
    "goal", "target", "competition" -> "目标"
    else -> "能力"
}

internal fun friendlySourceLabel(kind: String): String = when (kind.lowercase()) {
    "user_report" -> "本人描述"
    "coach_report" -> "教练记录"
    "video_observation" -> "视频观察"
    "inference" -> "待核实"
    else -> "个人记录"
}

internal fun friendlyStatusLabel(status: String): String = when (status.lowercase()) {
    "ready", "available" -> "可使用"
    "active" -> "有效"
    "candidate" -> "待确认"
    "partial", "partial_ready" -> "部分可用"
    "processing", "queued", "pending", "received" -> "处理中"
    "awaiting_visual" -> "待视频复核"
    "failed" -> "待重试"
    "disputed" -> "待核对"
    "expired" -> "已过期"
    "superseded" -> "已更新"
    "retracted", "forgotten" -> "已停用"
    else -> status.ifBlank { "已接收" }
}

internal fun formatFriendlyDate(iso: String?): String {
    if (iso.isNullOrBlank() || iso.length < 10) return ""
    val month = iso.substring(5, 7).trimStart('0')
    val day = iso.substring(8, 10).trimStart('0')
    return "${month}月${day}日"
}
