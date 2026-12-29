@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package com.skatingcoach.android.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.style.TextAlign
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
    val profile = if (recovery) state.recoveryBody?.let(state::profileForBody) ?: state.activeRuleProfile else state.activeRuleProfile
    if (recovery) recoveryMerge?.let {
        RecoveryMergeDialog(it, profile, vm::dismissRecoveryMerge, vm::applyRecoveryUpdate)
    }
    val bonusLast = profile.bonusLastElements.coerceAtLeast(0)
    val bonusMult = profile.bonusMultiplier

    val rows = if (recovery) state.recoveryBody?.elements.orEmpty() else state.draft.elements
    val evaluation = if (recovery) state.recoveryEvaluation else state.evaluation
    val timed = rows.any { it.plannedStartSeconds != null }
    val mainHasCombo = state.draft.elements.any { it.jumps.size > 1 }
    val ordered = remember(rows) { hasOrderedClock(rows) }
    val splitIndex = state.effectiveSplitIndex(recovery)
    val displayRows = remember(rows, splitIndex) {
        if (rows.isEmpty()) emptyList() else ProgramReorderHelper.buildRows(rows, splitIndex)
    }

    var editingElement by remember { mutableStateOf<Pair<Int, PlanElement>?>(null) }
    var showRenameDialog by rememberSaveable { mutableStateOf(false) }
    var showScenarioSheet by rememberSaveable { mutableStateOf(false) }
    var continuationScenario by rememberSaveable { mutableStateOf(false) }
    var showChecksDialog by rememberSaveable { mutableStateOf(false) }
    var cloudReloadTarget by remember(state.accountScope, state.draft.planId, recovery) { mutableStateOf<MainReloadTarget?>(null) }
    val cloudMainNewer = !recovery && state.draft.planRevision?.let { local ->
        state.plans.any { it.id == state.draft.planId && it.kind == "MAIN" && it.revision > local }
    } == true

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
        val start = boardRowIndex(from.index, displayRows.size)
        val end = boardRowIndex(to.index, displayRows.size)
        if (start != null && end != null && vm.reorderProgramRow(start, end, recovery)) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }
    val moveRow = { from: Int, to: Int ->
        if (!recovery) vm.beginDragUndoSnapshot()
        vm.reorderProgramRow(from, to, recovery)
    }
    val frozenCount = if (recovery) state.recoveryFrozenCount else 0
    val changedIds = state.solvedRecovery?.changedElementIds?.toSet().orEmpty()
    val failedIdx = frozenCount - 1
    var previousMode by remember { mutableStateOf(recovery) }
    LaunchedEffect(recovery) {
        if (previousMode != recovery) lazyListState.scrollToItem(0)
        previousMode = recovery
    }

    val violations = remember(evaluation) {
        evaluation?.checks?.filter { it.status == "VIOLATED" }.orEmpty()
    }
    val nonSatisfiedChecks = remember(evaluation) {
        evaluation?.checks?.filter { it.status != "SATISFIED" }.orEmpty()
    }

    Column(Modifier.fillMaxSize()) {
        var timing by rememberSaveable(state.accountScope, state.draft.sourceKey(), recovery) { mutableStateOf(false) }
        val timingOpen = timing && rows.isNotEmpty()
        androidx.activity.compose.BackHandler(timingOpen) { timing = false }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IcePillSwitch(
                options = listOf("主编排", "失误预案"),
                selectedIndex = if (recovery) 1 else 0,
                onSelect = { idx -> vm.showRecovery(idx == 1) },
                modifier = Modifier.weight(1f),
            )
            if (rows.isNotEmpty() && (timed || timing)) {
                TextButton(
                    onClick = { timing = !timing },
                    modifier = Modifier.heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Icon(if (timing) Icons.Outlined.Check else Icons.Outlined.Tune, null, Modifier.size(19.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (timing) "完成" else "调时间", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        if (timingOpen) {
            JumpTimeBoard(
                clock = state.jumpClock(), enabled = state.busy == null,
                total = evaluation?.evaluatedTotal?.let(profile::formatBv),
                onEdit = { editingElement = it to rows[it] },
                onCommit = vm::commitJumpTime,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        } else LazyColumn(
            state = lazyListState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        ) {
            item(key = Int.MIN_VALUE) {
                Column(
                    Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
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
                        TextButton(onClick = { vm.previewRecoveryUpdate() }, modifier = Modifier.heightIn(min = 48.dp), enabled = state.busy == null) {
                            Text("预览与最新主编排合并")
                        }
                    }
                    if (cloudMainNewer) {
                        InlineAlertStrip("云端编排已有新版，本机草稿仍保留。", ext.amber, ext.amberSoft)
                        TextButton(onClick = { cloudReloadTarget = MainReloadTarget(state.accountScope, state.draft) }, enabled = state.busy == null && state.connected) {
                            Text("载入云端版本")
                        }
                    }
                    if ((!recovery && state.draft.contextInvalidated) || (recovery && state.recoverySaved?.contextInvalidated == true)) {
                        InlineAlertStrip(
                            text = if (recovery) "关联资料已变更，请核对预案。" else "关联资料已变更，点此查看载入选项。",
                            accent = ext.rose,
                            bg = ext.roseSoft,
                            onClick = if (!recovery && state.connected && state.busy == null) {
                                { cloudReloadTarget = MainReloadTarget(state.accountScope, state.draft) }
                            } else null,
                        )
                    }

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

                    if (recovery && rows.isNotEmpty()) {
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
                    } else if (!recovery) {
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
            }
            if (displayRows.isEmpty()) item {
                EmptyProgramPanel(
                    recovery = recovery,
                    hasMainPlan = state.draft.elements.isNotEmpty(),
                    mainHasCombo = mainHasCombo,
                    onGoPrepare = { vm.destination(Destination.PREPARE) },
                    onAddJump = { vm.addElement(it) },
                    onSolveRecovery = {
                        if (state.connected && mainHasCombo) vm.solveRecovery() else showScenarioSheet = true
                    },
                    onChooseScenario = { continuationScenario = false; showScenarioSheet = true },
                    onMain = { vm.showRecovery(false) },
                )
            }
            itemsIndexed(displayRows, key = { _, row -> row.stableKey }) { position, row ->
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
                                    .moveActions(displayRows, position, frozenCount, moveRow)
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
                                last = row.jumpIndex == rows.lastIndex,
                                phase = if (profile.segment == "CUSTOM") null else
                                    jumpPhase(timed, ordered, score),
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
                                dragHandleModifier = if (frozen) Modifier else Modifier
                                    .moveActions(displayRows, position, frozenCount, moveRow)
                                    .draggableHandle(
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
            if (timed) item(key = "spacing") {
                JumpSpacing(state.jumpClock(), onOpen = { timing = true })
            }
        }

        // Keep editing, undo and save reachable even when large text pushes the score offscreen.
        Surface(
            color = MaterialTheme.colorScheme.surface,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val narrow = LocalDensity.current.fontScale > 1.15f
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
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                    modifier = Modifier.heightIn(min = 48.dp).then(if (rows.isEmpty()) Modifier.weight(1f) else Modifier),
                ) {
                    if (!narrow) {
                        Icon(Icons.Outlined.Add, "添加跳跃", Modifier.size(18.dp))
                        Spacer(Modifier.width(3.dp))
                    }
                    Text("添跳", style = MaterialTheme.typography.labelLarge)
                }

                if (!recovery && rows.isNotEmpty()) {
                    // Undo icon button
                    OutlinedIconButton(
                        onClick = vm::undo,
                        modifier = Modifier.size(48.dp),
                        shape = RoundedCornerShape(11.dp),
                        border = BorderStroke(1.dp, ext.cardBorder),
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.Undo, "撤销", Modifier.size(18.dp))
                    }

                    // Solve Recovery Plan shortcut
                    OutlinedButton(
                        onClick = {
                            if (state.recoveryBody != null || state.localRecoveries.isNotEmpty()) vm.showRecovery(true)
                            else if (state.connected && mainHasCombo) vm.solveRecovery() else showScenarioSheet = true
                        },
                        enabled = rows.isNotEmpty() && state.busy == null,
                        shape = RoundedCornerShape(11.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(if (state.recoveryBody == null && state.localRecoveries.isEmpty()) "演练失误" else "查看预案",
                            style = MaterialTheme.typography.labelLarge)
                    }
                } else if (recovery && rows.isNotEmpty()) {
                    if (vm.canUndoRecoveryTime()) {
                        OutlinedIconButton(
                            onClick = vm::undoRecoveryTime, modifier = Modifier.size(48.dp),
                            shape = RoundedCornerShape(11.dp), border = BorderStroke(1.dp, ext.cardBorder),
                        ) { Icon(Icons.AutoMirrored.Outlined.Undo, "撤销时间修改", Modifier.size(18.dp)) }
                    }
                    OutlinedButton(
                        onClick = { continuationScenario = true; showScenarioSheet = true },
                        enabled = rows.size > state.recoveryFrozenCount && state.busy == null,
                        shape = RoundedCornerShape(11.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("再次失误", style = MaterialTheme.typography.labelLarge)
                    }
                }

                // Keep pending local edits visible even after scrolling beyond the draft banner.
                val offlinePending = recovery && !state.connected &&
                    state.localRecoveries.any { it.id == state.recoveryDraftId }
                val localMain = !recovery && !state.connected && rows.isNotEmpty()
                Button(
                    onClick = { vm.savePlan(recovery) },
                    enabled = state.busy == null && rows.isNotEmpty() && state.connected &&
                        (!recovery || state.recoveryConflict() == null),
                    shape = RoundedCornerShape(11.dp),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = if (offlinePending || localMain) 1.dp else 4.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    colors = if (offlinePending || localMain) ButtonDefaults.buttonColors(
                        disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ) else ButtonDefaults.buttonColors(),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            if (recovery) "保存预案" else "保存方案",
                            style = MaterialTheme.typography.labelLarge,
                            textAlign = TextAlign.Center,
                        )
                        if (offlinePending) {
                            Text("离线 · 待同步", color = ext.amber, style = MaterialTheme.typography.labelSmall)
                        } else if (localMain) {
                            Text("仅本机草稿", color = ext.iceAccent, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }

    // Exact entry remains available from both the sequence and clock.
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

    val reloadTarget = cloudReloadTarget
    if (reloadTarget != null && !recovery) {
        AlertDialog(
            onDismissRequest = { cloudReloadTarget = null },
            title = { Text("载入云端版本？") },
            text = {
                Text(if (reloadTarget.stillVisible(state))
                    "本机未保存的主编排修改会被替换。失误预案和云端内容不会改变。"
                else "当前草稿已改变。本机修改已保留，请重新打开载入选项。")
            },
            confirmButton = {
                TextButton(onClick = {
                    cloudReloadTarget = null
                    vm.reloadMainPlan(reloadTarget)
                }, enabled = state.busy == null && reloadTarget.stillVisible(state)) { Text("替换本机草稿") }
            },
            dismissButton = { TextButton(onClick = { cloudReloadTarget = null }) { Text("保留本机草稿") } },
        )
    }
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
            onSolveQuick = { elementId, mode, actual, avoidAddedLoad ->
                showScenarioSheet = false
                continuationScenario = false
                vm.solveRecovery(elementId, mode, continuing, actual, avoidAddedLoad)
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

    BaikalGlassCard(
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
                val ok = evaluation?.evaluatedTotal != null && violationsCount == 0 && rows.isNotEmpty()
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
private fun RecoveryMergeDialog(
    current: PendingRecoveryMerge,
    profile: RuleProfile,
    dismiss: () -> Unit,
    apply: () -> Unit,
) {
    val original = current.original
    val base = original.generatedRecoveryBody()
    val preview = current.result
    fun rowText(row: PlanElement?) = row?.let {
        it.jumps.joinToString("+").ifBlank { "未填动作" } +
            (it.plannedStartSeconds?.let { seconds -> " · ${seconds} 秒" } ?: "")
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
                    val trial = current.trial
                    val score = trial?.evaluation
                    if (current.canApply) {
                        val frozen = original.completedPrefix.size
                        val total = trial?.verifiedMergeBv(frozen)
                        Text(total?.let { "合并试算：${profile.formatBv(it)} BV" }
                            ?: "合并试算：部分规则或分值尚待核实。")
                        val delta = comparableMergeDelta(current.beforeTrial, trial, frozen)
                        val before = current.beforeTrial?.verifiedMergeBv(frozen)
                        if (delta != null && before != null) {
                            Text("合并前：${profile.formatBv(before)} BV")
                            val magnitude = profile.formatBv(kotlin.math.abs(delta))
                            val sign = when {
                                magnitude == profile.formatBv(0.0) -> ""
                                delta > 0 -> "+"
                                else -> "−"
                            }
                            Text("合并前后分差：$sign$magnitude BV")
                        } else Text("合并前后分差：暂无可比较的完整分值。")
                        Text("继续会生成新的待保存预案，不覆盖旧版。")
                    } else {
                        Text("合并后的动作未通过试算，旧预案未被修改。")
                        if (trial != null && (!trial.prefixPreserved ||
                                trial.frozenElementCount != original.completedPrefix.size)) {
                            Text("已完成动作无法保持一致。")
                        }
                        score?.checks.orEmpty().filter { it.status == "VIOLATED" }.forEach { check ->
                            val index = preview.elements.indexOfFirst { it.id == check.elementId }
                            Text(if (index < 0) check.message else "第 ${index + 1} 跳：${check.message}")
                        }
                    }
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
                    val rowConflictsOnly = preview.conflicts.all {
                        it.issue in setOf(RecoveryMergeIssue.JUMP_CONTENT, RecoveryMergeIssue.START_TIME)
                    }
                    if (rowConflictsOnly) {
                        Text(
                            "可在当前预案里把冲突项改回原解，直接重新预览，不用保存旧案。若改的是主编排，先保存主编排。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (current.canApply) TextButton(onClick = apply) { Text("生成新预案") }
            else TextButton(onClick = dismiss) { Text("保留旧预案") }
        },
        dismissButton = { if (current.canApply) TextButton(onClick = dismiss) { Text("取消") } },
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
            val constrainedSolve = baseline?.avoidAddedLoad == true || solved?.avoidAddedLoad == true
            if (constrainedSolve) {
                Text("体力下降 · 求解时不增加后续单组跳数、总周数或最高周数（按动作代码）。BV 是理论分值，实际收益取决于动作完成。",
                    style = MaterialTheme.typography.bodySmall, color = ext.amber)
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

            // Allow the instruction to wrap; the same control still opens scenario editing.
            // The full, original solver message remains in the saved scenario record.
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
                            text = recoveryInstructionForDisplay(description, constrainedSolve)
                                .ifBlank { "点击选择失误位置，计算补救方案" },
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
            }
        }
    }
}

// Remove only the exact redundant solver sentence if the separate, structured
// fatigue flag is present. Keep the action, rule warnings, locks and history intact.
internal fun recoveryInstructionForDisplay(description: String, constrainedSolve: Boolean): String =
    if (constrainedSolve) description.replace(
        " 当前体力下降：不增加后续单组跳数、总周数或最高周数（按动作代码）；BV 为理论分值，非实际兑现收益。",
        "",
    ) else description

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
    val elevation by animateDpAsState(if (isDragging) 5.dp else 0.dp, tween(120), label = "lineLift")
    Surface(
        modifier = modifier.heightIn(min = 48.dp)
            .semantics { contentDescription = "$caption，按住可上下拖动" },
        color = if (isDragging) ext.iceAccentSoft else MaterialTheme.colorScheme.surfaceContainerLow,
        shadowElevation = elevation,
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Schedule, null, Modifier.size(16.dp), tint = ext.iceAccent)
            Text(
                text = caption, modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelLarge.merge(TabularNumStyle),
                color = ext.iceAccent,
            )
            Icon(Icons.Outlined.UnfoldMore, null, Modifier.size(20.dp), tint = ext.iceAccent)
        }
    }
}

@Composable
private fun CompactJumpRow(
    element: PlanElement,
    index: Int,
    last: Boolean,
    phase: String?,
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
    modifier: Modifier = Modifier,
    dragHandleModifier: Modifier = Modifier,
) {
    val ext = SkatingThemeTokens.colors
    val elevation by animateDpAsState(if (isDragging) 6.dp else 0.dp, tween(110), label = "rowElev")
    val scale by animateFloatAsState(if (isDragging) 1.012f else 1f, tween(110), label = "rowScale")

    val bgColor = when {
        isDragging -> MaterialTheme.colorScheme.surface
        frozen && isFailedRow -> ext.amberSoft
        frozen -> ext.frozenBg
        isChangedRow -> ext.iceAccentSoft
        else -> MaterialTheme.colorScheme.surface
    }
    val railColor = when {
        hasViolation -> ext.rose
        isFailedRow -> ext.amber
        frozen -> ext.validGreen
        else -> ext.iceAccent
    }
    val timeWidth = 49.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)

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
        modifier = modifier.fillMaxWidth().scale(scale),
        shape = RoundedCornerShape(
            topStart = if (index == 0) 14.dp else 0.dp,
            topEnd = if (index == 0) 14.dp else 0.dp,
            bottomStart = if (last) 14.dp else 0.dp,
            bottomEnd = if (last) 14.dp else 0.dp,
        ),
        color = bgColor,
        border = if (isDragging) BorderStroke(2.dp, ext.iceAccent) else null,
        shadowElevation = elevation,
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 58.dp)
                .bladeEdge(timeWidth, railColor, bgColor, element.jumps.size > 1, frozen, index == 0, last)
                .then(if (onClick != null) Modifier.clickable(onClickLabel = "编辑跳跃", onClick = onClick) else Modifier),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.width(timeWidth), horizontalAlignment = Alignment.End) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        String.format(java.util.Locale.ROOT, "%02d", index + 1),
                        style = MaterialTheme.typography.labelSmall.merge(TabularNumStyle),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (phase != null) Text(
                        phase, style = MaterialTheme.typography.labelSmall,
                        color = if (showBonus) ext.iceAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (element.plannedStartSeconds != null) Text(
                    planClock(element.plannedStartSeconds),
                    style = MaterialTheme.typography.labelMedium.merge(TabularNumStyle),
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.End,
                )
            }
            Spacer(Modifier.width(31.dp))
            Column(Modifier.weight(1f).padding(top = 5.dp, bottom = 5.dp, end = 3.dp)) {
                JumpCodeDisplay(element = element, muted = frozen && !isFailedRow)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (isFailedRow) {
                        Text("失误点 · 已锁定", style = MaterialTheme.typography.labelMedium, color = ext.amber)
                    } else if (isChangedRow) {
                        Text("补救", style = MaterialTheme.typography.labelMedium, color = ext.iceAccent)
                    }
                    if (frozen && !isFailedRow) {
                        Text("已完成", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (hasViolation) StatusPill("待调整", ext.roseSoft, ext.rose)
                    if (score?.repPenaltyApplied == true) StatusPill("+REP", ext.amberSoft, ext.amber)
                    if (showBonus) {
                        Text("×$bonusMult", style = MaterialTheme.typography.labelMedium.merge(TabularNumStyle),
                            color = ext.iceAccent, fontWeight = FontWeight.Bold)
                    } else if (overBonusCap) {
                        StatusPill("超上限", MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (!frozen && element.jumps.size > 1) {
                        Text(
                            if (element.type.equals("SEQUENCE", ignoreCase = true)) "连续跳" else "连跳",
                            modifier = Modifier.align(Alignment.CenterVertically),
                            style = MaterialTheme.typography.labelMedium, color = ext.iceAccent,
                        )
                    }
                    if (breakdownText != null && !frozen) {
                        Text(
                            text = breakdownText, modifier = Modifier.align(Alignment.CenterVertically),
                            style = MaterialTheme.typography.labelMedium.merge(TabularNumStyle),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Text(
                text = evaluatedBv?.let(profile::formatBv) ?: "--",
                style = MaterialTheme.typography.titleLarge.merge(TabularNumStyle),
                fontWeight = FontWeight.Bold,
                color = when {
                    hasViolation -> ext.rose
                    showBonus -> ext.iceAccent
                    frozen -> MaterialTheme.colorScheme.onSurfaceVariant
                    else -> MaterialTheme.colorScheme.onSurface
                },
                textDecoration = if (hasViolation && evaluatedBv == 0.0) TextDecoration.LineThrough else TextDecoration.None,
            )
            if (frozen) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Lock, "已完成锁定", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                Box(
                    modifier = dragHandleModifier.size(48.dp)
                        .semantics { contentDescription = "拖动调整第${index + 1}跳顺序" },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Outlined.DragIndicator, null, Modifier.size(22.dp),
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
    mainHasCombo: Boolean,
    onGoPrepare: () -> Unit,
    onAddJump: (List<String>) -> Unit,
    onSolveRecovery: () -> Unit,
    onChooseScenario: () -> Unit,
    onMain: () -> Unit,
) {
    val ext = SkatingThemeTokens.colors
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = 8.dp)) {
        if (recovery) {
            Text(when {
                !hasMainPlan -> "先排一组跳跃"
                mainHasCombo -> "如果连跳没接上"
                else -> "当前编排没有连跳"
            }, style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(8.dp))
            Text(when {
                !hasMainPlan -> "回到主编排，添加跳跃后再来演练失误。"
                mainHasCombo -> "先演练分值最高的连跳漏接，或选一跳，记下实际完成的动作。"
                else -> "无需默认漏接预案。需要时可自行选择失误位置，记录实际完成的动作。"
            }, style = MaterialTheme.typography.bodyMedium, color = muted)
            Spacer(Modifier.height(14.dp))
            Button(onClick = if (!hasMainPlan) onMain else if (mainHasCombo) onSolveRecovery else onChooseScenario,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)) {
                Text(when {
                    !hasMainPlan -> "回到主编排"
                    mainHasCombo -> "演练连跳漏接"
                    else -> "自己选失误位置"
                })
            }
            if (hasMainPlan && mainHasCombo) TextButton(onClick = onChooseScenario, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("自己选失误位置")
            }
        } else {
            Text("第一跳怎么开场？", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(5.dp))
            Text("选一组起跳，或点下方「添跳」自己输入。", style = MaterialTheme.typography.bodyMedium, color = muted)
            Spacer(Modifier.height(12.dp))
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
                Column {
                    val examples = listOf(listOf("3Lz", "3T") to "勾手接后外点冰",
                        listOf("2A") to "两周半", listOf("3S", "2T") to "后内结环接后外点冰")
                    examples.forEachIndexed { i, (jumps, hint) ->
                        if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 15.dp), color = ext.cardBorder)
                        Row(Modifier.fillMaxWidth().heightIn(min = 58.dp)
                            .clickable(onClickLabel = "添加第一跳") { onAddJump(jumps) }.padding(horizontal = 15.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(jumps.joinToString("+"), style = MaterialTheme.typography.titleLarge.merge(TabularNumStyle),
                                fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                            Text(hint, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = muted)
                            Icon(Icons.Outlined.Add, null, Modifier.size(21.dp), tint = ext.iceAccent)
                        }
                    }
                }
            }
            TextButton(onClick = onGoPrepare, modifier = Modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(4.dp)) {
                Text("按我的跳跃能力生成")
                Icon(Icons.Outlined.ChevronRight, null, Modifier.size(18.dp))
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
    onSolveQuick: (elementId: String?, mode: String, actual: String?, avoidAddedLoad: Boolean) -> Unit,
    onCreateCustom: (index: Int, actual: String, description: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val ext = SkatingThemeTokens.colors
    var selectedIdx by rememberSaveable { mutableIntStateOf(elements.drop(frozenCount).indexOfFirst { it.jumps.size > 1 }.coerceAtLeast(0) + frozenCount) }
    var mode by rememberSaveable {
        mutableStateOf(if (elements.drop(frozenCount).any { it.jumps.size > 1 }) "MISSED_COMBO" else "POPPED_TO_SINGLE")
    }
    var customActual by rememberSaveable { mutableStateOf(elements.getOrNull(selectedIdx)?.jumps?.firstOrNull().orEmpty()) }
    var customDesc by rememberSaveable { mutableStateOf("") }
    var reportedActual by rememberSaveable { mutableStateOf("") }
    var avoidAddedLoad by rememberSaveable { mutableStateOf(false) }
    val selectedHasCombo = (elements.getOrNull(selectedIdx)?.jumps?.size ?: 0) > 1
    val canChooseLoad = connected && mode != "CUSTOM" && selectedIdx < elements.lastIndex
    val requiresActual = mode == "POPPED_TO_SINGLE" || mode == "FALL_NO_COMBO"
    val actualCode = explicitFailureSingle(reportedActual)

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
        dragHandle = { SheetGrip() },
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
                                reportedActual = ""
                                if (mode == "MISSED_COMBO" && el.jumps.size < 2) mode = "POPPED_TO_SINGLE"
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
                        val available = code != "MISSED_COMBO" || selectedHasCombo
                        Surface(
                            onClick = { if (mode != code) { mode = code; reportedActual = "" } },
                            enabled = available,
                            shape = RoundedCornerShape(10.dp),
                            color = if (active) ext.iceAccentSoft else MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, if (active) ext.iceAccent else ext.cardBorder),
                        ) {
                            Text(
                                label,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                style = MaterialTheme.typography.labelLarge,
                                color = if (!available) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                    else if (active) ext.iceAccent else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }

                if (mode == "MISSED_COMBO" && connected) {
                    Text(
                        "只尝试给后续单跳接上连跳，不更换起跳动作。没有合规接法就保留原动作。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (requiresActual) {
                    Text("记录实际发生的单跳", style = MaterialTheme.typography.labelLarge)
                    Text("明确记录实际周数与跳种，再计算后续安排。摔倒扣分和 GOE 不包含在 BV 中。未完成或带判罚符号请选自定义。",
                        style = MaterialTheme.typography.bodySmall)
                    val family = elements.getOrNull(selectedIdx)?.jumps?.firstOrNull()?.let(::explicitFailureSingle)?.drop(1)
                    if (family != null) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            (1..4).map { "$it$family" }.filter { explicitFailureSingle(it) != null }.forEach { jump ->
                                FilterChip(selected = actualCode == jump, onClick = { reportedActual = jump },
                                    label = { Text("实际 $jump") })
                            }
                        }
                    }
                    OutlinedTextField(value = reportedActual, onValueChange = { reportedActual = it },
                        label = { Text("实际单跳代码") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        isError = reportedActual.isNotBlank() && actualCode == null)
                }
                if (mode == "CUSTOM" || (!connected && !requiresActual)) {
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
                if (canChooseLoad) {
                    FilterChip(
                        selected = avoidAddedLoad,
                        onClick = { avoidAddedLoad = !avoidAddedLoad },
                        label = { Text(if (avoidAddedLoad) "体力明显下降（已选）" else "体力明显下降") },
                        leadingIcon = if (avoidAddedLoad) {
                            { Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }
                        } else null,
                    )
                    if (avoidAddedLoad) Text("本次补救不增加后续单组跳数、总周数或最高周数。仅比较理论 BV，不估算完成概率。",
                        style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(4.dp))
            }

            HorizontalDivider(color = ext.cardBorder, thickness = 1.dp)
            Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                Button(
                    onClick = {
                        val chosen = elements.getOrNull(selectedIdx)
                        if (mode != "CUSTOM" && connected) {
                            onSolveQuick(chosen?.id, mode, if (requiresActual) actualCode else null, canChooseLoad && avoidAddedLoad)
                        } else {
                            if (requiresActual) {
                                val code = actualCode ?: return@Button
                                val kind = if (mode == "POPPED_TO_SINGLE") "跳空降周" else "摔倒中断"
                                onCreateCustom(selectedIdx, code, "第 ${selectedIdx + 1} 跳 $kind，实际完成 $code")
                            } else onCreateCustom(selectedIdx, customActual, customDesc)
                        }
                    },
                    enabled = selectedIdx in frozenCount until elements.size &&
                        (mode != "MISSED_COMBO" || selectedHasCombo) && (!requiresActual || actualCode != null),
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(if (mode != "CUSTOM" && connected) "计算补救方案" else "建立失误预案", style = MaterialTheme.typography.labelLarge)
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
    val ext = SkatingThemeTokens.colors
    val noticeColor = if (active) ext.amber else ext.iceAccent
    Row(
        Modifier.fillMaxWidth().background(if (active) ext.amberSoft else ext.iceAccentSoft, RoundedCornerShape(10.dp))
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = { show = true }, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            colors = ButtonDefaults.textButtonColors(contentColor = noticeColor),
            contentPadding = PaddingValues(0.dp), enabled = state.busy == null) {
            Icon(if (active) Icons.Outlined.CloudOff else Icons.Outlined.History, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(if (active) "本机预案草稿 · 待同步" else "本机预案草稿 · ${state.localRecoveries.size} 份")
        }
        if (active && state.recoverySaved != null && state.recoveryConflict() != null &&
            state.recoverySourceWarning() == null && !state.draft.contextInvalidated) {
            TextButton(onClick = vm::keepRecoveryAsCopy, modifier = Modifier.heightIn(min = 48.dp), enabled = state.busy == null) { Text("另存新预案") }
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
                        HorizontalDivider(Modifier.padding(vertical = 10.dp), color = ext.cardBorder)
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                entry.saved?.title ?: "新预案 · 已完成 ${entry.body.completedPrefix.size} 跳",
                                color = MaterialTheme.colorScheme.onSurface,
                                style = MaterialTheme.typography.titleMedium,
                            )
                            val changes = draftTimeChanges(entry.saved?.body?.elements.orEmpty(), entry.body.elements)
                            if (changes.isNotEmpty()) {
                                Column(
                                    Modifier.fillMaxWidth().background(ext.iceAccentSoft, RoundedCornerShape(10.dp))
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        "合乐时间 · 已保存 → 本机",
                                        color = ext.iceAccent, style = MaterialTheme.typography.labelMedium,
                                    )
                                    changes.forEach { change ->
                                        Text(
                                            change, color = MaterialTheme.colorScheme.onSurface,
                                            style = MaterialTheme.typography.titleMedium.merge(TabularNumStyle),
                                        )
                                    }
                                }
                            }
                            Text(entry.description, style = MaterialTheme.typography.bodySmall)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { show = false; vm.resumeLocalRecovery(entry.id) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                                    shape = RoundedCornerShape(12.dp),
                                ) { Text("继续编辑") }
                                TextButton(
                                    onClick = { show = false; deleting = entry },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    colors = ButtonDefaults.textButtonColors(contentColor = ext.rose),
                                ) { Text("删除本机草稿") }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { show = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("关闭") }
            },
        )
    }
    deleting?.let { entry ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除这份本机草稿？") },
            text = { Text("未同步的改动将丢失。已保存的方案和其他草稿不受影响。") },
            confirmButton = {
                TextButton(
                    onClick = { deleting = null; vm.discardLocalRecovery(entry.id) },
                    modifier = Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = ext.rose),
                ) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }, modifier = Modifier.heightIn(min = 48.dp)) { Text("取消") } },
        )
    }
}
