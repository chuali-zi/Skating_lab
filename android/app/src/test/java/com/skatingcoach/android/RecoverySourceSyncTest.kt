package com.skatingcoach.android

import com.skatingcoach.android.data.*
import com.skatingcoach.android.ui.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class RecoverySourceSyncTest {
    private val first = PlanElement("a", jumps = listOf("3S"), plannedStartSeconds = 20.0)
    private val second = PlanElement("b", jumps = listOf("2A"), plannedStartSeconds = 150.0)
    private val rawRules = Json.parseToJsonElement("""{"multiplier":1.10}""")
    private val canonical = Json.parseToJsonElement("""{"multiplier":1.1}""")
    private val d = LocalDraft(planId = "main", planRevision = 2L, elements = listOf(first, second),
        ruleSet = rawRules, secondHalfStartIndex = 0)
    private val saved = PlanView("main", "My plan", revision = 3L, body = PlanBody(elements = d.elements,
        ruleSet = canonical, ruleProfileId = d.ruleProfileId, secondHalfStartIndex = 0))

    @Test fun canonicalSaveAcknowledgementDoesNotInventDirtyRules() {
        val acknowledged = acknowledgeMainSave(d, d, saved)
        assertEquals(canonical, acknowledged.ruleSet)
        assertEquals(3L, acknowledged.planRevision)
        val r = PlanBody(elements = d.elements, completedPrefix = listOf(first), sourcePlanId = "main", sourcePlanRevision = 3)
        val state = CoachUiState(draft = acknowledged, plans = listOf(saved), recoveryBody = r)
        assertNull(state.recoverySourceWarning())
        assertNotNull(state.copy(draft = acknowledged.copy(ruleSet = rawRules)).recoverySourceWarning())
        assertNotNull(state.copy(draft = acknowledged.copy(planRevision = 2)).recoverySourceWarning())
    }

    @Test fun acknowledgedSaveDoesNotOverwriteEditsDuringRequestOrOtherPlan() {
        val edited = d.copy(elements = listOf(first,second.copy(jumps = listOf("1A"))))
        assertEquals(edited.elements,acknowledgeMainSave(d,edited,saved).elements)
        val other = LocalDraft(planId = "other", planRevision = 1)
        assertEquals(other,acknowledgeMainSave(d,other,saved))
    }

    @Test fun manualEditsAndFrozenPrefixSurviveSourceChangeWithSpecificReviewItems() {
        val base = CoachUiState(draft = d, recoveryBody = PlanBody(elements = d.elements,
            completedPrefix = listOf(first), sourcePlanId = "main", sourcePlanRevision = 2))
        val manual = base.withRecoveryLayout(listOf(first,second.copy(jumps=listOf("1A"))), 0)
        val changed = d.copy(elements = listOf(first, second.copy(plannedStartSeconds=160.0)))
        val retained = manual.recoveryAfterMainChange(changed).copy(draft=changed)
        assertEquals(manual.recoveryBody,retained.recoveryBody)
        assertEquals(listOf(first),retained.recoveryBody!!.completedPrefix)
        assertTrue(retained.recoveryReviewReasons.any { it.contains("第 2 跳") })
        assertNotNull(retained.recoverySourceWarning())
        assertNull(base.recoveryAfterMainChange(changed).recoveryBody)
    }

    @Test fun manualUnsavedRecoveryStillShowsReviewWithoutSourceId() {
        val draft = d.copy(planId=null, planRevision=null)
        val state=CoachUiState(draft=draft,recoveryManuallyEdited=true,recoveryBody=PlanBody(
            elements=draft.elements,completedPrefix=listOf(first)))
        val next=draft.copy(elements=listOf(second,first), secondHalfStartIndex=1)
        val retained=state.recoveryAfterMainChange(next).copy(draft=next)
        assertEquals(state.recoveryBody,retained.recoveryBody)
        assertTrue(retained.recoveryReviewReasons.contains("跳跃顺序已调整"))
        assertTrue(retained.recoveryReviewReasons.contains("后半程分界已调整"))
        assertNotNull(retained.recoverySourceWarning())
    }
    @Test fun savedRecoveryAndRosterChangesAreRetained() {
        val rec = PlanBody(elements=d.elements,completedPrefix=listOf(first),sourcePlanId="main",sourcePlanRevision=2)
        val state=CoachUiState(draft=d,recoveryBody=rec,recoverySaved=PlanView("rec","Recovery","RECOVERY",1,rec))
        val next=d.copy(selectedSingles=setOf("2S"))
        val retained=state.recoveryAfterMainChange(next)
        assertEquals(rec,retained.recoveryBody)
        assertTrue(retained.recoveryReviewReasons.contains("可用动作清单已修改"))
        assertTrue(recoveryMainChanges(d,d.copy(elements=listOf(first,PlanElement("c",jumps=listOf("2S")))))
            .contains("原第 2 跳已删除"))
    }
}
