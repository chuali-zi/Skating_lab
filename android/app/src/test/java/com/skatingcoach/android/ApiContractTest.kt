package com.skatingcoach.android

import com.skatingcoach.android.data.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class ApiContractTest {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }

    @Test
    fun legacyRecoveryFallbackRequiresMissingSolverAndReachableDefaultRoute() = runBlocking {
        val error = ApiException(500, "INTERNAL_ERROR", "Server error")
        fun missing() = MockResponse().setResponseCode(500).setBody("""{"code":"INTERNAL_ERROR"}""")
        MockWebServer().use { server ->
            val api = CoachApi(server.url("/").toString())
            server.enqueue(MockResponse().setResponseCode(200).setHeader("Allow", "POST,OPTIONS"))
            assertFalse(api.isRecoverySolverMissing(error))
            assertEquals("OPTIONS", server.takeRequest().method)
            server.enqueue(missing())
            server.enqueue(MockResponse().setResponseCode(200).setHeader("Allow", "POST,OPTIONS"))
            assertTrue(api.isRecoverySolverMissing(error))
            assertEquals("/api/v1/scoring/solve-recovery", server.takeRequest().path)
            assertEquals("/api/v1/scoring/default-failure", server.takeRequest().path)
            server.enqueue(missing())
            server.enqueue(missing())
            assertFalse(api.isRecoverySolverMissing(error))
            assertTrue(api.isRecoverySolverMissing(ApiException(404, null, "Missing")))
        }
    }

    @Test
    fun disconnectedServiceHasAnActionableMessageWithoutLosingTheCause() = runBlocking {
        val server = MockWebServer()
        server.start()
        val api = CoachApi(server.url("/").toString())
        server.shutdown()
        try {
            api.get<MemoryEnvelope>("/api/v1/memory")
            fail("Expected connection failure")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("暂时无法连接服务"))
            assertTrue(e.message.orEmpty().contains("当前输入已保留"))
            assertNotNull(e.cause)
        }
    }

    @Test
    fun completeCustomRulesKeepIdentityAndBonusAcrossOldAndCurrentPlanFormats() {
        val rules = Json.parseToJsonElement("""{"id":"club-finals","sourceReference":"俱乐部章程","baseValues":{"3S":8.0,"2A":7.77},"bonus":{"enabled":true,"multiplier":1.25,"lastElementsWindow":2,"maximumAwards":1},"limits":{"elements":{"maximum":4}},"sequenceMultiplier":1,"scoreScale":3,"roundingMode":"HALF_UP","allApplicableRulesRepresented":true}""")
        val catalog = LocalSkatingReference.defaultRuleProfiles
        for (reportedId in listOf(null, DEFAULT_RULE_PROFILE_ID, "club-finals")) {
            val profile = profileForSnapshot(catalog, reportedId, rules)
            assertEquals("club-finals", profile.id)
            assertEquals("club-finals", profile.displayName)
            assertEquals("CUSTOM", profile.segment)
            assertEquals(rules, profile.ruleSet)
            assertEquals(4, profile.maxElements)
            assertEquals(1, profile.bonusLastElements)
            assertEquals(1.25, profile.bonusMultiplier, 0.0)
            assertEquals(7.77, profile.catalogBv("2A", 3.30)!!, 0.0)
            assertEquals(7.77, profile.previewBv(listOf("2A"))!!, 0.0)
            assertNull(profile.catalogBv("2T", 1.30))
            assertNull(profile.catalogBv(null, 4.60))
            assertNull(profile.previewBv(listOf("2A", "2T")))
            assertEquals("9.713", profile.formatBv(9.713))
        }
        assertEquals("3.30", catalog.first().formatBv(3.3))
        assertNull(LocalSkatingReference.baseValueOf("3S", "club-finals"))
        assertEquals(DEFAULT_RULE_PROFILE_ID, profileForSnapshot(catalog, null, Json.parseToJsonElement("""{"id":"partial"}""")).id)
    }

    @Test
    fun singleJumpTypeIsSentEvenWhenItIsTheKotlinDefault() {
        val element = PlanElement("single-1", jumps = listOf("3S"))
        val encoded = Json.parseToJsonElement(Json.encodeToString(element)).jsonObject
        assertEquals("SINGLE", encoded.getValue("type").jsonPrimitive.content)
        val api = CoachApi("http://127.0.0.1:8080")
        val body = api.encodePlanBody(PlanBody(elements = listOf(element), ruleProfileId = DEFAULT_RULE_PROFILE_ID, secondHalfStartIndex = 0)).jsonObject
        assertEquals("SINGLE", body.getValue("elements").jsonArray.single().jsonObject.getValue("type").jsonPrimitive.content)
        assertEquals(DEFAULT_RULE_PROFILE_ID, body.getValue("ruleProfileId").jsonPrimitive.content)
        assertEquals(0, body.getValue("secondHalfStartIndex").jsonPrimitive.content.toInt())
    }

    @Test
    fun knowledgeDetailReadsNestedSourceAndOriginalLocator() {
        val detail = json.decodeFromString<KnowledgeDetail>(
            """{"source":{"id":"source-1","title":"比赛补充通知","status":"partial","revision":2},"blocks":[{"id":"block-1","text":"条款原文","locator":"第2页"}]}"""
        )
        assertEquals("比赛补充通知", detail.title)
        assertEquals("partial", detail.status)
        assertEquals("第2页", detail.blocks.single().locator)
    }

    @Test
    fun unknownScoreRemainsNullInsteadOfShowingKnownSubtotalAsTotal() {
        val score = json.decodeFromString<Evaluation>(
            """{"knownSubtotal":12.3,"evaluatedTotal":null,"scoreComplete":false,"checksComplete":false,"checks":[{"code":"TIME_UNKNOWN","status":"UNKNOWN","message":"时间待核实"}]}"""
        )
        assertNull(score.evaluatedTotal)
        assertFalse(score.scoreComplete)
        assertEquals("UNKNOWN", score.checks.single().status)
    }

    @Test
    fun recoveryRoundTripKeepsSourceAndFrozenPrefix() {
        val prefix = listOf(PlanElement("performed-1", jumps = listOf("2T"), plannedStartSeconds = 30.0))
        val body = PlanBody(
            elements = prefix + PlanElement("future-2", jumps = listOf("2A")),
            completedPrefix = prefix,
            sourcePlanId = "main-plan",
            failureDescription = "第一跳降周",
            ruleProfileId = DEFAULT_RULE_PROFILE_ID,
            secondHalfStartIndex = 1,
        )
        val restored = json.decodeFromString<PlanBody>(Json.encodeToString(body))
        assertEquals(prefix, restored.completedPrefix)
        assertEquals("main-plan", restored.sourcePlanId)
        assertEquals(DEFAULT_RULE_PROFILE_ID, restored.ruleProfileId)
        assertEquals(1, restored.secondHalfStartIndex)
    }

    @Test
    fun authenticatedRequestAndConflictArePreserved() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(409).setBody("""{"code":"REVISION_CONFLICT","message":"内容已更新，请刷新"}"""))
            val api = CoachApi(server.url("/").toString())
            api.token = "test-session-only"
            try {
                api.get<MemoryEnvelope>("/api/v1/memory")
                fail("Expected conflict")
            } catch (e: ApiException) {
                assertEquals(409, e.status)
                assertEquals("REVISION_CONFLICT", e.code)
                assertEquals("内容已更新，请刷新", e.message)
            }
            val request = server.takeRequest()
            assertEquals("Bearer test-session-only", request.getHeader("Authorization"))
            assertEquals("/api/v1/memory", request.path)
        }
    }

    @Test
    fun v2RuleProfilesCombosZayakAndSolvedRecoveryDecodeCleanly() {
        val profiles = json.decodeFromString<RuleProfilesEnvelope>(
            """{"defaultProfileId":"isu-2026-27-senior-women-fs","items":[{"id":"isu-2026-27-senior-women-fs","season":"2026/27","level":"成年","discipline":"女单","segment":"FS","segmentLabel":"自由滑","displayName":"2026/27 ISU · 成年女单 · 自由滑","shortLabel":"26/27 成年女单 FS","summary":"6跳 · 至多2连跳 · 后3跳×1.1","maxElements":6,"maxGroups":2,"bonusLastElements":3,"bonusMultiplier":1.1}]}"""
        )
        assertEquals("isu-2026-27-senior-women-fs", profiles.defaultProfileId)
        assertEquals(6, profiles.items.single().maxElements)

        val evaluation = json.decodeFromString<Evaluation>(
            """{"evaluatedTotal":40.55,"scoreComplete":true,"checksComplete":true,"hasViolations":false,"scoreMode":"OFFICIAL_RULES","effectiveSecondHalfStartIndex":3,"zayakLedger":{"elementCount":6,"maxElements":6,"groupCount":2,"maxGroups":2,"axelSatisfied":true,"repeatedHighJumps":["3Lz","3T"],"highRepeatUsed":2,"highRepeatMax":2,"summaryLine":"6/6跳 · 2/2连跳 · 含2A · 重复 3Lz/3T (2/2)"}}"""
        )
        assertEquals(40.55, evaluation.evaluatedTotal!!, 0.001)
        assertEquals("OFFICIAL_RULES", evaluation.scoreMode)
        assertEquals(3, evaluation.effectiveSecondHalfStartIndex)
        assertEquals(2, evaluation.zayakLedger?.highRepeatUsed)

        val solved = json.decodeFromString<SolvedRecovery>(
            """{"instruction":"第 4 跳 3Lz+3T 漏接仅成 3Lz → 第 6 跳补接 +3T","originalBv":40.55,"unchangedFailureBv":35.93,"recoveredBv":40.55,"recoveryDeltaBv":4.62,"secondHalfStartIndex":3,"changedElementIds":["e6"]}"""
        )
        assertEquals(4.62, solved.recoveryDeltaBv!!, 0.001)
        assertEquals(listOf("e6"), solved.changedElementIds)
    }

    @Test
    fun fallbackComboSuggesterAndValidatorHandleRealSkaterRoster() {
        val singles = setOf("3Lz", "3F", "3Lo", "3S", "3T", "2A", "2T", "2Lo", "2S", "2F")
        val suggestions = LocalSkatingReference.fallbackSuggestCombos(singles)
        val keys = suggestions.map { it.key }.toSet()
        assertTrue("3Lz+3T" in keys)
        assertTrue("3Lo+3T" in keys)
        assertTrue("3F+3T" in keys)
        assertTrue("3Lz+2A+SEQ" in keys)
        assertTrue("3F+1Eu+3S" in keys)

        val validRes = LocalSkatingReference.fallbackValidateCombo("3Lo+3T")
        assertTrue(validRes.valid)
        assertEquals(9.10, validRes.baseValue!!, 0.001)

        // 2026/27 ISU SOV: 1Eu = 0.00 -> 3S (4.3) + 1Eu (0.0) + 3F (5.3) = 9.60; 2025/26: 1Eu = 0.50 -> 10.10
        val euler2627 = LocalSkatingReference.fallbackValidateCombo("3S+1Eu+3F", "isu-2026-27-senior-women-fs")
        assertTrue(euler2627.valid)
        assertEquals(9.60, euler2627.baseValue!!, 0.001)

        val euler2526 = LocalSkatingReference.fallbackValidateCombo("3S+1Eu+3F", "isu-2025-26-senior-women-fs")
        assertTrue(euler2526.valid)
        assertEquals(10.10, euler2526.baseValue!!, 0.001)

        val invalidRes = LocalSkatingReference.fallbackValidateCombo("3Lz+3F")
        assertFalse(invalidRes.valid)
    }
}
