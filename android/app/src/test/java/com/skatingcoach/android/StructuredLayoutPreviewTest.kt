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

    private fun assertFails(block: () -> Unit) {
        try { block(); fail("Expected invalid request to be rejected") } catch (_: IllegalArgumentException) { }
    }
}
