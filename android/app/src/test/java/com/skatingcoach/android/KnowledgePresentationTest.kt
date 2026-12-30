package com.skatingcoach.android

import com.skatingcoach.android.data.KnowledgeItem
import com.skatingcoach.android.ui.*
import org.junit.Assert.*
import org.junit.Test

class KnowledgePresentationTest {
    @Test fun partialAndUnreadableSourcesAreNotReportedAsVerifiedRules() {
        val partial = KnowledgeItem("source", "补充规程", status = "partial", competitionKey = "本场比赛")
        assertEquals("部分文字可检索", knowledgeStatusLabel(partial))
        assertTrue(knowledgeReviewMessage(partial).contains("仍需复核"))
        assertEquals("适用比赛：本场比赛", knowledgeScopeLabel(partial))
        val unreadable = partial.copy(status = "awaiting_visual", competitionKey = null)
        assertEquals("待识别复核", knowledgeStatusLabel(unreadable))
        assertTrue(knowledgeReviewMessage(unreadable).contains("暂未提取到可靠文字"))
        assertEquals("适用范围：通用资料", knowledgeScopeLabel(unreadable))
        val ready = partial.copy(status = "ready")
        assertEquals("文字可检索", knowledgeStatusLabel(ready))
        assertTrue(knowledgeReviewMessage(ready).contains("未自动替换计分规则"))
    }
}
