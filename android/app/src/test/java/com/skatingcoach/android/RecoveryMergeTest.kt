package com.skatingcoach.android

import com.skatingcoach.android.data.Evaluation
import com.skatingcoach.android.data.RecoveryEvaluation
import com.skatingcoach.android.data.PlanBody
import com.skatingcoach.android.ui.allowsMergedDraft
import com.skatingcoach.android.ui.comparableMergeDelta
import com.skatingcoach.android.data.PlanElement
import com.skatingcoach.android.data.RecoveryMergeBase
import com.skatingcoach.android.ui.generatedRecoveryBody
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import com.skatingcoach.android.ui.RecoveryMergeConflict
import com.skatingcoach.android.ui.RecoveryMergeIssue
import com.skatingcoach.android.ui.previewRecoveryMerge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecoveryMergeTest {
    private val a = PlanElement("a", jumps = listOf("2T"), plannedStartSeconds = 45.0)
    private val b = PlanElement("b", jumps = listOf("2A"), plannedStartSeconds = 100.0)
    private val c = PlanElement("c", jumps = listOf("3S"), plannedStartSeconds = 150.0)
    private val bManual = b.copy(jumps = listOf("1A"))
    private val base = PlanBody(
        elements = listOf(a, b, c), completedPrefix = listOf(a),
        sourcePlanId = "plan", sourcePlanRevision = 3, ruleProfileId = "rules", secondHalfStartIndex = 2,
    )
    private val manual = base.copy(elements = listOf(a, bManual, c))
    private val refreshed = base.copy(
        sourcePlanRevision = 4, elements = listOf(a, b.copy(plannedStartSeconds = 105.0), c.copy(jumps = listOf("2S"))),
    )

    @Test fun combinesDisjointFieldsWithoutTouchingPerformedRows() {
        val preview = previewRecoveryMerge(base, manual, refreshed, sameScenario = true)
        assertTrue(preview.canApply)
        assertEquals(listOf(a, bManual.copy(plannedStartSeconds = 105.0), c.copy(jumps = listOf("2S"))), preview.elements)
        assertEquals(3L, manual.sourcePlanRevision!!)
    }

    @Test fun disjointEditsStillNeedWholeProgramTrialBeforeGeneratingADraft() {
        assertTrue(previewRecoveryMerge(base, manual, refreshed, true).canApply)
        val result = RecoveryEvaluation(true, 1, Evaluation(scoreComplete = true, checksComplete = true))
        assertTrue(result.allowsMergedDraft(1))
        assertFalse(result.copy(prefixPreserved = false).allowsMergedDraft(1))
        assertFalse(result.copy(frozenElementCount = 0).allowsMergedDraft(1))
        assertFalse(result.copy(evaluation = result.evaluation.copy(hasViolations = true)).allowsMergedDraft(1))
        // Missing scoring evidence is displayed as unresolved, never as a numeric score.
        assertTrue(result.copy(evaluation = Evaluation()).allowsMergedDraft(1))
    }

    @Test fun reportsOnlyLikeForLikeDeltasFromVerifiedTrials() {
        val scoring = Evaluation(ruleSetId = "isu", ruleVersion = "2026", evaluatedTotal = 9.23,
            scoreComplete = true, checksComplete = true, scoreMode = "RULE_PROFILE")
        val before = RecoveryEvaluation(true, 1, scoring)
        val after = before.copy(evaluation = scoring.copy(evaluatedTotal = 9.73))
        assertEquals(0.5, comparableMergeDelta(before, after, 1)!!, 1e-9)
        assertEquals(-0.5, comparableMergeDelta(after, before, 1)!!, 1e-9)
        assertEquals(0.0, comparableMergeDelta(after, after, 1)!!, 1e-9)
        assertEquals(null, comparableMergeDelta(null, after, 1))
        assertEquals(null, comparableMergeDelta(before, after, 2))
        for (unusable in listOf(scoring.copy(checksComplete = false), scoring.copy(scoreComplete = false),
            scoring.copy(evaluatedTotal = null), scoring.copy(hasViolations = true),
            scoring.copy(ruleVersion = "2025"), scoring.copy(scoreMode = "CUSTOM"))) {
            assertEquals(null, comparableMergeDelta(before, after.copy(evaluation = unusable), 1))
        }
    }

    @Test fun differentChangesToSameFieldPreserveManualAndNameRow() {
        val n = refreshed.copy(elements = listOf(a, b.copy(jumps = listOf("3A")), c))
        val preview = previewRecoveryMerge(base, manual, n, sameScenario = true)
        assertFalse(preview.canApply)
        assertEquals(manual.elements, preview.elements)
        assertEquals(listOf(RecoveryMergeConflict(RecoveryMergeIssue.JUMP_CONTENT, "b")), preview.conflicts)
    }

    @Test fun matchingChangesAreNotConflictsAndUndoRemovesManualIntent() {
        val n = refreshed.copy(elements = listOf(a, bManual, c))
        assertTrue(previewRecoveryMerge(base, manual, n, true).canApply)
        assertEquals(refreshed.elements, previewRecoveryMerge(base, base, refreshed, true).elements)
    }

    @Test fun oldOrUnrelatedSourcesAndUnverifiedScenarioAreReviewOnly() {
        assertEquals(RecoveryMergeIssue.MISSING_BASE, previewRecoveryMerge(null, manual, refreshed, true).conflicts.single().issue)
        assertEquals(RecoveryMergeIssue.SOURCE, previewRecoveryMerge(base, manual, base, true).conflicts.single().issue)
        assertEquals(RecoveryMergeIssue.SOURCE, previewRecoveryMerge(base, manual, refreshed.copy(sourcePlanId = "other"), true).conflicts.single().issue)
        assertEquals(RecoveryMergeIssue.SCENARIO, previewRecoveryMerge(base, manual, refreshed, false).conflicts.single().issue)
    }

    @Test fun refusesChangedOrMisplacedActualPrefix() {
        val changed = a.copy(plannedStartSeconds = 46.0)
        val n = refreshed.copy(completedPrefix = listOf(changed), elements = listOf(changed, b, c))
        assertEquals(RecoveryMergeIssue.PERFORMED_PREFIX, previewRecoveryMerge(base, manual, n, true).conflicts.single().issue)
        assertEquals(RecoveryMergeIssue.PERFORMED_PREFIX, previewRecoveryMerge(base, manual, refreshed.copy(elements = listOf(b, a, c)), true).conflicts.single().issue)
    }

    @Test fun noGuessingForRuleChangesOrStructuralEdits() {
        assertEquals(RecoveryMergeIssue.RULES_OR_SELECTION,
            previewRecoveryMerge(base, manual, refreshed.copy(ruleProfileId = "new"), true).conflicts.single().issue)
        for (rows in listOf(listOf(a, c, b), listOf(a, b), listOf(a, b, b), listOf(a, b, c, c.copy(id = "d")))) {
            val preview = previewRecoveryMerge(base, manual, refreshed.copy(elements = rows), true)
            assertEquals(RecoveryMergeIssue.ROW_ALIGNMENT, preview.conflicts.single().issue)
            assertEquals(manual.elements, preview.elements)
        }
    }

    @Test fun savedBaseRoundTripsSeparatelyFromEditedPlan() {
        val saved = manual.copy(recoveryMergeBase = RecoveryMergeBase("a", "MISSED_COMBO", listOf(b, c), 2))
        val reopened = Json.decodeFromString<PlanBody>(Json.encodeToString(saved))
        assertEquals(manual.elements, reopened.elements)
        assertEquals(base.elements, reopened.generatedRecoveryBody()?.elements)
        assertEquals(null, Json.decodeFromString<PlanBody>(Json.encodeToString(manual)).generatedRecoveryBody())
    }

    @Test fun bonusSplitIsMergedOnlyWhenNonConflicting() {
        val n = refreshed.copy(secondHalfStartIndex = 1)
        assertEquals(1, previewRecoveryMerge(base, manual, n, true).secondHalfStartIndex)
        val preview = previewRecoveryMerge(base, manual.copy(secondHalfStartIndex = 3), n, true)
        assertEquals(3, preview.secondHalfStartIndex)
        assertEquals(RecoveryMergeIssue.BONUS_SPLIT, preview.conflicts.single().issue)
    }
}
