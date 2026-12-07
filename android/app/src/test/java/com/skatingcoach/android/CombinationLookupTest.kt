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
