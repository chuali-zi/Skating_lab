@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package com.skatingcoach.android.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.skatingcoach.android.data.*

@Composable
internal fun KnowledgeScreen(
    state: CoachUiState,
    vm: CoachViewModel,
    onConnect: () -> Unit,
) {
    val ext = SkatingThemeTokens.colors
    var subTab by rememberSaveable { mutableIntStateOf(0) } // 0=问教练, 1=我的资料, 2=视频观察
    var videoSource by remember { mutableStateOf<KnowledgeItem?>(null) }

    LaunchedEffect(state.videoJobToOpen) {
        if (state.videoJobToOpen != null) subTab = 2
    }

    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            IcePillSwitch(
                options = listOf("问教练", "我的资料", "视频观察"),
                selectedIndex = subTab,
                onSelect = { idx ->
                    subTab = idx
                    if (idx != 2) {
                        videoSource = null
                        vm.closeVideo()
                    }
                },
            )
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (subTab) {
                0 -> ExpertScreen(
                    client = vm.connectedApi,
                    activeProfile = state.activeRuleProfile,
                    onConnect = onConnect,
                )

                1 -> DocumentsSubTab(
                    state = state,
                    vm = vm,
                    onOpenVideoReview = { item ->
                        videoSource = item
                        subTab = 2
                    },
                )

                2 -> VideoEvidenceScreen(
                    client = vm.connectedApi,
                    source = videoSource,
                    initial = state.videoJobToOpen,
                    onConnect = onConnect,
                    attach = vm::attachVideo,
                )
            }
        }
    }
}

@Composable
private fun DocumentsSubTab(
    state: CoachUiState,
    vm: CoachViewModel,
    onOpenVideoReview: (KnowledgeItem) -> Unit,
) {
    val ext = SkatingThemeTokens.colors
    val uriHandler = LocalUriHandler.current
    var showAddTextSheet by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var deleting by remember { mutableStateOf<KnowledgeItem?>(null) }
    var showProfessional by rememberSaveable { mutableStateOf(false) }
    val upload = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(vm::uploadKnowledge)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Top quick actions + search
        item {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("当前比赛：${state.draft.competition}", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("录入及搜索按当前比赛关联，通用资料也可检索。", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { showAddTextSheet = true },
                    enabled = state.busy == null && state.connected,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    shape = RoundedCornerShape(11.dp),
                ) {
                    Icon(Icons.Outlined.EditNote, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("录入规则/笔记")
                }
                OutlinedButton(
                    onClick = { upload.launch(arrayOf("*/*")) },
                    enabled = state.busy == null && state.connected,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    shape = RoundedCornerShape(11.dp),
                ) {
                    Icon(Icons.Outlined.UploadFile, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("上传文件")
                }
            }
        }

        item {
            OutlinedTextField(
                value = query,
                onValueChange = { if (it != query) { query = it; vm.clearKnowledgeSearch() } },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("在已上传资料中检索条款…", style = MaterialTheme.typography.bodySmall) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = ""; vm.clearKnowledgeSearch() }, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Outlined.Close, "清空检索词")
                            }
                        }
                        IconButton(onClick = { vm.searchKnowledge(query) }, enabled = state.connected && state.busy == null && query.isNotBlank(), modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Outlined.Search, "搜索资料")
                        }
                    }
                },
            )
        }

        state.searchResult?.takeIf { state.searchScope == state.draft.competition && state.submittedSearchQuery == query }?.let { result ->
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(if (result.mode == "lexical") "检索方式：关键词" else if (result.mode == "hybrid") "检索方式：混合检索" else "检索结果",
                        style = MaterialTheme.typography.labelMedium)
                    Text("本次命中：${result.items.size} 条", style = MaterialTheme.typography.labelMedium)
                    result.warnings.forEach { warning ->
                        Text(warning, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (result.items.isEmpty()) {
                item { Text("未找到匹配内容，可换关键词或补充资料。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            items(result.items, key = { "search-${it.id}" }) { hit ->
                SkatingCard(onClick = { vm.readKnowledge(hit.sourceId) }, cornerRadius = 12.dp) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(hit.title, style = MaterialTheme.typography.titleSmall)
                        state.knowledge.firstOrNull { it.id == hit.sourceId }?.let { source ->
                            Text(knowledgeScopeLabel(source), style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (hit.locator.isNotBlank()) Text(hit.locator, style = MaterialTheme.typography.labelSmall, color = ext.iceAccent)
                        Text(hit.text, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        if (query.isNotBlank() && (state.searchResult == null || state.searchScope != state.draft.competition || state.submittedSearchQuery != query)) {
            item { Text("请按当前比赛重新搜索。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }

        item {
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("全部个人资料（${state.knowledge.size}）", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                IconButton(onClick = vm::refresh, enabled = state.busy == null && state.connected, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Outlined.Refresh, "刷新", Modifier.size(18.dp))
                }
            }
        }

        if (state.knowledge.isEmpty()) {
            item {
                SkatingCard {
                    Column(Modifier.fillMaxWidth().padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("还没有上传个人资料", style = MaterialTheme.typography.titleSmall)
                        Text("比赛补充通知、教练笔记或规则截图都可以添加到这里。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        } else {
            items(state.knowledge, key = { it.id }) { item ->
                SkatingCard(onClick = { vm.readKnowledge(item.id) }, cornerRadius = 13.dp) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StatusPill(
                                text = knowledgeStatusLabel(item),
                                containerColor = if (item.status.lowercase() in setOf("ready", "available")) ext.validGreenSoft else ext.iceAccentSoft,
                                contentColor = if (item.status.lowercase() in setOf("ready", "available")) ext.validGreen else ext.iceAccent,
                            )
                            if (!item.competitionKey.isNullOrBlank() && item.competitionKey != state.draft.competition) {
                                Text("其他比赛", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Text(knowledgeScopeLabel(item), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (item.status == "awaiting_visual") {
                                TextButton(onClick = { onOpenVideoReview(item) }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                                    Text("若为视频，复核", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                            TextButton(onClick = { vm.readKnowledge(item.id) }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                                Text("查看原文", style = MaterialTheme.typography.labelMedium)
                            }
                            TextButton(onClick = { deleting = item }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                                Text("撤回", style = MaterialTheme.typography.labelMedium, color = ext.rose)
                            }
                        }
                    }
                }
            }
        }

        if (state.professionalSources.isNotEmpty()) {
            item {
                Surface(
                    onClick = { showProfessional = !showProfessional },
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                ) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("官方专业规则库（${state.professionalSources.size}）", style = MaterialTheme.typography.labelLarge)
                        Icon(if (showProfessional) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, Modifier.size(18.dp))
                    }
                }
            }
            if (showProfessional) {
                items(state.professionalSources, key = { it.id }) { src ->
                    SkatingCard(cornerRadius = 12.dp) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(src.title, style = MaterialTheme.typography.titleSmall)
                            Text(
                                listOfNotNull(src.publisher.takeIf { it.isNotBlank() }, src.season).joinToString(" · "),
                                style = MaterialTheme.typography.labelMedium,
                                color = ext.iceAccent,
                            )
                            Text(src.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (src.url.startsWith("https://")) {
                                TextButton(
                                    onClick = { uriHandler.openUri(src.url) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                                ) {
                                    Text("打开官方文档", style = MaterialTheme.typography.labelMedium)
                                    Spacer(Modifier.width(4.dp))
                                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.size(14.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddTextSheet) {
        var title by rememberSaveable { mutableStateOf("") }
        var body by rememberSaveable { mutableStateOf("") }
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showAddTextSheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
            dragHandle = { SheetGrip() },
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
                Text("录入自定义规则或笔记", style = MaterialTheme.typography.headlineSmall)
                Text("关联比赛：${state.draft.competition}。可直接填写零散说明，不需要固定格式。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("标题（可选）") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                )
                OutlinedTextField(
                    value = body,
                    onValueChange = { body = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("正文内容") },
                    placeholder = { Text("粘贴比赛补充规程、特殊计分要求或训练笔记…") },
                    minLines = 4,
                    shape = RoundedCornerShape(12.dp),
                )
                Button(
                    onClick = {
                        val submittedTitle = title
                        val submittedBody = body
                        vm.addKnowledge(submittedTitle, submittedBody) {
                            if (title == submittedTitle && body == submittedBody) showAddTextSheet = false
                        }
                    },
                    enabled = body.isNotBlank() && state.busy == null,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                ) { Text("提交资料") }
            }
        }
    }

    deleting?.let { item ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = { Text("撤回这份资料？", style = MaterialTheme.typography.headlineSmall) },
            text = { Text("后续建议将停止使用「${item.title}」。", style = MaterialTheme.typography.bodySmall) },
            confirmButton = {
                TextButton(onClick = { vm.deleteKnowledge(item.id); deleting = null }) {
                    Text("撤回", color = ext.rose)
                }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
        )
    }
}
