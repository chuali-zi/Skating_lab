package com.skatingcoach.android

import com.skatingcoach.android.data.*
import com.skatingcoach.android.ui.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class RecoveryDraftTest {
    private val actor = ActorIdentity("coach", "athlete", "synthetic")
    private val scope = accountDraftKey("https://rink.example/", actor)
    private val first = PlanElement("a", jumps = listOf("3S"), plannedStartSeconds = 20.0)
    private val next = PlanElement("b", jumps = listOf("2A"), plannedStartSeconds = 160.0)
    private val main = LocalDraft(planId = "main", planRevision = 4, elements = listOf(
        first.copy(type = "COMBINATION", jumps = listOf("3S", "2T")), next))
    private val source = PlanView("main", "Main", revision = 4, body = PlanBody(elements = main.elements))
    private val body = PlanBody(
        elements = listOf(first, next), completedPrefix = listOf(first), sourcePlanId = main.planId,
        sourcePlanRevision = main.planRevision, secondHalfStartIndex = 1, notes = "第一次失误",
        recoveryBaseline = RecoveryBaseline(9.23, 7.93, "rules", "1", timingBasis = "TIMED_V1"),
        recoveryMergeBase = RecoveryMergeBase("a", "MISSED_COMBO", listOf(next), 1, "3S+2T"),
        selection = Selection(listOf("2A"), listOf("3S+2T")), videoReview = ReviewRef("review", 2),
    )
    private val original = PlanView("rec", "First", "RECOVERY", 3, body)
    private val initial = CoachUiState(draft = main, accountScope = scope, recoveryMode = true,
        recoverySaved = original, recoveryBody = body, recoveryFrozenCount = 1, plans = listOf(source, original))

    private fun CoachUiState.edit(time: Double) = withRecoveryLayout(
        listOf(first, next.copy(plannedStartSeconds = time)), 1).checkpointRecovery()

    @Test fun accountAndSourcePartitionsDoNotAliasAndLogoutDetachesPointer() {
        val key = recoveryKey(scope, main)
        assertEquals(scope, activeDraftKey(scope))
        assertEquals(scope, accountDraftKey(" https://rink.example  ", actor.copy(displayName = "renamed")))
        assertFalse(key.contains("athlete") || key.contains("coach"))
        assertNotEquals(key, recoveryKey(accountDraftKey("https://rink.example", actor.copy(actorId = "other")), main))
        assertNotEquals(key, recoveryKey(accountDraftKey("https://rink.example", actor.copy(athleteId = "other")), main))
        assertNotEquals(key, recoveryKey(accountDraftKey("https://another.example", actor), main))
        assertNotEquals(key, recoveryKey(scope, main.copy(planId = "other")))
        assertNotEquals(key, recoveryKey(activeDraftKey(null), main))
        assertEquals(GUEST_DRAFT, activeDraftKey("draft.legacy"))
        assertEquals(key, recoveryKey(scope, main.copy(planRevision = 5)))
    }

    @Test fun coldOpenAfter162SecondsRestoresCompleteBodyAndLocksPrefixWithoutStaleScore() {
        val edited = initial.edit(162.0).copy(recoveryReviewReasons = listOf("原第 2 跳的动作或时间已修改"),
            recoveryFailureMode = "POP").checkpointRecovery()
        val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }
        val entries = json.decodeFromString<List<RecoveryDraft>>(json.encodeToString(edited.localRecoveries))
        assertEquals(1, entries.size)
        val cold = CoachUiState(accountScope = scope, draft = main, localRecoveries = entries).restoreRecovery(entries.single())
        assertEquals(Destination.PLAN, cold.destination)
        assertTrue(cold.recoveryMode && cold.recoveryManuallyEdited && !cold.connected)
        assertEquals(edited.recoveryBody, cold.recoveryBody)
        assertEquals(original, cold.recoverySaved)
        assertEquals(162.0, cold.recoveryBody!!.elements.last().plannedStartSeconds)
        assertEquals(1, cold.recoveryFrozenCount)
        assertEquals(body.recoveryBaseline, cold.recoveryBody!!.recoveryBaseline)
        assertEquals(body.recoveryMergeBase, cold.recoveryBody!!.recoveryMergeBase)
        assertEquals(edited.recoveryReviewReasons, cold.recoveryReviewReasons)
        assertEquals("POP", cold.recoveryFailureMode)
        assertNull(cold.recoveryEvaluation)
        assertNull(cold.solvedRecovery)
        assertSame(cold, cold.withRecoveryLayout(listOf(next, first), 1))
        assertFalse(entries.single().belongsTo(main.copy(planId = "other")))
        assertFalse(entries.single().copy(body = body.copy(elements = listOf(next))).belongsTo(main))
    }

    @Test fun sourceOrTargetRevisionChangesBlockPatchButNeverRebaseOfflineEditsImplicitly() {
        val ready = initial.edit(162.0).copy(connected = true)
        assertNull(ready.recoveryConflict())
        val targetChanged = ready.copy(plans = listOf(source, original.copy(revision = 4)))
        assertNotNull(targetChanged.recoveryConflict())
        assertEquals(3L, targetChanged.recoverySaved!!.revision)
        assertNull(targetChanged.copy(recoverySaved = null).recoveryConflict())
        assertNotNull(ready.copy(plans = listOf(source)).recoveryConflict())
        assertNotNull(ready.copy(plans = listOf(source.copy(revision = 5), original)).recoveryConflict())
        assertNotNull(ready.copy(plans = listOf(source.copy(revision = 5), original),
            draft = main.copy(planRevision = 5)).recoveryConflict())
        assertNotNull(ready.copy(draft = main.copy(contextInvalidated = true)).recoveryConflict())
        assertEquals(162.0, targetChanged.recoveryBody!!.elements.last().plannedStartSeconds)
    }

    @Test fun matchingAckOnlyDropsSubmittedRecoveryAndInFlightEditsRemainRetryable() {
        val firstEdit = initial.edit(162.0)
        val second = firstEdit.copy(recoverySaved = null).checkpointRecovery(newScenario = true)
        val ack = original.copy(revision = 4, body = firstEdit.recoveryBody!!)
        val result = second.localRecoveries.acknowledgeRecovery(firstEdit, ack)
        assertEquals(second.localRecoveries.first(), result.single())
        val later = firstEdit.edit(164.0).localRecoveries.acknowledgeRecovery(firstEdit, ack).single()
        assertEquals(164.0, later.body.elements.last().plannedStartSeconds)
        assertEquals(ack, later.saved)
        val firstPost = initial.copy(recoverySaved = null).edit(162.0)
        val afterPost = firstPost.edit(165.0).localRecoveries.acknowledgeRecovery(firstPost, ack).single()
        assertEquals(165.0, afterPost.body.elements.last().plannedStartSeconds)
        assertEquals(ack.id, afterPost.saved!!.id)
    }

    @Test fun unsavedSourcesAreDistinctAndFirstMainSaveBindsOnlyItsOwnDraft() {
        val local = main.copy(localSourceId = "p1", planId = null, planRevision = null)
        val other = local.copy(localSourceId = "p2")
        assertNotEquals(recoveryKey(scope, local), recoveryKey(scope, other))
        val pending = initial.copy(draft = local, recoverySaved = null,
            recoveryBody = body.copy(sourcePlanId = null, sourcePlanRevision = null)).edit(162.0)
        val bound = pending.localRecoveries.single().bindTo(source)
        assertTrue(bound.belongsTo(main))
        assertEquals(4L, bound.body.sourcePlanRevision)
        assertEquals(162.0, bound.body.elements.last().plannedStartSeconds)
        assertEquals(other, acknowledgeMainSave(local, other, source))
    }
}
