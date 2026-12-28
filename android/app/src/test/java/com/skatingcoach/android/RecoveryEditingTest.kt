package com.skatingcoach.android

import com.skatingcoach.android.data.*
import com.skatingcoach.android.ui.CoachUiState
import com.skatingcoach.android.ui.explicitFailureSingle
import com.skatingcoach.android.ui.EvaluationRequests
import com.skatingcoach.android.ui.recoveryDeltaForDisplay
import com.skatingcoach.android.ui.recoveryInstructionForDisplay
import com.skatingcoach.android.ui.savedRecoveryDelta
import com.skatingcoach.android.ui.stackRecoveryMetrics
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class RecoveryEditingTest {
    @Test fun explicitFallOrPopRequiresOneKnownSingleCode() {
        assertEquals("2Lz", explicitFailureSingle(" 2lz "))
        assertEquals("1A", explicitFailureSingle("1A"))
        assertEquals("2Lo", explicitFailureSingle("2LO"))
        for (raw in listOf("", "2Lz+2T", "0A", "5S", "2Z", "3T<")) {
            assertNull(raw, explicitFailureSingle(raw))
        }
    }

    @Test fun recoverySourceMismatchAndUnsavedMainEditsAreVisible() {
        val row = PlanElement("a", jumps = listOf("3S"))
        val main = PlanView("main", "比赛", revision = 3, body = PlanBody(elements = listOf(row)))
        val recovery = PlanBody(elements = listOf(row), completedPrefix = listOf(row), sourcePlanId = main.id, sourcePlanRevision = 3)
        val state = CoachUiState(plans = listOf(main), recoveryBody = recovery,
            draft = LocalDraft(planId = main.id, planRevision = 3, elements = listOf(row)))
        assertNull(state.recoverySourceWarning())
        assertNotNull(state.copy(plans = emptyList()).recoverySourceWarning())
        assertNotNull(state.copy(plans = listOf(main.copy(revision = 4))).recoverySourceWarning())
        assertNotNull(state.copy(draft = state.draft.copy(planId = "different")).recoverySourceWarning())
        assertNotNull(state.copy(draft = state.draft.copy(elements = listOf(row.copy(jumps = listOf("2S"))))).recoverySourceWarning())
    }

    @Test fun separateRecoveryScenariosReceiveDistinctTitles() {
        val state = CoachUiState(draft = LocalDraft(title = "比赛"),
            recoveryBody = PlanBody(completedPrefix = listOf(PlanElement("a"))))
        val base = state.nextRecoveryTitle()
        val first = PlanView("first", base, "RECOVERY", 1, PlanBody())
        val secondState = state.copy(plans = listOf(first))
        val second = secondState.nextRecoveryTitle()
        assertNotEquals(base, second)
        val thirdState = secondState.copy(plans = listOf(first, first.copy(id = "second", title = second)))
        assertNotEquals(base, thirdState.nextRecoveryTitle())
        assertNotEquals(second, thirdState.nextRecoveryTitle())
    }

    @Test fun fatigueInstructionDeduplicatesOnlyExactSolverSentenceAndPreservesOtherWarnings() {
        val action = "第 1 跳 3S+2T 漏接仅成 3S → 未找到符合本次体力限制的原路线补接，后续保持原安排"
        val fatigue = " 当前体力下降：不增加后续单组跳数、总周数或最高周数（按动作代码）；BV 为理论分值，非实际兑现收益。"
        val tail = " 原安排仍有规则待核对。 已保留后续固定跳位。 第 [1] 跳的实际完成与原固定动作不同，保留实际记录。"
        assertEquals(action + tail, recoveryInstructionForDisplay(action + fatigue + tail, true))
        assertEquals(action + fatigue + tail, recoveryInstructionForDisplay(action + fatigue + tail, false))
        val custom = action + " 当前体力下降：后续节奏需另行核对。"
        assertEquals(custom, recoveryInstructionForDisplay(custom, true))
        assertEquals("", recoveryInstructionForDisplay("", true))
    }

    @Test fun narrowOrLargeTextRecoveryComparisonStacks() {
        assertTrue(stackRecoveryMetrics(280f, 1f))
        assertTrue(stackRecoveryMetrics(360f, 1.5f))
        assertFalse(stackRecoveryMetrics(360f, 1f))
    }

    @Test fun olderEvaluationCannotPublishOrClearNewerPaneRequest() {
        val requests = EvaluationRequests()
        val main1 = requests.begin(false)
        val recovery1 = requests.begin(true)
        val main2 = requests.begin(false)
        assertFalse(requests.isLatest(false, main1))
        assertTrue(requests.isLatest(false, main2))
        assertTrue(requests.isLatest(true, recovery1))
        val recovery2 = requests.begin(true)
        assertFalse(requests.isLatest(true, recovery1))
        assertTrue(requests.isLatest(true, recovery2))
        assertTrue(requests.isLatest(false, main2))
        assertTrue(CoachUiState(evaluatingMain = true).evaluating)
        assertFalse(CoachUiState(recoveryMode = true, evaluatingMain = true).evaluating)
    }

    @Test fun savedBaselineRoundTripRetainsContinuationAndRequiresMatchingCompleteScore() {
        val baseline = RecoveryBaseline(12.0, 10.0, "rules", "v1", continuation = true, avoidAddedLoad = true)
        val saved = PlanBody(recoveryBaseline = baseline)
        val reopened = Json.decodeFromString<PlanBody>(Json.encodeToString(saved))
        assertEquals(baseline, reopened.recoveryBaseline)
        val current = Evaluation(ruleSetId = "rules", ruleVersion = "v1", evaluatedTotal = 8.5, scoreComplete = true)
        assertEquals(-1.5, savedRecoveryDelta(reopened.recoveryBaseline, current)!!, 0.001)
        assertNull(savedRecoveryDelta(baseline, current.copy(scoreComplete = false)))
        assertNull(savedRecoveryDelta(baseline, current.copy(ruleVersion = "v2")))
        assertNull(savedRecoveryDelta(null, current))
        assertNull(Json.decodeFromString<PlanBody>("{}").recoveryBaseline)
        assertFalse(Json.decodeFromString<RecoveryBaseline>("{}").avoidAddedLoad)
    }

    @Test fun historicalDeltaOnlyComparesTheSameTimingBasis() {
        val timed = Evaluation(ruleSetId = "rules", ruleVersion = "v1", evaluatedTotal = 9.36,
            scoreComplete = true, checks = listOf(RuleCheck("TIMED_BONUS_V1", "SATISFIED", message = "")))
        val legacy = RecoveryBaseline(9.79, 8.36, "rules", "v1")
        assertNull(savedRecoveryDelta(legacy, timed))
        val fixed = legacy.copy(unchangedFailureBv = 7.93, timingBasis = "TIMED_V1")
        assertEquals(1.43, savedRecoveryDelta(fixed, timed)!!, 0.001)
        val draft = timed.copy(effectiveSecondHalfStartIndex = 2,
            checks = listOf(RuleCheck("DRAFT_LAYOUT_BONUS", "SATISFIED", message = "")))
        assertNull(savedRecoveryDelta(fixed, draft))
        assertNull(savedRecoveryDelta(fixed.copy(timingBasis = "DRAFT_1"), draft))
    }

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
