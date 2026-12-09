package com.skatingcoach.android

import com.skatingcoach.android.data.*
import com.skatingcoach.android.ui.CoachUiState
import com.skatingcoach.android.ui.recoveryDeltaForDisplay
import org.junit.Assert.*
import org.junit.Test

class RecoveryEditingTest {
    @Test fun recoveryDeltaReflectsCurrentCompleteScoreIncludingLosses() {
        val solved = SolvedRecovery(unchangedFailureBv = 10.0, recoveryDeltaBv = 2.0,
            evaluation = Evaluation(evaluatedTotal = 12.0, scoreComplete = true))
        assertEquals(2.0, recoveryDeltaForDisplay(solved, null)!!, 0.001)
        assertEquals(-1.5, recoveryDeltaForDisplay(solved, Evaluation(evaluatedTotal = 8.5, scoreComplete = true))!!, 0.001)
        assertNull(recoveryDeltaForDisplay(solved, Evaluation(evaluatedTotal = 20.0, scoreComplete = false)))
        assertNull(recoveryDeltaForDisplay(solved.copy(unchangedFailureBv = null), null))
    }

    @Test fun manualEditReplacesSolverAdviceAndKeepsTheFrozenScenario() {
        val actual = PlanElement("first", jumps = listOf("3Lz"))
        val later = PlanElement("later", jumps = listOf("2T"))
        val prefix = listOf(actual)
        val rows = prefix + later
        val scenario = FailureScenario("first", 1, "3Lz+3T", prefix, listOf(later), "开场漏接第二跳")
        val old = "后续保持原安排"
        val body = PlanBody(elements = rows, completedPrefix = prefix, failureDescription = old, secondHalfStartIndex = 1)
        val state = CoachUiState(
            recoveryBody = body, recoveryEvaluation = Evaluation(evaluatedTotal = 7.33), recoveryDescription = old,
            solvedRecovery = SolvedRecovery(scenario = scenario, instruction = old, unchangedFailureBv = 7.33, recoveredBv = 7.33),
        )
        assertSame(state, state.withRecoveryLayout(rows, 1))
        assertSame(state, state.withRecoveryLayout(listOf(later, actual), 1))
        val edited = state.withRecoveryLayout(prefix + later.copy(jumps = listOf("2A")), 1)
        assertEquals(scenario.description, edited.recoveryBody?.notes)
        assertEquals(edited.recoveryBody?.failureDescription, edited.recoveryDescription)
        assertTrue(edited.recoveryDescription.contains("2A"))
        assertFalse(edited.recoveryDescription.contains(old))
        assertEquals(listOf(later.id), edited.solvedRecovery?.changedElementIds)
        assertEquals(7.33, edited.solvedRecovery?.unchangedFailureBv)
        assertNull(edited.solvedRecovery?.recoveredBv)
        assertNull(edited.recoveryEvaluation)
        val removed = edited.withRecoveryLayout(prefix, 1)
        assertTrue(removed.recoveryDescription.contains("无后续跳跃"))
        assertEquals(scenario.description, removed.recoveryBody?.notes)
    }
}
