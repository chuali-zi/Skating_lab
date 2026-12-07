package com.skatingcoach.android

import com.skatingcoach.android.data.*
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class PendingWritesTest {
    @Test
    fun ambiguousWritesRetainIdentityAcrossRestartAndConfirmedWritesReleaseIt() = runBlocking {
        val storage = mutableMapOf<String, String>()
        fun journal() = PendingWrites(storage::get) { key, value ->
            if (value == null) storage.remove(key) else storage[key] = value
        }
        val signature = requestFingerprint("memory", "training note")
        val interrupted = runCatching {
            journal().submit(signature) { throw IOException("response lost") }
        }
        assertTrue(interrupted.exceptionOrNull() is IOException)
        val original = storage.getValue(signature)
        assertEquals(original, journal().submit(signature) { it })
        val feedback = confirmationAfterRefresh("已保存") { throw IOException("list unavailable") }
        assertTrue(feedback.startsWith("已保存"))
        assertTrue(feedback.contains("刷新失败"))
        assertNotEquals(original, journal().submit(signature) { it })
        assertNotEquals(requestFingerprint("ab", "c"), requestFingerprint("a", "bc"))
    }

    @Test
    fun rejectionClearsKeyButServerFailureCanBeRetried() = runBlocking {
        val storage = mutableMapOf<String, String>()
        val writes = PendingWrites(storage::get) { key, value ->
            if (value == null) storage.remove(key) else storage[key] = value
        }
        runCatching { writes.submit("one") { throw ApiException(503, null, "unavailable") } }
        assertTrue(storage.containsKey("one"))
        runCatching { writes.submit("one") { throw ApiException(400, null, "invalid") } }
        assertFalse(storage.containsKey("one"))
    }

    @Test
    fun draftIdentityIgnoresJsonFormattingAndSetOrderButKeepsElementOrder() {
        val first = LocalDraft(
            selectedSingles = linkedSetOf("2A", "3S"),
            globallyExcludedJumps = linkedSetOf("3T", "4T"),
            elements = listOf(PlanElement("a"), PlanElement("b")),
            ruleSet = Json.parseToJsonElement("""{"bonus":{"multiplier":1.10},"id":"club"}"""),
        )
        val equivalent = first.copy(
            selectedSingles = linkedSetOf("3S", "2A"),
            globallyExcludedJumps = linkedSetOf("4T", "3T"),
            ruleSet = Json.parseToJsonElement("""{"id":"club","bonus":{"multiplier":1.1}}"""),
        )
        assertEquals(draftFingerprint(first), draftFingerprint(equivalent))
        assertNotEquals(draftFingerprint(first), draftFingerprint(first.copy(globallyExcludedJumps = emptySet())))
        assertNotEquals(draftFingerprint(first), draftFingerprint(first.copy(elements = first.elements.reversed())))
        assertNotEquals(draftFingerprint(first), draftFingerprint(first.copy(situation = "edited")))
    }

    @Test
    fun pollingTimeoutKeepsRunIdAndDropsResultsAfterDraftSwitch() = runBlocking {
        val pending = PendingRecommendation("draft-hash", "original-session", runId = "run")
        assertEquals(pending, Json.decodeFromString<PendingRecommendation>(Json.encodeToString(pending)))
        val queued = RecommendationRun("run", "QUEUED")
        val timedOut = pollRecommendation(queued, { true }, { queued.copy(status = "RUNNING") }, {}, 1)
        assertTrue(timedOut!!.inProgress)
        assertEquals(pending.runId, timedOut.id)
        val complete = pollRecommendation(timedOut, { true }, { queued.copy(status = "SUCCEEDED") }, {})!!
        assertFalse(complete.inProgress)
        var sameDraft = true
        val stale = pollRecommendation(queued, { sameDraft }, {
            sameDraft = false
            complete
        }, { fail("A stale run must not publish progress or candidates") })
        assertNull(stale)
        assertEquals(complete, pollRecommendation(complete, { true }, { error("terminal run polled") }, {}))
    }
}
