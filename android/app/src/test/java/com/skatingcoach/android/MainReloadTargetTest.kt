package com.skatingcoach.android

import com.skatingcoach.android.data.LocalDraft
import com.skatingcoach.android.data.PlanBody
import com.skatingcoach.android.data.PlanView
import com.skatingcoach.android.ui.CoachUiState
import com.skatingcoach.android.ui.Destination
import com.skatingcoach.android.ui.MainReloadTarget
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainReloadTargetTest {
    private val draft = LocalDraft(planId = "main-a", planRevision = 3, title = "本机修改")
    private val initial = CoachUiState(connected = true, accountScope = "account-a",
        destination = Destination.PLAN, draft = draft)
    private val target = MainReloadTarget(initial.accountScope, draft)
    private val currentCloud = PlanView("main-a", "云端", revision = 5, body = PlanBody(elements = emptyList()))

    @Test fun onlyTheConfirmedWorkingDraftCanBeReplaced() {
        assertTrue(target.stillVisible(initial.copy(busy = "正在同步最新方案", plans = listOf(currentCloud))))
        assertFalse(target.stillVisible(initial.copy(draft = draft.copy(title = "后来输入的标题"))))
        assertFalse(target.stillVisible(initial.copy(draft = draft.copy(planId = "main-b"))))
        assertFalse(target.stillVisible(initial.copy(accountScope = "account-b")))
        assertFalse(target.stillVisible(initial.copy(recoveryMode = true)))
        assertFalse(target.stillVisible(initial.copy(destination = Destination.PREPARE)))
        assertFalse(target.stillVisible(initial.copy(connected = false)))
    }

    @Test fun staleOrMismatchedResponseDoesNotReplaceDraft() {
        val listing = listOf(currentCloud, currentCloud.copy(id = "main-b", revision = 6))
        assertFalse(target.accepts(currentCloud.copy(revision = 4), listing))
        assertFalse(target.accepts(currentCloud.copy(revision = 2), emptyList()))
        assertFalse(target.accepts(currentCloud.copy(id = "main-b"), listing))
        assertFalse(target.accepts(currentCloud.copy(kind = "RECOVERY"), listing))
        assertTrue(target.accepts(currentCloud, listing))
        assertTrue(target.accepts(currentCloud.copy(revision = 6), listing))
    }
}
