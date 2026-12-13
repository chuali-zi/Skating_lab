@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package com.skatingcoach.android.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skatingcoach.android.data.*
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@Composable
internal fun PlanScreen(
    state: CoachUiState,
    vm: CoachViewModel,
) {
    val ext = SkatingThemeTokens.colors
    val haptic = LocalHapticFeedback.current
    val recovery = state.recoveryMode
    val recoveryMerge by vm.recoveryMerge.collectAsState()
    if (recovery) recoveryMerge?.let { RecoveryMergeDialog(it, vm::dismissRecoveryMerge, vm::applyRecoveryUpdate) }
    val profile = if (recovery) state.recoveryBody?.let(state::profileForBody) ?: state.activeRuleProfile else state.activeRuleProfile
    val bonusLast = profile.bonusLastElements.coerceAtLeast(0)
    val bonusMult = profile.bonusMultiplier

    val rows = if (recovery) state.recoveryBody?.elements.orEmpty() else state.draft.elements
    val evaluation = if (recovery) state.recoveryEvaluation else state.evaluation
    val timed = rows.any { it.plannedStartSeconds != null }
    val splitIndex = state.effectiveSplitIndex(recovery)
    val displayRows = remember(rows, splitIndex) {
        if (rows.isEmpty()) emptyList() else ProgramReorderHelper.buildRows(rows, splitIndex)
    }

    var editingElement by remember { mutableStateOf<Pair<Int, PlanElement>?>(null) }
    var showRenameDialog by rememberSaveable { mutableStateOf(false) }
    var showScenarioSheet by rememberSaveable { mutableStateOf(false) }
    var continuationScenario by rememberSaveable { mutableStateOf(false) }
    var showChecksDialog by rememberSaveable { mutableStateOf(false) }

    // Fast 180ms debounced authoritative scoring when rows or bonus split line change
    val evalSignature = Triple(rows, splitIndex, profile)
    LaunchedEffect(evalSignature, recovery, state.connected) {
        if (state.connected && rows.isNotEmpty()) {
            kotlinx.coroutines.delay(180)
            vm.evaluate(recovery)
        }
    }

    val lazyListState = rememberLazyListState()
    val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        if (vm.reorderProgramRow(from.index, to.index, recovery)) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    val violations = remember(evaluation) {
        evaluation?.checks?.filter { it.status == "VIOLATED" }.orEmpty()
    }
    val nonSatisfiedChecks = remember(evaluation) {
        evaluation?.checks?.filter { it.status != "SATISFIED" }.orEmpty()
    }

    Column(Modifier.fillMaxSize()) {
        // 1. Compact Header Stack (Mode switcher + 3-tier Pareto switcher + Telemetry bar)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp)
                .padding(top = 6.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Mode switch: 主编排 | 失误预案
            IcePillSwitch(
                options = listOf("主编排", "失误预案"),
                selectedIndex = if (recovery) 1 else 0,
                onSelect = { idx -> vm.showRecovery(idx == 1) },
            )

            // Context warnings (compact, only shown when truly needed)
            if (evaluation?.scoreMode == "HISTORICAL_RULES") {
                InlineAlertStrip(
                    if (recovery) "历史计分版本 · 保留原预案规则和基准。"
                    else "历史计分版本 · 如需按新规则试算，请在上方重选赛季。",
                    ext.amber, ext.amberSoft,
                )
            }
            if (state.localRecoveries.isNotEmpty()) LocalRecoveryActions(state, vm)
            if (recovery) state.recoveryConflict()?.let {
                InlineAlertStrip(it, ext.amber, ext.amberSoft)
            }
            if (recovery && state.connected && state.recoveryBody?.let {
                    it.recoveryMergeBase != null && it.sourcePlanId == state.draft.planId &&
                        (state.draft.planRevision ?: 0L) > (it.sourcePlanRevision ?: Long.MAX_VALUE)
                } == true) {
                TextButton(onClick = { vm.previewRecoveryUpdate() }, enabled = state.busy == null) {
                    Text("预览与最新主编排合并")
                }
            }
            if ((!recovery && state.draft.contextInvalidated) || (recovery && state.recoverySaved?.contextInvalidated == true)) {
                InlineAlertStrip(
                    text = "关联资料已变更，点此刷新最新方案",
                    accent = ext.rose,
                    bg = ext.roseSoft,
                    onClick = if (!recovery) vm::reloadPlan else null,
                )
            }

            // 3-Tier Pareto Candidate Horizontal Switcher (zero prose wall, zero RAG spam!)
            if (!recovery && state.candidates.size > 1) {
                CandidateTierStrip(
                    profile = profile,
                    candidates = state.candidates,
                    selectedId = state.selectedCandidateId,
                    onSelect = { cand ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        vm.useCandidate(cand)
                    },
                )
            }

            // Compact Telemetry Bar (BV + Zayak health in Main mode; 3-number comparison + instruction in Recovery mode)
            if (recovery) {
                RecoveryTelemetryBar(
                    profile = profile,
                    solved = state.solvedRecovery,
                    evaluation = evaluation,
                    description = state.recoveryDescription,
                    recoveryBody = state.recoveryBody,
                    reviewReasons = state.recoveryReviewReasons,
                    evaluating = state.evaluating,
                    hasMainPlan = state.draft.elements.isNotEmpty(),
                    onSwitchScenario = { continuationScenario = false; showScenarioSheet = true },
                )
            } else {
                MainTelemetryBar(
                    title = state.draft.title,
                    profile = profile,
                    evaluation = evaluation,
                    evaluating = state.evaluating,
                    rows = rows,
                    splitIndex = splitIndex,
                    bonusLast = bonusLast,
                    bonusMult = bonusMult,
                    activeCandidate = state.selectedCandidate,
                    violationsCount = violations.size,
                    onRename = { showRenameDialog = true },
                    onShowChecks = { if (nonSatisfiedChecks.isNotEmpty()) showChecksDialog = true },
                )
            }
        }

        // 2. Single-Screen Reorderable PPC List (ONLY jump rows + draggable physical 1.1x line!)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 14.dp),
        ) {
            if (displayRows.isEmpty()) {
                EmptyProgramPanel(
                    recovery = recovery,
                    hasMainPlan = state.draft.elements.isNotEmpty(),
                    onGoPrepare = { vm.destination(Destination.PREPARE) },
                    onAddJump = { vm.addElement(listOf("3Lz", "3T"), "COMBINATION") },
                    onSolveRecovery = {
                        if (state.connected) vm.solveRecovery() else showScenarioSheet = true
                    },
                )
            } else {
                val changedIds = state.solvedRecovery?.changedElementIds?.toSet().orEmpty()
                val failedIdx = if (recovery && state.recoveryFrozenCount > 0) state.recoveryFrozenCount - 1 else -1

                LazyColumn(
                    state = lazyListState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    items(displayRows, key = { it.stableKey }) { row ->
                        ReorderableItem(
                            state = reorderableState,
                            key = row.stableKey,
                            enabled = when (row) {
                                is ProgramListRow.BonusLineRow -> true
                                is ProgramListRow.JumpRow -> !(recovery && row.jumpIndex < state.recoveryFrozenCount)
                            },
                        ) { isDragging ->
                            when (row) {
                                is ProgramListRow.BonusLineRow -> {
                                    PhysicalBonusDividerRow(
                                        caption = bonusDividerCaption(
                                            timed, evaluation, rows.size, splitIndex, bonusLast, bonusMult,
                                        ),
                                        isDragging = isDragging,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .draggableHandle(
                                                onDragStarted = {
                                                    if (!recovery) vm.beginDragUndoSnapshot()
                                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                },
                                            ),
                                    )
                                }

                                is ProgramListRow.JumpRow -> {
                                    val frozen = recovery && row.jumpIndex < state.recoveryFrozenCount
                                    val isFailedRow = recovery && row.jumpIndex == failedIdx
                                    val isChangedRow = recovery && row.element.id in changedIds
                                    val score = evaluation?.elements?.firstOrNull { it.elementId == row.element.id }
                                    val rowHasViolation = violations.any { it.elementId == row.element.id }

                                    // A timed action cannot acquire a bonus from a contradictory draft divider.
                                    val inSecondHalfByLine = row.jumpIndex >= splitIndex
                                    val bonusWindowStart = maxOf(splitIndex, rows.size - bonusLast)
                                    val optimisticBonus = inSecondHalfByLine && row.jumpIndex >= bonusWindowStart
                                    val showBonus = when {
                                        timed -> score?.bonusApplied == true
                                        state.evaluating || score?.bonusApplied == null -> optimisticBonus
                                        else -> score.bonusApplied
                                    }
                                    val overBonusCap = if (timed) score?.bonusStatus == "SECOND_HALF_OVER_CAP"
                                        else inSecondHalfByLine && row.jumpIndex < bonusWindowStart && !showBonus

                                    CompactJumpRow(
                                        element = row.element,
                                        index = row.jumpIndex,
                                        profile = profile,
                                        score = score,
                                        timed = timed,
                                        showBonus = showBonus,
                                        overBonusCap = overBonusCap,
                                        bonusMult = bonusMult,
                                        frozen = frozen,
                                        isFailedRow = isFailedRow,
                                        isChangedRow = isChangedRow,
                                        hasViolation = rowHasViolation,
                                        isDragging = isDragging,
                                        onClick = if (frozen) null else { { editingElement = row.jumpIndex to row.element } },
                                        dragHandleModifier = if (frozen) Modifier else Modifier.draggableHandle(
                                            onDragStarted = {
                                                if (!recovery) vm.beginDragUndoSnapshot()
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            },
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Pinned Compact Action Dock (always visible without scrolling!)
        Surface(
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, ext.cardBorder),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Add Jump button
                FilledTonalButton(
                    onClick = {
                        if (recovery) {
                            vm.addRecoveryElement()
                            val newList = vm.state.value.recoveryBody?.elements.orEmpty()
                            if (newList.isNotEmpty()) editingElement = newList.lastIndex to newList.last()
                        } else {
                            vm.addElement()
                        }
                    },
                    enabled = !recovery || state.recoveryBody != null,
                    shape = RoundedCornerShape(11.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    modifier = Modifier.height(42.dp),
                ) {
                    Icon(Icons.Outlined.Add, "添加跳跃", Modifier.size(17.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("添跳", style = MaterialTheme.typography.labelLarge)
                }

                if (!recovery) {
                    // Undo icon button
                    OutlinedIconButton(
                        onClick = vm::undo,
                        modifier = Modifier.size(42.dp),
                        shape = RoundedCornerShape(11.dp),
                        border = BorderStroke(1.dp, ext.cardBorder),
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.Undo, "撤销", Modifier.size(18.dp))
                    }

                    // Solve Recovery Plan shortcut
                    OutlinedButton(
                        onClick = {
                            if (state.recoveryBody != null || state.localRecoveries.isNotEmpty()) vm.showRecovery(true)
                            else if (state.connected) vm.solveRecovery() else showScenarioSheet = true
                        },
                        enabled = rows.isNotEmpty() && state.busy == null,
                        shape = RoundedCornerShape(11.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        modifier = Modifier.height(42.dp),
                    ) {
                        Text("失误预案", style = MaterialTheme.typography.labelLarge)
                    }
                } else {
                    OutlinedButton(
                        onClick = { continuationScenario = true; showScenarioSheet = true },
                        enabled = rows.size > state.recoveryFrozenCount && state.busy == null,
                        shape = RoundedCornerShape(11.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        modifier = Modifier.height(42.dp),
                    ) {
                        Text("再次失误", style = MaterialTheme.typography.labelLarge)
                    }
                }

                // Primary Save CTA
                Button(
                    onClick = { vm.savePlan(recovery) },
                    enabled = state.busy == null && rows.isNotEmpty() && state.connected &&
                        (!recovery || state.recoveryConflict() == null),
                    shape = RoundedCornerShape(11.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                    modifier = Modifier.weight(1f).height(42.dp),
                ) {
                    Text(if (recovery) "保存预案" else "保存方案", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }

    // Tap-to-edit Jump BottomSheet (with collapsed "高级 · 合乐时间点")
    editingElement?.let { (idx, el) ->
        val frozen = recovery && idx < state.recoveryFrozenCount
        JumpEditBottomSheet(
            element = el,
            index = idx,
            profile = profile,
            catalog = state.catalog,
            selectedSingles = state.draft.selectedSingles,
            selectedCombinations = state.draft.selectedCombinations,
            comboSuggestions = state.comboSuggestions,
            onSave = { jumps, time ->
                if (recovery) vm.updateRecoveryElement(el.id, jumps, time)
                else vm.updateElement(el.id, jumps, time)
            },
            onDelete = if (frozen) null else {
                {
                    if (recovery) vm.removeRecoveryElement(idx)
                    else vm.removeElement(el.id)
                }
            },
            onDismiss = { editingElement = null },
        )
    }

    // Rename Plan Dialog
    if (showRenameDialog) {
        var draftTitle by remember(state.draft.title) { mutableStateOf(state.draft.title) }
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = { Text("修改方案名称", style = MaterialTheme.typography.headlineSmall) },
            text = {
                OutlinedTextField(
                    value = draftTitle,
                    onValueChange = { draftTitle = it },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    label = { Text("方案名称") },
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (draftTitle.isNotBlank()) vm.updateTitle(draftTitle.trim())
                        showRenameDialog = false
                    },
                    shape = RoundedCornerShape(10.dp),
                ) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { showRenameDialog = false }) { Text("取消") } },
        )
    }

    // Rule Violations / Checks Popover Dialog (on-demand only, never clutters main screen!)
    if (showChecksDialog) {
        AlertDialog(
            onDismissRequest = { showChecksDialog = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            title = { Text("规则核查提示", style = MaterialTheme.typography.headlineSmall) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    nonSatisfiedChecks.forEach { check ->
                        val isErr = check.status == "VIOLATED"
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                            Icon(
                                if (isErr) Icons.Outlined.ErrorOutline else Icons.Outlined.Info,
                                null,
                                Modifier.size(18.dp).padding(top = 2.dp),
                                tint = if (isErr) ext.rose else ext.amber,
                            )
                            Text(check.message, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showChecksDialog = false }) { Text("知道了") } },
        )
    }

    // Recovery Scenario Selector Sheet (supports instant deterministic solver + custom mode)
    if (showScenarioSheet || state.pendingVideoReview != null) {
        val continuing = continuationScenario && showScenarioSheet && state.recoveryBody != null
        RecoveryScenarioSheet(
            elements = if (continuing) state.recoveryBody?.elements.orEmpty() else state.draft.elements,
            frozenCount = if (continuing) state.recoveryFrozenCount else 0,
            connected = state.connected,
            videoNote = state.pendingVideoReview?.capability_note,
            onSolveQuick = { elementId, mode ->
                showScenarioSheet = false
                continuationScenario = false
                vm.solveRecovery(elementId, mode, continuing)
            },
            onCreateCustom = { idx, actual, desc ->
                showScenarioSheet = false
                continuationScenario = false
                vm.createRecovery(idx, actual, desc, continuing)
            },
            onDismiss = {
                showScenarioSheet = false
                continuationScenario = false
                vm.clearPendingReview()
            },
        )
    }
}

@Composable
private fun CandidateTierStrip(
    profile: RuleProfile,
    candidates: List<Candidate>,
    selectedId: String?,
    onSelect: (Candidate) -> Unit,
) {
    val ext = SkatingThemeTokens.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        candidates.take(3).forEach { cand ->
            val selected = cand.id == selectedId
            val bg by animateColorAsState(
                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                label = "tierBg",
            )
            val borderColor by animateColorAsState(
                if (selected) MaterialTheme.colorScheme.primary else ext.cardBorder,
                label = "tierBorder",
            )
            Surface(
                onClick = { onSelect(cand) },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                color = bg,
                border = BorderStroke(1.dp, borderColor),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                ) {
                    Text(
                        text = cand.tierLabel.ifBlank { cand.title.take(4) },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (selected) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f) else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        val bvVal = cand.totalBv ?: cand.evaluation?.evaluatedTotal
                        Text(
                            text = bvVal?.let(profile::formatBv) ?: "--",
                            style = MaterialTheme.typography.titleSmall.merge(TabularNumStyle),
                            fontWeight = FontWeight.Bold,
                            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                        )
                        val delta = cand.deltaBvFromConservative
                        if (delta != null && delta > 0.005) {
                            Text(
                                text = "+${profile.formatBv(delta)}",
                                style = MaterialTheme.typography.labelSmall.merge(TabularNumStyle),
                                color = if (selected) Color(0xFF7DD3FC) else ext.iceAccent,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MainTelemetryBar(
    title: String,
    profile: RuleProfile,
    evaluation: Evaluation?,
    evaluating: Boolean,
    rows: List<PlanElement>,
    splitIndex: Int,
    bonusLast: Int,
    bonusMult: Double,
    activeCandidate: Candidate?,
    violationsCount: Int,
    onRename: () -> Unit,
    onShowChecks: () -> Unit,
) {
    val ext = SkatingThemeTokens.colors
    // Compute authoritative BV (or instant local preview when offline / mid-drag)
    val localEstimatedBv = remember(rows, splitIndex, bonusLast, bonusMult, profile) {
        if (rows.isEmpty() || profile.segment == "CUSTOM" || rows.any { it.plannedStartSeconds != null }) null
        else {
            val bonusStart = maxOf(splitIndex, rows.size - bonusLast)
            var sum = 0.0
            rows.forEachIndexed { idx, el ->
                val base = LocalSkatingReference.baseValueOfElement(el.jumps, profile.id) ?: return@remember null
                sum += if (idx >= bonusStart) base * bonusMult else base
            }
            sum
        }
    }
    val displayBv = evaluation?.evaluatedTotal ?: localEstimatedBv
    val isEstimated = evaluation?.isPositionEstimate() == true ||
        (evaluation?.evaluatedTotal == null && localEstimatedBv != null)

    val zayakText = evaluation?.zayakLedger?.summaryLine?.takeIf { it.isNotBlank() }
        ?: activeCandidate?.zayakSummary?.takeIf { it.isNotBlank() }
        ?: if (rows.isEmpty()) "点击下方添跳，或从「准备」生成编排" else "${rows.size} 组跳跃 · 后半计分以开始时间为准"

    SkatingCard(
        cornerRadius = 14.dp,
        containerColor = MaterialTheme.colorScheme.surface,
        borderColor = if (violationsCount > 0) ext.rose.copy(alpha = 0.4f) else ext.cardBorder,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clickable(onClick = onRename),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        text = title.ifBlank { "我的编排" },
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Icon(
                        Icons.Outlined.Edit,
                        contentDescription = "重命名",
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (evaluating) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(13.dp).padding(bottom = 3.dp),
                            strokeWidth = 1.8.dp,
                            color = ext.iceAccent,
                        )
                    }
                    Text(
                        text = if (isEstimated) "试算 BV" else "BV",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 3.dp),
                    )
                    AnimatedContent(
                        targetState = displayBv?.let(profile::formatBv) ?: "--.--",
                        transitionSpec = { fadeIn() togetherWith fadeOut() },
                        label = "totalBvAnim",
                    ) { scoreStr ->
                        Text(
                            text = scoreStr,
                            style = MaterialTheme.typography.displaySmall.copy(fontSize = 24.sp, lineHeight = 28.sp),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            // Compact 1-line Zayak ledger / violation indicator
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = violationsCount > 0, onClick = onShowChecks),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val ok = violationsCount == 0 && rows.isNotEmpty()
                Icon(
                    imageVector = when {
                        violationsCount > 0 -> Icons.Outlined.ErrorOutline
                        ok -> Icons.Outlined.CheckCircle
                        else -> Icons.Outlined.DragIndicator
                    },
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = when {
                        violationsCount > 0 -> ext.rose
                        ok -> ext.validGreen
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Text(
                    text = if (violationsCount > 0) "发现 $violationsCount 处规则待调整（点此查看）· $zayakText" else zayakText,
                    style = MaterialTheme.typography.bodySmall.merge(TabularNumStyle),
                    color = if (violationsCount > 0) ext.rose else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun RecoveryMergeDialog(current: PendingRecoveryMerge, dismiss: () -> Unit, apply: () -> Unit) {
    val original = current.original
    val base = original.generatedRecoveryBody()
    val preview = current.result
    fun rowText(row: PlanElement?) = row?.let {
        it.jumps.joinToString("+").ifBlank { "未填动作" } +
            (it.plannedStartSeconds?.let { seconds -> " · ${seconds} 秒" } ?: " · 时间未填")
    } ?: "无对应动作"
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("预案合并预览") },
        text = {
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("主编排 v${original.sourcePlanRevision} → v${current.source.revision}；前 ${original.completedPrefix.size} 项实绩保留。")
                if (preview.canApply) {
                    val changed = preview.elements.filterIndexed { i, row -> original.elements.getOrNull(i) != row }
                    if (changed.isEmpty() && preview.secondHalfStartIndex == original.secondHalfStartIndex) {
                        Text("后续编排没有需要改动的字段。")
                    }
                    changed.forEach { row ->
                        val index = preview.elements.indexOf(row) + 1
                        Text("第 ${index} 跳：${rowText(original.elements.firstOrNull { it.id == row.id })} → ${rowText(row)}")
                    }
                    if (preview.secondHalfStartIndex != original.secondHalfStartIndex) Text("后半试排分界将随新版更新。")
                    Text("继续会生成新的待保存预案，不覆盖旧版。")
                } else {
                    Text("发现冲突，旧预案未被修改。")
                    preview.conflicts.forEach { conflict ->
                        val what = when (conflict.issue) {
                            RecoveryMergeIssue.MISSING_BASE -> "旧预案缺少原始求解"
                            RecoveryMergeIssue.SOURCE -> "主编排来源或版本不一致"
                            RecoveryMergeIssue.SCENARIO -> "原失误情景无法可靠复现"
                            RecoveryMergeIssue.PERFORMED_PREFIX -> "新解会改变已完成动作"
                            RecoveryMergeIssue.RULES_OR_SELECTION -> "规则或可用动作清单已改变"
                            RecoveryMergeIssue.ROW_ALIGNMENT -> "后续动作有新增、删除或调序"
                            RecoveryMergeIssue.JUMP_CONTENT -> "双方都修改了跳法"
                            RecoveryMergeIssue.START_TIME -> "双方都修改了时间"
                            RecoveryMergeIssue.BONUS_SPLIT -> "后半分界存在冲突"
                        }
                        val id = conflict.rowId
                        val index = original.elements.indexOfFirst { it.id == id }
                        Text(if (index < 0) what else "第 ${index + 1} 跳：$what")
                        if (id != null) {
                            Text("原解 ${rowText(base?.elements?.firstOrNull { it.id == id })}\n手改 ${rowText(original.elements.firstOrNull { it.id == id })}\n新解 ${rowText(current.refreshed.elements.firstOrNull { it.id == id })}",
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (preview.canApply) TextButton(onClick = apply) { Text("生成新预案") }
            else TextButton(onClick = dismiss) { Text("保留旧预案") }
        },
        dismissButton = { if (preview.canApply) TextButton(onClick = dismiss) { Text("取消") } },
    )
}

internal fun recoveryDeltaForDisplay(solved: SolvedRecovery?, evaluation: Evaluation?): Double? {
    val baseline = solved?.unchangedFailureBv ?: return null
    val current = evaluation ?: solved.evaluation ?: return null
    if (!current.scoreComplete) return null
    return current.evaluatedTotal?.minus(baseline)
}

internal fun savedRecoveryDelta(baseline: RecoveryBaseline?, current: Evaluation?): Double? {
    if (baseline == null || !baseline.matches(current) || current?.scoreComplete != true) return null
    val unchanged = baseline.unchangedFailureBv?.takeIf { it.isFinite() && it >= 0 } ?: return null
    return current.evaluatedTotal?.takeIf { it.isFinite() }?.minus(unchanged)
}

@Composable
private fun RecoveryTelemetryBar(
    profile: RuleProfile,
    solved: SolvedRecovery?,
    evaluation: Evaluation?,
    description: String,
    recoveryBody: PlanBody?,
    reviewReasons: List<String>,
    evaluating: Boolean,
    hasMainPlan: Boolean,
    onSwitchScenario: () -> Unit,
) {
    val ext = SkatingThemeTokens.colors
    var showHistory by rememberSaveable { mutableStateOf(false) }
    if (showHistory && recoveryBody != null) {
        AlertDialog(
            onDismissRequest = { showHistory = false },
            title = { Text("失误情景记录") },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("已完成动作（固定）", style = MaterialTheme.typography.titleSmall)
                    if (recoveryBody.completedPrefix.isEmpty()) Text("暂无已完成动作")
                    recoveryBody.completedPrefix.forEachIndexed { index, element ->
                        Text("${index + 1}. ${element.jumps.joinToString("+").ifBlank { "未完成" }}",
                            style = MaterialTheme.typography.bodyMedium)
                    }
                    if (reviewReasons.isNotEmpty()) {
                        HorizontalDivider()
                        Text("主编排待核项", style = MaterialTheme.typography.titleSmall, color = ext.amber)
                        reviewReasons.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
                    }
                    if (recoveryBody.notes.isNotBlank()) {
                        HorizontalDivider()
                        Text("情景历史", style = MaterialTheme.typography.titleSmall)
                        Text(recoveryBody.notes)
                    }
                    if (description.isNotBlank() && description != recoveryBody.notes) {
                        HorizontalDivider()
                        Text("当前补救说明", style = MaterialTheme.typography.titleSmall)
                        Text(description)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showHistory = false }) { Text("关闭") } },
        )
    }
    SkatingCard(
        cornerRadius = 14.dp,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            // Preserve all labels and values on narrower devices and with large accessibility text.
            val baseline = recoveryBody?.recoveryBaseline
            val currentEvaluation = evaluation ?: solved?.evaluation
            val recovered = if (currentEvaluation?.scoreComplete == true) currentEvaluation.evaluatedTotal else null
            val delta = if (baseline != null) savedRecoveryDelta(baseline, currentEvaluation) else recoveryDeltaForDisplay(solved, evaluation)
            val originalLabel = if (baseline?.continuation == true) "失误前方案" else "原计划"
            val originalValue = (baseline?.originalBv ?: solved?.originalBv)?.let(profile::formatBv) ?: "--"
            val unchangedValue = (baseline?.unchangedFailureBv ?: solved?.unchangedFailureBv)?.let(profile::formatBv) ?: "--"
            val recoveredValue = recovered?.let(profile::formatBv) ?: "--"
            val fontScale = LocalDensity.current.fontScale
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                if (stackRecoveryMetrics(maxWidth.value, fontScale)) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        RecoveryMetricRow(originalLabel, originalValue, MaterialTheme.colorScheme.onSurfaceVariant)
                        RecoveryMetricRow("失误照旧", unchangedValue, ext.amber)
                        HorizontalDivider()
                        RecoveryMetricRow("预案补救", recoveredValue, ext.iceAccent)
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MetricCol(originalLabel, originalValue, MaterialTheme.colorScheme.onSurfaceVariant)
                        Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        MetricCol("失误照旧", unchangedValue, ext.amber)
                        Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        MetricCol("预案补救", recoveredValue, ext.iceAccent)
                    }
                }
            }
            if (currentEvaluation?.isPositionEstimate() == true) {
                Text("后半按位置试算；填写开始时间后可按比赛阈值核对。",
                    style = MaterialTheme.typography.bodySmall, color = ext.amber)
            }
            if (delta != null) {
                when {
                    kotlin.math.abs(delta) <= 0.005 -> Text("补救收益：无明显 BV 变化", style = MaterialTheme.typography.bodySmall)
                    else -> {
                        val improved = delta > 0
                        StatusPill(
                            text = "补救收益 " + profile.formatDeltaBv(delta),
                            containerColor = if (improved) ext.validGreenSoft else ext.roseSoft,
                            contentColor = if (improved) ext.validGreen else ext.rose,
                        )
                    }
                }
            }

            if (evaluating) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 1.8.dp)
                    Text("正在更新预案分值…", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (evaluation?.scoreComplete == false || (evaluation == null && solved?.evaluation?.scoreComplete == false)) {
                Text("分值尚不完整，不显示补救收益。", style = MaterialTheme.typography.bodySmall, color = ext.amber)
            }

            if (recoveryBody?.recoveryBaseline != null) {
                val baseline = recoveryBody.recoveryBaseline
                val current = evaluation ?: solved?.evaluation
                Text(if (current != null && !baseline.matches(current)) "历史基线与当前计分口径不同，不比较收益。" else "基线来自本次失误情景的历史求解；补救分以当前计算为准。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (recoveryBody != null && solved == null) {
                Text("未保存可核对的历史基线，仅展示当前补救分值。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (recoveryBody != null) {
                TextButton(onClick = { showHistory = true }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Text("已完成 ${recoveryBody.completedPrefix.size} 项 · 查看情景记录", style = MaterialTheme.typography.labelMedium)
                }
            }

            // One-line actionable instruction strip
            if (description.isNotBlank() || hasMainPlan) {
                Surface(
                    onClick = onSwitchScenario,
                    shape = RoundedCornerShape(10.dp),
                    color = ext.iceAccentSoft,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Icons.Outlined.Bolt, null, Modifier.size(15.dp), tint = ext.iceAccent)
                        Text(
                            text = description.ifBlank { "点击选择失误位置，自动计算最优补救方案" },
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

internal fun stackRecoveryMetrics(widthDp: Float, fontScale: Float): Boolean =
    widthDp / fontScale.coerceAtLeast(1f) < 300f

@Composable
private fun RecoveryMetricRow(label: String, value: String, color: Color) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.titleMedium.merge(TabularNumStyle),
            fontWeight = FontWeight.Bold, color = color)
    }
}

@Composable
private fun MetricCol(label: String, value: String, color: Color) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleMedium.merge(TabularNumStyle), fontWeight = FontWeight.SemiBold, color = color)
    }
}

internal fun bonusDividerCaption(
    timed: Boolean, evaluation: Evaluation?, size: Int, split: Int, bonusLast: Int, bonusMult: Double,
): String {
    if (timed) {
        val scores = evaluation?.elements
        if (scores == null || scores.size != size || scores.any { it.bonusApplied == null }) {
            return "计划线 · 时间加成待核"
        }
        return "计划线 · 按时间加成 ${scores.count { it.bonusApplied == true }} 跳"
    }
    val below = (size - split).coerceAtLeast(0)
    val count = if (below <= bonusLast) "$below/${bonusLast}跳" else "后${bonusLast}跳 · 共${below}跳"
    return "后半程试算 ×$bonusMult（$count）"
}

/**
 * Physical draggable "×1.1" second-half divider row embedded directly in the jump list.
 * Users can either drag any jump across this line OR drag this line itself up/down!
 */
@Composable
private fun PhysicalBonusDividerRow(
    caption: String,
    isDragging: Boolean,
    modifier: Modifier = Modifier,
) {
    val ext = SkatingThemeTokens.colors
    val elevation by animateDpAsState(if (isDragging) 6.dp else 0.dp, label = "lineElev")
    val scale by animateFloatAsState(if (isDragging) 1.02f else 1f, label = "lineScale")

    Row(
        modifier = modifier
            .height(34.dp)
            .scale(scale)
            .semantics { contentDescription = "$caption，按住可上下拖动" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .weight(1f)
                .height(if (isDragging) 2.5.dp else 1.5.dp)
                .background(ext.iceDivider.copy(alpha = if (isDragging) 1f else 0.65f), RoundedCornerShape(999.dp))
        )
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = if (isDragging) ext.iceAccent else ext.iceAccentSoft,
            border = BorderStroke(1.dp, ext.iceDivider.copy(alpha = 0.55f)),
            shadowElevation = elevation,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(
                    Icons.Outlined.AcUnit,
                    contentDescription = null,
                    modifier = Modifier.size(13.dp),
                    tint = if (isDragging) Color.White else ext.iceAccent,
                )
                Text(
                    text = caption,
                    style = MaterialTheme.typography.labelMedium.merge(TabularNumStyle),
                    fontWeight = FontWeight.SemiBold,
                    color = if (isDragging) Color.White else ext.iceAccent,
                )
                Icon(
                    Icons.Outlined.UnfoldMore,
                    contentDescription = null,
                    modifier = Modifier.size(13.dp),
                    tint = if (isDragging) Color.White.copy(alpha = 0.9f) else ext.iceAccent.copy(alpha = 0.8f),
                )
            }
        }
        Box(
            Modifier
                .weight(1f)
                .height(if (isDragging) 2.5.dp else 1.5.dp)
                .background(ext.iceDivider.copy(alpha = if (isDragging) 1f else 0.65f), RoundedCornerShape(999.dp))
        )
    }
}

/**
 * Ultra-compact single-line PPC jump card (~54dp tall, 44dp when frozen in recovery) so
 * all 6-7 jumps + the 1.1x divider fit cleanly on ONE phone screen with silky drag-and-drop!
 */
@Composable
private fun CompactJumpRow(
    element: PlanElement,
    index: Int,
    profile: RuleProfile,
    score: ElementScore?,
    timed: Boolean,
    showBonus: Boolean,
    overBonusCap: Boolean,
    bonusMult: Double,
    frozen: Boolean,
    isFailedRow: Boolean,
    isChangedRow: Boolean,
    hasViolation: Boolean,
    isDragging: Boolean,
    onClick: (() -> Unit)?,
    dragHandleModifier: Modifier,
) {
    val ext = SkatingThemeTokens.colors
    val elevation by animateDpAsState(if (isDragging) 8.dp else 0.dp, label = "rowElev")
    val scale by animateFloatAsState(if (isDragging) 1.015f else 1f, label = "rowScale")

    val bgColor = when {
        isDragging -> MaterialTheme.colorScheme.surface
        frozen && isFailedRow -> ext.amberSoft.copy(alpha = 0.65f)
        frozen -> ext.frozenBg
        isChangedRow -> ext.iceAccentSoft.copy(alpha = 0.5f)
        else -> MaterialTheme.colorScheme.surface
    }
    val borderColor = when {
        isDragging -> ext.iceAccent
        hasViolation -> ext.rose
        isFailedRow -> ext.amber
        isChangedRow -> ext.iceAccent.copy(alpha = 0.7f)
        frozen -> ext.frozenBorder
        showBonus -> ext.iceAccent.copy(alpha = 0.32f)
        else -> ext.cardBorder
    }

    // Compute row BV (authoritative or optimistic while dragging)
    val baseBv = score?.baseValue ?: profile.previewBv(element.jumps)
    val evaluatedBv = when {
        timed || profile.segment == "CUSTOM" || score?.repPenaltyApplied == true -> score?.evaluatedValue
        score?.evaluatedValue != null && score.bonusApplied == showBonus -> score.evaluatedValue
        baseBv != null -> if (showBonus) baseBv * bonusMult else baseBv
        else -> null
    }
    val breakdownText = remember(element.jumps, score?.jumpBaseValues, profile) {
        if (element.jumps.size <= 1) null
        else if (score != null && score.jumpBaseValues.size == element.jumps.size) {
            score.jumpBaseValues.joinToString("+", transform = profile::formatBv)
        } else {
            val parts = element.jumps.mapNotNull { profile.catalogBv(it, LocalSkatingReference.baseValueOf(it, profile.id)) }
            if (parts.size == element.jumps.size) parts.joinToString("+", transform = profile::formatBv) else null
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .scale(scale)
            .heightIn(min = if (frozen) 44.dp else 54.dp)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        shape = RoundedCornerShape(12.dp),
        color = bgColor,
        border = BorderStroke(if (isDragging || isChangedRow || isFailedRow) 1.4.dp else 1.dp, borderColor),
        shadowElevation = elevation,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Left index badge
            Text(
                text = String.format(java.util.Locale.ROOT, "%02d", index + 1),
                modifier = Modifier.width(22.dp),
                style = MaterialTheme.typography.labelLarge.merge(TabularNumStyle),
                color = when {
                    isFailedRow -> ext.amber
                    showBonus -> ext.iceAccent
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            )

            // Jump code + micro tags
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    JumpCodeDisplay(element = element, muted = frozen && !isFailedRow)
                    if (showBonus) {
                        StatusPill(
                            text = "×$bonusMult",
                            containerColor = ext.iceAccentSoft,
                            contentColor = ext.iceAccent,
                        )
                    } else if (overBonusCap) {
                        StatusPill(
                            text = "超上限",
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (score?.repPenaltyApplied == true) {
                        StatusPill(
                            text = "+REP",
                            containerColor = ext.amberSoft,
                            contentColor = ext.amber,
                        )
                    }
                    if (isFailedRow) {
                        StatusPill(
                            text = "失误点",
                            containerColor = ext.amberSoft,
                            contentColor = ext.amber,
                        )
                    } else if (isChangedRow) {
                        StatusPill(
                            text = "补救",
                            containerColor = ext.iceAccentSoft,
                            contentColor = ext.iceAccent,
                        )
                    }
                }
                if (breakdownText != null && !frozen) {
                    Text(
                        text = breakdownText,
                        style = MaterialTheme.typography.labelSmall.merge(TabularNumStyle),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }

            // Right-aligned BV value
            Text(
                text = evaluatedBv?.let(profile::formatBv) ?: "--",
                style = MaterialTheme.typography.titleMedium.merge(TabularNumStyle),
                fontWeight = FontWeight.Bold,
                color = when {
                    hasViolation -> ext.rose
                    showBonus -> ext.iceAccent
                    frozen -> MaterialTheme.colorScheme.onSurfaceVariant
                    else -> MaterialTheme.colorScheme.onSurface
                },
                textDecoration = if (hasViolation && evaluatedBv == 0.0) TextDecoration.LineThrough else TextDecoration.None,
            )

            // Drag handle OR Lock indicator (44dp instant drag hitbox, strictly isolated from click!)
            if (frozen) {
                Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Outlined.Lock,
                        contentDescription = "已完成锁定",
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    )
                }
            } else {
                Box(
                    modifier = dragHandleModifier
                        .size(44.dp)
                        .semantics { contentDescription = "拖动调整第${index + 1}跳顺序" },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Outlined.DragHandle,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = if (isDragging) ext.iceAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun InlineAlertStrip(
    text: String,
    accent: Color,
    bg: Color,
    onClick: (() -> Unit)? = null,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        shape = RoundedCornerShape(10.dp),
        color = bg,
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(Icons.Outlined.Info, null, Modifier.size(15.dp), tint = accent)
            Text(text, style = MaterialTheme.typography.bodySmall, color = accent, maxLines = 2)
        }
    }
}

@Composable
private fun EmptyProgramPanel(
    recovery: Boolean,
    hasMainPlan: Boolean,
    onGoPrepare: () -> Unit,
    onAddJump: () -> Unit,
    onSolveRecovery: () -> Unit,
) {
    val ext = SkatingThemeTokens.colors
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = ext.iceAccentSoft,
            modifier = Modifier.size(56.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    if (recovery) Icons.Outlined.HealthAndSafety else Icons.Outlined.ViewAgenda,
                    null,
                    Modifier.size(28.dp),
                    tint = ext.iceAccent,
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = if (recovery) "尚未生成失误预案" else "还没有编排内容",
            style = MaterialTheme.typography.titleLarge,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (recovery) {
                if (hasMainPlan) "自动针对最高 BV 连跳漏接计算最优补救，也可指定任意失误情景。"
                else "先在主编排生成或添加跳跃，再一键演练失误补救。"
            } else {
                "前往「准备」勾选单跳与连跳一键生成三档编排，或直接手动添跳。"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (recovery && hasMainPlan) {
                Button(onClick = onSolveRecovery, shape = RoundedCornerShape(12.dp)) {
                    Text("自动计算默认预案")
                }
            } else {
                Button(onClick = onGoPrepare, shape = RoundedCornerShape(12.dp)) {
                    Text("去准备生成")
                }
                OutlinedButton(onClick = onAddJump, shape = RoundedCornerShape(12.dp)) {
                    Text("手动添加第一跳")
                }
            }
        }
    }
}

@Composable
private fun RecoveryScenarioSheet(
    elements: List<PlanElement>,
    frozenCount: Int,
    connected: Boolean,
    videoNote: String?,
    onSolveQuick: (elementId: String?, mode: String) -> Unit,
    onCreateCustom: (index: Int, actual: String, description: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val ext = SkatingThemeTokens.colors
    var selectedIdx by rememberSaveable { mutableIntStateOf(elements.drop(frozenCount).indexOfFirst { it.jumps.size > 1 }.coerceAtLeast(0) + frozenCount) }
    var mode by rememberSaveable { mutableStateOf("MISSED_COMBO") }
    var customActual by rememberSaveable { mutableStateOf(elements.getOrNull(selectedIdx)?.jumps?.firstOrNull().orEmpty()) }
    var customDesc by rememberSaveable { mutableStateOf("连跳第一跳落冰不稳，未接上后跳") }

    val modes = listOf(
        "MISSED_COMBO" to "连跳漏接",
        "POPPED_TO_SINGLE" to "跳空降周",
        "FALL_NO_COMBO" to "摔倒中断",
        "CUSTOM" to "自定义",
    )

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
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
                .imePadding(),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(if (frozenCount > 0) "记录再次失误" else "设定失误情景", style = MaterialTheme.typography.headlineSmall)
                if (frozenCount > 0) {
                    Text("前 $frozenCount 项已完成，保持锁定；仅选择后续跳跃。", style = MaterialTheme.typography.bodySmall)
                }
                videoNote?.let {
                    Surface(shape = RoundedCornerShape(10.dp), color = ext.iceAccentSoft) {
                        Text("关联视频复核：$it", Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }

                Text("失误发生在哪一跳", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    elements.drop(frozenCount).forEachIndexed { offset, el ->
                        val idx = offset + frozenCount
                        val active = idx == selectedIdx
                        Surface(
                            onClick = {
                                selectedIdx = idx
                                customActual = el.jumps.firstOrNull().orEmpty()
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        ) {
                            Text(
                                "${idx + 1}. ${el.jumps.joinToString("+")}",
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                style = MaterialTheme.typography.labelMedium.merge(TabularNumStyle),
                                color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }

                Text("失误类型", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    modes.forEach { (code, label) ->
                        val active = mode == code
                        Surface(
                            onClick = { mode = code },
                            shape = RoundedCornerShape(10.dp),
                            color = if (active) ext.iceAccentSoft else MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, if (active) ext.iceAccent else ext.cardBorder),
                        ) {
                            Text(
                                label,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                style = MaterialTheme.typography.labelLarge,
                                color = if (active) ext.iceAccent else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }

                if (mode == "CUSTOM" || !connected) {
                    OutlinedTextField(
                        value = customActual,
                        onValueChange = { customActual = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("这一跳实际完成的动作") },
                        placeholder = { Text("例如 3Lz 或降周 2Lz") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                    )
                    OutlinedTextField(
                        value = customDesc,
                        onValueChange = { customDesc = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("情景备注") },
                        minLines = 2,
                        shape = RoundedCornerShape(12.dp),
                    )
                }
                Spacer(Modifier.height(4.dp))
            }

            HorizontalDivider(color = ext.cardBorder, thickness = 1.dp)
            Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                Button(
                    onClick = {
                        val chosen = elements.getOrNull(selectedIdx)
                        if (mode != "CUSTOM" && connected) {
                            onSolveQuick(chosen?.id, mode)
                        } else {
                            onCreateCustom(selectedIdx, customActual, customDesc)
                        }
                    },
                    enabled = selectedIdx in frozenCount until elements.size,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(if (mode != "CUSTOM" && connected) "立即求解最优补救" else "建立失误预案", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
private fun LocalRecoveryActions(state: CoachUiState, vm: CoachViewModel) {
    var show by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<RecoveryDraft?>(null) }
    val active = state.recoveryMode && state.recoveryDraftId != null
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { show = true }, modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(0.dp), enabled = state.busy == null) {
            Icon(Icons.Outlined.Save, null, Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(if (active) "本机预案草稿 · 待同步" else "本机预案草稿 · ${state.localRecoveries.size} 份")
        }
        if (active && state.recoverySaved != null && state.recoveryConflict() != null &&
            state.recoverySourceWarning() == null && !state.draft.contextInvalidated) {
            TextButton(onClick = vm::keepRecoveryAsCopy, enabled = state.busy == null) { Text("另存新预案") }
        }
    }
    if (show) {
        AlertDialog(
            onDismissRequest = { show = false },
            title = { Text("本机预案草稿") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(state.draft.title, style = MaterialTheme.typography.titleSmall)
                    state.localRecoveries.forEach { entry ->
                        HorizontalDivider(Modifier.padding(vertical = 8.dp))
                        Text(entry.saved?.title ?: "新预案 · 已完成 ${entry.body.completedPrefix.size} 跳")
                        Text(entry.description, style = MaterialTheme.typography.bodySmall)
                        Row {
                            TextButton(onClick = { show = false; vm.resumeLocalRecovery(entry.id) }) { Text("继续编辑") }
                            TextButton(onClick = { show = false; deleting = entry }) { Text("删除本机草稿") }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { show = false }) { Text("关闭") } },
        )
    }
    deleting?.let { entry ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除这份本机草稿？") },
            text = { Text("未同步的改动将丢失。已保存的方案和其他草稿不受影响。") },
            confirmButton = { TextButton(onClick = { deleting = null; vm.discardLocalRecovery(entry.id) }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
        )
    }
}
