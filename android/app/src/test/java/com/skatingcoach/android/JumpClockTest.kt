package com.skatingcoach.android

import com.skatingcoach.android.data.*
import com.skatingcoach.android.ui.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class JumpClockTest {
    private fun row(i: Int, time: Double?) = PlanElement("j$i", "SEQUENCE", listOf("3T<", "2A"), time)
    private val rows = listOf(row(0, 20.25), row(1, null), row(2, 119.999), row(3, 190.5))
    private val rules = Json.parseToJsonElement("""{"bonus":{"enabled":true,"startsAtSeconds":120,"includeBoundary":true}}""")
    private val draft = LocalDraft(elements = rows, secondHalfStartIndex = 0, ruleSet = rules)
    private val state = CoachUiState(draft = draft)
    private val clock = state.jumpClock()

    @Test fun spacingReflectsUserTimesWithoutSortingOrInventingIntervals() {
        assertEquals("还有 2 跳未定时", jumpSpacing(listOf(null, 150.0, Double.NaN)))
        assertEquals("第 2 跳早于上一跳", jumpSpacing(listOf(150.0, 20.0)))
        assertEquals("相邻两跳时间相同", jumpSpacing(listOf(20.0, 20.0)))
        assertEquals("两跳相隔 130 秒", jumpSpacing(listOf(20.0, 150.0)))
        assertEquals("两跳相隔 80 秒", jumpSpacing(listOf(20.0, 100.0)))
        assertEquals("最短间隔 0.001 秒", jumpSpacing(listOf(20.0, 119.999, 120.0)))
    }

    @Test fun previewReadsSnapshotNotDraftDivider() {
        assertEquals("前半", clock.half!!.phase(119.999))
        assertEquals("后半", clock.half!!.phase(120.0))
        val exclusive = halfMark(Json.parseToJsonElement("""{"bonus":{"enabled":true,"startsAtSeconds":80,"includeBoundary":false}}"""))
        assertEquals("前半", exclusive!!.phase(80.0))
        assertEquals("后半", exclusive.phase(80.001))
        assertNull(halfMark(Json.parseToJsonElement("""{"bonus":{"enabled":false,"startsAtSeconds":120,"includeBoundary":true}}""")))
        assertNull(halfMark(null))
        assertNull(halfMark(Json.parseToJsonElement("""{"bonus":{"enabled":true,"startsAtSeconds":120}}""")))
    }

    @Test fun missingAndFractionalNeighboursConstrainWithoutInventingTimes() {
        val range = clock.window(2)!!
        assertEquals(20.25, range.drag(-1.0), 0.0)
        assertEquals(190.5, range.drag(999.0), 0.0)
        assertEquals(119.999, range.drag(119.999), 0.0)
        assertNull(clock.window(1)!!.current)
        assertEquals(119.999, clock.window(1)!!.drag(130.0), 0.0)
        assertNull(clock.changed(2, 119.999))
        assertNull(clock.changed(2, 20.0))
        assertNull(clock.changed(2, Double.NaN))
        assertEquals(rows.mapIndexed { i, el -> if (i == 2) el.copy(plannedStartSeconds = 120.0) else el },
            clock.changed(2, 120.0))
    }

    @Test fun invalidOrderAndDuplicateIdsFailClosed() {
        assertNull(clock.copy(rows = rows.reversed()).window(1))
        assertNull(clock.copy(rows = rows + rows[1]).changed(1, 90.0))
        assertNull(clock.changed(-1, 0.0))
        assertNull(clock.changed(5, 0.0))
        assertNull(clock.copy(rows = listOf(row(1, 0.0), row(2, null), row(3, 0.0))).changed(1, 1.0))
    }

    @Test fun recoveryUsesItsOwnRulesAndNeverMovesTheCompletedPrefix() {
        val body = PlanBody(elements = rows, completedPrefix = rows.take(1),
            ruleSet = Json.parseToJsonElement("""{"bonus":{"enabled":true,"startsAtSeconds":105,"includeBoundary":true}}"""))
        val clock = state.copy(recoveryBody = body, recoveryMode = true).jumpClock()
        assertNull(clock.window(0))
        assertNull(clock.changed(0, 22.0))
        assertEquals("后半", clock.half!!.phase(105.0))
        assertEquals(body.completedPrefix, clock.changed(1, 21.0)!!.take(1))
        assertNotEquals(clock, state.copy(recoveryBody = body, recoveryMode = true, accountScope = "other").jumpClock())
    }

    @Test fun undoRestoresOnlyTheMatchingCheckpointAndRejectsStaleRequests() {
        val body = PlanBody(elements = rows, completedPrefix = rows.take(1))
        val saved = state.copy(recoveryBody = body, recoveryMode = true, recoveryFrozenCount = 1).checkpointRecovery()
        val old = saved.localRecoveries.single()
        val sibling = old.copy(id = "side")
        val next = saved.copy(localRecoveries = listOf(old, sibling))
            .withRecoveryLayout(saved.jumpClock().changed(2, 145.0)!!, 0).checkpointRecovery()
        val undo = RecoveryClockUndo(9L, next.jumpClock(), next.localRecoveries.first(), old, old.id, body, null, false, "")
        assertEquals(listOf(old, sibling), undo.restore(next, 9L)!!.localRecoveries)
        assertEquals(listOf(sibling), undo.copy(previous = null, draftId = null).restore(next, 9L)!!.localRecoveries)
        assertNull(undo.restore(next.copy(accountScope = "someone else"), 9L))
        assertNull(undo.restore(next.copy(localRecoveries = listOf(sibling)), 9L))
        assertNull(undo.restore(next.copy(busy = "saving"), 9L))
        assertNull(undo.restore(next, 10L))
    }
}
