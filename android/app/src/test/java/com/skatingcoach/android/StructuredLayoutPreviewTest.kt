package com.skatingcoach.android

import com.skatingcoach.android.data.*
import com.skatingcoach.android.ui.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class StructuredLayoutPreviewTest {
    private val profile = LocalSkatingReference.defaultRuleProfiles.first { it.id == DEFAULT_RULE_PROFILE_ID }
    private val draft = LocalDraft(selectedSingles = setOf("2A", "3S", "2Lo"),
        selectedCombinations = setOf("3S+2T", "3S+3T"), globallyExcludedJumps = setOf("3T"),
        situation = "不发送此私人备注")
    private val state = CoachUiState(connected = true, accountScope = "skater", draft = draft)
    private val target = LayoutPreviewTarget("skater", draft, profile)
    private val input = LayoutPreviewInput(3, 1, mapOf(1 to "2A", 3 to "3S+2T"), setOf("3S+2T"), setOf("3S"))

    @Test fun exactPreferencesAndPinsAreEncodedWithoutFreeTextOrTime() {
        val request = target.payload(input)
        assertEquals(listOf("2A", "2Lo", "3S", "3S+2T"), target.actions)
        assertEquals("2A", request["conditions"]!!.jsonObject["fixedPositions"]!!.jsonObject["1"]!!.jsonPrimitive.content)
        assertEquals("3S+2T", request["conditions"]!!.jsonObject["fixedPositions"]!!.jsonObject["3"]!!.jsonPrimitive.content)
        assertEquals("3S+2T", request["preferences"]!!.jsonObject["lessStableActions"]!!.jsonArray.single().jsonPrimitive.content)
        assertEquals("3S", request["preferences"]!!.jsonObject["avoidInSecondHalf"]!!.jsonArray.single().jsonPrimitive.content)
        assertEquals(3, request["slots"]!!.jsonPrimitive.int)
        assertEquals(1, request["secondHalfStartIndex"]!!.jsonPrimitive.int)
        assertFalse(request.toString().contains(draft.situation))
        assertFalse("elements" in request)
        assertFails { target.payload(input.copy(fixedPositions = mapOf(1 to "3S+3T"))) }
        assertFails { target.payload(input.copy(unstable = setOf("4A"))) }
        assertFails { target.payload(input.copy(split = 4)) }
        assertFails { target.payload(input.copy(fixedPositions = mapOf(4 to "2A"))) }
        assertFails { target.payload(input.copy(fixedPositions = mapOf(0 to "2A"))) }
    }

    @Test fun decreasingCountRequiresExplicitReleaseAndPinsRemainAbsolute() {
        assertEquals(listOf(3), input.strandedPositions(2))
        assertNull(input.resize(2, profile.bonusLastElements))
        assertEquals(input.fixedPositions, input.resize(4, profile.bonusLastElements)!!.fixedPositions)
        val reduced = input.pin(3, null).resize(2, profile.bonusLastElements)!!
        assertEquals(mapOf(1 to "2A"), reduced.fixedPositions)
        assertEquals(emptyMap<Int, String>(), reduced.pin(1, "2A").fixedPositions)
        assertEquals(mapOf(1 to "3S"), reduced.pin(1, "3S").fixedPositions)
        assertFails { reduced.pin(3, "2A") }
    }

    @Test fun rejectsSolverCandidateThatDoesNotMatchEveryAbsolutePin() {
        val candidate = StructuredLayoutCandidate(listOf(
            PlanElement("first", jumps = listOf("2A")),
            PlanElement("middle", jumps = listOf("2Lo")),
            PlanElement("last", jumps = listOf("3S", "2T")),
        ), Evaluation())
        assertTrue(input.matches(candidate))
        assertFalse(input.matches(candidate.copy(elements = candidate.elements.reversed())))
        assertFalse(input.matches(candidate.copy(elements = candidate.elements.take(2))))

    }

    @Test fun exactActionAndJumpTypeExclusionsHaveDifferentMeaning() {
        val unrestricted = LayoutPreviewInput(3, 1, mapOf(1 to "2A"), required = setOf("3S+2T"), forbidden = setOf("3S"))
        assertNull(unrestricted.conflict(target.actions))
        val conditions = target.payload(unrestricted)["conditions"]!!.jsonObject
        assertEquals("3S+2T", conditions["requiredElements"]!!.jsonArray.single().jsonPrimitive.content)
        assertEquals("3S", conditions["forbiddenElements"]!!.jsonArray.single().jsonPrimitive.content)
        assertTrue(unrestricted.permits("3S+2T"))
        assertFalse(unrestricted.permits("3S"))
        val forbiddenJump = unrestricted.copy(forbiddenJumps = setOf("3S"))
        assertFalse(forbiddenJump.permits("3S+2T"))
        assertFalse(forbiddenJump.permits("3S+2A+SEQ"))
        assertTrue(forbiddenJump.conflict(target.actions)!!.contains("3S+2T"))
        assertFails { target.payload(forbiddenJump) }
        assertEquals("2Lo", target.payload(unrestricted.copy(forbiddenJumps = setOf("2Lo")))["conditions"]!!
            .jsonObject["forbiddenJumpCodes"]!!.jsonArray.single().jsonPrimitive.content)
        assertNotNull(unrestricted.copy(required = setOf("3S+3T")).conflict(target.actions))
        assertNotNull(unrestricted.copy(slots = 1).conflict(target.actions))
        assertNull(unrestricted.copy(required = setOf("2A"), slots = 1).conflict(target.actions))
        assertNotNull(LayoutPreviewInput(2, 1, forbidden = target.actions.toSet()).conflict(target.actions))
    }

    @Test fun checksReturnedCandidatesForAllHardConstraints() {
        val hard = LayoutPreviewInput(3, 1, mapOf(1 to "2A"), required = setOf("3S+2T"), forbidden = setOf("3S"),
            forbiddenJumps = setOf("2Lo"))
        val candidate = StructuredLayoutCandidate(listOf(
            PlanElement("first", jumps = listOf("2A")),
            PlanElement("middle", jumps = listOf("3S", "2T")),
            PlanElement("last", jumps = listOf("2A")),
        ), Evaluation())
        assertTrue(hard.matches(candidate))
        assertFalse(hard.matches(candidate.copy(elements = candidate.elements.map { it.copy(jumps = listOf("2A")) })))
        assertFalse(hard.matches(candidate.copy(elements = candidate.elements.dropLast(1) + PlanElement("banned", jumps = listOf("3S")))))
        assertFalse(hard.matches(candidate.copy(elements = candidate.elements.dropLast(1) + PlanElement("banned", jumps = listOf("2A", "2Lo")))))
    }

    @Test fun preferredActionsAreSoftAndRepeatedCoverageCannotBeInflated() {
        val request = LayoutPreviewInput(3, 1, mapOf(1 to "2A"), preferred = setOf("2Lo"))
        assertEquals("2Lo", target.payload(request)["preferences"]!!.jsonObject["preferredActions"]!!
            .jsonArray.single().jsonPrimitive.content)
        assertNull(request.copy(forbidden = setOf("2Lo")).conflict(target.actions))
        assertFalse("preferredActions" in target.payload(request.copy(preferred = emptySet()))["preferences"]!!.jsonObject)
        val candidate = StructuredLayoutCandidate(listOf(
            PlanElement("first", jumps = listOf("2A")), PlanElement("middle", jumps = listOf("2Lo")),
            PlanElement("last", jumps = listOf("2Lo"))), Evaluation(),
            LayoutPreferenceFit(0, 0, 1, 1),
            LayoutPreferenceDetails(preferredActions = listOf(LayoutPreferenceMatch(2, "2Lo"))))
        assertTrue(request.priorityFitMatches(candidate))
        assertFalse(request.priorityFitMatches(candidate.copy(preferenceFit = LayoutPreferenceFit(0, 0, 2, 1))))
        assertFalse(request.priorityFitMatches(candidate.copy(preferenceDetails = LayoutPreferenceDetails(
            preferredActions = listOf(LayoutPreferenceMatch(1, "2Lo"))))))
        assertFalse(request.priorityFitMatches(candidate.copy(preferenceFit = null)))
        val missing = candidate.copy(elements = candidate.elements.map { it.copy(jumps = listOf("2A")) },
            preferenceFit = LayoutPreferenceFit(0, 0, 0, 1), preferenceDetails = LayoutPreferenceDetails())
        assertTrue(request.priorityFitMatches(missing))
    }

    @Test fun compactSummaryKeepsAllConditionsAndClearRetainsCountAndSplit() {
        val selected = input.copy(required = setOf("2Lo"), forbidden = setOf("3S"),
            forbiddenJumps = setOf("2Lo"), preferred = setOf("3S+2T", "2A"))
        assertTrue(selected.hasConditions)
        assertEquals("固定：第 1 跳 2A、第 3 跳 3S+2T · 必选：2Lo · 禁用完整动作：3S · 禁用跳种：2Lo", selected.hardSummary())
        assertEquals("不太稳：3S+2T · 后半程不宜：3S · 优先：2A、3S+2T", selected.softSummary())
        assertNotNull(selected.conflict(target.actions))
        val cleared = selected.clearConditions()
        assertEquals(LayoutPreviewInput(3, 1), cleared)
        assertFalse(cleared.hasConditions)
        assertEquals("无", cleared.hardSummary())
        assertEquals("无", cleared.softSummary())
        assertNull(cleared.conflict(target.actions))
        val payload = target.payload(cleared)
        assertFalse("conditions" in payload)
        assertEquals(3, payload["slots"]!!.jsonPrimitive.int)
        assertEquals(1, payload["secondHalfStartIndex"]!!.jsonPrimitive.int)
        assertTrue(payload["preferences"]!!.jsonObject["lessStableActions"]!!.jsonArray.isEmpty())
        assertTrue(payload["preferences"]!!.jsonObject["avoidInSecondHalf"]!!.jsonArray.isEmpty())
        assertFalse("preferredActions" in payload["preferences"]!!.jsonObject)
        assertEquals(selected.fixedPositions, input.fixedPositions)
    }

    @Test fun resultNeverReplacesAnExistingOrChangedDraft() {
        assertTrue(target.canAdopt(state))
        assertFalse(target.canAdopt(state.copy(accountScope = "other")))
        assertFalse(target.canAdopt(state.copy(draft = draft.copy(selectedSingles = setOf("2A")))))
        assertFalse(target.canAdopt(state.copy(connected = false)))
        assertFalse(target.canAdopt(state.copy(runId = "run")))
        val saved = state.copy(draft = draft.copy(planId = "saved"))
        assertFalse(LayoutPreviewTarget("skater", saved.draft, profile).canAdopt(saved))
        val unsaved = state.copy(draft = draft.copy(elements = listOf(PlanElement("row", jumps = listOf("2A")))))
        assertFalse(LayoutPreviewTarget("skater", unsaved.draft, profile).canAdopt(unsaved))
        assertFalse(target.canAdopt(state.copy(recoveryMode = true)))
    }

    @Test fun boundedSearchAndNoSolutionAreDistinguishedAndIncompleteScoresCannotBeAdopted() {
        val legal = StructuredLayoutCandidate(listOf(PlanElement("row", jumps = listOf("2A"))),
            Evaluation(scoreComplete = true, checksComplete = true, evaluatedTotal = 3.3))
        val found = StructuredLayoutResult("FOUND", false, secondHalfStartIndex = 1, candidates = listOf(legal))
        assertTrue(found.statusLabel().contains("可能还有更好方案"))
        assertEquals(legal, found.adoptableCandidate(0))
        assertNull(found.copy(outcome = "SEARCH_BUDGET_EXHAUSTED").adoptableCandidate(0))
        assertNull(found.copy(secondHalfStartIndex = 2).adoptableCandidate(0))
        assertNull(found.copy(candidates = listOf(legal.copy(evaluation = legal.evaluation.copy(scoreComplete = false)))).adoptableCandidate(0))
        assertTrue(StructuredLayoutResult("NO_LEGAL_LAYOUT", true).statusLabel().contains("已确认"))
        assertTrue(StructuredLayoutResult("SEARCH_BUDGET_EXHAUSTED", false).statusLabel().contains("尚未"))
    }

    @Test fun separateCandidateCopyKeepsSourceAndRecoveryContextOutOfNewBody() {
        val original = draft.copy(planId = "cloud-A", planRevision = 7, elements = listOf(
            PlanElement("source1", jumps = listOf("2A")), PlanElement("source2", jumps = listOf("2Lo"))),
            secondHalfStartIndex = 1)
        val context = state.copy(draft = original)
        val comparison = LayoutPreviewTarget("skater", original, profile)
        val candidate = StructuredLayoutCandidate(listOf(PlanElement("candidate1", jumps = listOf("2A")),
            PlanElement("candidate2", jumps = listOf("3S"))),
            Evaluation(scoreComplete = true, checksComplete = true, evaluatedTotal = 8.03))
        val result = StructuredLayoutResult("FOUND", true, secondHalfStartIndex = 1, candidates = listOf(candidate))
        assertTrue(comparison.canSaveCopy(context))
        assertFalse(comparison.canAdopt(context))
        assertFalse(comparison.canSaveCopy(context.copy(accountScope = "different")))
        assertFalse(comparison.canSaveCopy(context.copy(draft = original.copy(title = "edited"))))
        assertFalse(comparison.canSaveCopy(context.copy(recoveryMode = true)))
        assertFalse(comparison.canSaveCopy(context.copy(runId = "pending")))
        assertFalse(target.canSaveCopy(state))
        val copy = comparison.candidateBody(result, 0)!!
        assertEquals(candidate.elements, copy.elements)
        assertEquals(1, copy.secondHalfStartIndex)
        assertNull(copy.sourcePlanId)
        assertNull(copy.sourcePlanRevision)
        assertTrue(copy.completedPrefix.isEmpty())
        assertEquals("", copy.notes)
        assertEquals(original.elements, comparison.draft.elements)
        assertNull(comparison.candidateBody(result.copy(outcome = "NO_LEGAL_LAYOUT"), 0))
    }

    @Test fun onlyMatchingCompleteRuleAndPositionalBasisProducesDelta() {
        val original = draft.copy(elements = listOf(PlanElement("a", jumps = listOf("2A")),
            PlanElement("b", jumps = listOf("2Lo"))), secondHalfStartIndex = 1)
        val t = LayoutPreviewTarget("skater", original, profile)
        val base = Evaluation(ruleSetId = "rules", ruleVersion = "v1", scoreMode = "OFFICIAL_RULES",
            scoreComplete = true, checksComplete = true, effectiveSecondHalfStartIndex = 1, evaluatedTotal = 5.17)
        val candidate = StructuredLayoutCandidate(listOf(PlanElement("c", jumps = listOf("2A")),
            PlanElement("d", jumps = listOf("3S"))), base.copy(evaluatedTotal = 8.03))
        val result = StructuredLayoutResult("FOUND", true, secondHalfStartIndex = 1, candidates = listOf(candidate))
        assertEquals(2.86, t.comparableDelta(base, result, 0)!!, 0.00001)
        assertNull(t.comparableDelta(null, result, 0))
        assertNull(t.comparableDelta(base.copy(ruleVersion = "v2"), result, 0))
        assertNull(t.comparableDelta(base.copy(scoreComplete = false), result, 0))
        assertNull(t.comparableDelta(base.copy(hasViolations = true), result, 0))
        assertNull(t.comparableDelta(base.copy(scoreMode = "CUSTOM"), result, 0))
        assertNull(t.comparableDelta(base, result.copy(secondHalfStartIndex = 0), 0))
        val timed = original.copy(elements = original.elements.map { it.copy(plannedStartSeconds = 10.0) })
        assertNull(LayoutPreviewTarget("skater", timed, profile).comparableDelta(base, result, 0))
        val payload = t.baselinePayload()
        assertEquals(1, payload["secondHalfStartIndex"]!!.jsonPrimitive.int)
        assertFalse(payload.toString().contains(draft.situation))
    }

    private fun assertFails(block: () -> Unit) {
        try { block(); fail("Expected invalid request to be rejected") } catch (_: IllegalArgumentException) { }
    }
}
