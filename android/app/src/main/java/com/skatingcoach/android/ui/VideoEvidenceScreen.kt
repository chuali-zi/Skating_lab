@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.skatingcoach.android.ui

import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.skatingcoach.android.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun VideoEvidenceScreen(
    client: CoachApi?,
    source: KnowledgeItem?,
    initial: String?,
    onConnect: () -> Unit,
    attach: (VideoReview) -> Unit,
) {
    val ext = SkatingThemeTokens.colors
    val resolver = LocalContext.current.contentResolver
    val tasks = rememberCoroutineScope()
    var pendingSource by remember(source?.id) { mutableStateOf(source) }
    var uri by remember { mutableStateOf<Uri?>(null) }
    var fileName by remember(source?.id) { mutableStateOf(source?.title.orEmpty()) }
    var consent by remember { mutableStateOf(false) }
    var index by remember { mutableStateOf<VideoIndex?>(null) }
    var selected by remember(initial) { mutableStateOf(initial) }
    var refresh by remember { mutableIntStateOf(0) }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { chosen ->
        uri = chosen
        pendingSource = null
        consent = false
        fileName = chosen?.let {
            resolver.query(it, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } ?: ""
    }

    LaunchedEffect(client, refresh) {
        val c = client ?: return@LaunchedEffect
        try {
            index = c.get(CoachApi.VIDEO_PATH)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (client == null) {
            SkatingCard(containerColor = ext.iceAccentSoft, borderColor = ext.iceAccent.copy(alpha = 0.28f)) {
                Row(
                    Modifier.fillMaxWidth().padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(Icons.Outlined.CloudOff, null, Modifier.size(18.dp), tint = ext.iceAccent)
                    Text("连接服务后可上传训练短视频做关键帧观察复核。", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    FilledTonalButton(onClick = onConnect, modifier = Modifier.heightIn(min = 48.dp), shape = RoundedCornerShape(10.dp)) { Text("连接") }
                }
            }
            return
        }

        SkatingCard {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("训练视频关键帧复核", style = MaterialTheme.typography.titleMedium)
                Text(
                    "支持 1–10 秒、10 MiB 以内的 H.264 MP4 片段（≤ 1920×1080）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = { consent = false; pick.launch(arrayOf("video/mp4")) },
                    enabled = !sending,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = RoundedCornerShape(11.dp),
                ) {
                    Icon(Icons.Outlined.VideoLibrary, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("选择 MP4 片段")
                }

                if (pendingSource != null || uri != null) {
                    Text(fileName.ifBlank { "已选择视频片段" }, style = MaterialTheme.typography.titleSmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = consent, onCheckedChange = { consent = it }, enabled = !sending)
                        Text(
                            "授权将采样关键帧发送至云端视觉分析服务（仅发送图像帧，不上传原声）。",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(
                        onClick = {
                            sending = true; consent = false; error = null
                            tasks.launch {
                                try {
                                    val job = client.submitVideo(resolver, uri, pendingSource?.id)
                                    selected = job.id; uri = null; pendingSource = null; fileName = ""; refresh++
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    error = e.message
                                } finally {
                                    sending = false
                                }
                            }
                        },
                        enabled = index?.submission_enabled == true && consent && !sending,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(11.dp),
                    ) {
                        Text(if (sending) "正在提交采样…" else "开始关键帧观察")
                    }
                }
                if (index?.submission_enabled == false) {
                    Text("当前服务暂未开启视频采样，可继续浏览历史复核结果。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        error?.let {
            Surface(shape = RoundedCornerShape(12.dp), color = ext.roseSoft) {
                Text(it, Modifier.fillMaxWidth().padding(12.dp), style = MaterialTheme.typography.bodySmall, color = ext.rose)
            }
        }

        selected?.let { id ->
            key(id) {
                VideoDetail(
                    client = client,
                    id = id,
                    onChange = { refresh++ },
                    onDelete = { selected = null; refresh++ },
                    attach = attach,
                )
            }
        }

        SkatingCard {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("历史观察片段", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    IconButton(onClick = { refresh++ }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Outlined.Refresh, "刷新", Modifier.size(18.dp))
                    }
                }
                val jobs = index?.jobs.orEmpty()
                if (jobs.isEmpty()) {
                    Text("暂无历史视频片段。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    jobs.forEach { row ->
                        Surface(
                            onClick = { selected = row.id },
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected == row.id) ext.iceAccentSoft else MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, if (selected == row.id) ext.iceAccent else ext.cardBorder),
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(formatFriendlyDate(row.created_at), style = MaterialTheme.typography.bodySmall)
                                StatusPill(
                                    text = videoStatus(row.status),
                                    containerColor = MaterialTheme.colorScheme.surface,
                                    contentColor = ext.iceAccent,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoDetail(
    client: CoachApi,
    id: String,
    onChange: () -> Unit,
    onDelete: () -> Unit,
    attach: (VideoReview) -> Unit,
) {
    val ext = SkatingThemeTokens.colors
    var job by remember { mutableStateOf<VideoJob?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    val tasks = rememberCoroutineScope()

    LaunchedEffect(attempt) {
        try {
            error = null
            do {
                val current = client.get<VideoJob>("${CoachApi.VIDEO_PATH}/$id")
                job = current
                if (current.status !in setOf("queued", "running")) {
                    onChange(); break
                }
                delay(1600)
            } while (true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message; job = null
        }
    }

    SkatingCard {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(job?.let { videoStatus(it.status) } ?: "读取中…", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                IconButton(onClick = { attempt++ }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Outlined.Refresh, "重新读取", Modifier.size(18.dp))
                }
                if (job != null) {
                    IconButton(onClick = { confirmDelete = true }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Outlined.DeleteOutline, "删除片段", Modifier.size(18.dp), tint = ext.rose)
                    }
                }
            }
            job?.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = ext.rose) }
            error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = ext.rose) }

            job?.result?.let { clip ->
                Text(
                    "${clip.duration_seconds}s · ${clip.frame_timestamps_seconds.size} 关键帧",
                    style = MaterialTheme.typography.bodySmall.merge(TabularNumStyle),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                var frame by remember { mutableStateOf<Int?>(null) }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    clip.frame_timestamps_seconds.forEachIndexed { i, t ->
                        val active = frame == i
                        Surface(
                            onClick = { frame = i },
                            shape = RoundedCornerShape(9.dp),
                            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        ) {
                            Text(
                                "帧 ${i + 1} · ${t}s",
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                style = MaterialTheme.typography.labelMedium.merge(TabularNumStyle),
                                color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
                frame?.let { n ->
                    key(n) {
                        var pic by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
                        LaunchedEffect(n) {
                            try {
                                val bytes = client.videoFrame(id, n)
                                pic = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = e.message
                            }
                        }
                        pic?.let {
                            Image(
                                it,
                                contentDescription = "第 ${n + 1} 帧",
                                modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp).clip(RoundedCornerShape(12.dp)),
                            )
                        }
                    }
                }
                if ("SUBJECT_REVIEW_REQUIRED" in clip.quality_flags) {
                    Text("请查看关键帧并核对滑冰者主体。", style = MaterialTheme.typography.bodySmall, color = ext.amber)
                }
                if (clip.model_output.observations.isEmpty()) {
                    Text("未提取到可供采纳的动作观察。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                clip.model_output.observations.forEachIndexed { i, obs ->
                    val saved = job?.reviews?.firstOrNull { it.observation_index == i }
                    key(i, saved?.revision) {
                        ReviewEditor(client, id, i, obs, saved, onSaved = { job = null; attempt++ }, attach = attach)
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = { Text("删除视频片段？", style = MaterialTheme.typography.headlineSmall) },
            text = { Text("采样帧与复核记录将一并移除。", style = MaterialTheme.typography.bodySmall) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        tasks.launch {
                            try {
                                client.delete("${CoachApi.VIDEO_PATH}/$id"); onDelete()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = e.message
                            }
                        }
                    },
                ) { Text("删除", color = ext.rose) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
        )
    }
}

@Composable
private fun ReviewEditor(
    client: CoachApi,
    id: String,
    i: Int,
    obs: FrameObservation,
    saved: VideoReview?,
    onSaved: () -> Unit,
    attach: (VideoReview) -> Unit,
) {
    val ext = SkatingThemeTokens.colors
    var note by remember { mutableStateOf(saved?.capability_note ?: obs.visible_evidence) }
    var writing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val tasks = rememberCoroutineScope()

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, ext.cardBorder),
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("观察 ${i + 1} · ${obs.visible_evidence}", style = MaterialTheme.typography.titleSmall)
            val confidence = when (obs.confidence) { "high" -> "高"; "medium" -> "中"; else -> "低" }
            Text(
                "依据第 ${obs.frame_indices.joinToString("、") { (it + 1).toString() }} 帧 · 置信度 $confidence",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = note,
                onValueChange = { note = it.take(400) },
                modifier = Modifier.fillMaxWidth(),
                enabled = !writing,
                label = { Text("核对备注") },
                shape = RoundedCornerShape(10.dp),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("accept" to "采纳", "correct" to "纠正", "ignore" to "忽略").forEach { (decision, label) ->
                    FilledTonalButton(
                        enabled = !writing && (decision == "ignore" || note.isNotBlank()),
                        onClick = {
                            writing = true
                            tasks.launch {
                                try {
                                    client.reviewVideo(id, i, decision, note.trim().takeUnless { decision == "ignore" })
                                    onSaved()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    error = e.message
                                } finally {
                                    writing = false
                                }
                            }
                        },
                        shape = RoundedCornerShape(9.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    ) { Text(label, style = MaterialTheme.typography.labelMedium) }
                }
            }
            saved?.let { previous ->
                val tag = when (previous.decision) { "correct" -> "已纠正"; "accept" -> "已采纳"; else -> "已忽略" }
                Text("已保存第 ${previous.revision} 版 · $tag", style = MaterialTheme.typography.bodySmall, color = ext.validGreen)
                if (previous.capability_note != null) {
                    OutlinedButton(
                        onClick = { attach(previous) },
                        enabled = !writing && note.trim() == previous.capability_note,
                        shape = RoundedCornerShape(10.dp),
                    ) { Text("关联到失误预案") }
                }
            }
            error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = ext.rose) }
        }
    }
}

private fun videoStatus(value: String) = when (value) {
    "queued" -> "等待处理"
    "running" -> "正在分析"
    "completed" -> "已完成"
    "failed" -> "处理失败"
    else -> value
}
