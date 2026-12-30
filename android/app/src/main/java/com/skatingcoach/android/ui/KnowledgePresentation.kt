package com.skatingcoach.android.ui

import com.skatingcoach.android.data.KnowledgeItem

/** Retrieval status is not a claim that supplied rules are executable or verified. */
internal fun knowledgeStatusLabel(item: KnowledgeItem): String = when (item.status.lowercase()) {
    "ready", "available" -> "文字可检索"
    "partial", "partial_ready" -> "部分文字可检索"
    "awaiting_visual" -> "待识别复核"
    else -> friendlyStatusLabel(item.status)
}

internal fun knowledgeScopeLabel(item: KnowledgeItem): String =
    item.competitionKey?.takeIf { it.isNotBlank() }?.let { "适用比赛：$it" } ?: "适用范围：通用资料"

internal fun knowledgeReviewMessage(item: KnowledgeItem): String = when (item.status.lowercase()) {
    "partial", "partial_ready" -> "已保留提取到的文字。版式、图片、表格及缺失条款仍需复核；请补充不清楚的部分。"
    "awaiting_visual" -> "原文件已保存，暂未提取到可靠文字。可补充文字说明或更清晰的资料。"
    "failed" -> "资料处理未完成。可刷新查看状态，或补充文字说明与清晰文件。"
    "ready", "available" -> "以下是可检索的资料文字；特殊计分与例外条款仍需核对，未自动替换计分规则。"
    "superseded" -> "这是历史资料版本，请核对当前版本。"
    else -> "资料正在处理，可刷新查看进度。"
}
