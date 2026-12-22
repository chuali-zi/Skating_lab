@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.skatingcoach.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.skatingcoach.android.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
internal data class LayoutPreferenceFit(val lessStableCount: Int, val avoidedActionInSecondHalfCount: Int)

@Serializable
internal data class LayoutPreferenceMatch(val position: Int, val action: String)

@Serializable
internal data class LayoutPreferenceDetails(
    val lessStableActions: List<LayoutPreferenceMatch> = emptyList(),
    val avoidedActionsInSecondHalf: List<LayoutPreferenceMatch> = emptyList(),
)

@Serializable
internal data class StructuredLayoutCandidate(
    val elements: List<PlanElement>,
    val evaluation: Evaluation,
    val preferenceFit: LayoutPreferenceFit? = null,
    val preferenceDetails: LayoutPreferenceDetails? = null,
)

@Serializable
internal data class StructuredLayoutIssue(val code: String, val subject: String = "") {
    fun label(): String = when (code) {
        "NO_CONFIRMED_ACTIONS" -> "请选择可用动作"
        "REQUIRED_OR_FIXED_ACTION_FORBIDDEN" -> "固定动作含禁用动作"
        "REQUIRED_OR_FIXED_ACTION_NOT_SELECTED" -> "固定动作不在已选清单中"
        "INVALID_ACTION_CODE" -> "动作不符合当前规则"
        "INVALID_PREFERENCE_ACTION" -> "偏好动作格式无效"
        "CONFIRMED_RULE_PROFILE_REQUIRED" -> "请选择已确认的比赛规则"
        "CUSTOM_RULES_INCOMPLETE" -> "自定义规则资料不完整"
        "INPUT_TOO_LARGE", "PREFERENCES_TOO_LARGE" -> "已选动作过多，请缩小范围"
        else -> code
    }
}

@Serializable
internal data class StructuredLayoutResult(
    val outcome: String,
    val searchComplete: Boolean,
    val visitedNodes: Int = 0,
    val secondHalfStartIndex: Int? = null,
    val issues: List<StructuredLayoutIssue> = emptyList(),
    val candidates: List<StructuredLayoutCandidate> = emptyList(),
) {
    fun statusLabel(): String = when (outcome) {
        "FOUND" -> if (searchComplete) "已完成本次有约束搜索" else "已找到合法候选，搜索预算已用完，可能还有更好方案"
        "NO_LEGAL_LAYOUT" -> if (searchComplete) "已确认没有符合条件的合法编排" else "尚未确认是否有解"
        "SEARCH_BUDGET_EXHAUSTED" -> "搜索预算已用完，尚未找到方案"
        "INPUT_CONFLICT" -> "输入条件冲突，请检查动作与固定跳位"
        "RULES_UNRESOLVED" -> "当前规则资料不足，无法确认计分与合法性"
        else -> "未取得可用的求解结果"
    }
}

internal data class LayoutPreviewTarget(val accountScope: String, val draft: LocalDraft, val profile: RuleProfile) {
    val selection get() = SelectionEditor.planSelection(draft)
    val actions: List<String>
        get() {
            val s = selection
            val forbidden = s.globallyExcludedJumps.toSet()
            return (s.selectedSingles + s.selectedCombinations + s.selectedSequences).distinct()
                .filter { action -> action.removeSuffix("+SEQ").split('+').none { it in forbidden } }
                .sorted()
        }
    val maxSlots get() = profile.maxElements.coerceIn(0, 12)
    fun isCurrent(state: CoachUiState): Boolean =
        state.connected && state.destination == Destination.PREPARE &&
            state.accountScope == accountScope && state.draft == draft && state.activeRuleProfile == profile

    fun canAdopt(state: CoachUiState): Boolean = isCurrent(state) &&
        state.busy == null && state.runId == null && !state.recoveryMode && state.recoveryBody == null &&
        state.localRecoveries.isEmpty() && draft.planId == null && draft.elements.isEmpty() && !draft.contextInvalidated

    fun payload(input: LayoutPreviewInput): JsonObject {
        val allowed = actions.toSet()
        require(input.slots in 1..maxSlots && input.split in 0..input.slots)
        require(input.first == null || input.first in allowed)
        require(allowed.containsAll(input.unstable) && allowed.containsAll(input.avoidLate))
        return buildJsonObject {
            put("ruleProfileId", profile.id)
            (draft.ruleSet ?: profile.ruleSet)?.let { put("ruleSet", it) }
            put("selection", Json.encodeToJsonElement(selection))
            put("slots", input.slots)
            put("secondHalfStartIndex", input.split)
            input.first?.let { action -> put("conditions", buildJsonObject {
                put("fixedPositions", buildJsonObject { put("1", action) })
            }) }
            put("preferences", buildJsonObject {
                put("lessStableActions", Json.encodeToJsonElement(input.unstable.sorted()))
                put("avoidInSecondHalf", Json.encodeToJsonElement(input.avoidLate.sorted()))
            })
        }
    }
}

internal data class LayoutPreviewInput(
    val slots: Int, val split: Int, val first: String? = null,
    val unstable: Set<String> = emptySet(), val avoidLate: Set<String> = emptySet(),
)

internal fun StructuredLayoutResult.adoptableCandidate(index: Int): StructuredLayoutCandidate? {
    if (outcome != "FOUND") return null
    val candidate = candidates.getOrNull(index) ?: return null
    val split = secondHalfStartIndex ?: return null
    return candidate.takeIf {
        it.elements.isNotEmpty() && split in 0..it.elements.size &&
            it.evaluation.scoreComplete && it.evaluation.checksComplete && !it.evaluation.hasViolations &&
            it.evaluation.evaluatedTotal?.isFinite() == true
    }
}

@Composable
internal fun StructuredLayoutDialog(
    target: LayoutPreviewTarget,
    state: CoachUiState,
    client: CoachApi,
    onDismiss: () -> Unit,
    onAdopt: (StructuredLayoutResult, Int) -> Boolean,
) {
    val actions = remember(target) { target.actions }
    val initialSlots = target.maxSlots.coerceAtLeast(1)
    var input by remember(target) { mutableStateOf(LayoutPreviewInput(
        initialSlots, ProgramReorderHelper.effectiveSplitIndex(initialSlots, null, target.profile.bonusLastElements)
    )) }
    var result by remember(target) { mutableStateOf<StructuredLayoutResult?>(null) }
    var error by remember(target) { mutableStateOf<String?>(null) }
    var busy by remember(target) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    fun edit(next: LayoutPreviewInput) {
        input = next
        result = null
        error = null
    }
    LaunchedEffect(result) { if (result != null) scroll.scrollTo(0) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("按明确偏好试排") },
        text = {
            Column(Modifier.verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("直接计算合法编排。可选偏好只改变排序，固定首跳始终是硬条件。", style = MaterialTheme.typography.bodySmall)
                result?.let { output ->
                    Text(output.statusLabel(), style = MaterialTheme.typography.titleSmall)
                    output.issues.forEach { issue ->
                        Text(listOf(issue.label(), issue.subject).filter(String::isNotBlank).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall)
                    }
                    output.candidates.forEachIndexed { index, candidate ->
                        HorizontalDivider()
                        val order = candidate.elements.joinToString(" → ") { jumpNotation(it) }
                        val bv = candidate.evaluation.evaluatedTotal?.let(target.profile::formatBv) ?: "—"
                        Text("候选 ${index + 1} · $bv BV", style = MaterialTheme.typography.titleSmall)
                        Text(order, style = MaterialTheme.typography.bodyMedium)
                        candidate.preferenceFit?.let { fit ->
                            Text("不太稳 ${fit.lessStableCount} 项 · 后半程不宜 ${fit.avoidedActionInSecondHalfCount} 项",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        candidate.preferenceDetails?.let { detail ->
                            detail.lessStableActions.forEach { Text("第 ${it.position} 跳 ${it.action} · 不太稳", style = MaterialTheme.typography.bodySmall) }
                            detail.avoidedActionsInSecondHalf.forEach { Text("第 ${it.position} 跳 ${it.action} · 后半程不宜", style = MaterialTheme.typography.bodySmall) }
                        }
                        if (target.canAdopt(state) && output.adoptableCandidate(index) != null) {
                            OutlinedButton(onClick = { if (onAdopt(output, index)) onDismiss() }, enabled = !busy) {
                                Text("打开候选 ${index + 1} 到编排")
                            }
                        }
                    }
                    if (!target.canAdopt(state)) Text("现有编排、预案或待处理任务已保留；本次只供对比，不替换原稿。",
                        style = MaterialTheme.typography.bodySmall)
                    HorizontalDivider()
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Text("跳数", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    (1..target.maxSlots).forEach { count ->
                        FilterChip(selected = input.slots == count, enabled = !busy, onClick = {
                            edit(input.copy(slots = count, split = ProgramReorderHelper.effectiveSplitIndex(
                                count, null, target.profile.bonusLastElements)))
                        }, label = { Text("$count 跳") })
                    }
                }
                Text("后半程分界 · 按跳位，不需填秒数", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    (0..input.slots).forEach { split ->
                        FilterChip(selected = input.split == split, enabled = !busy,
                            onClick = { edit(input.copy(split = split)) },
                            label = { Text(if (split == input.slots) "无后半程" else "第 ${split + 1} 跳起") })
                    }
                }
                Text("固定首跳（可选）", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    FilterChip(selected = input.first == null, enabled = !busy,
                        onClick = { edit(input.copy(first = null)) }, label = { Text("不限首跳") })
                    actions.forEach { action ->
                        FilterChip(selected = input.first == action, enabled = !busy,
                            onClick = { edit(input.copy(first = if (input.first == action) null else action)) },
                            label = { Text("首跳 $action") })
                    }
                }
                Text("不太稳的完整动作（可多选）", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    actions.forEach { action ->
                        FilterChip(selected = action in input.unstable, enabled = !busy, onClick = {
                            edit(input.copy(unstable = if (action in input.unstable) input.unstable - action else input.unstable + action))
                        }, label = { Text("$action 不太稳") })
                    }
                }
                Text("后半程不宜的完整动作（可多选）", style = MaterialTheme.typography.titleSmall)
                if (input.split == input.slots) Text("本次没有后半程，此项不影响排序。", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    actions.forEach { action ->
                        FilterChip(selected = action in input.avoidLate, enabled = !busy, onClick = {
                            edit(input.copy(avoidLate = if (action in input.avoidLate) input.avoidLate - action else input.avoidLate + action))
                        }, label = { Text("$action 后半程不宜") })
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && actions.isNotEmpty() && target.maxSlots > 0, onClick = {
                val submitted = input
                result = null
                error = null
                busy = true
                scope.launch {
                    try {
                        result = client.post<StructuredLayoutResult>("/api/v1/scoring/solve-layout", target.payload(submitted))
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { error = e.message ?: "试排未完成，请重试。" }
                    finally { busy = false }
                }
            }) { Text(if (busy) "正在试排…" else "计算试排") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭试排") } },
    )
}
