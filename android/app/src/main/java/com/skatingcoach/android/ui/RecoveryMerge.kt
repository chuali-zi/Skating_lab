package com.skatingcoach.android.ui

import com.skatingcoach.android.data.PlanBody
import com.skatingcoach.android.data.PlanElement
import com.skatingcoach.android.data.RecoveryEvaluation
import com.skatingcoach.android.data.RecoveryMergeBase
import com.skatingcoach.android.data.SolvedRecovery

internal enum class RecoveryMergeIssue {
    MISSING_BASE, SOURCE, SCENARIO, PERFORMED_PREFIX, RULES_OR_SELECTION, ROW_ALIGNMENT,
    JUMP_CONTENT, START_TIME, BONUS_SPLIT
}

internal data class RecoveryMergeConflict(val issue: RecoveryMergeIssue, val rowId: String? = null)

internal data class RecoveryMergePreview(
    val elements: List<PlanElement>,
    val secondHalfStartIndex: Int?,
    val conflicts: List<RecoveryMergeConflict>,
) {
    val canApply: Boolean get() = conflicts.isEmpty()
}

internal fun RecoveryEvaluation.allowsMergedDraft(expectedFrozenCount: Int): Boolean =
    prefixPreserved && frozenElementCount == expectedFrozenCount && !evaluation.hasViolations

internal fun RecoveryEvaluation.verifiedMergeBv(frozenCount: Int): Double? =
    evaluation.evaluatedTotal?.takeIf {
        it.isFinite() && allowsMergedDraft(frozenCount) && evaluation.scoreComplete && evaluation.checksComplete
    }

internal fun comparableMergeDelta(before: RecoveryEvaluation?, after: RecoveryEvaluation?, frozenCount: Int): Double? {
    if (before == null || after == null) return null
    val oldBv = before.verifiedMergeBv(frozenCount) ?: return null
    val newBv = after.verifiedMergeBv(frozenCount) ?: return null
    val old = before.evaluation
    val new = after.evaluation
    if (old.ruleSetId.isNullOrBlank() || old.ruleSetId != new.ruleSetId ||
        old.ruleVersion.isNullOrBlank() || old.ruleVersion != new.ruleVersion ||
        old.scoreMode.isNullOrBlank() || old.scoreMode != new.scoreMode
    ) return null
    return (newBv - oldBv).takeIf(Double::isFinite)
}

/**
 * B is the actual solver output before the user's edits, not the original main plan.
 * Caller supplies whether the new solve used the same explicit failure identity and mode.
 * This function never edits sources, attaches a new revision, or carries scoring results.
 */
internal fun previewRecoveryMerge(
    base: PlanBody?,
    manual: PlanBody,
    refreshed: PlanBody,
    sameScenario: Boolean,
): RecoveryMergePreview {
    fun blocked(issue: RecoveryMergeIssue) = RecoveryMergePreview(
        manual.elements, manual.secondHalfStartIndex, listOf(RecoveryMergeConflict(issue)),
    )

    base ?: return blocked(RecoveryMergeIssue.MISSING_BASE)
    val source = base.sourcePlanId
    val baseRevision = base.sourcePlanRevision
    val refreshedRevision = refreshed.sourcePlanRevision
    if (source == null || source != manual.sourcePlanId || source != refreshed.sourcePlanId ||
        baseRevision == null || baseRevision != manual.sourcePlanRevision ||
        refreshedRevision == null || refreshedRevision <= baseRevision
    ) return blocked(RecoveryMergeIssue.SOURCE)
    if (!sameScenario) return blocked(RecoveryMergeIssue.SCENARIO)

    val prefix = base.completedPrefix
    if (prefix.isEmpty() || listOf(base, manual, refreshed).any {
        it.completedPrefix != prefix || it.elements.take(prefix.size) != prefix
    }) return blocked(RecoveryMergeIssue.PERFORMED_PREFIX)
    if (listOf(manual, refreshed).any {
        it.ruleProfileId != base.ruleProfileId || it.ruleSet != base.ruleSet || it.selection != base.selection
    }) return blocked(RecoveryMergeIssue.RULES_OR_SELECTION)
    if (listOf(base, manual, refreshed).any {
        val ids = it.elements.map(PlanElement::id)
        ids.any(String::isBlank) || ids.distinct().size != ids.size
    }) return blocked(RecoveryMergeIssue.ROW_ALIGNMENT)

    val suffixIds = base.elements.drop(prefix.size).map(PlanElement::id)
    val manualRows = manual.elements.drop(prefix.size)
    val refreshedRows = refreshed.elements.drop(prefix.size)
    // Structural edits need review; no attempt to guess which performed or future row matches.
    if (manualRows.map(PlanElement::id) != suffixIds || refreshedRows.map(PlanElement::id) != suffixIds)
        return blocked(RecoveryMergeIssue.ROW_ALIGNMENT)

    val conflicts = mutableListOf<RecoveryMergeConflict>()
    fun <T> merge(b: T, m: T, n: T, issue: RecoveryMergeIssue, rowId: String? = null): T = when {
        m == b -> n
        n == b || m == n -> m
        else -> {
            conflicts += RecoveryMergeConflict(issue, rowId)
            m
        }
    }

    val suffix = base.elements.drop(prefix.size).mapIndexed { index, b ->
        val m = manualRows[index]
        val n = refreshedRows[index]
        // Treat type and jumps as one field, or a merge can make an invalid jump group.
        val (type, jumps) = merge(b.type to b.jumps, m.type to m.jumps, n.type to n.jumps,
            RecoveryMergeIssue.JUMP_CONTENT, b.id)
        m.copy(type = type, jumps = jumps, plannedStartSeconds = merge(
            b.plannedStartSeconds, m.plannedStartSeconds, n.plannedStartSeconds,
            RecoveryMergeIssue.START_TIME, b.id,
        ))
    }
    val split = merge(base.secondHalfStartIndex, manual.secondHalfStartIndex,
        refreshed.secondHalfStartIndex, RecoveryMergeIssue.BONUS_SPLIT)
    if (split != null && split !in 0..manual.elements.size) return blocked(RecoveryMergeIssue.BONUS_SPLIT)
    return RecoveryMergePreview(prefix + suffix, split, conflicts)
}

internal fun PlanBody.captureRecoveryMergeBase(solved: SolvedRecovery, mode: String): RecoveryMergeBase? {
    val failureId = solved.scenario?.elementId ?: return null
    val suffix = elements.drop(completedPrefix.size)
    if (sourcePlanId == null || (sourcePlanRevision ?: 0L) < 1 || failureId.isBlank() || failureId.length > 128 ||
        failureId != completedPrefix.lastOrNull()?.id || elements != solved.proposedElements ||
        elements.take(completedPrefix.size) != completedPrefix ||
        elements.size > 24 || elements.map(PlanElement::id).distinct().size != elements.size ||
        elements.any { it.id.isBlank() } ||
        suffix.any { row ->
            row.id.length > 128 || row.type !in setOf("SINGLE", "COMBINATION", "SEQUENCE") ||
                row.jumps.size > 8 || row.jumps.any { it.length > 32 } ||
                (row.plannedStartSeconds?.let { !it.isFinite() || it < 0 } == true)
        } ||
        (secondHalfStartIndex?.let { it !in 0..elements.size } == true) ||
        mode !in setOf("MISSED_COMBO", "POPPED_TO_SINGLE", "FALL_NO_COMBO")
    ) return null
    val trigger = solved.scenario?.plannedElementKey?.takeIf { it.isNotBlank() && it.length <= 128 } ?: return null
    return RecoveryMergeBase(failureId, mode, suffix, secondHalfStartIndex, trigger)
}

internal fun PlanBody.generatedRecoveryBody(): PlanBody? = recoveryMergeBase?.let {
    copy(elements = completedPrefix + it.generatedSuffix, secondHalfStartIndex = it.secondHalfStartIndex)
}
