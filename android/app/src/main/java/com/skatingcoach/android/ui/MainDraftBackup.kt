package com.skatingcoach.android.ui

import com.skatingcoach.android.data.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.UUID

internal const val MAIN_BACKUP_MAX_BYTES = 64 * 1024

// A portable copy of the active MAIN only. No remote IDs, revisions, credentials,
// account name, URL, scores, recoveries, or writable rule payload.
@Serializable
internal data class BackupRow(val type: String, val jumps: List<String>, val plannedStartSeconds: Double?)

@Serializable
internal data class MainDraftBackup(
    val format: String,
    val version: Int,
    val scope: String,
    val ruleProfileId: String,
    val ruleFingerprint: String,
    val title: String,
    val competition: String,
    val situation: String,
    val singles: List<String>,
    val excludedDefaults: List<String>,
    val combinations: List<String>,
    val excludedCombinationDefaults: List<String>,
    val sequences: List<String>,
    val excludedJumps: List<String>,
    val rows: List<BackupRow>,
    val secondHalfStartIndex: Int?,
) {
    fun validate() {
        require(format == "skating-lab-main-draft" && version == 1) { "不支持此备份文件版本。" }
        require(scope == GUEST_DRAFT || scope.matches(Regex("draft\\.v2\\.[a-f0-9]{64}"))) { "备份来源无效。" }
        require(ruleProfileId in LocalSkatingReference.defaultRuleProfiles.map { it.id } &&
            ruleFingerprint.matches(Regex("[a-f0-9]{64}"))) { "此版本仅支持已知 ISU 规则备份。" }
        require(title.isNotBlank() && title.length <= 160 && competition.length <= 256 && situation.length <= 4096) {
            "备份文字字段无效或过长。"
        }
        val singlesCatalog = LocalSkatingReference.jumpOrderIndex.keys
        val jumpCatalog = singlesCatalog + "1Eu"
        fun validList(values: List<String>, predicate: (String) -> Boolean) =
            values.size <= 256 && values.distinct().size == values.size && values.all(predicate)
        fun group(value: String): Boolean {
            val parts = value.removeSuffix("+SEQ").split('+')
            return parts.size in 2..3 && parts.all { it in jumpCatalog }
        }
        require(listOf(singles, excludedDefaults, excludedJumps).all { validList(it) { it in singlesCatalog } } &&
            listOf(combinations, excludedCombinationDefaults, sequences).all { validList(it, ::group) }) {
            "备份可用动作清单无效。"
        }
        require(rows.size <= 32 && (secondHalfStartIndex == null || secondHalfStartIndex in 0..rows.size)) {
            "备份跳数或后半程分界无效。"
        }
        require(rows.all { row ->
            row.type in setOf("SINGLE", "COMBINATION", "SEQUENCE") &&
                row.jumps.size <= 3 && row.jumps.all { it in jumpCatalog } &&
                (row.jumps.isEmpty() || (row.type == "SINGLE" && row.jumps.size == 1 && row.jumps[0] != "1Eu") ||
                    (row.type != "SINGLE" && row.jumps.size in 2..3)) &&
                (row.plannedStartSeconds?.let { it.isFinite() && it in 0.0..86400.0 } ?: true)
        }) { "备份动作或时间无效。" }
        require(rows.isNotEmpty() || singles.isNotEmpty() || combinations.isNotEmpty() || sequences.isNotEmpty()) {
            "没有可备份的编排或已选动作。"
        }
    }

    fun restore(target: CoachUiState): LocalDraft {
        validate()
        require(target.accountScope == scope && (scope == GUEST_DRAFT || target.connected)) {
            "请在原账号及原服务中连接后恢复；访客备份只能在访客模式恢复。"
        }
        require(target.canRestoreMainBackup()) { "当前已有草稿或编辑，请保留原稿；仅可恢复到空白编排。" }
        val profile = target.ruleProfiles.firstOrNull { it.id == ruleProfileId }
            ?: error("当前没有备份对应的规则。")
        require(snapshotFingerprint(profile.ruleSet) == ruleFingerprint ||
            // A previous beta used an exact array-order fingerprint. Accept only if
            // that exact representation still matches the verified live snapshot.
            draftFingerprint(LocalDraft(ruleSet = profile.ruleSet)) == ruleFingerprint) {
            "当前规则快照与备份不同，暂不恢复，避免改变计分依据。"
        }
        return LocalDraft(
            localSourceId = UUID.randomUUID().toString(),
            selectedSingles = singles.toSet(), excludedDefaults = excludedDefaults.toSet(),
            selectedCombinations = combinations.toSet(), excludedCombinationDefaults = excludedCombinationDefaults.toSet(),
            selectedSequences = sequences.toSet(), globallyExcludedJumps = excludedJumps.toSet(),
            situation = situation, competition = competition, ruleProfileId = ruleProfileId,
            title = title, elements = rows.map {
                PlanElement(UUID.randomUUID().toString(), it.type, it.jumps, it.plannedStartSeconds)
            }, secondHalfStartIndex = secondHalfStartIndex, ruleSet = profile.ruleSet,
        )
    }
}

// ScoringModels declares these five paths as Set, not List. Jackson's
// registry and persisted plan projector can serialize the same Set in different order.
// Normalize only these known unordered string/enum paths. Never ignore elements,
// unknown arrays, a rule version, or a changed scoring value.
private val ruleSetPaths = setOf(
    "bonus.eligibleTypes", "bonus.eligibleElementKeys", "limits.requiredJumps",
    "zayak.shortProgramRequirements.axels", "zayak.shortProgramRequirements.otherSolos",
)

private fun normalizeRuleSets(value: JsonElement, path: String = ""): JsonElement = when (value) {
    is JsonObject -> JsonObject(value.mapValues { (key, child) ->
        normalizeRuleSets(child, if (path.isEmpty()) key else "$path.$key")
    })
    is JsonArray -> if (path in ruleSetPaths && value.all { it is JsonPrimitive && it.isString } &&
        value.distinct().size == value.size) {
        JsonArray(value.sortedBy { (it as JsonPrimitive).content })
    } else value
    else -> value
}

internal fun snapshotFingerprint(snapshot: JsonElement?): String =
    draftFingerprint(LocalDraft(ruleSet = snapshot?.let { normalizeRuleSets(it) }))

internal fun CoachUiState.canRestoreMainBackup(): Boolean {
    val d = draft
    val default = LocalDraft()
    // Connection binds default rule metadata even on a fresh editor. Ignore only that metadata.
    val initialProfile = ruleProfiles.firstOrNull { it.id == default.ruleProfileId }
    val blank = default.copy(competition = initialProfile?.displayName?.ifBlank { default.competition } ?: default.competition,
        ruleSet = initialProfile?.ruleSet)
    return !recoveryMode && localRecoveries.isEmpty() && recoveryBody == null && candidates.isEmpty() &&
        runId == null && pendingVideoReview == null && (accountScope == GUEST_DRAFT || connected) &&
        (d == default || d == blank)
}

// Compare the actual storage encoding against the encoding of the confirmed
// visible draft. Decoding and sanitizing only one side can change nullable/default
// rule metadata or roster representations even without a user edit. Structural JSON
// equality keeps unknown/nonempty fields, row identity and every persisted value strict;
// the same declared Set canonicalization is allowed for rule metadata only.
internal fun persistedMainBackupMatches(raw: String, current: LocalDraft, codec: Json): Boolean =
    runCatching {
        val stored = codec.parseToJsonElement(raw) as? JsonObject ?: return@runCatching false
        val expected = codec.parseToJsonElement(codec.encodeToString(current)) as? JsonObject ?: return@runCatching false
        stored == expected || (
            stored.keys == expected.keys &&
            stored.filterKeys { it != "ruleSet" } == expected.filterKeys { it != "ruleSet" } &&
            snapshotFingerprint(stored["ruleSet"]) == snapshotFingerprint(expected["ruleSet"])
        )
    }.getOrDefault(false)

internal data class MainBackupTarget(val scope: String, val draft: LocalDraft) {
    fun matches(state: CoachUiState) = scope == state.accountScope && draft == state.draft && !state.recoveryMode && state.destination == Destination.PLAN
}

internal fun makeMainBackup(target: MainBackupTarget): MainDraftBackup {
    val d = target.draft
    return MainDraftBackup(
        "skating-lab-main-draft", 1, target.scope, d.ruleProfileId, snapshotFingerprint(d.ruleSet),
        d.title, d.competition, d.situation, d.selectedSingles.sorted(), d.excludedDefaults.sorted(),
        d.selectedCombinations.sorted(), d.excludedCombinationDefaults.sorted(), d.selectedSequences.sorted(),
        d.globallyExcludedJumps.sorted(), d.elements.map { BackupRow(it.type, it.jumps, it.plannedStartSeconds) },
        d.secondHalfStartIndex,
    ).also { it.validate() }
}

private val backupJson = Json { encodeDefaults = true; ignoreUnknownKeys = false }

internal fun encodeMainBackup(backup: MainDraftBackup): ByteArray =
    backupJson.encodeToString(backup).toByteArray(Charsets.UTF_8).also {
        require(it.size <= MAIN_BACKUP_MAX_BYTES) { "备份文件超过 64 KB。" }
    }

// Bound both bytes and nesting before parsing externally selected JSON.
internal fun readMainBackup(input: InputStream): MainDraftBackup {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(4096)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        if (count == 0) throw IllegalArgumentException("备份文件读取中断。")
        require(output.size() + count <= MAIN_BACKUP_MAX_BYTES) { "备份文件超过 64 KB。" }
        output.write(buffer, 0, count)
    }
    val raw = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(output.toByteArray())).toString()
    var depth = 0
    var quoted = false
    var escaped = false
    for (ch in raw) {
        if (quoted) {
            if (escaped) escaped = false else if (ch == '\\') escaped = true else if (ch == '"') quoted = false
        } else when (ch) {
            '"' -> quoted = true
            '{', '[' -> { depth++; require(depth <= 12) { "备份文件结构过深。" } }
            '}', ']' -> { depth--; require(depth >= 0) { "备份文件结构无效。" } }
        }
    }
    require(depth == 0 && !quoted) { "备份文件不完整。" }
    val backup = try { backupJson.decodeFromString<MainDraftBackup>(raw) }
    catch (_: Exception) { throw IllegalArgumentException("无法识别此编排备份文件。") }
    backup.validate()
    return backup
}
