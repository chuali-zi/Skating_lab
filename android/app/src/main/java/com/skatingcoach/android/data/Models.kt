package com.skatingcoach.android.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

const val DEFAULT_RULE_PROFILE_ID = "isu-2026-27-senior-women-fs"

@Serializable
data class DevSession(
    val token: String,
    val actorId: String,
    val athleteId: String,
    val displayName: String = "选手",
    val expiresAt: String = "",
    val devOnly: Boolean = true,
)

@Serializable
data class ActorIdentity(
    val actorId: String,
    val athleteId: String,
    val displayName: String = "选手",
)

@Serializable
data class Conversation(val id: String, val revision: Long = 0)

@Serializable
data class JumpOption(
    val code: String,
    val label: String,
    val revolutions: Int,
    val baseValue: Double? = null,
)

@Serializable
data class ComboSuggestion(
    val key: String,
    val type: String = "COMBINATION",
    val jumps: List<String> = emptyList(),
    val baseValue: Double = 0.0,
    val tag: String = "",
)

@Serializable
data class ComboSuggestEnvelope(
    val items: List<ComboSuggestion> = emptyList(),
)

@Serializable
data class ComboValidationResult(
    val valid: Boolean = false,
    val normalizedKey: String = "",
    val type: String = "COMBINATION",
    val jumps: List<String> = emptyList(),
    val baseValue: Double? = null,
    val message: String = "",
)

@Serializable
data class RuleProfile(
    val id: String,
    val season: String = "",
    val level: String = "",
    val discipline: String = "",
    val segment: String = "",
    val segmentLabel: String = "",
    val displayName: String = "",
    val shortLabel: String = "",
    val summary: String = "",
    val maxElements: Int = 6,
    val maxGroups: Int = 2,
    val bonusLastElements: Int = 3,
    val bonusMultiplier: Double = 1.1,
    val ruleSet: JsonElement? = null,
)

@Serializable
data class RuleProfilesEnvelope(
    val defaultProfileId: String = DEFAULT_RULE_PROFILE_ID,
    val items: List<RuleProfile> = emptyList(),
)

@Serializable
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
data class PlanElement(
    val id: String,
    @kotlinx.serialization.EncodeDefault val type: String = "SINGLE",
    val jumps: List<String> = emptyList(),
    val plannedStartSeconds: Double? = null,
)

@Serializable
data class PlanBody(
    val elements: List<PlanElement> = emptyList(),
    val ruleSet: JsonElement? = null,
    val notes: String = "",
    val completedPrefix: List<PlanElement> = emptyList(),
    val sourcePlanId: String? = null,
    val failureDescription: String? = null,
    val selection: Selection? = null,
    val sourcePlanRevision: Long? = null,
    val videoReview: ReviewRef? = null,
    val ruleProfileId: String? = null,
    val secondHalfStartIndex: Int? = null,
    val recoveryBaseline: RecoveryBaseline? = null,
    val recoveryMergeBase: RecoveryMergeBase? = null,
)

/** Solver suffix before any manual edits. This is not historical scoring evidence. */
@Serializable
data class RecoveryMergeBase(
    val failureElementId: String,
    val failureMode: String,
    val generatedSuffix: List<PlanElement>,
    val secondHalfStartIndex: Int? = null,
    val failurePlannedKey: String? = null,
)

/** Historical solver result; never substituted for a fresh evaluation of the current plan. */
@Serializable
data class RecoveryBaseline(
    val originalBv: Double? = null,
    val unchangedFailureBv: Double? = null,
    val ruleSetId: String? = null,
    val ruleVersion: String? = null,
    val continuation: Boolean = false,
    val timingBasis: String? = null,
    val avoidAddedLoad: Boolean = false,
) {
    fun matches(evaluation: Evaluation?): Boolean = evaluation != null &&
        ruleSetId != null && ruleVersion != null &&
        ruleSetId == evaluation.ruleSetId && ruleVersion == evaluation.ruleVersion &&
        timingBasis == evaluation.timingBasis()
}

internal fun Evaluation.timingBasis(): String? = when {
    checks.any { it.code == "TIMED_BONUS_V1" } -> "TIMED_V1"
    checks.any { it.code == "DRAFT_LAYOUT_BONUS" } -> effectiveSecondHalfStartIndex?.let { "DRAFT_$it" }
    else -> null
}

internal fun Evaluation.isPositionEstimate(): Boolean = checks.any { it.code == "DRAFT_LAYOUT_BONUS" }

internal fun SolvedRecovery.recordBaseline(continuation: Boolean = false) = RecoveryBaseline(
    originalBv = originalBv?.takeIf { it.isFinite() && it >= 0 },
    unchangedFailureBv = unchangedFailureBv?.takeIf { it.isFinite() && it >= 0 },
    ruleSetId = evaluation?.ruleSetId,
    ruleVersion = evaluation?.ruleVersion,
    continuation = continuation,
    timingBasis = evaluation?.timingBasis(),
    avoidAddedLoad = avoidAddedLoad,
)

@Serializable
data class PlanView(
    val id: String,
    val title: String,
    val kind: String = "MAIN",
    val revision: Long,
    val body: PlanBody,
    val createdAt: String = "",
    val updatedAt: String = "",
    val contextInvalidated: Boolean = false,
)

@Serializable
data class Selection(
    val selectedSingles: List<String>,
    val selectedCombinations: List<String>,
    val selectedSequences: List<String> = emptyList(),
    val globallyExcludedJumps: List<String> = emptyList(),
)

@Serializable
data class ZayakLedger(
    val elementCount: Int = 0,
    val maxElements: Int = 6,
    val groupCount: Int = 0,
    val maxGroups: Int = 2,
    val threeJumpGroupCount: Int = 0,
    val maxThreeJumpGroups: Int = 1,
    val axelSatisfied: Boolean = true,
    val repeatedHighJumps: List<String> = emptyList(),
    val highRepeatUsed: Int = 0,
    val highRepeatMax: Int = 2,
    val repPenaltyElementIds: List<String> = emptyList(),
    val eulerSequenceConflict: Boolean = false,
    val summaryLine: String = "",
)

@Serializable
data class ElementScore(
    val elementId: String,
    val position: Int = 0,
    val elementKey: String = "",
    val baseValue: Double? = null,
    val bonusApplied: Boolean? = null,
    val bonusMultiplier: Double? = null,
    val evaluatedValue: Double? = null,
    val jumpBaseValues: List<Double> = emptyList(),
    val bonusStatus: String? = null,
    val repPenaltyApplied: Boolean = false,
)

@Serializable
data class RuleCheck(
    val code: String,
    val status: String,
    val elementId: String? = null,
    val message: String,
    val ruleReference: String? = null,
)

@Serializable
data class Evaluation(
    val ruleSetId: String? = null,
    val ruleVersion: String? = null,
    val baseTotal: Double? = null,
    val knownSubtotal: Double = 0.0,
    val evaluatedTotal: Double? = null,
    val scoreComplete: Boolean = false,
    val checksComplete: Boolean = false,
    val hasViolations: Boolean = false,
    val elements: List<ElementScore> = emptyList(),
    val checks: List<RuleCheck> = emptyList(),
    val scoreMode: String? = null,
    val effectiveSecondHalfStartIndex: Int? = null,
    val zayakLedger: ZayakLedger? = null,
)

@Serializable
data class RecoveryEvaluation(
    val prefixPreserved: Boolean,
    val frozenElementCount: Int,
    val evaluation: Evaluation,
)

@Serializable
data class SavedRecovery(val plan: PlanView, val evaluation: Evaluation)

@Serializable
data class FailureScenario(
    val elementId: String,
    val position: Int,
    val plannedElementKey: String,
    val completedPrefix: List<PlanElement>,
    val unchangedSuffix: List<PlanElement>,
    val description: String,
)

@Serializable
data class SolvedRecovery(
    val scenario: FailureScenario? = null,
    val instruction: String = "",
    val originalBv: Double? = null,
    val unchangedFailureBv: Double? = null,
    val recoveredBv: Double? = null,
    val recoveryDeltaBv: Double? = null,
    val completedPrefix: List<PlanElement> = emptyList(),
    val proposedElements: List<PlanElement> = emptyList(),
    val secondHalfStartIndex: Int? = null,
    val changedElementIds: List<String> = emptyList(),
    val evaluation: Evaluation? = null,
    val avoidAddedLoad: Boolean = false,
)

@Serializable
data class RecommendationRun(
    val id: String,
    val status: String,
    val result: JsonElement? = null,
    val errorCode: String? = null,
    val progress: JsonElement? = null,
)

@Serializable
data class CompetitionSummary(
    val key: String,
    val name: String,
    val series: String = "",
    val discipline: String = "",
    val level: String = "",
    val programType: String = "",
    val durationSeconds: Int? = null,
    val secondHalfStartSeconds: Int? = null,
    val ruleSummary: String = "",
)

@Serializable
data class CompetitionSearchEnvelope(val items: List<CompetitionSummary> = emptyList())

@Serializable
data class MemoryItem(
    val id: String,
    val kind: String = "",
    val subjectKey: String = "",
    val statement: String,
    val scopeType: String = "global",
    val scopeId: String? = null,
    val evidenceKind: String = "user_report",
    val status: String = "active",
    val revision: Long = 1,
    val sourceId: String? = null,
    val observedAt: String? = null,
    val validUntil: String? = null,
)

@Serializable
data class MemoryEnvelope(
    val revision: Long = 0,
    val privacyEpoch: Long = 0,
    val items: List<MemoryItem> = emptyList(),
)

@Serializable
data class MemorySource(
    val id: String,
    val content: String,
    val scopeId: String? = null,
    val status: String = "",
    val createdAt: String = "",
)

@Serializable
data class KnowledgeItem(
    val id: String,
    val title: String,
    val sourceKind: String = "",
    val status: String = "",
    val revision: Long = 1,
    val sourceUrl: String? = null,
    val createdAt: String = "",
    val competitionKey: String? = null,
)

@Serializable
data class KnowledgeEnvelope(val items: List<KnowledgeItem> = emptyList())

@Serializable
data class ProfessionalSource(
    val id: String,
    val title: String,
    val publisher: String = "",
    val url: String,
    val category: String = "",
    val season: String? = null,
    val accessNote: String = "",
    val summary: String = "",
    val verifiedOn: String = "",
    val readyForScoring: Boolean = false,
)

@Serializable
data class ProfessionalCatalog(val items: List<ProfessionalSource> = emptyList())

@Serializable
data class KnowledgeBlock(val id: String, val text: String, val locator: String = "")

@Serializable
data class KnowledgeDetail(
    val source: KnowledgeItem,
    val blocks: List<KnowledgeBlock> = emptyList(),
) {
    val title get() = source.title
    val status get() = source.status
}

@Serializable
data class SearchHit(
    val id: String,
    val sourceId: String,
    val title: String,
    val text: String,
    val locator: String = "",
    val sourceUrl: String? = null,
    val sourceVersion: Long = 1,
    val sourceKind: String = "",
)

@Serializable
data class SearchResult(
    val mode: String = "",
    val items: List<SearchHit> = emptyList(),
    val warnings: List<String> = emptyList(),
)

@Serializable
data class LocalDraft(
    val localSourceId: String = "initial",
    val selectedSingles: Set<String> = emptySet(),
    val excludedDefaults: Set<String> = emptySet(),
    val selectedCombinations: Set<String> = emptySet(),
    val excludedCombinationDefaults: Set<String> = emptySet(),
    val selectedSequences: Set<String> = emptySet(),
    val situation: String = "",
    val competition: String = "2026/27 ISU · 成年女单 · 自由滑",
    val ruleProfileId: String = DEFAULT_RULE_PROFILE_ID,
    val title: String = "我的编排",
    val elements: List<PlanElement> = emptyList(),
    val secondHalfStartIndex: Int? = null,
    val planId: String? = null,
    val planRevision: Long? = null,
    val ruleSet: JsonElement? = null,
    val contextInvalidated: Boolean = false,
    val globallyExcludedJumps: Set<String> = emptySet(),
)
