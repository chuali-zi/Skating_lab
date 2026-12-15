@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.skatingcoach.android.ui

import android.net.Uri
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.skatingcoach.android.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ExpertScreen(
    client: CoachApi?,
    activeProfile: RuleProfile,
    onConnect: () -> Unit,
) {
    val ext = SkatingThemeTokens.colors
    val jobs = rememberCoroutineScope()
    val links = LocalUriHandler.current
    var question by remember { mutableStateOf("") }
    var reply by remember { mutableStateOf<ExpertResult?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val quickPrompts = listOf(
        "3T< 的基础分是多少？",
        "自由滑三周跳重复次数规则",
        "+2A+SEQ 连续跳如何计分？",
        "自由滑缺少 Axel 会扣什么分？",
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (client == null) {
            item {
                SkatingCard(containerColor = ext.iceAccentSoft, borderColor = ext.iceAccent.copy(alpha = 0.28f)) {
                    Row(
                        Modifier.fillMaxWidth().padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Icons.Outlined.CloudOff, null, Modifier.size(18.dp), tint = ext.iceAccent)
                        Text("连接服务后即可向花滑规则教练提问查证。", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        FilledTonalButton(onClick = onConnect, modifier = Modifier.heightIn(min = 48.dp), shape = RoundedCornerShape(10.dp)) { Text("连接") }
                    }
                }
            }
        }

        item {
            SkatingCard {
                Column(
                    Modifier.fillMaxWidth().padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text("花滑规则与技术问答", style = MaterialTheme.typography.titleMedium)
                        StatusPill(
                            text = activeProfile.shortLabel.ifBlank { "ISU 规则" },
                            containerColor = ext.iceAccentSoft,
                            contentColor = ext.iceAccent,
                        )
                    }

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        quickPrompts.forEach { sample ->
                            Surface(
                                onClick = { question = sample; reply = null },
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                            ) {
                                Box(
                                    Modifier.heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 6.dp),
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    Text(
                                        sample, style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = question,
                        onValueChange = { question = it.take(1200); reply = null },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy && client != null,
                        label = { Text("输入你想核查的规则或分值问题") },
                        placeholder = { Text("例如：2026/27 自由滑 1Eu 与 +SEQ 能否同时用？") },
                        minLines = 2,
                        shape = RoundedCornerShape(12.dp),
                    )

                    Button(
                        onClick = {
                            val c = client ?: return@Button
                            busy = true; error = null; reply = null
                            jobs.launch {
                                try {
                                    reply = c.get("/api/v1/knowledge/expert?q=${Uri.encode(question)}&competitionKey=${Uri.encode(activeProfile.id)}")
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    error = e.message
                                } finally {
                                    busy = false
                                }
                            }
                        },
                        enabled = client != null && question.isNotBlank() && !busy,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(11.dp),
                    ) {
                        if (busy) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                            Spacer(Modifier.width(8.dp))
                            Text("正在查阅官方条款…")
                        } else {
                            Icon(Icons.Outlined.Search, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("查证并回答")
                        }
                    }
                }
            }
        }

        error?.let { msg ->
            item {
                Surface(shape = RoundedCornerShape(12.dp), color = ext.roseSoft) {
                    Text(msg, Modifier.fillMaxWidth().padding(12.dp), style = MaterialTheme.typography.bodySmall, color = ext.rose)
                }
            }
        }

        reply?.let { result ->
            item {
                val (badgeLabel, badgeBg, badgeFg) = when (result.status) {
                    "matched" -> Triple("已核实条款", ext.validGreenSoft, ext.validGreen)
                    "conflict" -> Triple("存在口径差异", ext.amberSoft, ext.amber)
                    "non_current" -> Triple("需核对现行赛季", ext.amberSoft, ext.amber)
                    else -> Triple("暂未收录", MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
                }
                SkatingCard {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("核查结论", style = MaterialTheme.typography.titleMedium)
                            StatusPill(badgeLabel, badgeBg, badgeFg)
                        }
                        if (result.answers.isEmpty()) {
                            Text(
                                if (result.reason == "unsupported_scope") "当前赛季、组别或赛段暂未收录该项细则。" else "现有已核资料不足以直接给出确定结论。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            result.answers.forEach { answer ->
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(answer.text, style = MaterialTheme.typography.bodyLarge)
                                    if (answer.conditions.isNotBlank()) {
                                        Text(
                                            answer.conditions,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }

                        if (result.evidence.isNotEmpty()) {
                            HorizontalDivider(color = ext.cardBorder)
                            Text("规则出处", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            result.evidence.forEach { hit ->
                                Surface(
                                    onClick = { hit.sourceUrl?.takeIf { it.startsWith("https://") }?.let(links::openUri) },
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    border = BorderStroke(1.dp, ext.cardBorder),
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Icon(Icons.Outlined.Description, null, Modifier.size(16.dp), tint = ext.iceAccent)
                                        Text(
                                            "${hit.title} · ${hit.locator}",
                                            modifier = Modifier.weight(1f),
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (hit.sourceUrl?.startsWith("https://") == true) {
                                            Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
