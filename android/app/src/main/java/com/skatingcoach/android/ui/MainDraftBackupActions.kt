package com.skatingcoach.android.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun MainDraftBackupActions(state: CoachUiState, vm: CoachViewModel) {
    var exportTarget by remember { mutableStateOf<MainBackupTarget?>(null) }
    var importTarget by remember { mutableStateOf<MainBackupTarget?>(null) }
    var picked by remember { mutableStateOf<Uri?>(null) }
    var show by remember { mutableStateOf(false) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val target = exportTarget
        exportTarget = null
        if (uri != null && target != null) vm.exportMainBackup(uri, target)
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        picked = uri
        if (uri == null) importTarget = null
    }
    IconButton(onClick = { show = true }, enabled = state.busy == null, modifier = Modifier.size(44.dp)) {
        Icon(Icons.Outlined.SaveAlt, contentDescription = "本机草稿备份")
    }
    if (show) {
        AlertDialog(
            onDismissRequest = { show = false },
            title = { Text("主编排备份与恢复") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("导出当前主编排的动作、时间、分界、已选动作及文字到你选择的 JSON 文件。文件不含登录凭据、云端方案 ID 或失误预案，请自行妥善保管。")
                    Text("恢复仅支持相同账号和服务、相同规则快照；访客文件仅在访客模式恢复。恢复为独立本机草稿，不覆盖云端。")
                    if (!state.canRestoreMainBackup()) Text("当前编排并非空白，不能覆盖恢复。", color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                Column {
                    TextButton(
                        enabled = state.busy == null && (state.draft.elements.isNotEmpty() || state.draft.selectedSingles.isNotEmpty() ||
                            state.draft.selectedCombinations.isNotEmpty() || state.draft.selectedSequences.isNotEmpty()),
                        onClick = {
                            val target = MainBackupTarget(state.accountScope, state.draft)
                            if (vm.prepareMainBackup(target)) {
                                exportTarget = target
                                show = false
                                export.launch("skating-main-draft.json")
                            }
                        },
                    ) { Text("导出主编排") }
                    TextButton(enabled = state.busy == null && state.canRestoreMainBackup(), onClick = {
                        importTarget = MainBackupTarget(state.accountScope, state.draft)
                        show = false
                        import.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                    }) { Text("选择备份文件") }
                }
            },
            dismissButton = { TextButton(onClick = { show = false }) { Text("关闭") } },
        )
    }
    val uri = picked
    val target = importTarget
    if (uri != null && target != null) {
        AlertDialog(
            onDismissRequest = { picked = null; importTarget = null },
            title = { Text("恢复独立本机草稿？") },
            text = { Text("从所选文件恢复到当前空白编排。不会关联原云端方案或自动保存，规则或来源不一致时拒绝恢复。") },
            confirmButton = {
                TextButton(enabled = state.busy == null && target.matches(state) && state.canRestoreMainBackup(), onClick = {
                    picked = null; importTarget = null
                    vm.importMainBackup(uri, target)
                }) { Text("确认恢复草稿") }
            },
            dismissButton = { TextButton(onClick = { picked = null; importTarget = null }) { Text("取消") } },
        )
    }
}
