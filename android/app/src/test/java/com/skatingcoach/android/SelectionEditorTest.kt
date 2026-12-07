package com.skatingcoach.android

import com.skatingcoach.android.data.JumpOption
import com.skatingcoach.android.data.LocalDraft
import com.skatingcoach.android.data.PlanElement
import com.skatingcoach.android.data.Selection
import com.skatingcoach.android.ui.ProgramListRow
import com.skatingcoach.android.ui.ProgramReorderHelper
import com.skatingcoach.android.ui.SelectionEditor
import org.junit.Assert.*
import org.junit.Test

class SelectionEditorTest {
    private val catalog = listOf(
        JumpOption("1S", "后内结环", 1, 0.4),
        JumpOption("1Eu", "Euler 连接跳", 1, 0.5),
        JumpOption("2A", "阿克塞尔", 2, 3.3),
        JumpOption("2T", "后外点冰", 2, 1.3),
        JumpOption("3S", "后内结环", 3, 4.3),
        JumpOption("3T", "后外点冰", 3, 4.2),
    )

    @Test
    fun restoredPlanShowsSavedSequencesAndCanDeselectThemOnce() {
        val sequence = "3Lz+2A+SEQ"
        val oldSequence = "3S+2A+SEQ"
        val previous = LocalDraft(selectedCombinations = setOf("2T+2T"), excludedDefaults = setOf("2T"))
        val selection = Selection(listOf("3Lz"), listOf("3Lz+3T", oldSequence), listOf(sequence))
        val restored = SelectionEditor.restorePlanSelection(previous, selection, catalog)
        assertEquals(setOf("3Lz+3T", oldSequence, sequence), restored.selectedCombinations)
        assertEquals(setOf(oldSequence, sequence), restored.selectedSequences)
        assertEquals(setOf("1S", "2A", "2T"), restored.excludedDefaults)
        assertTrue(SelectionEditor.isCombinationSelected(restored.selectedCombinations, "3Lz+2A"))
        val toggled = SelectionEditor.toggleCombination(restored, "3Lz+2A")
        assertFalse(sequence in toggled.selectedCombinations)
        assertFalse(sequence in toggled.selectedSequences)
        assertEquals(LocalDraft(), SelectionEditor.restorePlanSelection(restored, null, catalog))
    }

    @Test
    fun lowerDefaultsRespectExplicitCancellation() {
        var draft = SelectionEditor.toggleSingle(LocalDraft(), "3S", catalog)
        assertTrue("2A" in draft.selectedSingles)
        draft = SelectionEditor.toggleSingle(draft, "2A", catalog)
        assertTrue("3S" in draft.selectedSingles)
        draft = SelectionEditor.toggleSingle(draft, "3T", catalog)
        assertFalse("2A" in draft.selectedSingles)
        assertTrue("2T" in draft.selectedSingles)
    }

    @Test
    fun clearingDoublesDropsEveryHigherSingleButKeepsLowerChoicesAndIndependentGroups() {
        val jumps = catalog + listOf(JumpOption("1T", "后外点冰", 1), JumpOption("4T", "后外点冰", 4))
        var draft = SelectionEditor.toggleSingle(LocalDraft(), "4T", jumps)
        draft = SelectionEditor.toggleSingle(draft, "1S", jumps)
        draft = SelectionEditor.toggleSingle(draft, "3T", jumps)
        draft = SelectionEditor.toggleCombination(draft, "3S+3T")
        draft = SelectionEditor.toggleCombination(draft, "3S+2A+SEQ")
        // An old plan can contain higher jumps missing from the current catalog.
        draft = draft.copy(selectedSingles = draft.selectedSingles + "5T")
        val cleared = SelectionEditor.toggleGroup(draft, 2, jumps)
        assertEquals(setOf("1T"), cleared.selectedSingles)
        assertEquals(draft.selectedCombinations, cleared.selectedCombinations)
        assertEquals(draft.selectedSequences, cleared.selectedSequences)
        assertEquals(setOf("1S", "3T"), cleared.excludedDefaults)

        val reselected = SelectionEditor.toggleSingle(cleared, "4T", jumps)
        assertEquals(setOf("1T", "2A", "2T", "3S", "4T"), reselected.selectedSingles)
    }

    @Test
    fun partialGroupCanBeCompletedOrClearedWithItsHigherSelections() {
        val partial = LocalDraft(selectedSingles = setOf("1S", "2T", "3S"), excludedDefaults = setOf("2A"))
        assertEquals(setOf("1S", "2A", "2T", "3S"), SelectionEditor.toggleGroup(partial, 2, catalog).selectedSingles)
        val cleared = SelectionEditor.clearFromGroup(partial, 2, catalog)
        assertEquals(setOf("1S"), cleared.selectedSingles)
        assertEquals(setOf("2A"), cleared.excludedDefaults)
        val empty = SelectionEditor.clearFromGroup(cleared, 1, catalog)
        assertTrue(empty.selectedSingles.isEmpty())
        assertTrue(empty.excludedDefaults.isEmpty())
        assertEquals(partial, SelectionEditor.clearFromGroup(partial, 9, catalog))
    }

    @Test
    fun savedLowerOmissionsStayExcludedWhenSelectingAnotherTriple() {
        val saved = Selection(listOf("1S", "2T", "3S", "1Eu"), emptyList(), emptyList())
        val restored = SelectionEditor.restorePlanSelection(LocalDraft(), saved, catalog)
        assertEquals(setOf("2A"), restored.excludedDefaults)
        val expanded = SelectionEditor.toggleSingle(restored, "3T", catalog)
        assertEquals(setOf("1S", "2T", "3S", "3T"), expanded.selectedSingles)
        assertTrue(SelectionEditor.toggleSingle(expanded, "2A", catalog).excludedDefaults.isEmpty())
    }

    @Test
    fun savedGlobalExclusionsSurviveLocalEditsAndResetWhenOpeningAnotherPlan() {
        val saved = Selection(listOf("1S", "2T", "2A", "3S"), listOf("3S+3T"), globallyExcludedJumps = listOf("3T"))
        val restored = SelectionEditor.restorePlanSelection(LocalDraft(), saved, catalog)
        val cleared = SelectionEditor.toggleGroup(restored, 2, catalog)
        val edited = SelectionEditor.toggleSingle(cleared, "1S", catalog)
        val outgoing = SelectionEditor.planSelection(edited)
        assertEquals(listOf("3T"), outgoing.globallyExcludedJumps)
        assertEquals(listOf("3S+3T"), outgoing.selectedCombinations)
        assertTrue(outgoing.selectedSingles.isEmpty())
        val next = SelectionEditor.restorePlanSelection(edited, null, catalog)
        assertTrue(next.globallyExcludedJumps.isEmpty())
    }

    @Test
    fun singleAndCombinationSelectionsStayIndependent() {
        var draft = SelectionEditor.toggleCombination(LocalDraft(), "3S+3T")
        draft = SelectionEditor.toggleSingle(draft, "3T", catalog)
        draft = SelectionEditor.toggleSingle(draft, "3T", catalog)
        assertFalse("3T" in draft.selectedSingles)
        assertTrue("3S+3T" in draft.selectedCombinations)
    }

    @Test
    fun cancelledCombinationDefaultDoesNotReappear() {
        var draft = SelectionEditor.toggleCombination(LocalDraft(), "3S+3T")
        draft = SelectionEditor.toggleCombination(draft, "3S+2T")
        draft = SelectionEditor.toggleCombination(draft, "3S+3T")
        draft = SelectionEditor.toggleCombination(draft, "3S+3T")
        assertFalse("3S+2T" in draft.selectedCombinations)
    }

    @Test
    fun reopeningSavedCombinationsPreservesAnOmittedLowerDefault() {
        val saved = Selection(emptyList(), listOf("3S+3T", "3F+3T", "3F+2T"))
        val restored = SelectionEditor.restorePlanSelection(LocalDraft(), saved, catalog)
        assertEquals(setOf("3S+2T"), restored.excludedCombinationDefaults)
        val removed = SelectionEditor.toggleCombination(restored, "3S+3T")
        val reselected = SelectionEditor.toggleCombination(removed, "3S+3T")
        assertEquals(saved.selectedCombinations.toSet(), reselected.selectedCombinations)
    }

    @Test
    fun legacySequenceSpellingsShareOneEntryWhenRestoredToggledAndSent() {
        val seq = "3S+2A+SEQ"
        val bare = "3S+2A"
        val legacy = LocalDraft(selectedCombinations = setOf(bare, "3S+3T"), selectedSequences = setOf(seq, bare))
        val saved = SelectionEditor.planSelection(legacy)
        assertEquals(listOf(seq), saved.selectedSequences)
        assertEquals(listOf("3S+3T"), saved.selectedCombinations)

        val restored = SelectionEditor.restorePlanSelection(legacy, saved.copy(selectedCombinations = listOf(bare)), catalog)
        assertEquals(setOf(seq), restored.selectedCombinations)
        val removed = SelectionEditor.toggleCombination(restored, bare)
        assertTrue(removed.selectedCombinations.isEmpty())
        assertTrue(removed.selectedSequences.isEmpty())
        val reselected = SelectionEditor.toggleCombination(removed, bare)
        assertEquals(setOf(seq), reselected.selectedCombinations)
        assertEquals(setOf(seq), reselected.selectedSequences)
    }

    @Test
    fun clearingAllSinglesResetsExcludedDefaultsSoChecking3SLinksLowerJumpsAgain() {
        // Reproduces real-user video 00:21-00:46 bug: clearing previous draft via group toggles
        // must not permanently poison lower-rev auto-linking on a fresh selection.
        var draft = SelectionEditor.toggleGroup(LocalDraft(), 3, catalog)
        assertTrue("1S" in draft.selectedSingles)
        assertTrue("2A" in draft.selectedSingles)
        draft = SelectionEditor.toggleGroup(draft, 3, catalog)
        draft = SelectionEditor.toggleGroup(draft, 2, catalog)
        draft = SelectionEditor.toggleGroup(draft, 1, catalog)
        assertTrue(draft.selectedSingles.isEmpty())

        draft = SelectionEditor.toggleSingle(draft, "3S", catalog)
        assertTrue("2A" in draft.selectedSingles)
        assertTrue("2T" in draft.selectedSingles)
        assertTrue("1S" in draft.selectedSingles)
        assertFalse("1Eu" in draft.selectedSingles)
    }

    @Test
    fun tripleLutzComboAlsoAddsLower2TDefaultAndSequencesTrackSeparately() {
        var draft = SelectionEditor.toggleCombination(LocalDraft(), "3Lz+3T")
        assertTrue("3Lz+3T" in draft.selectedCombinations)
        assertTrue("3Lz+2T" in draft.selectedCombinations)

        draft = SelectionEditor.toggleCombination(draft, "3Lz+2A+SEQ")
        assertTrue("3Lz+2A+SEQ" in draft.selectedCombinations)
        assertTrue("3Lz+2A+SEQ" in draft.selectedSequences)
    }

    @Test
    fun draggingJumpAcrossPhysicalBonusLineUpdatesSplitIndex() {
        val els = listOf("3S", "2A", "3F", "3Lz+3T", "3F+3T", "3Lz").mapIndexed { i, code ->
            PlanElement("e${i + 1}", if ('+' in code) "COMBINATION" else "SINGLE", code.split('+'))
        }
        // Display rows: [e1(0), e2(1), e3(2), LINE(3), e4(4), e5(5), e6(6)]
        val rows = ProgramReorderHelper.buildRows(els, 3)
        assertEquals(7, rows.size)
        assertTrue(rows[3] is ProgramListRow.BonusLineRow)

        // Drag e4 (display index 4) UP across LINE (display index 3)
        val afterCross = ProgramReorderHelper.moveRow(els, 3, fromDisplayIndex = 4, toDisplayIndex = 3)
        assertNotNull(afterCross)
        assertEquals(4, afterCross!!.secondHalfStartIndex)
        assertEquals(els.map { it.id }, afterCross.elements.map { it.id })

        // Drag LINE itself from index 4 UP to index 2
        val afterLineDrag = ProgramReorderHelper.moveRow(afterCross.elements, afterCross.secondHalfStartIndex, fromDisplayIndex = 4, toDisplayIndex = 2)
        assertNotNull(afterLineDrag)
        assertEquals(2, afterLineDrag!!.secondHalfStartIndex)
        assertEquals(els.map { it.id }, afterLineDrag.elements.map { it.id })
    }

    @Test
    fun recoveryFrozenPrefixCannotBeMovedOrCrossed() {
        val els = listOf("2A", "3S", "3Lz", "3F", "3Lo").mapIndexed { i, code ->
            PlanElement("e${i + 1}", "SINGLE", listOf(code))
        }
        // First 3 elements frozen; split at 3 -> [e1(0), e2(1), e3(2), LINE(3), e4(4), e5(5)]
        assertNull(ProgramReorderHelper.moveRow(els, 3, fromDisplayIndex = 1, toDisplayIndex = 4, frozenCount = 3))
        assertNull(ProgramReorderHelper.moveRow(els, 3, fromDisplayIndex = 4, toDisplayIndex = 1, frozenCount = 3))

        // Dragging non-frozen e5 up to e4 is permitted
        val valid = ProgramReorderHelper.moveRow(els, 3, fromDisplayIndex = 5, toDisplayIndex = 4, frozenCount = 3)
        assertNotNull(valid)
        assertEquals(listOf("e1", "e2", "e3", "e5", "e4"), valid!!.elements.map { it.id })
    }
}
