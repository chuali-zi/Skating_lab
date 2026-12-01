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
        val restored = SelectionEditor.restorePlanSelection(previous, selection)
        assertEquals(setOf("3Lz+3T", oldSequence, sequence), restored.selectedCombinations)
        assertEquals(setOf(oldSequence, sequence), restored.selectedSequences)
        assertTrue(restored.excludedDefaults.isEmpty())
        assertTrue(SelectionEditor.isCombinationSelected(restored.selectedCombinations, "3Lz+2A"))
        val toggled = SelectionEditor.toggleCombination(restored, "3Lz+2A")
        assertFalse(sequence in toggled.selectedCombinations)
        assertFalse(sequence in toggled.selectedSequences)
        assertEquals(LocalDraft(), SelectionEditor.restorePlanSelection(restored, null))
    }

    @Test
    fun lowerDefaultsRespectExplicitCancellation() {
        var draft = SelectionEditor.toggleSingle(LocalDraft(), "3S", catalog)
        assertTrue("2A" in draft.selectedSingles)
        draft = SelectionEditor.toggleSingle(draft, "2A", catalog)
        draft = SelectionEditor.toggleSingle(draft, "3T", catalog)
        assertFalse("2A" in draft.selectedSingles)
        assertTrue("2T" in draft.selectedSingles)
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
