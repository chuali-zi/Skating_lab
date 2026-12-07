package com.skatingcoach.android

import com.skatingcoach.android.data.LocalDraft
import com.skatingcoach.android.ui.CoachUiState
import org.junit.Assert.*
import org.junit.Test

class SinglesRemovalUndoTest {
    private val before = LocalDraft(
        selectedSingles = linkedSetOf("3S", "2T", "1S"),
        excludedDefaults = setOf("2A"),
    )
    private val cleared = before.copy(selectedSingles = emptySet(), excludedDefaults = emptySet())

    @Test fun undoRestoresSinglesAndExceptionsWhilePreservingInterveningEdits() {
        val removal = requireNotNull(CoachUiState(draft = before).singlesUndoAfter(cleared, true))
        val state = CoachUiState(draft = cleared, singlesRemovalUndo = removal)
        assertEquals(3, state.singlesUndoCount)
        val edited = cleared.copy(situation = "今天练连跳", selectedCombinations = setOf("2T+2T"))
        assertSame(removal, state.singlesUndoAfter(edited, false))
        val restored = removal.restore(edited)
        assertEquals(before.selectedSingles.toList(), restored.selectedSingles.toList())
        assertEquals(before.excludedDefaults, restored.excludedDefaults)
        assertEquals(edited.situation, restored.situation)
        assertEquals(edited.selectedCombinations, restored.selectedCombinations)
        assertNull(state.copy(draft = edited).singlesUndoAfter(restored, false))
    }

    @Test fun subsequentSinglesEditsAndScopeChangesInvalidateThePreviousUndo() {
        val initial = CoachUiState(draft = before)
        val partial = before.copy(selectedSingles = setOf("1S"))
        val first = requireNotNull(initial.singlesUndoAfter(partial, true))
        val state = initial.copy(draft = partial, singlesRemovalUndo = first)
        assertEquals(2, state.singlesUndoCount)
        assertNull(state.singlesUndoAfter(partial.copy(selectedSingles = setOf("1S", "1T")), false))
        assertNull(state.singlesUndoAfter(partial.copy(planId = "another-plan"), false))
        assertNull(state.singlesUndoAfter(partial.copy(contextInvalidated = true), false))
        val second = requireNotNull(state.singlesUndoAfter(cleared, true))
        assertEquals(1, second.count)
        assertEquals(partial, second.restore(cleared))
    }
}
