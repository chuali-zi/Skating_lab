package com.skatingcoach.android

import com.skatingcoach.android.data.*
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class CombinationLookupTest {
    private val profile = LocalSkatingReference.defaultRuleProfiles.first()

    @Test
    fun offlineEulerCountingAndAxelSequencesRespectTheSeason() {
        for (rules in LocalSkatingReference.defaultRuleProfiles.filter { it.segment == "FS" }) {
            fun checkCode(code: String) = LocalSkatingReference.fallbackValidateCombo(code, rules.id)
            val combined = checkCode("2A+2A+Eu+2S+SEQ")
            assertEquals(rules.id, rules.season == "2026/27", combined.valid)
            if (combined.valid) {
                assertEquals("2A+2A+1Eu+2S+SEQ", combined.normalizedKey)
                assertEquals(7.90, combined.baseValue!!, 0.0001)
            }
            val euler = checkCode("3Lz+1Eu+3S")
            assertTrue(euler.valid)
            assertEquals(if (rules.season == "2026/27") 10.20 else 10.70, euler.baseValue!!, 0.0001)
            val turn = checkCode("3F+Eu+2A")
            assertTrue(turn.valid)
            assertEquals("3F+1Eu+2A", turn.normalizedKey)
            assertEquals(if (rules.season == "2026/27") 8.60 else 9.10, turn.baseValue!!, 0.0001)
            assertFalse(LocalSkatingReference.isSequenceKey("3F+Eu+2A"))
            assertEquals("COMBINATION", LocalSkatingReference.elementTypeForJumps(listOf("3F", "1Eu", "2A")))
            assertFalse(checkCode("3F+Eu+2A+SEQ").valid)
            for (bad in listOf("3S+2T+SEQ", "2A+2T+2T+2Lo", "3Lz+1Eu+2T", "3Lz+1Eu+2S+1Eu", "3S++2T")) {
                assertFalse(bad, checkCode(bad).valid)
            }
        }
    }

    @Test
    fun offlineShortProgramCombinationsFollowLevelAndDiscipline() {
        for (rules in LocalSkatingReference.defaultRuleProfiles.filter { it.segment == "SP" }) {
            fun valid(code: String) = LocalSkatingReference.fallbackValidateCombo(code, rules.id).valid
            assertEquals(rules.id, rules.level == "青年" && rules.discipline == "女单", valid("2S+2T"))
            assertEquals(rules.id, rules.level == "成年" && rules.discipline == "男单", valid("4T+2T"))
            assertTrue(rules.id, valid("3T+2T"))
            assertFalse(rules.id, valid("4T+4T"))
            assertFalse(rules.id, valid("3T+1T"))
        }
    }

    @Test
    fun singleRotationRosterGivesFreeSkatingLeadsAndTailsAndNoShortProgramCandidates() {
        val singles = setOf("1S", "1T", "1Lo")
        val free = LocalSkatingReference.defaultRuleProfiles.first { it.segment == "FS" }
        val short = LocalSkatingReference.defaultRuleProfiles.first { it.segment == "SP" }
        assertEquals(singles, LocalSkatingReference.selectedComboLeads(singles, free).toSet())
        assertEquals(listOf("1T", "1Lo"), LocalSkatingReference.singleRotationTails(singles))
        val expected = singles.flatMap { listOf("$it+1T", "$it+1Lo") }.toSet()
        assertEquals(expected, LocalSkatingReference.fallbackSuggestCombos(singles, ruleProfileId = free.id).map { it.key }.toSet())
        assertTrue(LocalSkatingReference.selectedComboLeads(singles, short).isEmpty())
        assertTrue(LocalSkatingReference.fallbackSuggestCombos(singles, ruleProfileId = short.id).isEmpty())
        assertTrue(LocalSkatingReference.fallbackSuggestCombos(setOf("1S"), ruleProfileId = free.id).isEmpty())
        assertEquals(listOf("2T"), LocalSkatingReference.selectedComboLeads(singles + "2T", free))
    }

    @Test
    fun offlineShortProgramSuggestionsAndValidationAgreeOnSequencesTriplesAndQuads() = runBlocking {
        val shortProgram = LocalSkatingReference.defaultRuleProfiles.first { it.segment == "SP" && it.discipline == "女单" }
        val singles = setOf("4S", "3S", "3T", "2T", "2A")
        val suggestions = lookupComboSuggestions(null, singles, shortProgram.id, "")
        assertTrue(suggestions.any { it.key == "3S+3T" })
        assertTrue(suggestions.all { it.type == "COMBINATION" && it.jumps.size == 2 && "4S" !in it.jumps })
        for (code in listOf("3S+1Eu+3S", "3S+2A+SEQ", "3S+2T+2Lo", "4S+3T")) {
            assertFalse(code, validateCombination(null, code, shortProgram).valid)
        }
    }

    @Test
    fun emptyServerResultIsPreservedAndNetworkFailureUsesCurrentSearch() = runBlocking {
        val singles = setOf("3S", "3T", "2T")
        MockWebServer().use { server ->
            val client = CoachApi(server.url("/").toString())
            server.enqueue(MockResponse().setBody("""{"items":[]}"""))
            assertTrue(lookupComboSuggestions(client, singles, profile.id, "2T").isEmpty())
            server.enqueue(MockResponse().setResponseCode(503))
            val fallback = lookupComboSuggestions(client, singles, profile.id, "2T")
            assertTrue(fallback.any { it.key == "3S+2T" })
            assertTrue(fallback.all { "2T" in it.key })
        }
    }

    @Test
    fun validationDistinguishesServerDecisionFromLocalSyntaxCheck() = runBlocking {
        MockWebServer().use { server ->
            val client = CoachApi(server.url("/").toString())
            server.enqueue(MockResponse().setBody("""{"valid":false,"message":"当前比赛不可用"}"""))
            assertFalse(validateCombination(client, "3S+2T", profile).valid)
            val offline = validateCombination(null, "3S+2T", profile)
            assertEquals("3S+2T", offline.normalizedKey)
            assertTrue(offline.message.contains("规则待核验"))
            val custom = validateCombination(client, "3S+2T", profile.copy(id = "club", segment = "CUSTOM"))
            assertEquals(offline.message, custom.message)
            assertEquals(1, server.requestCount)
        }
    }
}
