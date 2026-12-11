package com.skatingcoach.android

import com.skatingcoach.android.data.LocalDraft
import com.skatingcoach.android.data.PlanElement
import com.skatingcoach.android.ui.rebaseUndoAfterSave
import com.skatingcoach.android.ui.safeUndoDraft
import org.junit.Assert.*
import org.junit.Test

class PlanUndoRevisionTest {
    private val a = PlanElement("a", jumps = listOf("3S", "2T"), plannedStartSeconds = 20.0)
    private val b = PlanElement("b", jumps = listOf("2A"), plannedStartSeconds = 150.0)

    @Test fun saveReorderUndoRetainsLatestRevisionAndStableRows() {
        val original = LocalDraft(planId = "main", planRevision = 1, elements = listOf(a,b))
        val reordered = original.copy(elements = listOf(b,a))
        val saved = reordered.copy(planRevision = 2)
        val restored = safeUndoDraft(saved, rebaseUndoAfterSave(reordered,saved,original))!!
        assertEquals("main", restored.planId)
        assertEquals(2L, restored.planRevision)
        assertEquals(listOf(a,b), restored.elements)
    }

    @Test fun firstSaveRebasesSameUnsavedDraftUndoWithoutDetachingIt() {
        val original = LocalDraft(elements = listOf(a))
        val before = original.copy(elements = listOf(a,b))
        val saved = before.copy(planId = "new", planRevision = 1)
        val restored = safeUndoDraft(saved,rebaseUndoAfterSave(before,saved,original))!!
        assertEquals("new", restored.planId)
        assertEquals(1L, restored.planRevision)
        assertEquals(listOf(a), restored.elements)
    }

    @Test fun staleDifferentOrInvalidatedSnapshotsCannotBeRestored() {
        val current = LocalDraft(planId = "main", planRevision = 3)
        assertNull(safeUndoDraft(current,current.copy(planRevision = 2)))
        assertNull(safeUndoDraft(current,current.copy(planId = "other")))
        assertNull(safeUndoDraft(current.copy(contextInvalidated = true),current))
        assertNull(rebaseUndoAfterSave(current,current.copy(planRevision = 4),current.copy(planRevision = 2)))
        assertNull(rebaseUndoAfterSave(current,current.copy(planId = "other",planRevision = 4),current))
    }
}
