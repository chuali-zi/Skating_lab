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
internal data class LayoutPreferenceFit(
    val lessStableCount: Int, val avoidedActionInSecondHalfCount: Int,
    val preferredActionCount: Int? = null, val preferredActionTotal: Int? = null,
)

@Serializable
internal data class LayoutPreferenceMatch(val position: Int, val action: String)

@Serializable
internal data class LayoutPreferenceDetails(
    val lessStableActions: List<LayoutPreferenceMatch> = emptyList(),
    val avoidedActionsInSecondHalf: List<LayoutPreferenceMatch> = emptyList(),
    val preferredActions: List<LayoutPreferenceMatch> = emptyList(),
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
        "REQUIRED_OR_FIXED_ACTION_FORBIDDEN" -> "必选或固定动作与禁用条件冲突"
        "REQUIRED_OR_FIXED_ACTION_NOT_SELECTED" -> "必选或固定动作不在已选清单中"
        "NOT_ENOUGH_FREE_POSITIONS" -> "剩余跳位不足以容纳全部必选动作"
        "FIXED_POSITION_OUT_OF_RANGE" -> "固定跳位超出编排范围"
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
        "INPUT_CONFLICT" -> "输入条件冲突，请检查必选、禁用与固定跳位"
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

    fun canSaveCopy(state: CoachUiState): Boolean = isCurrent(state) &&
        state.busy == null && state.runId == null && !state.recoveryMode &&
        draft.elements.isNotEmpty() && !draft.contextInvalidated

    val baselineSplit: Int
        get() = ProgramReorderHelper.effectiveSplitIndex(draft.elements.size, draft.secondHalfStartIndex, profile.bonusLastElements)

    fun baselinePayload(): JsonObject = buildJsonObject {
        require(draft.elements.isNotEmpty())
        put("elements", Json.encodeToJsonElement(draft.elements))
        put("ruleProfileId", profile.id)
        put("ruleSet", draft.ruleSet ?: profile.ruleSet ?: JsonNull)
        put("selection", Json.encodeToJsonElement(selection))
        put("secondHalfStartIndex", baselineSplit)
    }

    fun candidateBody(result: StructuredLayoutResult, index: Int): PlanBody? {
        val choice = result.adoptableCandidate(index) ?: return null
        return PlanBody(elements = choice.elements, ruleProfileId = profile.id,
            ruleSet = draft.ruleSet ?: profile.ruleSet, selection = selection,
            secondHalfStartIndex = result.secondHalfStartIndex)
    }

    /** A positional estimate cannot be subtracted from a timed or differently segmented plan. */
    fun comparableDelta(baseline: Evaluation?, result: StructuredLayoutResult, index: Int): Double? {
        val candidate = result.adoptableCandidate(index) ?: return null
        val evaluated = candidate.evaluation
        val before = baseline ?: return null
        val total = before.evaluatedTotal?.takeIf { it.isFinite() } ?: return null
        if (!before.scoreComplete || !before.checksComplete || before.hasViolations ||
            before.ruleSetId.isNullOrBlank() || before.ruleVersion.isNullOrBlank() || before.scoreMode.isNullOrBlank() ||
            before.ruleSetId != evaluated.ruleSetId || before.ruleVersion != evaluated.ruleVersion ||
            before.scoreMode != evaluated.scoreMode ||
            draft.elements.size != candidate.elements.size || baselineSplit != result.secondHalfStartIndex ||
            before.effectiveSecondHalfStartIndex != evaluated.effectiveSecondHalfStartIndex ||
            draft.elements.any { it.plannedStartSeconds != null } ||
            candidate.elements.any { it.plannedStartSeconds != null }) return null
        return evaluated.evaluatedTotal?.minus(total)?.takeIf { it.isFinite() }
    }

    fun payload(input: LayoutPreviewInput): JsonObject {
        require(input.slots in 1..maxSlots && input.split in 0..input.slots)
        require(input.conflict(actions) == null) { input.conflict(actions) ?: "无效条件" }
        return buildJsonObject {
            put("ruleProfileId", profile.id)
            (draft.ruleSet ?: profile.ruleSet)?.let { put("ruleSet", it) }
            put("selection", Json.encodeToJsonElement(selection))
            put("slots", input.slots)
            put("secondHalfStartIndex", input.split)
            if (input.fixedPositions.isNotEmpty() || input.required.isNotEmpty() ||
                input.forbidden.isNotEmpty() || input.forbiddenJumps.isNotEmpty()) put("conditions", buildJsonObject {
                put("requiredElements", Json.encodeToJsonElement(input.required.sorted()))
                put("forbiddenElements", Json.encodeToJsonElement(input.forbidden.sorted()))
                put("forbiddenJumpCodes", Json.encodeToJsonElement(input.forbiddenJumps.sorted()))
                put("fixedPositions", buildJsonObject {
                    input.fixedPositions.toSortedMap().forEach { (position, action) -> put(position.toString(), action) }
                })
            })
            put("preferences", buildJsonObject {
                put("lessStableActions", Json.encodeToJsonElement(input.unstable.sorted()))
                put("avoidInSecondHalf", Json.encodeToJsonElement(input.avoidLate.sorted()))
                if (input.preferred.isNotEmpty()) put("preferredActions", Json.encodeToJsonElement(input.preferred.sorted()))
            })
        }
    }
}

internal data class LayoutPreviewInput(
    val slots: Int, val split: Int, val fixedPositions: Map<Int, String> = emptyMap(),
    val unstable: Set<String> = emptySet(), val avoidLate: Set<String> = emptySet(),
    val required: Set<String> = emptySet(), val forbidden: Set<String> = emptySet(),
    val forbiddenJumps: Set<String> = emptySet(), val preferred: Set<String> = emptySet(),
) {
    val hasConditions: Boolean get() = fixedPositions.isNotEmpty() || required.isNotEmpty() ||
        forbidden.isNotEmpty() || forbiddenJumps.isNotEmpty() || unstable.isNotEmpty() ||
        avoidLate.isNotEmpty() || preferred.isNotEmpty()

    /** Clear only the constraints for this trial. Count, split, and the source draft are independent. */
    fun clearConditions(): LayoutPreviewInput = LayoutPreviewInput(slots, split)

    fun hardSummary(): String = listOfNotNull(
        fixedPositions.takeIf { it.isNotEmpty() }?.toSortedMap()?.entries?.joinToString("、") { (position, action) -> "第 $position 跳 $action" }?.let { "固定：$it" },
        required.takeIf { it.isNotEmpty() }?.sorted()?.joinToString("、")?.let { "必选：$it" },
        forbidden.takeIf { it.isNotEmpty() }?.sorted()?.joinToString("、")?.let { "禁用完整动作：$it" },
        forbiddenJumps.takeIf { it.isNotEmpty() }?.sorted()?.joinToString("、")?.let { "禁用跳种：$it" },
    ).joinToString(" · ").ifEmpty { "无" }

    fun softSummary(): String = listOfNotNull(
        unstable.takeIf { it.isNotEmpty() }?.sorted()?.joinToString("、")?.let { "不太稳：$it" },
        avoidLate.takeIf { it.isNotEmpty() }?.sorted()?.joinToString("、")?.let { "后半程不宜：$it" },
        preferred.takeIf { it.isNotEmpty() }?.sorted()?.joinToString("、")?.let { "优先：$it" },
    ).joinToString(" · ").ifEmpty { "无" }

    fun permits(action: String): Boolean =
        action !in forbidden && action.removeSuffix("+SEQ").split('+').none { it in forbiddenJumps }

    fun conflict(actions: List<String>): String? {
        val selected = actions.toSet()
        if (fixedPositions.keys.any { it !in 1..slots }) return "固定跳位超出编排范围。"
        if (!selected.containsAll(required + forbidden + fixedPositions.values + unstable + avoidLate + preferred) ||
            !actions.flatMap { it.removeSuffix("+SEQ").split('+') }.containsAll(forbiddenJumps))
            return "条件包含未选择的动作。"
        val needed = required + fixedPositions.values
        val blocked = needed.filterNot(::permits).sorted()
        if (blocked.isNotEmpty()) return "必选或固定动作与禁用条件冲突：${blocked.joinToString("、")}。"
        if ((required - fixedPositions.values.toSet()).size > slots - fixedPositions.size)
            return "剩余跳位不足，请减少必选动作或解除固定跳位。"
        if (selected.none(::permits)) return "没有可用动作，请解除部分禁用条件。"
        return null
    }

    fun strandedPositions(newCount: Int): List<Int> = fixedPositions.keys.filter { it > newCount }.sorted()

    fun resize(newCount: Int, bonusLastElements: Int): LayoutPreviewInput? {
        if (newCount < 1 || strandedPositions(newCount).isNotEmpty()) return null
        return copy(slots = newCount, split = ProgramReorderHelper.effectiveSplitIndex(newCount, null, bonusLastElements))
    }

    fun pin(position: Int, action: String?): LayoutPreviewInput {
        require(position in 1..slots)
        return copy(fixedPositions = if (action == null || fixedPositions[position] == action)
            fixedPositions - position else fixedPositions + (position to action))
    }

    fun priorityFitMatches(candidate: StructuredLayoutCandidate): Boolean {
        if (preferred.isEmpty()) return true
        val actual = candidate.elements.map(::jumpNotation).toSet().intersect(preferred)
        val fit = candidate.preferenceFit ?: return false
        val details = candidate.preferenceDetails?.preferredActions ?: return false
        val detailed = details.map { match ->
            val action = candidate.elements.getOrNull(match.position - 1)?.let(::jumpNotation) ?: return false
            if (action.removeSuffix("+SEQ") != match.action.removeSuffix("+SEQ")) return false
            action
        }
        return fit.preferredActionCount == actual.size && fit.preferredActionTotal == preferred.size &&
            detailed.size == actual.size && detailed.toSet() == actual
    }

    fun matches(candidate: StructuredLayoutCandidate): Boolean =
        candidate.elements.size == slots &&
            candidate.elements.all { permits(jumpNotation(it)) } &&
            candidate.elements.map(::jumpNotation).containsAll(required) &&
            fixedPositions.all { (position, action) ->
                candidate.elements.getOrNull(position - 1)?.let(::jumpNotation) == action
            }
}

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

private enum class TrialSection { FIXED, HARD, PREFERRED, UNSTABLE, LATE }

@Composable
internal fun StructuredLayoutDialog(
    target: LayoutPreviewTarget,
    state: CoachUiState,
    client: CoachApi,
    onDismiss: () -> Unit,
    onAdopt: (StructuredLayoutResult, Int) -> Boolean,
    onSaveCopy: suspend (StructuredLayoutResult, Int) -> PlanView,
) {
    val actions = remember(target) { target.actions }
    val initialSlots = target.draft.elements.size.takeIf { it in 1..target.maxSlots } ?: target.maxSlots.coerceAtLeast(1)
    var input by remember(target) { mutableStateOf(LayoutPreviewInput(
        initialSlots, ProgramReorderHelper.effectiveSplitIndex(initialSlots, target.draft.secondHalfStartIndex.takeIf { target.draft.elements.size == initialSlots }, target.profile.bonusLastElements)
    )) }
    var selectedPosition by remember(target) { mutableIntStateOf(1) }
    var expandedSection by remember(target) { mutableStateOf<TrialSection?>(null) }
    val fixedExpanded = expandedSection == TrialSection.FIXED
    val hardExpanded = expandedSection == TrialSection.HARD
    val preferredExpanded = expandedSection == TrialSection.PREFERRED
    val unstableExpanded = expandedSection == TrialSection.UNSTABLE
    val lateExpanded = expandedSection == TrialSection.LATE
    fun toggle(section: TrialSection) {
        expandedSection = if (expandedSection == section) null else section
    }
    val conflict = input.conflict(actions)
    val jumpCodes = remember(actions) { actions.flatMap { it.removeSuffix("+SEQ").split('+') }.distinct().sorted() }
    var result by remember(target) { mutableStateOf<StructuredLayoutResult?>(null) }
    var baseline by remember(target) { mutableStateOf<Evaluation?>(null) }
    var savedCopies by remember(target) { mutableStateOf<Map<Int, PlanView>>(emptyMap()) }
    var error by remember(target) { mutableStateOf<String?>(null) }
    var resizeError by remember(target) { mutableStateOf<String?>(null) }
    var busy by remember(target) { mutableStateOf(false) }
    var savingCopy by remember(target) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    fun edit(next: LayoutPreviewInput) {
        input = next
        result = null
        baseline = null
        savedCopies = emptyMap()
        error = null
        resizeError = null
    }
    LaunchedEffect(result) { if (result != null) scroll.scrollTo(0) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("按明确偏好试排") },
        text = {
            Column(Modifier.verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("固定、必选和禁用是硬条件。合法候选按不太稳更少、后半程不宜更少、优先动作命中更多、BV 更高的顺序排序。", style = MaterialTheme.typography.bodySmall)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                conflict?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Text("本次试排：${input.slots} 跳 · ${if (input.split == input.slots) "无后半程" else "第 ${input.split + 1} 跳起为后半程"}",
                    style = MaterialTheme.typography.titleSmall)
                Text("硬条件：${input.hardSummary()}", style = MaterialTheme.typography.bodySmall)
                Text("软偏好：${input.softSummary()}", style = MaterialTheme.typography.bodySmall)
                if (input.hasConditions) {
                    TextButton(enabled = !busy, onClick = {
                        edit(input.clearConditions())
                        expandedSection = null
                        selectedPosition = 1
                        scope.launch { scroll.scrollTo(0) }
                    }) { Text("清空试排条件") }
                    Text("仅清空本次硬条件和软偏好，保留跳数、分界及原编排。", style = MaterialTheme.typography.bodySmall)
                }
                result?.let { output ->
                    Text(output.statusLabel(), style = MaterialTheme.typography.titleSmall)
                    if (input.preferred.isNotEmpty()) Text("优先：${input.preferred.sorted().joinToString("、")}", style = MaterialTheme.typography.bodySmall)
                    output.issues.forEach { issue ->
                        Text(listOf(issue.label(), issue.subject).filter(String::isNotBlank).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall)
                    }
                    if (target.draft.elements.isNotEmpty()) {
                        Text("当前本机主编排 · 对比基准", style = MaterialTheme.typography.titleSmall)
                        Text(target.draft.elements.joinToString(" → ") { jumpNotation(it) })
                        val original = baseline?.takeIf { it.scoreComplete && it.checksComplete && !it.hasViolations }
                            ?.evaluatedTotal?.takeIf { it.isFinite() }
                        Text(original?.let { "当前 BV ${target.profile.formatBv(it)}" } ?: "当前 BV 尚未完整复算",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    output.candidates.forEachIndexed { index, candidate ->
                        HorizontalDivider()
                        val order = candidate.elements.joinToString(" → ") { jumpNotation(it) }
                        val bv = candidate.evaluation.evaluatedTotal?.let(target.profile::formatBv) ?: "—"
                        Text("候选 ${index + 1} · $bv BV", style = MaterialTheme.typography.titleSmall)
                        Text(order, style = MaterialTheme.typography.bodyMedium)
                        if (target.draft.elements.isNotEmpty()) {
                            val delta = target.comparableDelta(baseline, output, index)
                            Text(delta?.let { "同口径 BV 差值 ${target.profile.formatDeltaBv(it)}" }
                                ?: "计分或分段口径不同／基准未完整复算，分别显示 BV。",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        candidate.preferenceFit?.let { fit ->
                            Text("不太稳 ${fit.lessStableCount} 项 · 后半程不宜 ${fit.avoidedActionInSecondHalfCount} 项",
                                style = MaterialTheme.typography.bodySmall)
                            if (fit.preferredActionCount != null && fit.preferredActionTotal != null)
                                Text("优先命中 ${fit.preferredActionCount}/${fit.preferredActionTotal} 个动作",
                                    style = MaterialTheme.typography.bodySmall)
                        }
                        candidate.preferenceDetails?.let { detail ->
                            detail.lessStableActions.forEach { Text("第 ${it.position} 跳 ${it.action} · 不太稳", style = MaterialTheme.typography.bodySmall) }
                            detail.avoidedActionsInSecondHalf.forEach { Text("第 ${it.position} 跳 ${it.action} · 后半程不宜", style = MaterialTheme.typography.bodySmall) }
                            detail.preferredActions.forEach { Text("第 ${it.position} 跳 ${it.action} · 优先命中", style = MaterialTheme.typography.bodySmall) }
                        }
                        if (target.canAdopt(state) && output.adoptableCandidate(index) != null) {
                            OutlinedButton(onClick = { if (onAdopt(output, index)) onDismiss() }, enabled = !busy) {
                                Text("打开候选 ${index + 1} 到编排")
                            }
                        }
                        val saved = savedCopies[index]
                        if (saved != null) Text("已另存为新编排：${saved.title}", style = MaterialTheme.typography.bodyMedium)
                        else if (target.canSaveCopy(state) && output.adoptableCandidate(index) != null) {
                            OutlinedButton(enabled = !busy, onClick = {
                                if (busy || savedCopies.containsKey(index)) return@OutlinedButton
                                busy = true
                                savingCopy = true
                                error = null
                                scope.launch {
                                    try {
                                        val copy = onSaveCopy(output, index)
                                        savedCopies = savedCopies + (index to copy)
                                    } catch (e: CancellationException) { throw e }
                                    catch (e: Exception) { error = e.message ?: "另存未完成，请重试。" }
                                    finally { busy = false; savingCopy = false }
                                }
                            }) { Text("另存候选 ${index + 1} 为新编排") }
                        }
                    }
                    if (!target.canAdopt(state)) Text("现有编排与预案保持不变；另存仅新增独立主编排，不替换当前原稿。",
                        style = MaterialTheme.typography.bodySmall)
                    HorizontalDivider()
                }
                Text("跳数", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    (1..target.maxSlots).forEach { count ->
                        FilterChip(selected = input.slots == count, enabled = !busy, onClick = {
                            val resized = input.resize(count, target.profile.bonusLastElements)
                            if (resized == null) {
                                val positions = input.strandedPositions(count).joinToString("、")
                                resizeError = "请先解除第 $positions 跳的固定动作，再减少跳数。"
                            } else {
                                selectedPosition = selectedPosition.coerceAtMost(count)
                                edit(resized)
                            }
                        }, label = { Text("$count 跳") })
                    }
                }
                resizeError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Text("后半程分界 · 按跳位，不需填秒数", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    (0..input.slots).forEach { split ->
                        FilterChip(selected = input.split == split, enabled = !busy,
                            onClick = { edit(input.copy(split = split)) },
                            label = { Text(if (split == input.slots) "无后半程" else "第 ${split + 1} 跳起") })
                    }
                }
                OutlinedButton(onClick = { toggle(TrialSection.FIXED) }, enabled = !busy) {
                    Text(if (fixedExpanded) "收起固定跳位" else "设置固定跳位")
                }
                if (fixedExpanded) {
                    Text("先选择跳位，再选完整动作。再次点击固定动作即可解除。", style = MaterialTheme.typography.bodySmall)
                    if (input.fixedPositions.isNotEmpty()) {
                        Text(input.fixedPositions.toSortedMap().entries.joinToString(" · ") { (position, action) ->
                            "第 $position 跳固定 $action"
                        }, style = MaterialTheme.typography.bodySmall)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        (1..input.slots).forEach { position ->
                            FilterChip(selected = selectedPosition == position, enabled = !busy,
                                onClick = { selectedPosition = position },
                                label = { Text("跳位 $position") })
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        FilterChip(selected = input.fixedPositions[selectedPosition] == null, enabled = !busy,
                            onClick = { edit(input.pin(selectedPosition, null)) }, label = { Text("解除第 $selectedPosition 跳") })
                        actions.forEach { action ->
                            FilterChip(selected = input.fixedPositions[selectedPosition] == action, enabled = !busy,
                                onClick = { edit(input.pin(selectedPosition, action)) },
                                label = { Text("固定第 $selectedPosition 跳 $action") })
                        }
                    }
                }
                HorizontalDivider()
                OutlinedButton(onClick = { toggle(TrialSection.HARD) }, enabled = !busy) {
                    Text(if (hardExpanded) "收起必选与禁用" else "设置必选与禁用")
                }
                if (hardExpanded) {
                    Text("仅影响本次试排，不修改可用动作清单。必选完整动作至少出现一次。", style = MaterialTheme.typography.bodySmall)
                    Text("必选完整动作", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        actions.forEach { action ->
                            FilterChip(selected = action in input.required, enabled = !busy, onClick = {
                                edit(input.copy(required = if (action in input.required) input.required - action else input.required + action))
                            }, label = { Text("必选 $action") })
                        }
                    }
                    Text("禁用完整动作（不禁止其组成跳）", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        actions.forEach { action ->
                            FilterChip(selected = action in input.forbidden, enabled = !busy, onClick = {
                                edit(input.copy(forbidden = if (action in input.forbidden) input.forbidden - action else input.forbidden + action))
                            }, label = { Text("禁用动作 $action") })
                        }
                    }
                    Text("禁用跳种（连跳、序列中也不得出现）", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        jumpCodes.forEach { code ->
                            FilterChip(selected = code in input.forbiddenJumps, enabled = !busy, onClick = {
                                edit(input.copy(forbiddenJumps = if (code in input.forbiddenJumps) input.forbiddenJumps - code else input.forbiddenJumps + code))
                            }, label = { Text("禁用跳种 $code") })
                        }
                    }
                }
                conflict?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                HorizontalDivider()
                OutlinedButton(onClick = { toggle(TrialSection.PREFERRED) }, enabled = !busy) {
                    Text(if (preferredExpanded) "收起优先动作" else "设置优先动作")
                }
                if (input.preferred.isNotEmpty()) {
                    if (preferredExpanded) Text("优先：${input.preferred.sorted().joinToString("、")}", style = MaterialTheme.typography.bodySmall)
                    val blocked = input.preferred.filterNot(input::permits).sorted()
                    if (blocked.isNotEmpty()) Text("被禁用的优先动作不会出现：${blocked.joinToString("、")}", style = MaterialTheme.typography.bodySmall)
                }
                if (preferredExpanded) {
                    Text("软偏好：尽量覆盖不同的完整动作，同一动作重复只算一次；不等于必选。", style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        actions.forEach { action ->
                            FilterChip(selected = action in input.preferred, enabled = !busy, onClick = {
                                edit(input.copy(preferred = if (action in input.preferred) input.preferred - action else input.preferred + action))
                            }, label = { Text("优先 $action") })
                        }
                    }
                }
                HorizontalDivider()
                OutlinedButton(onClick = { toggle(TrialSection.UNSTABLE) }, enabled = !busy) {
                    Text(if (unstableExpanded) "收起稳定性偏好" else "设置稳定性偏好")
                }
                if (unstableExpanded) {
                    Text("不太稳的完整动作（可多选）", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        actions.forEach { action ->
                            FilterChip(selected = action in input.unstable, enabled = !busy, onClick = {
                                edit(input.copy(unstable = if (action in input.unstable) input.unstable - action else input.unstable + action))
                            }, label = { Text("$action 不太稳") })
                        }
                    }
                }
                HorizontalDivider()
                OutlinedButton(onClick = { toggle(TrialSection.LATE) }, enabled = !busy) {
                    Text(if (lateExpanded) "收起后半程偏好" else "设置后半程偏好")
                }
                if (lateExpanded) {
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
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && conflict == null && actions.isNotEmpty() && target.maxSlots > 0, onClick = {
                val submitted = input
                expandedSection = null
                result = null
                baseline = null
                savedCopies = emptyMap()
                error = null
                resizeError = null
                busy = true
                scope.launch {
                    try {
                        val response = client.post<StructuredLayoutResult>("/api/v1/scoring/solve-layout", target.payload(submitted))
                        if (response.outcome == "FOUND" &&
                            (response.secondHalfStartIndex != submitted.split || response.candidates.isEmpty() ||
                                response.candidates.any { candidate -> !submitted.matches(candidate) ||
                                    candidate.elements.any { jumpNotation(it) !in actions } })) {
                            error = "求解结果与本次硬条件、可用动作或分界不一致，请重试。"
                        } else if (response.outcome == "FOUND" && response.candidates.any { !submitted.priorityFitMatches(it) }) {
                            error = "当前求解结果的优先动作统计不一致，请更新服务或重试。"
                        } else {
                            if (response.outcome == "FOUND" && target.draft.elements.isNotEmpty()) {
                                try {
                                    baseline = client.post<Evaluation>("/api/v1/scoring/evaluate", target.baselinePayload())
                                } catch (e: CancellationException) { throw e }
                                catch (_: Exception) { baseline = null }
                            }
                            result = response
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { error = e.message ?: "试排未完成，请重试。" }
                    finally { busy = false }
                }
            }) { Text(if (savingCopy) "正在另存…" else if (busy) "正在试排…" else "计算试排") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("关闭试排") } },
    )
}
