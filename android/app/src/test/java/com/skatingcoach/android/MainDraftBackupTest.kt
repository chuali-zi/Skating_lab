package com.skatingcoach.android

import com.skatingcoach.android.data.*
import com.skatingcoach.android.ui.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class MainDraftBackupTest {
    private val scope = "draft.v2." + "a".repeat(64)
    private val blank = CoachUiState(connected = true, accountScope = scope)
    private val source = LocalDraft(
        localSourceId = "private-local", planId = "private-cloud", planRevision = 7,
        title = "本机编排", situation = "合成练习", selectedSingles = setOf("3Lz", "2T", "2Lo"),
        selectedCombinations = setOf("3Lz+2T"), excludedDefaults = setOf("2A"),
        elements = listOf(PlanElement("private-row1", "COMBINATION", listOf("3Lz","2T"), 20.0),
            PlanElement("private-row2", "SINGLE", listOf("2Lo"), 180.0)), secondHalfStartIndex = 1,
    )
    private val backup = makeMainBackup(MainBackupTarget(scope, source))

    @Test fun sameScopeRoundTripProducesIndependentDraftWithoutWriteIdentity() {
        val bytes = encodeMainBackup(backup)
        val text = bytes.toString(Charsets.UTF_8)
        for (value in listOf("private-local","private-cloud","private-row1","planId","planRevision","token","baseUrl")) {
            assertFalse(value, text.contains(value))
        }
        val copy = readMainBackup(bytes.inputStream()).restore(blank)
        assertNull(copy.planId)
        assertNull(copy.planRevision)
        assertNotEquals(source.localSourceId, copy.localSourceId)
        assertNotEquals(source.elements.map { it.id }, copy.elements.map { it.id })
        assertEquals(source.copy(localSourceId = copy.localSourceId, planId = null, planRevision = null,
            elements = source.elements.zip(copy.elements).map { (old, new) -> old.copy(id = new.id) }), copy)
    }

    @Test fun refuseNonblankWrongAccountAndUnverifiedScope() {
        assertFalse(blank.copy(draft = source).canRestoreMainBackup())
        assertFalse(blank.copy(draft = LocalDraft(title = "未保存标题")).canRestoreMainBackup())
        assertFalse(blank.copy(draft = LocalDraft(selectedSingles = setOf("2A"))).canRestoreMainBackup())
        listOf(blank.copy(accountScope = "draft.v2."+"b".repeat(64)),
            blank.copy(connected = false), blank.copy(draft=source), CoachUiState()).forEach {
            assertTrue(runCatching { backup.restore(it) }.isFailure)
        }
        assertFalse(MainBackupTarget(scope, source).matches(blank))
        assertFalse(MainBackupTarget(scope, LocalDraft()).matches(blank.copy(recoveryMode = true)))
    }

    @Test fun ruleSetSerializationOrderDoesNotChangeBackupButScoringChangesDo() {
        val original=Json.parseToJsonElement("""{"id":"isu","version":"v2","bonus":{"eligibleTypes":["SINGLE","COMBINATION","SEQUENCE"],"eligibleElementKeys":["2A","3S"],"multiplier":1.10},"limits":{"requiredJumps":["2A","3Lo"]},"zayak":{"shortProgramRequirements":{"axels":["2A","3A"],"otherSolos":["3S","3Lz"]}},"unresolvedClauses":["a","b"]}""")
        val reorder=Json.parseToJsonElement("""{"unresolvedClauses":["a","b"],"zayak":{"shortProgramRequirements":{"otherSolos":["3Lz","3S"],"axels":["3A","2A"]}},"limits":{"requiredJumps":["3Lo","2A"]},"bonus":{"multiplier":1.1,"eligibleElementKeys":["3S","2A"],"eligibleTypes":["SEQUENCE","SINGLE","COMBINATION"]},"version":"v2","id":"isu"}""")
        assertNotEquals(draftFingerprint(LocalDraft(ruleSet=original)), draftFingerprint(LocalDraft(ruleSet=reorder)))
        assertEquals(snapshotFingerprint(original),snapshotFingerprint(reorder))
        val changed = listOf(
            reorder.toString().replace("\"multiplier\":1.1","\"multiplier\":1.2"),
            reorder.toString().replace("\"version\":\"v2\"","\"version\":\"v3\""),
            reorder.toString().replace("[\"SEQUENCE\",\"SINGLE\",\"COMBINATION\"]","[\"SINGLE\",\"COMBINATION\"]"),
            reorder.toString().replace("[\"a\",\"b\"]","[\"b\",\"a\"]"),
            reorder.toString().replace("[\"3Lo\",\"2A\"]","[\"3Lo\",\"3Lo\",\"2A\"]")
        )
        changed.forEach { assertNotEquals(snapshotFingerprint(original),snapshotFingerprint(Json.parseToJsonElement(it))) }
        val sourceRules=source.copy(ruleSet=original)
        val portable=makeMainBackup(MainBackupTarget(scope,sourceRules))
        val liveProfiles=blank.ruleProfiles.map { if(it.id==source.ruleProfileId) it.copy(ruleSet=reorder) else it }
        val live=blank.copy(ruleProfiles=liveProfiles,
            draft=LocalDraft(ruleSet=reorder,competition=liveProfiles.first { it.id==source.ruleProfileId }.displayName))
        assertEquals(reorder,portable.restore(live).ruleSet)
    }

    @Test fun persistedBlankMustExactlyMatchItsOwnStorageEncoding() {
        val codec=Json { ignoreUnknownKeys=true; explicitNulls=false; coerceInputValues=true }
        val visible=LocalDraft(ruleSet=Json.parseToJsonElement("""{"id":"isu","bonus":{"threshold":null,"eligibleTypes":["SINGLE","SEQUENCE"]}}"""))
        val raw=codec.encodeToString(visible)
        assertTrue(persistedMainBackupMatches(raw,visible,codec))
        assertTrue(persistedMainBackupMatches(raw.replace("[\"SINGLE\",\"SEQUENCE\"]","[\"SEQUENCE\",\"SINGLE\"]"),visible,codec))
        assertFalse(persistedMainBackupMatches(raw.replace("[\"SINGLE\",\"SEQUENCE\"]","[\"SINGLE\"]"),visible,codec))
        assertFalse(persistedMainBackupMatches(codec.encodeToString(visible.copy(title="hidden edit")),visible,codec))
        assertFalse(persistedMainBackupMatches(codec.encodeToString(visible.copy(planId="hidden remote id")),visible,codec))
        assertFalse(persistedMainBackupMatches(codec.encodeToString(visible.copy(elements=source.elements)),visible,codec))
        assertFalse(persistedMainBackupMatches(raw.replaceFirst("{","{\"unknownPersistedRecord\":true,"),visible,codec))
        assertFalse(persistedMainBackupMatches("{broken",visible,codec))
        assertFalse(persistedMainBackupMatches(raw,visible.copy(ruleSet=Json.parseToJsonElement("""{"id":"changed"}""")),codec))
    }

    @Test fun strictInvalidFilesAndRuleMismatchRejected() {
        listOf(backup.copy(version = 99), backup.copy(secondHalfStartIndex=3),
            backup.copy(rows = listOf(BackupRow("SINGLE",listOf("2A"), -1.0))),
            backup.copy(rows = listOf(BackupRow("SINGLE",listOf("2A","2T"), null))),
            backup.copy(singles = listOf("2A", "2A")), backup.copy(singles=listOf("invalid"))).forEach {
            assertTrue(runCatching { readMainBackup(encodeMainBackup(it).inputStream()) }.isFailure)
        }
        assertTrue(runCatching { readMainBackup(ByteArray(MAIN_BACKUP_MAX_BYTES+1).inputStream()) }.isFailure)
        assertTrue(runCatching { readMainBackup(("[".repeat(13)+"]".repeat(13)).byteInputStream()) }.isFailure)
        val malicious = encodeMainBackup(backup).toString(Charsets.UTF_8).replaceFirst("{", "{\"planId\":\"fake\",")
        assertTrue(runCatching { readMainBackup(malicious.byteInputStream()) }.isFailure)
        val rules = Json.parseToJsonElement("{\"id\":\"different\"}")
        assertTrue(runCatching { backup.restore(blank.copy(ruleProfiles = blank.ruleProfiles.map {
            if (it.id == backup.ruleProfileId) it.copy(ruleSet = rules) else it
        })) }.isFailure)
    }
}
