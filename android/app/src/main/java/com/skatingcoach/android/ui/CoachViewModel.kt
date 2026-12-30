package com.skatingcoach.android.ui

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.skatingcoach.android.BuildConfig
import com.skatingcoach.android.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody
import okio.BufferedSink
import okio.source
import java.security.MessageDigest
import java.util.UUID

internal fun parsePlanTime(input: String): Double? = input.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }

/** Only the newest evaluation for each pane may publish a result or finish its spinner. */
internal class EvaluationRequests {
    private val versions = LongArray(2)
    fun begin(recovery: Boolean): Long = ++versions[if (recovery) 1 else 0]
    fun isLatest(recovery: Boolean, ticket: Long): Boolean = versions[if (recovery) 1 else 0] == ticket
}

enum class Destination(val label: String) {
    PREPARE("准备"),
    PLAN("编排"),
    KNOWLEDGE("资料"),
    MEMORY("档案"),
}

data class Candidate(
    val id: String = UUID.randomUUID().toString(),
    val tier: String = "BALANCED",
    val tierLabel: String = "建议方案",
    val title: String,
    val shortTag: String = "",
    val oneLiner: String = "",
    val totalBv: Double? = null,
    val deltaBvFromConservative: Double? = null,
    val secondHalfStartIndex: Int? = null,
    val secondHalfComboCount: Int? = null,
    val zayakSummary: String = "",
    val body: PlanBody,
    val kind: String = "MAIN",
    val rationale: String = "",
    val evidenceIds: Set<String> = emptySet(),
    val evaluation: Evaluation? = null,
    val defaultRecovery: SolvedRecovery? = null,
)

class SinglesRemovalUndo internal constructor(
    val count: Int,
    private val selected: Set<String>,
    private val excluded: Set<String>,
) {
    internal fun restore(draft: LocalDraft) = draft.copy(selectedSingles = selected, excludedDefaults = excluded)
}

data class CoachUiState(
    val destination: Destination = Destination.PREPARE,
    val recoveryMode: Boolean = false,
    val baseUrl: String = "http://127.0.0.1:8080",
    val connected: Boolean = false,
    val displayName: String = "",
    val busy: String? = null,
    val agentTrace: List<String> = emptyList(),
    val error: String? = null,
    val notice: String? = null,
    val draft: LocalDraft = LocalDraft(),
    val accountScope: String = GUEST_DRAFT,
    val localRecoveries: List<RecoveryDraft> = emptyList(),
    val recoveryDraftId: String? = null,
    val singlesRemovalUndo: SinglesRemovalUndo? = null,
    val catalog: List<JumpOption> = LocalSkatingReference.defaultJumps,
    val ruleProfiles: List<RuleProfile> = LocalSkatingReference.defaultRuleProfiles,
    val competitions: List<CompetitionSummary> = emptyList(),
    val comboSuggestions: List<ComboSuggestion> = emptyList(),
    val comboSuggestionsLoading: Boolean = false,
    val plans: List<PlanView> = emptyList(),
    val evaluation: Evaluation? = null,
    val evaluatingMain: Boolean = false,
    val evaluatingRecovery: Boolean = false,
    val memories: List<MemoryItem> = emptyList(),
    val memorySource: MemorySource? = null,
    val selectedEvidence: SearchHit? = null,
    val knowledge: List<KnowledgeItem> = emptyList(),
    val professionalSources: List<ProfessionalSource> = emptyList(),
    val knowledgeDetail: KnowledgeDetail? = null,
    val searchResult: SearchResult? = null,
    val searchScope: String? = null,
    val submittedSearchQuery: String? = null,
    val explanation: String = "",
    val candidates: List<Candidate> = emptyList(),
    val selectedCandidateId: String? = null,
    val recommendationEvidence: List<SearchHit> = emptyList(),
    val runId: String? = null,
    val recoveryBody: PlanBody? = null,
    val recoveryEvaluation: Evaluation? = null,
    val recoveryFrozenCount: Int = 0,
    val recoveryDescription: String = "",
    val recoverySaved: PlanView? = null,
    val recoveryManuallyEdited: Boolean = false,
    val recoveryReviewReasons: List<String> = emptyList(),
    val solvedRecovery: SolvedRecovery? = null,
    val recoveryFailureMode: String = "MISSED_COMBO",
    val pendingVideoReview: VideoReview? = null,
    val videoJobToOpen: String? = null,
) {
    val evaluating get() = if (recoveryMode) evaluatingRecovery else evaluatingMain
    val singlesUndoCount get() = singlesRemovalUndo?.count ?: 0

    internal fun singlesUndoAfter(next: LocalDraft, rememberRemoval: Boolean): SinglesRemovalUndo? {
        if (next.planId != draft.planId || next.contextInvalidated != draft.contextInvalidated) return null
        if (next.selectedSingles == draft.selectedSingles && next.excludedDefaults == draft.excludedDefaults) {
            return singlesRemovalUndo
        }
        val removed = draft.selectedSingles.size - next.selectedSingles.size
        return if (rememberRemoval && removed > 0) {
            SinglesRemovalUndo(removed, draft.selectedSingles, draft.excludedDefaults)
        } else null
    }

    val activeRuleProfile: RuleProfile
        get() = profileForSnapshot(ruleProfiles, draft.ruleProfileId, draft.ruleSet)

    fun profileForBody(body: PlanBody): RuleProfile {
        val inherit = body.ruleProfileId == null || body.ruleProfileId == draft.ruleProfileId
        val rules = body.ruleSet ?: draft.ruleSet.takeIf { inherit }
        return profileForSnapshot(ruleProfiles, body.ruleProfileId ?: draft.ruleProfileId, rules)
    }

    val selectedCandidate: Candidate?
        get() = candidates.firstOrNull { it.id == selectedCandidateId }

    fun effectiveSplitIndex(recovery: Boolean): Int {
        val els = if (recovery) recoveryBody?.elements.orEmpty() else draft.elements
        val explicit = if (recovery) {
            recoveryBody?.secondHalfStartIndex ?: recoveryEvaluation?.effectiveSecondHalfStartIndex
        } else {
            draft.secondHalfStartIndex ?: evaluation?.effectiveSecondHalfStartIndex
        }
        val profile = if (recovery) recoveryBody?.let(::profileForBody) ?: activeRuleProfile else activeRuleProfile
        return ProgramReorderHelper.effectiveSplitIndex(els.size, explicit, profile.bonusLastElements)
    }

    internal fun recoverySourceWarning(): String? {
        val recovery = recoveryBody ?: return null
        if (recoveryReviewReasons.isNotEmpty()) return "主编排已变化：保留当前预案及已完成动作，请查看情景记录中的待核项。"
        val sourceId = recovery.sourcePlanId ?: recoverySaved?.body?.sourcePlanId ?: return null
        val source = plans.firstOrNull { it.id == sourceId && it.kind == "MAIN" }
            ?: return "关联主编排当前不可用，请同步方案列表。"
        if (draft.planId != sourceId) return "当前主编排不是该预案的来源，请重新打开关联方案。"
        if (draft.planRevision != source.revision) return "主方案版本已更新，请同步最新主编排。"
        if (recovery.sourcePlanRevision != null && recovery.sourcePlanRevision != source.revision)
            return "主方案已更新；已完成及手动编辑内容保留，请核对后续动作。"
        if (draft.elements != source.body.elements ||
            (source.body.ruleProfileId != null && draft.ruleProfileId != source.body.ruleProfileId) ||
            (source.body.secondHalfStartIndex != null && effectiveSplitIndex(false) != source.body.secondHalfStartIndex) ||
            (source.body.ruleSet != null && (draft.ruleSet ?: activeRuleProfile.ruleSet) != source.body.ruleSet))
            return "主编排存在未保存的动作或规则修改，请核对预案。"
        return null
    }

    /** Retain an explicitly edited or recorded recovery rather than silently replacing it. */
    internal fun recoveryAfterMainChange(next: LocalDraft): CoachUiState {
        val changes = recoveryMainChanges(draft, next)
        if (changes.isEmpty() || recoveryBody == null) return this
        return if (recoveryManuallyEdited || recoverySaved != null || recoveryDraftId != null) {
            copy(recoveryReviewReasons = (recoveryReviewReasons + changes).distinct())
        } else {
            copy(recoveryBody = null, recoveryEvaluation = null, solvedRecovery = null,
                recoveryFrozenCount = 0, recoveryDescription = "", recoveryReviewReasons = emptyList())
        }
    }

    internal fun nextRecoveryTitle(): String {
        val base = "${draft.title} · 失误预案"
        val taken = plans.map { it.title }.toSet()
        if (base !in taken) return base
        val detail = "$base · 第${recoveryBody?.completedPrefix?.size ?: 0}跳"
        if (detail !in taken) return detail
        var n = 2
        while ("$detail ($n)" in taken) n++
        return "$detail ($n)"
    }

    internal fun withRecoveryLayout(elements: List<PlanElement>, split: Int?): CoachUiState {
        val body = recoveryBody ?: return this
        val prefix = body.completedPrefix
        if (elements.take(prefix.size) != prefix) return this
        val divider = split?.coerceIn(0, elements.size)
        if (body.elements == elements && body.secondHalfStartIndex == divider) return this
        val suffix = elements.drop(prefix.size)
        val description = if (suffix.isEmpty()) "手工编排 · 无后续跳跃" else {
            "手工编排 · 后续依次为 " + suffix.joinToString("、") { row ->
                val key = row.jumps.joinToString("+").ifBlank { "待填写" }
                if (row.type == "SEQUENCE") "$key+SEQ" else key
            }
        }
        val originalSuffix = solvedRecovery?.scenario?.unchangedSuffix
        val changedIds = if (originalSuffix == null) emptyList() else suffix.mapIndexedNotNull { index, row ->
            row.id.takeIf { row != originalSuffix.getOrNull(index) }
        }
        return copy(
            recoveryBody = body.copy(
                elements = elements, secondHalfStartIndex = divider, failureDescription = description,
                notes = body.notes.ifBlank { solvedRecovery?.scenario?.description ?: body.failureDescription.orEmpty() },
            ),
            recoveryDescription = description,
            recoveryManuallyEdited = true,
            recoveryEvaluation = null,
            solvedRecovery = solvedRecovery?.copy(
                instruction = description, proposedElements = elements, changedElementIds = changedIds,
                secondHalfStartIndex = divider, recoveredBv = null, recoveryDeltaBv = null, evaluation = null,
            ),
        )
    }
}

internal fun recoveryMainChanges(previous: LocalDraft, next: LocalDraft): List<String> = buildList {
    val before = previous.elements.associateBy { it.id }
    val after = next.elements.associateBy { it.id }
    previous.elements.forEachIndexed { index, item ->
        val updated = after[item.id]
        when {
            updated == null -> add("原第 ${index + 1} 跳已删除")
            updated != item -> add("原第 ${index + 1} 跳的动作或时间已修改")
        }
    }
    next.elements.forEachIndexed { index, item ->
        if (item.id !in before) add("新增第 ${index + 1} 跳")
    }
    val commonBefore = previous.elements.map { it.id }.filter { it in after }
    val commonAfter = next.elements.map { it.id }.filter { it in before }
    if (commonBefore != commonAfter) add("跳跃顺序已调整")
    if (previous.secondHalfStartIndex != next.secondHalfStartIndex) add("后半程分界已调整")
    if (previous.ruleProfileId != next.ruleProfileId || previous.ruleSet != next.ruleSet) add("计分规则已修改")
    if (SelectionEditor.planSelection(previous) != SelectionEditor.planSelection(next)) add("可用动作清单已修改")
    if (previous.planId != next.planId) add("主方案来源已改变")
}

// The server projects plan bodies into its canonical schema. A successful save
// adopts that representation for fields the user did not edit during the request.
internal fun acknowledgeMainSave(submitted: LocalDraft, current: LocalDraft, saved: PlanView): LocalDraft {
    if (current.sourceKey() != submitted.sourceKey() || current.planRevision != submitted.planRevision) return current
    val body = saved.body
    return current.copy(
        planId = saved.id, planRevision = saved.revision, contextInvalidated = saved.contextInvalidated,
        elements = if (current.elements == submitted.elements) body.elements else current.elements,
        secondHalfStartIndex = if (current.secondHalfStartIndex == submitted.secondHalfStartIndex) body.secondHalfStartIndex else current.secondHalfStartIndex,
        ruleSet = if (current.ruleSet == submitted.ruleSet) body.ruleSet ?: current.ruleSet else current.ruleSet,
        ruleProfileId = if (current.ruleProfileId == submitted.ruleProfileId) body.ruleProfileId ?: current.ruleProfileId else current.ruleProfileId,
    )
}

// Undo snapshots contain editor content, but never regain an older server revision.
internal fun rebaseUndoAfterSave(before: LocalDraft, saved: LocalDraft, undo: LocalDraft?): LocalDraft? {
    if (undo == null || undo.planId != before.planId || undo.planRevision != before.planRevision ||
        undo.contextInvalidated || saved.contextInvalidated || saved.planId == null || saved.planRevision == null ||
        (before.planId != null && before.planId != saved.planId)) return null
    return undo.copy(planId = saved.planId, planRevision = saved.planRevision, contextInvalidated = saved.contextInvalidated,
        ruleSet = if (undo.ruleSet == before.ruleSet) saved.ruleSet else undo.ruleSet,
        ruleProfileId = if (undo.ruleProfileId == before.ruleProfileId) saved.ruleProfileId else undo.ruleProfileId)
}

internal fun safeUndoDraft(current: LocalDraft, undo: LocalDraft?): LocalDraft? =
    undo?.takeIf { it.sourceKey() == current.sourceKey() && it.planRevision == current.planRevision &&
        !it.contextInvalidated && !current.contextInvalidated }

// Capture the editor shown to the user, not whichever editor is open when the request starts.
internal data class MainReloadTarget(val accountScope: String, val draft: LocalDraft) {
    fun stillVisible(state: CoachUiState): Boolean =
        state.connected && state.destination == Destination.PLAN && !state.recoveryMode &&
            state.accountScope == accountScope && state.draft == draft

    fun accepts(latest: PlanView, listed: List<PlanView>): Boolean {
        val id = draft.planId ?: return false
        if (latest.id != id || latest.kind != "MAIN") return false
        val knownRevision = listed.filter { it.id == id && it.kind == "MAIN" }
            .maxOfOrNull { it.revision } ?: 0L
        return latest.revision >= maxOf(draft.planRevision ?: 0L, knownRevision)
    }
}

internal data class PendingRecoveryMerge(
    val editVersion: Long,
    val original: PlanBody,
    val originalSaved: PlanView?,
    val source: PlanView,
    val refreshed: PlanBody,
    val result: RecoveryMergePreview,
    val trial: RecoveryEvaluation?,
    val beforeTrial: RecoveryEvaluation?,
) {
    val canApply: Boolean get() = result.canApply &&
        trial?.allowsMergedDraft(original.completedPrefix.size) == true
}

class CoachViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = application.getSharedPreferences("local_draft", 0)
    private val writes = PendingWrites({ key -> prefs.getString(key, null) }, { key, id ->
        prefs.edit().putString(key, id).apply()
    })
    private var pendingRecommendation: PendingRecommendation? = null
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }
    private var draftStorageKey = activeDraftKey(prefs.getString("lastDraftKey", null))
    private fun loadMain(scope: String) = sanitizeDraft(runCatching {
        json.decodeFromString<LocalDraft>(prefs.getString(scope, null) ?: "{}")
    }.getOrDefault(LocalDraft()))

    private fun loadRecoveries(scope: String, main: LocalDraft): List<RecoveryDraft> {
        val raw = prefs.getString(recoveryKey(scope, main), null) ?: return emptyList()
        return json.decodeFromString<List<RecoveryDraft>>(raw).also { entries ->
            require(entries.all { it.belongsTo(main) })
        }
    }

    private fun CoachUiState.withLocalDrafts(resume: Boolean): CoachUiState {
        val entries = runCatching { loadRecoveries(accountScope, draft) }.getOrElse {
            return copy(error = "本机预案读取失败，已保留原稿。")
        }
        val ready = copy(localRecoveries = entries)
        return if (resume && entries.isNotEmpty()) ready.restoreRecovery(entries.first()) else ready
    }

    private fun initialState(): CoachUiState {
        val main = loadMain(draftStorageKey)
        return CoachUiState(
            accountScope = draftStorageKey,
            baseUrl = prefs.getString("baseUrl", "http://127.0.0.1:8080")!!,
            draft = main,
            comboSuggestions = LocalSkatingReference.fallbackSuggestCombos(main.selectedSingles, ruleProfileId = main.ruleProfileId),
        ).withLocalDrafts(resume = true)
    }

    private val mutableState = MutableStateFlow(initialState())
    val state = mutableState.asStateFlow()
    private var api: CoachApi? = null
    internal val connectedApi get() = api
    private var conversationId: String? = null
    private var localEditVersion = 0L
    private var knowledgeSearchGeneration = 0L
    private val evaluationRequests = EvaluationRequests()
    private val pendingRecoveryMerge = MutableStateFlow<PendingRecoveryMerge?>(null)
    internal val recoveryMerge = pendingRecoveryMerge.asStateFlow()
    private var undoDraft: LocalDraft? = null
    private var recoveryTimeUndo: RecoveryClockUndo? = null
    private data class ReviewUndo(
        val version: Long,
        val source: JumpClock,
        val target: PlanBody?,
        val reasons: List<String>,
    )
    private var reviewUndo: ReviewUndo? = null
    private var privacyEpoch: Long? = null
    private var suggestJob: Job? = null
    private var videoReviewVersion = 0L

    private fun android.content.SharedPreferences.Editor.putRecoveries(
        owner: String, main: LocalDraft, entries: List<RecoveryDraft>,
    ): android.content.SharedPreferences.Editor {
        val key = recoveryKey(owner, main)
        return if (entries.isEmpty()) remove(key) else putString(key, json.encodeToString(entries))
    }

    // Only confirmed editor actions checkpoint. Keep one atomic file for the source and its
    // recoveries. Do not signal durable success until the write has completed.
    private fun checkpoint(newScenario: Boolean = false) {
        val current = state.value
        val next = runCatching {
            loadRecoveries(draftStorageKey, current.draft)
            current.checkpointRecovery(newScenario)
        }.getOrElse {
            mutableState.update { it.copy(error = "无法写入本机预案，请保留当前页面并核对来源。") }
            return
        }
        val committed = prefs.edit().putString(draftStorageKey, json.encodeToString(next.draft))
            .putRecoveries(draftStorageKey, next.draft, next.localRecoveries).commit()
        mutableState.value = if (committed) next else next.copy(error = "预案写入失败，请保留当前页面并检查本机存储空间。")
    }

    fun resumeLocalRecovery(id: String) {
        val current = state.value
        val entry = current.localRecoveries.firstOrNull { it.id == id } ?: return
        pendingRecoveryMerge.value = null
        localEditVersion++
        mutableState.value = current.restoreRecovery(entry)
        evaluate(true)
    }

    fun discardLocalRecovery(id: String) {
        val current = state.value
        if (current.busy != null || current.localRecoveries.none { it.id == id }) return
        val remaining = current.localRecoveries.filterNot { it.id == id }
        if (!prefs.edit().putRecoveries(draftStorageKey, current.draft, remaining).commit()) {
            mutableState.update { it.copy(error = "本机草稿未能删除。") }
            return
        }
        pendingRecoveryMerge.value = null
        localEditVersion++
        val next = current.copy(localRecoveries = remaining)
        mutableState.value = if (current.recoveryDraftId == id) next.clearRecovery() else next
    }

    fun keepRecoveryAsCopy() {
        val current = state.value
        if (current.busy != null || current.recoverySaved == null || current.recoveryDraftId == null) return
        pendingRecoveryMerge.value = null
        localEditVersion++
        mutableState.value = current.copy(recoverySaved = null, notice = "将另存新预案，云端原件保留。")
        checkpoint()
    }

    private fun resetSession() {
        suggestJob?.cancel()
        api?.token = null
        api = null
        conversationId = null
        pendingRecommendation = null
        pendingRecoveryMerge.value = null
        undoDraft = null
        recoveryTimeUndo = null
        reviewUndo = null
        privacyEpoch = null
        videoReviewVersion++
        localEditVersion++
    }

    fun editOffline() {
        if (state.value.busy != null || !state.value.connected) return
        clearKnowledgeSearch()
        resetSession()
        mutableState.update { it.copy(destination = Destination.PLAN, connected = false,
            evaluatingMain = false, evaluatingRecovery = false, comboSuggestionsLoading = false,
            error = null, notice = null) }
    }

    fun logout() {
        if (state.value.busy != null) return
        resetSession()
        draftStorageKey = GUEST_DRAFT
        val detached = prefs.edit().remove("lastDraftKey").commit()
        mutableState.value = initialState().copy(notice = "已退出账号，重新登录原账号可继续本机草稿。",
            error = if (detached) null else "本机存储异常，退出状态未能写入。")
    }

    private fun sanitizeDraft(draft: LocalDraft): LocalDraft {
        val cleanSingles = draft.selectedSingles.filterNot { it.equals("1Eu", ignoreCase = true) }.toSet()
        val groups = SelectionEditor.planSelection(draft)
        val cleanExcluded = if (cleanSingles.isEmpty()) emptySet() else draft.excludedDefaults.filterNot { it.equals("1Eu", ignoreCase = true) }.toSet()
        val profileId = draft.ruleProfileId.ifBlank { DEFAULT_RULE_PROFILE_ID }
        val comp = draft.competition.ifBlank {
            LocalSkatingReference.defaultRuleProfiles.firstOrNull { it.id == profileId }?.displayName
                ?: "2026/27 ISU · 成年女单 · 自由滑"
        }
        return draft.copy(
            selectedSingles = cleanSingles,
            selectedCombinations = (groups.selectedCombinations + groups.selectedSequences).toSet(),
            selectedSequences = groups.selectedSequences.toSet(),
            excludedDefaults = cleanExcluded,
            ruleProfileId = profileId,
            competition = comp,
        )
    }

    fun openVideo(job: String) { mutableState.update { it.copy(destination = Destination.KNOWLEDGE, videoJobToOpen = job) } }
    fun closeVideo() { mutableState.update { it.copy(videoJobToOpen = null) } }
    fun attachVideo(review: VideoReview) {
        val draft = state.value.draft
        if (draft.planId == null || draft.contextInvalidated || draft.elements.isEmpty()) {
            mutableState.update { it.copy(error = "请先在编排页保存当前主方案，再关联视频观察。") }
            return
        }
        videoReviewVersion++
        mutableState.update { it.copy(pendingVideoReview = review, videoJobToOpen = null, destination = Destination.PLAN) }
    }
    fun clearPendingReview() {
        videoReviewVersion++
        mutableState.update { it.copy(pendingVideoReview = null) }
    }

    fun destination(value: Destination) {
        if (state.value.destination == Destination.KNOWLEDGE && value != Destination.KNOWLEDGE) clearKnowledgeSearch()
        mutableState.update { it.copy(destination = value) }
    }

    fun clearKnowledgeSearch() {
        knowledgeSearchGeneration++
        mutableState.update { it.copy(searchResult = null, searchScope = null, submittedSearchQuery = null) }
    }
    fun showRecovery(value: Boolean) {
        mutableState.update { it.copy(recoveryMode = value) }
        if (value && state.value.recoveryBody == null && state.value.localRecoveries.isNotEmpty()) {
            resumeLocalRecovery(state.value.localRecoveries.first().id)
        } else if (value && state.value.recoveryBody == null && state.value.draft.elements.any { it.jumps.size > 1 } && state.value.connected) {
            solveRecovery()
        }
    }
    fun clearNotice() { mutableState.update { it.copy(notice = null) } }
    fun clearError() { mutableState.update { it.copy(error = null) } }
    fun closeKnowledgeDetail() { mutableState.update { it.copy(knowledgeDetail = null) } }
    fun closeMemorySource() { mutableState.update { it.copy(memorySource = null) } }
    fun openEvidence(evidence: SearchHit) { mutableState.update { it.copy(selectedEvidence = evidence) } }
    fun closeEvidence() { mutableState.update { it.copy(selectedEvidence = null) } }

    fun selectRuleProfile(profile: RuleProfile) {
        changeDraft { draft ->
            val nextSplit = if (draft.elements.isEmpty()) {
                null
            } else {
                ProgramReorderHelper.effectiveSplitIndex(draft.elements.size, null, profile.bonusLastElements)
            }
            draft.copy(
                ruleProfileId = profile.id,
                competition = profile.displayName.ifBlank { profile.shortLabel },
                ruleSet = profile.ruleSet,
                secondHalfStartIndex = nextSplit,
            )
        }
        refreshComboSuggestions()
        if (state.value.connected && state.value.draft.elements.isNotEmpty()) {
            evaluate(false)
        }
    }

    fun selectCompetition(item: CompetitionSummary) {
        val matchedProfile = state.value.ruleProfiles.firstOrNull {
            it.id == item.key || it.displayName == item.name
        }
        if (matchedProfile != null) {
            selectRuleProfile(matchedProfile)
            return
        }
        changeDraft { it.copy(competition = item.name) }
        val client = api ?: return
        viewModelScope.launch {
            runCatching {
                val detail = client.get<JsonObject>("/api/v1/competitions/${Uri.encode(item.key)}")
                val rules = detail["executableRuleSet"] ?: detail["ruleSet"]
                if (api === client && rules != null && rules !is JsonNull) {
                    changeDraft { if (it.competition == item.name) it.copy(ruleSet = rules) else it }
                }
            }
        }
    }

    private fun changeDraft(
        recordUndo: Boolean = true,
        clearCandidateSelection: Boolean = false,
        rememberSinglesRemoval: Boolean = false,
        restoreReview: List<String>? = null,
        transform: (LocalDraft) -> LocalDraft,
    ) {
        val before = state.value
        val previous = before.draft
        val next = transform(previous)
        if (next == previous) return
        if (previous.competition != next.competition) clearKnowledgeSearch()
        reviewUndo = null
        val rosterChanged = previous.selectedSingles != next.selectedSingles ||
            previous.selectedCombinations != next.selectedCombinations ||
            previous.selectedSequences != next.selectedSequences ||
            previous.globallyExcludedJumps != next.globallyExcludedJumps
        // Program undo restores a full draft. A newer roster edit supersedes that snapshot.
        if (rosterChanged || previous.excludedDefaults != next.excludedDefaults ||
            previous.excludedCombinationDefaults != next.excludedCombinationDefaults || previous.planId != next.planId) {
            undoDraft = null
        } else if (recordUndo) {
            undoDraft = previous
        }
        val clearRun = pendingRecommendation?.let { it.draftFingerprint != draftFingerprint(next) } == true
        val edit = prefs.edit().putString(draftStorageKey, json.encodeToString(next))
        if (clearRun) {
            pendingRecommendation = null
            edit.remove("$draftStorageKey.pendingRecommendation")
        }
        val layoutChanged = previous.elements != next.elements ||
            previous.secondHalfStartIndex != next.secondHalfStartIndex ||
            previous.ruleProfileId != next.ruleProfileId
        val scoreChanged = layoutChanged || previous.ruleSet != next.ruleSet || rosterChanged
        if (scoreChanged) localEditVersion++
        mutableState.update { st ->
            // Automatically regenerate only untouched drafts; never erase deliberate recovery edits.
            val updated = st.recoveryAfterMainChange(next)
            updated.copy(
                recoveryReviewReasons = restoreReview ?: updated.recoveryReviewReasons,
                draft = next,
                singlesRemovalUndo = st.singlesUndoAfter(next, rememberSinglesRemoval),
                runId = if (clearRun) null else st.runId,
                evaluation = st.evaluation.takeIf { next.elements.isNotEmpty() && !scoreChanged },
                candidates = if (rosterChanged) emptyList() else st.candidates,
                explanation = if (rosterChanged) "" else st.explanation,
                recommendationEvidence = if (rosterChanged) emptyList() else st.recommendationEvidence,
                selectedCandidateId = if (clearCandidateSelection || rosterChanged) null else st.selectedCandidateId,
            )
        }
        if (previous.sourceKey() != next.sourceKey()) {
            pendingRecoveryMerge.value = null
            mutableState.value = state.value.clearRecovery().copy(localRecoveries = emptyList())
                .withLocalDrafts(resume = false)
        }
        edit.apply()
        if (state.value.recoveryDraftId != null && before.recoveryReviewReasons != state.value.recoveryReviewReasons) {
            checkpoint()
        }
    }

    fun beginDragUndoSnapshot() {
        undoDraft = state.value.draft
    }

    fun updateSituation(value: String) = changeDraft { it.copy(situation = value) }
    fun updateCompetition(value: String) {
        val matched = state.value.ruleProfiles.firstOrNull {
            it.displayName == value || it.shortLabel == value || it.id == value ||
                (value == ISU_SCOPE_LABEL && it.id == DEFAULT_RULE_PROFILE_ID)
        }
        if (matched != null) {
            selectRuleProfile(matched)
        } else {
            changeDraft { it.copy(competition = value) }
        }
    }
    fun updateTitle(value: String) = changeDraft { it.copy(title = value) }

    fun toggleSingle(code: String) {
        changeDraft { SelectionEditor.toggleSingle(it, code, state.value.catalog) }
        refreshComboSuggestions()
    }

    fun toggleGroup(revolutions: Int) {
        changeDraft(rememberSinglesRemoval = true) { SelectionEditor.toggleGroup(it, revolutions, state.value.catalog) }
        refreshComboSuggestions()
    }

    fun clearFromGroup(revolutions: Int) {
        changeDraft(rememberSinglesRemoval = true) { SelectionEditor.clearFromGroup(it, revolutions, state.value.catalog) }
        refreshComboSuggestions()
    }

    fun clearAllSingles() {
        changeDraft(rememberSinglesRemoval = true) { it.copy(selectedSingles = emptySet(), excludedDefaults = emptySet()) }
        refreshComboSuggestions()
    }

    fun undoSinglesRemoval() {
        val removal = state.value.singlesRemovalUndo ?: return
        changeDraft(recordUndo = false, transform = removal::restore)
        refreshComboSuggestions()
    }

    fun toggleCombination(code: String) {
        changeDraft { SelectionEditor.toggleCombination(it, code) }
    }

    fun removeGlobalExclusion(code: String) {
        changeDraft { it.copy(globallyExcludedJumps = it.globallyExcludedJumps - code) }
    }

    fun addCombination(code: String) {
        if (!SelectionEditor.isCombinationSelected(state.value.draft.selectedCombinations, code)) toggleCombination(code)
    }

    fun refreshComboSuggestions() {
        suggestJob?.cancel()
        val draft = state.value.draft
        if (api == null || draft.selectedSingles.isEmpty()) {
            val items = LocalSkatingReference.fallbackSuggestCombos(draft.selectedSingles, ruleProfileId = draft.ruleProfileId)
            mutableState.update { it.copy(comboSuggestions = items, comboSuggestionsLoading = false) }
            return
        }
        mutableState.update { it.copy(comboSuggestions = emptyList(), comboSuggestionsLoading = true) }
        suggestJob = viewModelScope.launch {
            val items = lookupComboSuggestions(api, draft.selectedSingles, draft.ruleProfileId, "")
            if (isActive) mutableState.update { it.copy(comboSuggestions = items, comboSuggestionsLoading = false) }
        }
    }

    fun undo() {
        val previous = safeUndoDraft(state.value.draft, undoDraft)
        undoDraft = null
        if (previous == null) return
        val profileChanged = previous.ruleProfileId != state.value.draft.ruleProfileId
        val review = reviewUndo?.takeIf {
            it.version == localEditVersion && it.source == state.value.jumpClock() && it.target == state.value.recoveryBody
        }
        reviewUndo = null
        changeDraft(recordUndo = false, restoreReview = review?.reasons) { previous }
        if (profileChanged) refreshComboSuggestions()
        mutableState.update { it.copy(notice = "已撤销最近一次修改") }
    }

    /** Only called on release or an explicit accessibility / keyboard action. */
    internal fun commitJumpTime(clock: JumpClock, index: Int, seconds: Double): Boolean {
        val before = state.value
        if (before.busy != null || before.jumpClock() != clock) return false
        val changed = clock.changed(index, seconds) ?: return false
        if (!clock.recovery) {
            changeDraft(clearCandidateSelection = true) { it.copy(elements = changed) }
            reviewUndo = ReviewUndo(localEditVersion, state.value.jumpClock(), state.value.recoveryBody,
                before.recoveryReviewReasons)
            return true
        }
        val body = before.recoveryBody ?: return false
        if (changed.take(body.completedPrefix.size) != body.completedPrefix) return false
        editRecovery { changed }
        val after = state.value
        val written = after.localRecoveries.singleOrNull { it.id == after.recoveryDraftId && it.body == after.recoveryBody }
            ?: return false
        recoveryTimeUndo = RecoveryClockUndo(localEditVersion, after.jumpClock(), written,
            before.localRecoveries.find { it.id == written.id }, before.recoveryDraftId, body,
            before.solvedRecovery, before.recoveryManuallyEdited, before.recoveryDescription)
        return true
    }

    internal fun canUndoRecoveryTime(): Boolean =
        recoveryTimeUndo?.restore(state.value, localEditVersion) != null

    internal fun undoRecoveryTime() {
        val restored = recoveryTimeUndo?.restore(state.value, localEditVersion) ?: return
        if (!prefs.edit().putRecoveries(draftStorageKey, restored.draft, restored.localRecoveries).commit()) {
            mutableState.update { it.copy(error = "未能撤销时间修改，请检查本机存储空间。") }
            return
        }
        recoveryTimeUndo = null
        localEditVersion++
        mutableState.value = restored.copy(notice = "已撤销时间修改")
    }

    internal fun prepareMainBackup(target: MainBackupTarget): Boolean {
        if (!target.matches(state.value) || state.value.busy != null) return false
        return runCatching { encodeMainBackup(makeMainBackup(target)); true }.getOrElse {
            mutableState.update { st -> st.copy(error = it.message ?: "当前编排无法备份。") }
            false
        }
    }

    internal fun exportMainBackup(uri: Uri, target: MainBackupTarget) = operation("正在导出主编排备份") {
        check(target.matches(state.value)) { "选择文件期间编排或账号已变化，请重新导出。" }
        val bytes = encodeMainBackup(makeMainBackup(target))
        withContext(Dispatchers.IO) {
            val resolver = getApplication<Application>().contentResolver
            val output = resolver.openOutputStream(uri, "wt") ?: error("无法打开所选备份文件。")
            output.use { it.write(bytes) }
        }
        mutableState.update { it.copy(notice = "主编排备份已导出。") }
    }

    internal fun importMainBackup(uri: Uri, target: MainBackupTarget) = operation("正在读取主编排备份") {
        check(target.matches(state.value) && state.value.canRestoreMainBackup()) {
            "当前编辑不再空白，请保留原稿后重新选择。"
        }
        val backup = withContext(Dispatchers.IO) {
            val input = getApplication<Application>().contentResolver.openInputStream(uri)
                ?: error("无法打开所选备份文件。")
            input.use(::readMainBackup)
        }
        val current = state.value
        check(target.matches(current) && current.accountScope == draftStorageKey) { "账号或草稿已变化，未恢复。" }
        val restored = backup.restore(current)
        // Check persisted data as well as the visible state; a corrupt or hidden draft is
        // not an empty slot. Neither the original plan nor any recovery is rewritten.
        check(pendingRecommendation == null && prefs.getString("$draftStorageKey.pendingRecommendation", null) == null &&
            loadRecoveries(draftStorageKey, current.draft).isEmpty()) {
            "当前存在尚未处理的本机记录，未恢复。"
        }
        prefs.getString(draftStorageKey, null)?.let { raw ->
            check(persistedMainBackupMatches(raw, current.draft, json)) { "本机记录不一致，未恢复。" }
        }
        check(prefs.edit().putString(draftStorageKey, json.encodeToString(restored)).commit()) {
            "写入本机草稿失败，请保留备份文件。"
        }
        undoDraft = null
        reviewUndo = null
        pendingRecoveryMerge.value = null
        localEditVersion++
        mutableState.value = current.clearRecovery().copy(
            draft = restored, localRecoveries = emptyList(), singlesRemovalUndo = null,
            evaluation = null, candidates = emptyList(), selectedCandidateId = null,
            explanation = "", recommendationEvidence = emptyList(), destination = Destination.PLAN,
            notice = "已恢复为独立本机主编排，尚未保存云端。",
        )
        refreshComboSuggestions()
    }

    fun newPlan() {
        if (pendingRecommendation != null) rememberRecommendation(null)
        val profile = state.value.activeRuleProfile
        changeDraft(clearCandidateSelection = true) {
            it.copy(
                localSourceId = UUID.randomUUID().toString(),
                title = "新的编排",
                elements = emptyList(),
                secondHalfStartIndex = null,
                planId = null,
                planRevision = null,
                ruleProfileId = profile.id,
                ruleSet = profile.ruleSet,
                contextInvalidated = false,
            )
        }
        undoDraft = null
        mutableState.update {
            it.copy(
                singlesRemovalUndo = null,
                recoveryMode = false,
                recoveryBody = null,
                recoveryManuallyEdited = false,
                recoveryReviewReasons = emptyList(),
                recoverySaved = null,
                solvedRecovery = null,
                evaluation = null,
                explanation = "",
                candidates = emptyList(),
                selectedCandidateId = null,
                destination = Destination.PLAN,
            )
        }
    }

    fun addElement(initialJumps: List<String> = emptyList(), initialType: String? = null) {
        val type = initialType ?: LocalSkatingReference.elementTypeForJumps(initialJumps)
        val el = PlanElement(UUID.randomUUID().toString(), type = type, jumps = initialJumps)
        changeDraft(clearCandidateSelection = true) { draft ->
            val nextEls = draft.elements + el
            val bonusLast = state.value.activeRuleProfile.bonusLastElements
            val split = draft.secondHalfStartIndex ?: ProgramReorderHelper.effectiveSplitIndex(nextEls.size, null, bonusLast)
            draft.copy(elements = nextEls, secondHalfStartIndex = split.coerceIn(0, nextEls.size))
        }
    }

    fun removeElement(id: String) {
        changeDraft(clearCandidateSelection = true) { draft ->
            val removedIdx = draft.elements.indexOfFirst { it.id == id }
            if (removedIdx < 0) return@changeDraft draft
            val nextEls = draft.elements.filterNot { it.id == id }
            val currentSplit = draft.secondHalfStartIndex
            val nextSplit = when {
                nextEls.isEmpty() -> null
                currentSplit == null -> null
                removedIdx < currentSplit -> (currentSplit - 1).coerceIn(0, nextEls.size)
                else -> currentSplit.coerceIn(0, nextEls.size)
            }
            draft.copy(elements = nextEls, secondHalfStartIndex = nextSplit)
        }
    }

    fun updateElement(id: String, jumps: String, time: String) {
        val rawParts = jumps.split('+').map(String::trim).filter(String::isNotBlank)
        val explicitSeq = rawParts.lastOrNull()?.equals("SEQ", ignoreCase = true) == true
        val codes = if (explicitSeq) rawParts.dropLast(1) else rawParts
        changeDraft(clearCandidateSelection = true) { draft ->
            draft.copy(elements = draft.elements.map { row ->
                if (row.id != id) return@map row
                row.copy(
                    jumps = codes,
                    type = if (explicitSeq) "SEQUENCE" else LocalSkatingReference.elementTypeForJumps(codes, row.type),
                    plannedStartSeconds = parsePlanTime(time),
                )
            })
        }
    }

    fun moveElement(from: Int, to: Int) {
        if (to !in state.value.draft.elements.indices) return
        changeDraft(clearCandidateSelection = true) { draft ->
            val rows = draft.elements.toMutableList()
            rows.add(to, rows.removeAt(from))
            draft.copy(elements = rows)
        }
    }

    /**
     * Unified drag handler for both jump rows and the physical "×1.1" second-half divider line.
     */
    fun reorderProgramRow(fromDisplayIndex: Int, toDisplayIndex: Int, recovery: Boolean = false): Boolean {
        val current = state.value
        val els = if (recovery) current.recoveryBody?.elements.orEmpty() else current.draft.elements
        val split = current.effectiveSplitIndex(recovery)
        val frozen = if (recovery) current.recoveryFrozenCount else 0
        val moved = ProgramReorderHelper.moveRow(els, split, fromDisplayIndex, toDisplayIndex, frozen)
            ?: return false
        if (recovery) {
            editRecovery(moved.secondHalfStartIndex) { moved.elements }
        } else {
            changeDraft(recordUndo = false, clearCandidateSelection = true) { draft ->
                draft.copy(
                    elements = moved.elements,
                    secondHalfStartIndex = moved.secondHalfStartIndex,
                )
            }
        }
        return true
    }

    private fun mainSnapshot(plan: PlanView, seed: LocalDraft): LocalDraft {
        val st = state.value
        val profile = profileForSnapshot(st.ruleProfiles, plan.body.ruleProfileId, plan.body.ruleSet)
        return SelectionEditor.restorePlanSelection(seed, plan.body.selection, st.catalog).copy(
            title = plan.title,
            elements = plan.body.elements,
            secondHalfStartIndex = plan.body.secondHalfStartIndex,
            situation = plan.body.notes,
            planId = plan.id,
            planRevision = plan.revision,
            ruleProfileId = profile.id,
            competition = profile.displayName,
            ruleSet = plan.body.ruleSet ?: profile.ruleSet,
            contextInvalidated = plan.contextInvalidated,
        )
    }

    private fun parkedMainKey(scope: String, id: String) =
        "$scope.main-draft.v1." + requestFingerprint(id)

    private fun openMainSnapshot(plan: PlanView, refresh: Boolean): Boolean {
        val st = state.value
        val current = st.draft
        val currentId = current.planId
        val key = parkedMainKey(st.accountScope, plan.id)
        val remote = mainSnapshot(plan, current)
        val parked = if (refresh || currentId == plan.id) null else runCatching {
            prefs.getString(key, null)?.let { raw ->
                json.decodeFromString<LocalDraft>(raw).also { require(it.planId == plan.id) }
            }
        }.getOrElse {
            mutableState.update { it.copy(error = "本机编排草稿读取失败，已保留原稿。") }
            return false
        }
        val next = when {
            refresh -> remote
            currentId == plan.id && current != remote -> current.copy(contextInvalidated = plan.contextInvalidated)
            parked != null -> parked.copy(contextInvalidated = plan.contextInvalidated)
            else -> remote
        }
        if (currentId != plan.id || refresh) {
            // Park the previous edit before switching the active draft. Browsing never writes to the server.
            val editor = prefs.edit()
            if (currentId != null && currentId != plan.id) {
                val previousKey = parkedMainKey(st.accountScope, currentId)
                val base = st.plans.firstOrNull { it.id == currentId && it.kind == "MAIN" }
                if (base != null && current == mainSnapshot(base, current)) editor.remove(previousKey)
                else editor.putString(previousKey, json.encodeToString(current))
            }
            if (refresh) editor.remove(key)
            if (!editor.commit()) {
                mutableState.update { it.copy(error = "无法保留本机编排草稿，暂未切换。") }
                return false
            }
        }
        changeDraft(clearCandidateSelection = true) { next }
        if (currentId != plan.id || refresh) undoDraft = null
        refreshComboSuggestions()
        mutableState.value = state.value.clearRecovery().withLocalDrafts(resume = false).copy(
            singlesRemovalUndo = null, destination = Destination.PLAN,
            explanation = "", candidates = emptyList(), selectedCandidateId = null,
            notice = if (parked == null) null else if (parked.planRevision == plan.revision)
                "已恢复本机未保存的主编排。" else "已恢复本机草稿；云端版本有更新，保存前请核对。",
        )
        return true
    }

    fun openPlan(plan: PlanView) = openPlan(plan, refresh = false)

    private fun openPlan(plan: PlanView, refresh: Boolean) {
        pendingRecoveryMerge.value = null
        if (pendingRecommendation != null) rememberRecommendation(null)
        if (plan.kind == "RECOVERY") {
            val source = state.value.plans.firstOrNull { it.id == plan.body.sourcePlanId && it.kind == "MAIN" }
            if (source == null) {
                mutableState.update { it.copy(error = "关联主编排当前不可用，请同步方案列表后重试。") }
                return
            }
            // Viewing a sibling recovery is not a request to reload its main program.
            // Keep unsaved edits and their undo state; the source checks still block unsafe saves.
            if (state.value.draft.planId != source.id) {
                if (!openMainSnapshot(source, refresh = false)) return
            } else {
                mutableState.update { it.clearRecovery() }
            }
            state.value.localRecoveries.firstOrNull { it.saved?.id == plan.id }?.let {
                resumeLocalRecovery(it.id)
                return
            }
            localEditVersion++
            mutableState.update {
                it.copy(
                    singlesRemovalUndo = null,
                    recoveryMode = true,
                    recoveryDraftId = null,
                    recoveryBody = plan.body.copy(ruleProfileId = it.profileForBody(plan.body).id),
                    recoverySaved = plan,
                    recoveryManuallyEdited = false,
                    recoveryReviewReasons = emptyList(),
                    recoveryFrozenCount = plan.body.completedPrefix.size,
                    recoveryDescription = plan.body.failureDescription.orEmpty(),
                    recoveryEvaluation = null,
                    solvedRecovery = null,
                    destination = Destination.PLAN,
                )
            }
        } else if (!openMainSnapshot(plan, refresh)) {
            return
        }
        evaluate(plan.kind == "RECOVERY")
    }

    internal fun reloadMainPlan(target: MainReloadTarget) = operation("正在同步最新方案") {
        val retainMessage = "当前草稿或方案已改变，未替换本机内容。"
        check(target.stillVisible(state.value)) { retainMessage }
        val id = target.draft.planId ?: return@operation
        val client = requireApi()
        val latest = client.get<PlanView>("/api/v1/plans/$id")
        val current = state.value
        check(api === client && target.stillVisible(current)) { retainMessage }
        check(target.accepts(latest, current.plans)) { "未取得最新云端版本，本机草稿已保留。请重试。" }
        openPlan(latest, refresh = true)
        mutableState.update { it.copy(plans = it.plans.map { plan ->
            if (plan.id == latest.id && plan.revision <= latest.revision) latest else plan
        }) }
    }

    fun connect(baseUrl: String, token: String) = operation("正在连接服务") {
        val parsed = Uri.parse(baseUrl.trim())
        require(
            parsed.scheme == "https" ||
                (BuildConfig.DEBUG && parsed.scheme == "http" && parsed.host in setOf("127.0.0.1", "localhost", "10.0.2.2"))
        ) { "请输入 HTTPS 服务地址；开发版支持本机转发地址。" }
        val client = withContext(Dispatchers.IO) { CoachApi(baseUrl) }
        val identity = if (token.isNotBlank()) {
            client.token = token.trim()
            client.get<ActorIdentity>("/api/v1/me")
        } else {
            check(BuildConfig.DEBUG) { "请提供访问凭据。" }
            val session = client.post<DevSession>("/api/v1/dev/session")
            client.token = session.token
            ActorIdentity(session.actorId, session.athleteId, session.displayName)
        }
        val catalog = client.get<List<JumpOption>>("/api/v1/catalog/jumps")
            .filterNot { it.code.equals("1Eu", ignoreCase = true) }
            .ifEmpty { LocalSkatingReference.defaultJumps }
        val profileEnvelope = runCatching { client.get<RuleProfilesEnvelope>("/api/v1/rule-profiles") }.getOrNull()
        val profiles = profileEnvelope?.items?.takeIf { it.isNotEmpty() } ?: LocalSkatingReference.defaultRuleProfiles
        val defaultProfileId = profileEnvelope?.defaultProfileId?.takeIf { it.isNotBlank() } ?: DEFAULT_RULE_PROFILE_ID
        val session = client.post<Conversation>("/api/v1/sessions")
        val nextDraftKey = accountDraftKey(baseUrl, identity)
        // Older installations scoped only the main draft by service + athlete. Migrate it
        // once after /me verified ownership. Never use its unverified pointer on cold start.
        val legacyKey = "draft." + MessageDigest.getInstance("SHA-256")
            .digest("${baseUrl.trim().trimEnd('/')}|${identity.athleteId}".toByteArray())
            .joinToString("") { "%02x".format(it) }
        val migrate = !prefs.contains(nextDraftKey) && prefs.contains(legacyKey)
        val adoptGuest = draftStorageKey == GUEST_DRAFT && !prefs.contains(nextDraftKey) && !migrate
        val loadedDraft = when {
            migrate -> loadMain(legacyKey)
            adoptGuest || draftStorageKey == nextDraftKey -> state.value.draft
            else -> loadMain(nextDraftKey)
        }
        val sanitized = sanitizeDraft(loadedDraft)
        val boundProfile = profileForSnapshot(profiles, sanitized.ruleProfileId, sanitized.ruleSet, defaultProfileId)
        val scopedDraft = sanitized.copy(
            ruleProfileId = boundProfile.id,
            competition = boundProfile.displayName.ifBlank { sanitized.competition },
            ruleSet = sanitized.ruleSet ?: boundProfile.ruleSet,
        )
        val edit = prefs.edit()
            .putString("baseUrl", baseUrl.trim())
            .putString("lastDraftKey", nextDraftKey)
            .putString(nextDraftKey, json.encodeToString(scopedDraft))
        if (migrate) {
            edit.remove(legacyKey)
            val pending = "$legacyKey.pendingRecommendation"
            edit.putString("$nextDraftKey.pendingRecommendation", prefs.getString(pending, null)).remove(pending)
        }
        if (adoptGuest) {
            val entries = loadRecoveries(GUEST_DRAFT, loadedDraft)
            edit.putRecoveries(nextDraftKey, scopedDraft, entries)
                .remove(recoveryKey(GUEST_DRAFT, loadedDraft)).remove(GUEST_DRAFT)
        }
        check(edit.commit()) { "无法保存本机账号状态，请检查存储空间。" }
        resetSession()
        api = client
        conversationId = session.id
        draftStorageKey = nextDraftKey
        mutableState.value = CoachUiState(
            baseUrl = baseUrl.trim(),
            accountScope = nextDraftKey,
            connected = true,
            displayName = identity.displayName,
            catalog = catalog,
            ruleProfiles = profiles,
            draft = scopedDraft,
            comboSuggestions = LocalSkatingReference.fallbackSuggestCombos(scopedDraft.selectedSingles, ruleProfileId = scopedDraft.ruleProfileId),
            notice = "已连接并同步规则库",
            busy = "正在同步档案",
        ).withLocalDrafts(resume = true)
        val storedRun = prefs.getString("$nextDraftKey.pendingRecommendation", null)?.let {
            runCatching { json.decodeFromString<PendingRecommendation>(it) }.getOrNull()
        }
        rememberRecommendation(storedRun?.takeIf { it.draftFingerprint == draftFingerprint(scopedDraft) })
        // Older clients stored completed run IDs as well, without identifying the originating draft.
        prefs.edit().remove("$nextDraftKey.recommendation").apply()
        refreshAll(client)
        refreshComboSuggestions()
        if (scopedDraft.elements.isNotEmpty()) evaluate(false)
        if (state.value.recoveryBody != null) evaluate(true)
    }

    fun refresh() = operation("正在同步") {
        clearKnowledgeSearch()
        refreshAll(requireApi())
    }

    private suspend fun refreshAll(client: CoachApi) {
        val plans = client.get<List<PlanView>>("/api/v1/plans")
        val memories = client.get<MemoryEnvelope>("/api/v1/memory")
        val knowledge = client.get<KnowledgeEnvelope>("/api/v1/knowledge")
        val catalog = client.get<ProfessionalCatalog>("/api/v1/knowledge/catalog")
        val competitions = runCatching { client.get<CompetitionSearchEnvelope>("/api/v1/competitions?limit=10").items }.getOrDefault(emptyList())
        val profiles = runCatching { client.get<RuleProfilesEnvelope>("/api/v1/rule-profiles").items }
            .getOrDefault(emptyList())
            .ifEmpty { state.value.ruleProfiles }
        val revoked = privacyEpoch != null && privacyEpoch != memories.privacyEpoch
        if (revoked || state.value.knowledge != knowledge.items) clearKnowledgeSearch()
        if (revoked) undoDraft = null
        privacyEpoch = memories.privacyEpoch
        mutableState.update {
            val invalidated = plans.firstOrNull { plan -> plan.id == it.draft.planId }?.contextInvalidated ?: it.draft.contextInvalidated
            val boundProfile = profiles.firstOrNull { p -> p.id == it.draft.ruleProfileId }
            it.copy(
                plans = plans,
                singlesRemovalUndo = if (revoked || invalidated) null else it.singlesRemovalUndo,
                memories = memories.items,
                knowledge = knowledge.items,
                professionalSources = catalog.items,
                competitions = competitions,
                ruleProfiles = profiles,
                draft = it.draft.copy(
                    contextInvalidated = invalidated,
                    ruleSet = it.draft.ruleSet ?: boundProfile?.ruleSet,
                ),
                explanation = if (revoked || invalidated) "" else it.explanation,
                candidates = if (revoked || invalidated) emptyList() else it.candidates,
                selectedCandidateId = if (revoked || invalidated) null else it.selectedCandidateId,
                recommendationEvidence = if (revoked || invalidated) emptyList() else it.recommendationEvidence,
                memorySource = if (revoked) null else it.memorySource,
                selectedEvidence = if (revoked) null else it.selectedEvidence,
                knowledgeDetail = if (revoked) null else it.knowledgeDetail,
                searchResult = if (revoked) null else it.searchResult,
            )
        }
    }

    private fun body(): PlanBody {
        val d = state.value.draft
        val profile = state.value.activeRuleProfile
        val split = d.secondHalfStartIndex ?: ProgramReorderHelper.effectiveSplitIndex(d.elements.size, null, profile.bonusLastElements)
        return PlanBody(
            elements = d.elements,
            ruleSet = d.ruleSet ?: profile.ruleSet,
            notes = d.situation,
            selection = optionalSelection(),
            ruleProfileId = profile.id,
            secondHalfStartIndex = if (d.elements.isEmpty()) null else split,
        )
    }

    private fun optionalSelection(): Selection? {
        val d = state.value.draft
        if (d.selectedSingles.isEmpty() && d.selectedCombinations.isEmpty() &&
            d.selectedSequences.isEmpty() && d.globallyExcludedJumps.isEmpty()) return null
        return SelectionEditor.planSelection(d)
    }

    private fun evaluationPayload(planBody: PlanBody, profile: RuleProfile, recovery: Boolean) =
        buildJsonObject {
            val split = planBody.secondHalfStartIndex
                ?: ProgramReorderHelper.effectiveSplitIndex(planBody.elements.size, null, profile.bonusLastElements)
            put(if (recovery) "proposedElements" else "elements", json.encodeToJsonElement(planBody.elements))
            if (recovery) put("completedPrefix", json.encodeToJsonElement(planBody.completedPrefix))
            put("ruleProfileId", profile.id)
            put("secondHalfStartIndex", split)
            put("ruleSet", planBody.ruleSet ?: profile.ruleSet ?: JsonNull)
            put("selection", planBody.selection?.let { json.encodeToJsonElement(it) } ?: JsonNull)
        }

    fun evaluate(recovery: Boolean = false) {
        val client = api ?: return
        val version = localEditVersion
        val snapshot = state.value
        val ticket = evaluationRequests.begin(recovery)
        val planBody = if (recovery) snapshot.recoveryBody else body()
        if (planBody == null || planBody.elements.isEmpty()) {
            mutableState.update { if (recovery) it.copy(recoveryEvaluation = null, evaluatingRecovery = false) else it.copy(evaluation = null, evaluatingMain = false) }
            return
        }
        fun validResult() = api === client && version == localEditVersion && evaluationRequests.isLatest(recovery, ticket)
        val profile = snapshot.profileForBody(planBody)
        mutableState.update { if (recovery) it.copy(evaluatingRecovery = true) else it.copy(evaluatingMain = true) }
        viewModelScope.launch {
            try {
                val payload = evaluationPayload(planBody, profile, recovery)
                val result = if (recovery) {
                    client.post<RecoveryEvaluation>("/api/v1/scoring/recovery", payload).evaluation
                } else {
                    client.post<Evaluation>("/api/v1/scoring/evaluate", payload)
                }
                if (validResult()) {
                    mutableState.update {
                        if (recovery) {
                            it.copy(
                                recoveryEvaluation = result,
                                solvedRecovery = it.solvedRecovery?.copy(
                                    recoveredBv = result.evaluatedTotal,
                                    recoveryDeltaBv = if (result.scoreComplete && result.evaluatedTotal != null && it.solvedRecovery.unchangedFailureBv != null) {
                                        result.evaluatedTotal - it.solvedRecovery.unchangedFailureBv
                                    } else null,
                                    evaluation = result,
                                )
                            )
                        } else {
                            it.copy(evaluation = result)
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (validResult()) mutableState.update { it.copy(error = e.message ?: "分值计算失败，请稍后重试。") }
            } finally {
                if (evaluationRequests.isLatest(recovery, ticket)) {
                    mutableState.update { if (recovery) it.copy(evaluatingRecovery = false) else it.copy(evaluatingMain = false) }
                }
            }
        }
    }

    fun savePlan(recovery: Boolean = false) = operation("正在保存方案") {
        val client = requireApi()
        val snapshot = state.value
        val planBody = if (recovery) snapshot.recoveryBody ?: error("请先选择失误情景") else body()
        if (recovery) snapshot.recoveryConflict()?.let { error(it) }
        val existingId = if (recovery) snapshot.recoverySaved?.id else snapshot.draft.planId
        val revision = if (recovery) snapshot.recoverySaved?.revision else snapshot.draft.planRevision
        val title = if (recovery) snapshot.recoverySaved?.title ?: snapshot.nextRecoveryTitle() else snapshot.draft.title
        val payload = buildJsonObject {
            put("title", title)
            put("kind", if (recovery) "RECOVERY" else "MAIN")
            put("body", client.encodePlanBody(planBody))
            revision?.let { put("expectedRevision", it) }
        }
        val saved = if (recovery && existingId == null) {
            val sourceId = snapshot.draft.planId ?: error("请先保存主编排，再保存关联的失误预案。")
            check(planBody.sourcePlanId == null || planBody.sourcePlanId == sourceId) { "请先打开预案对应的主编排。" }
            val path = "/api/v1/plans/$sourceId/recovery"
            val request = buildJsonObject {
                put("expectedRevision", snapshot.draft.planRevision ?: 0)
                put("title", title)
                put("completedPrefix", json.encodeToJsonElement(planBody.completedPrefix))
                put("proposedElements", json.encodeToJsonElement(planBody.elements))
                put("ruleProfileId", snapshot.profileForBody(planBody).id)
                planBody.secondHalfStartIndex?.let { put("secondHalfStartIndex", it) }
                put("ruleSet", planBody.ruleSet ?: JsonNull)
                put("selection", planBody.selection?.let { json.encodeToJsonElement(it) } ?: JsonNull)
                put("failureDescription", planBody.failureDescription.orEmpty())
                if (planBody.notes.isNotEmpty()) put("notes", planBody.notes)
                planBody.recoveryBaseline?.let { put("recoveryBaseline", json.encodeToJsonElement(it)) }
                planBody.recoveryMergeBase?.let { put("recoveryMergeBase", json.encodeToJsonElement(it)) }
                planBody.videoReview?.let { put("videoReview", json.encodeToJsonElement(it)) }
            }
            submitWrite(path, request.toString()) { id ->
                client.post<SavedRecovery>(path, JsonObject(request + ("requestId" to JsonPrimitive(id)))).plan
            }
        } else if (existingId == null) {
            submitWrite("/api/v1/plans", payload.toString()) { id ->
                client.post<PlanView>("/api/v1/plans", JsonObject(payload + ("requestId" to JsonPrimitive(id))))
            }
        } else {
            client.patch<PlanView>("/api/v1/plans/$existingId", payload)
        }
        if (recovery) confirmRecovery(snapshot, saved) else confirmMain(snapshot, saved)
        mutableState.update { it.copy(plans = listOf(saved) + it.plans.filterNot { plan -> plan.id == saved.id }) }
        refreshAfterWrite(client, "方案已保存")
    }

    private fun confirmRecovery(submitted: CoachUiState, saved: PlanView) {
        val main = submitted.draft
        val scope = submitted.accountScope
        val current = state.value
        val entries = loadRecoveries(scope, main).acknowledgeRecovery(submitted, saved)
        val committed = prefs.edit().putRecoveries(scope, main, entries).commit()
        if (current.accountScope != scope || current.draft.sourceKey() != main.sourceKey()) return
        val sameTarget = current.recoveryDraftId == submitted.recoveryDraftId &&
            current.recoverySaved?.id == submitted.recoverySaved?.id
        val updated = current.copy(localRecoveries = entries)
        mutableState.value = when {
            !committed -> current.copy(error = "云端已保存，本机草稿清理失败，请核对版本。")
            sameTarget && current.recoveryBody == submitted.recoveryBody &&
                entries.none { it.id == current.recoveryDraftId } ->
                updated.copy(recoveryBody = saved.body, recoverySaved = saved, recoveryDraftId = null)
            entries.any { it.id == current.recoveryDraftId && it.saved?.id == saved.id } -> {
                val newer = entries.first { it.id == current.recoveryDraftId }
                updated.copy(recoveryBody = newer.body, recoverySaved = saved)
            }
            else -> updated
        }
    }

    private fun confirmMain(submitted: CoachUiState, saved: PlanView) {
        val current = state.value
        val before = submitted.draft
        if (before.sourceKey() != current.draft.sourceKey() || before.planRevision != current.draft.planRevision) return
        val main = acknowledgeMainSave(before, current.draft, saved)
        undoDraft = rebaseUndoAfterSave(before, main, undoDraft)
        val edit = prefs.edit().putString(draftStorageKey, json.encodeToString(main))
        var next = current.copy(draft = main, singlesRemovalUndo = current.singlesUndoAfter(main, false))
        if (before.planId == null) {
            val bound = loadRecoveries(draftStorageKey, before).map { it.bindTo(saved) }
            edit.remove(recoveryKey(draftStorageKey, before)).putRecoveries(draftStorageKey, main, bound)
            next = next.copy(localRecoveries = bound,
                recoveryBody = next.recoveryBody?.copy(sourcePlanId = main.planId, sourcePlanRevision = main.planRevision))
        }
        mutableState.value = if (edit.commit()) next else next.copy(error = "主方案已保存，本机版本写入失败。")
    }

    fun recommend(recovery: Boolean = false) = operation("正在生成编排方案") {
        val client = requireApi()
        val session = conversationId ?: error("请先连接服务")
        val snapshot = state.value
        val profile = snapshot.activeRuleProfile
        if (recovery) {
            // In recovery mode, run deterministic recovery solver directly for sub-second response!
            solveRecoveryInternal(client, failureElementId = null, failureMode = "MISSED_COMBO")
            return@operation
        }
        mutableState.update {
            it.copy(
                explanation = "",
                candidates = emptyList(),
                selectedCandidateId = null,
                recommendationEvidence = emptyList(),
                agentTrace = emptyList(),
            )
        }
        val sel = optionalSelection()
        val prompt = buildString {
            appendLine("请结合我的单跳、连跳与状态偏好生成可编辑的跳跃编排。")
            appendLine("比赛规则：${profile.displayName}（${profile.summary}）")
            if (snapshot.draft.situation.isNotBlank()) {
                appendLine("个人说明：${snapshot.draft.situation}")
            }
        }
        val fingerprint = draftFingerprint(snapshot.draft)
        val pending = pendingRecommendation?.takeIf { it.draftFingerprint == fingerprint }
            ?: PendingRecommendation(fingerprint, session).also(::rememberRecommendation)
        val payload = buildJsonObject {
            put("requestId", pending.requestId)
            put("sessionId", pending.sessionId)
            put("prompt", prompt)
            snapshot.draft.planId?.let { put("planId", it) }
            put("ruleProfileId", profile.id)
            put("competitionKey", profile.displayName)
            put("competition", profile.displayName)
            put("situation", snapshot.draft.situation)
            (snapshot.draft.ruleSet ?: profile.ruleSet)?.let { put("ruleSet", it) }
            sel?.let { put("selection", json.encodeToJsonElement(it)) }
        }
        var acknowledged = pending.runId != null
        try {
            val initial = if (pending.runId == null) client.post<RecommendationRun>("/api/v1/recommendations", payload)
                else client.get<RecommendationRun>("/api/v1/recommendations/${pending.runId}")
            if (pendingRecommendation != pending) return@operation
            acknowledged = true
            val accepted = pending.copy(runId = initial.id)
            rememberRecommendation(accepted)
            readRun(client, accepted, initial)
        } catch (e: ApiException) {
            if (pendingRecommendation?.requestId == pending.requestId &&
                ((!acknowledged && e.definitivelyRejected()) || e.status in setOf(404, 410))) {
                rememberRecommendation(null)
            }
            throw e
        }
    }

    private fun rememberRecommendation(pending: PendingRecommendation?) {
        pendingRecommendation = pending
        prefs.edit().putString("$draftStorageKey.pendingRecommendation", pending?.let { json.encodeToString(it) }).apply()
        mutableState.update { it.copy(runId = pending?.runId) }
    }

    private suspend fun readRun(client: CoachApi, pending: PendingRecommendation, initial: RecommendationRun) {
        val run = pollRecommendation(initial, { pendingRecommendation == pending }, { id ->
            delay(500)
            client.get("/api/v1/recommendations/$id")
        }, { run ->
            val prog = run.progress?.jsonObject
            val label = prog?.get("stageLabel")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            val steps = prog?.get("steps")?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
            if (label != null || steps.isNotEmpty()) {
                val busyText = when {
                    label == null -> state.value.busy
                    label.startsWith("正在") -> label
                    else -> "正在$label"
                }
                mutableState.update { it.copy(busy = busyText, agentTrace = steps) }
            }
        }) ?: return
        if (run.inProgress) {
            mutableState.update { it.copy(notice = "方案仍在计算中，可稍后继续查看") }
            return
        }
        val draftStillCurrent = pending.draftFingerprint == draftFingerprint(state.value.draft)
        if (!draftStillCurrent || run.status != "SUCCEEDED") rememberRecommendation(null)
        if (!draftStillCurrent) return
        if (run.status == "PROVIDER_UNAVAILABLE") {
            error("暂无法连接云端教练服务，本地草稿已保留，请稍后重试。")
        }
        if (run.status == "REDACTED") {
            mutableState.update { it.copy(explanation = "", candidates = emptyList(), selectedCandidateId = null, recommendationEvidence = emptyList(), runId = null) }
            error("所引用资料已撤回，请重新生成方案。")
        }
        if (run.status in setOf("FAILED", "CANCELLED", "STALE")) {
            when (run.errorCode) {
                "LAYOUT_CONSTRAINTS_UNSATISFIED" -> error("未找到符合要求的方案。请检查可用动作、比赛要求、必用或禁用动作及固定跳位。草稿已保留。")
                "FIXED_POSITION_CONFLICT" -> error("同一跳位指定了不同动作，请核对后重新编排。")
            }
            error("方案生成未完成（${run.errorCode ?: run.status}），请重试。")
        }
        check(run.status == "SUCCEEDED") { "方案尚未完成，请稍后重试。" }

        val result = run.result?.jsonObject
        val resultRuleProfileId = result?.get("ruleProfileId")?.jsonPrimitive?.contentOrNull
            ?: state.value.draft.ruleProfileId
        val resultRuleSet = result?.get("ruleSet")?.takeUnless { it is JsonNull }
            ?: state.value.ruleProfiles.firstOrNull { it.id == resultRuleProfileId }?.ruleSet
            ?: state.value.draft.ruleSet
        val explanation = result?.get("explanation")?.jsonPrimitive?.contentOrNull.orEmpty()
        val evidence = result?.get("evidence")?.let {
            runCatching { json.decodeFromJsonElement<List<SearchHit>>(it) }.getOrDefault(emptyList())
        }.orEmpty()

        val candidates = result?.get("candidates")?.jsonArray?.mapIndexedNotNull { idx, element ->
            runCatching {
                val obj = element.jsonObject
                val candEval = obj["evaluation"]?.takeUnless { it is JsonNull }?.let {
                    runCatching { json.decodeFromJsonElement<Evaluation>(it) }.getOrNull()
                }
                val candRecovery = obj["defaultRecovery"]?.takeUnless { it is JsonNull }?.let {
                    runCatching { json.decodeFromJsonElement<SolvedRecovery>(it) }.getOrNull()
                }
                val splitIdx = obj["secondHalfStartIndex"]?.jsonPrimitive?.intOrNull
                    ?: candEval?.effectiveSecondHalfStartIndex
                val rawBody = obj["body"]?.takeUnless { it is JsonNull }
                val parsedBody = if (rawBody != null) {
                    val b = json.decodeFromJsonElement<PlanBody>(rawBody)
                    b.copy(
                        ruleSet = b.ruleSet ?: resultRuleSet,
                        ruleProfileId = b.ruleProfileId ?: resultRuleProfileId,
                        secondHalfStartIndex = b.secondHalfStartIndex ?: splitIdx,
                    )
                } else {
                    PlanBody(
                        elements = json.decodeFromJsonElement(obj["elements"] ?: JsonArray(emptyList())),
                        ruleSet = resultRuleSet,
                        ruleProfileId = resultRuleProfileId,
                        secondHalfStartIndex = splitIdx,
                    )
                }
                val tier = obj["tier"]?.jsonPrimitive?.contentOrNull ?: when (idx) {
                    0 -> "CONSERVATIVE"
                    1 -> "BALANCED"
                    else -> "AGGRESSIVE"
                }
                val tierLabel = obj["tierLabel"]?.jsonPrimitive?.contentOrNull ?: when (tier.uppercase()) {
                    "CONSERVATIVE" -> "稳健版"
                    "BALANCED" -> "均衡版"
                    "AGGRESSIVE" -> "进取版"
                    else -> "方案 ${idx + 1}"
                }
                val totalBv = obj["totalBv"]?.jsonPrimitive?.doubleOrNull
                    ?: candEval?.evaluatedTotal
                Candidate(
                    id = obj["id"]?.jsonPrimitive?.contentOrNull ?: "cand-$idx-${tier.lowercase()}",
                    tier = tier,
                    tierLabel = tierLabel,
                    title = obj["title"]?.jsonPrimitive?.contentOrNull ?: tierLabel,
                    shortTag = obj["shortTag"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    oneLiner = obj["oneLiner"]?.jsonPrimitive?.contentOrNull
                        ?: obj["rationale"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    totalBv = totalBv,
                    deltaBvFromConservative = obj["deltaBvFromConservative"]?.jsonPrimitive?.doubleOrNull,
                    secondHalfStartIndex = splitIdx,
                    secondHalfComboCount = obj["secondHalfComboCount"]?.jsonPrimitive?.intOrNull,
                    zayakSummary = obj["zayakSummary"]?.jsonPrimitive?.contentOrNull
                        ?: candEval?.zayakLedger?.summaryLine.orEmpty(),
                    body = parsedBody,
                    kind = obj["kind"]?.jsonPrimitive?.contentOrNull ?: "MAIN",
                    rationale = obj["rationale"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    evidenceIds = obj["evidenceIds"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }?.toSet().orEmpty(),
                    evaluation = candEval,
                    defaultRecovery = candRecovery,
                )
            }.getOrNull()
        }.orEmpty()

        mutableState.update {
            it.copy(
                explanation = explanation,
                candidates = candidates,
                recommendationEvidence = evidence,
                destination = Destination.PLAN,
            )
        }
        // Automatically load the default tier directly into the single-screen PPC editor!
        val primaryCandidate = candidates.firstOrNull { it.tier.equals("BALANCED", ignoreCase = true) }
            ?: candidates.firstOrNull()
        if (primaryCandidate != null) {
            useCandidate(primaryCandidate)
        }
        // Usually changeDraft has atomically retired this marker along with saving the new draft.
        if (pendingRecommendation == pending) rememberRecommendation(null)
    }

    /** Create a new independent MAIN, never bind the active draft (or its recoveries) to it. */
    internal suspend fun saveStructuredLayoutCopy(
        target: LayoutPreviewTarget, result: StructuredLayoutResult, index: Int, client: CoachApi,
    ): PlanView {
        check(api === client && target.canSaveCopy(state.value)) { "当前编排或账户已改变，请重新试排。" }
        val planBody = target.candidateBody(result, index) ?: error("候选尚未完整通过计分与规则检查。")
        val payload = buildJsonObject {
            put("title", "${target.draft.title} · 试排候选 ${index + 1}")
            put("kind", "MAIN")
            put("body", client.encodePlanBody(planBody))
        }
        val saved = submitWrite("/api/v1/plans", payload.toString()) { id ->
            client.post<PlanView>("/api/v1/plans", JsonObject(payload + ("requestId" to JsonPrimitive(id))))
        }
        check(saved.kind == "MAIN" && saved.id != target.draft.planId) { "服务器返回的另存对象不正确，请刷新列表核对。" }
        if (api === client && state.value.accountScope == target.accountScope) {
            mutableState.update { it.copy(plans = listOf(saved) + it.plans.filterNot { plan -> plan.id == saved.id },
                notice = "候选已另存为新编排，当前本机原稿保留。") }
        }
        return saved
    }

    internal fun adoptStructuredLayout(target: LayoutPreviewTarget, result: StructuredLayoutResult, index: Int): Boolean {
        if (!target.canAdopt(state.value)) {
            mutableState.update { it.copy(error = "当前编排已改变，试排未替换本机内容。") }
            return false
        }
        val choice = result.adoptableCandidate(index) ?: return false
        val split = result.secondHalfStartIndex ?: return false
        useCandidate(Candidate(
            title = "试排候选 ${index + 1}",
            body = PlanBody(elements = choice.elements, ruleProfileId = target.profile.id,
                ruleSet = target.draft.ruleSet ?: target.profile.ruleSet,
                secondHalfStartIndex = split, selection = target.selection),
            evaluation = choice.evaluation,
            secondHalfStartIndex = split,
        ))
        mutableState.update { it.copy(destination = Destination.PLAN, candidates = emptyList(),
            explanation = "", recommendationEvidence = emptyList(), selectedCandidateId = null,
            notice = "已打开试排候选。本机可继续编辑，需主动保存才会写入云端。") }
        return true
    }

    fun useCandidate(candidate: Candidate) {
        val profile = state.value.profileForBody(candidate.body)
        if (candidate.kind == "RECOVERY") {
            val prefix = candidate.body.completedPrefix.ifEmpty { state.value.recoveryBody?.completedPrefix.orEmpty() }
            val recovered = candidate.body.copy(
                completedPrefix = prefix,
                sourcePlanId = candidate.body.sourcePlanId ?: state.value.draft.planId,
                sourcePlanRevision = candidate.body.sourcePlanRevision ?: state.value.draft.planRevision,
                failureDescription = candidate.body.failureDescription ?: state.value.recoveryDescription,
                ruleProfileId = profile.id,
                secondHalfStartIndex = candidate.secondHalfStartIndex ?: candidate.body.secondHalfStartIndex,
            )
            localEditVersion++
            mutableState.update {
                it.copy(
                    recoveryMode = true,
                    recoveryBody = recovered,
                    recoveryManuallyEdited = true,
                    recoveryReviewReasons = it.recoveryReviewReasons,
                    singlesRemovalUndo = null,
                    recoveryDescription = recovered.failureDescription.orEmpty(),
                    solvedRecovery = null,
                    recoveryFrozenCount = prefix.size,
                    recoverySaved = null,
                    recoveryEvaluation = candidate.evaluation,
                    selectedCandidateId = candidate.id,
                )
            }
            checkpoint(newScenario = true)
            if (candidate.evaluation == null) evaluate(true)
        } else {
            val split = candidate.secondHalfStartIndex
                ?: candidate.body.secondHalfStartIndex
                ?: candidate.evaluation?.effectiveSecondHalfStartIndex
                ?: ProgramReorderHelper.effectiveSplitIndex(candidate.body.elements.size, null, profile.bonusLastElements)
            changeDraft(clearCandidateSelection = false) {
                it.copy(
                    localSourceId = UUID.randomUUID().toString(),
                    title = candidate.title,
                    elements = candidate.body.elements,
                    secondHalfStartIndex = split,
                    ruleProfileId = profile.id,
                    competition = profile.displayName,
                    ruleSet = candidate.body.ruleSet ?: profile.ruleSet,
                    planId = null,
                    planRevision = null,
                    contextInvalidated = false,
                )
            }
            val defaultRec = candidate.defaultRecovery
            mutableState.update { st ->
                st.copy(
                    recoveryMode = false,
                    recoveryManuallyEdited = false,
                    recoveryReviewReasons = emptyList(),
                    singlesRemovalUndo = null,
                    selectedCandidateId = candidate.id,
                    evaluation = candidate.evaluation ?: st.evaluation,
                    solvedRecovery = defaultRec,
                    recoveryBody = defaultRec?.let { rec ->
                        PlanBody(
                            elements = rec.proposedElements,
                            ruleSet = candidate.body.ruleSet ?: st.draft.ruleSet ?: profile.ruleSet,
                            completedPrefix = rec.completedPrefix,
                            sourcePlanId = null,
                            failureDescription = rec.instruction.ifBlank { rec.scenario?.description.orEmpty() },
                            selection = optionalSelection(),
                            ruleProfileId = profile.id,
                            secondHalfStartIndex = rec.secondHalfStartIndex ?: split,
                            recoveryBaseline = rec.recordBaseline(),
                        )
                    },
                    recoveryFrozenCount = defaultRec?.completedPrefix?.size ?: 0,
                    recoveryDescription = defaultRec?.instruction.orEmpty(),
                    recoveryEvaluation = defaultRec?.evaluation,
                    recoverySaved = null,
                )
            }
            if (candidate.evaluation == null) {
                evaluate(false)
            }
        }
    }

    fun dismissRecoveryMerge() { pendingRecoveryMerge.value = null }

    internal fun previewRecoveryUpdate() = operation("正在核对预案与最新主编排") {
        pendingRecoveryMerge.value = null
        val client = requireApi()
        val snapshot = state.value
        val manual = snapshot.recoveryBody ?: error("请先打开要核对的预案。")
        val key = manual.recoveryMergeBase ?: error("该预案未记录原始求解，请保留旧案并新建方案。")
        val base = manual.generatedRecoveryBody() ?: error("找不到原始求解。")
        val sourceId = manual.sourcePlanId ?: error("预案未关联已保存主编排。")
        check(snapshot.draft.planId == sourceId) { "请先打开该预案关联的主编排。" }
        val version = localEditVersion
        val source = client.get<PlanView>("/api/v1/plans/$sourceId")
        check(source.kind == "MAIN" && !source.contextInvalidated) { "主编排或关联资料需要先核对。" }
        check(source.revision == snapshot.draft.planRevision && source.body.elements == snapshot.draft.elements &&
            (source.body.ruleProfileId == null || source.body.ruleProfileId == snapshot.draft.ruleProfileId) &&
            (source.body.secondHalfStartIndex == null || source.body.secondHalfStartIndex == snapshot.effectiveSplitIndex(false)) &&
            (source.body.ruleSet == null || source.body.ruleSet == (snapshot.draft.ruleSet ?: snapshot.activeRuleProfile.ruleSet))
        ) { "请先同步或保存主编排，再比较预案。" }
        check(source.revision > (manual.sourcePlanRevision ?: Long.MAX_VALUE)) { "没有更新的主编排版本需要合并。" }
        check(source.body.elements.any { it.id == key.failureElementId }) { "原失误动作已不存在，保留旧预案。" }

        val solved = client.post<SolvedRecovery>("/api/v1/scoring/solve-recovery", buildJsonObject {
            put("elements", json.encodeToJsonElement(source.body.elements))
            put("ruleProfileId", source.body.ruleProfileId ?: snapshot.draft.ruleProfileId)
            source.body.ruleSet?.let { put("ruleSet", it) }
            source.body.secondHalfStartIndex?.let { put("secondHalfStartIndex", it) }
            source.body.selection?.let { put("selection", json.encodeToJsonElement(it)) }
            put("failureElementId", key.failureElementId)
            put("failureMode", key.failureMode)
            if (manual.recoveryBaseline?.avoidAddedLoad == true) put("avoidAddedLoad", true)
            if (key.failureMode != "MISSED_COMBO") {
                manual.completedPrefix.lastOrNull()?.jumps?.singleOrNull()?.let { put("customActualJumps", it) }
            }
        })
        check(solved.avoidAddedLoad == (manual.recoveryBaseline?.avoidAddedLoad == true)) { "当前服务未确认体力限制，保留旧预案。" }
        check(api === client && version == localEditVersion && state.value.recoveryBody == manual) {
            "方案在核对期间有修改，请重新预览。"
        }
        var refreshed = manual.copy(
            elements = solved.proposedElements,
            completedPrefix = solved.completedPrefix,
            sourcePlanRevision = source.revision,
            ruleProfileId = source.body.ruleProfileId ?: snapshot.draft.ruleProfileId,
            ruleSet = source.body.ruleSet,
            selection = source.body.selection,
            secondHalfStartIndex = solved.secondHalfStartIndex ?: source.body.secondHalfStartIndex,
            recoveryBaseline = solved.recordBaseline(),
            recoveryMergeBase = null,
        )
        refreshed = refreshed.copy(recoveryMergeBase = refreshed.captureRecoveryMergeBase(solved, key.failureMode))
        val result = previewRecoveryMerge(base, manual, refreshed,
            solved.scenario?.elementId == key.failureElementId && refreshed.recoveryMergeBase != null &&
                key.failurePlannedKey != null && solved.scenario?.plannedElementKey == key.failurePlannedKey)
        // A conflict-free field merge is not necessarily a legal program as a whole.
        val proposed = refreshed.copy(elements = result.elements, secondHalfStartIndex = result.secondHalfStartIndex)
        val profile = snapshot.profileForBody(proposed)
        val trial = if (result.canApply) {
            client.post<RecoveryEvaluation>("/api/v1/scoring/recovery", evaluationPayload(proposed, profile, recovery = true))
        } else null
        val beforeTrial = if (trial?.verifiedMergeBv(manual.completedPrefix.size) != null) {
            if (manual.elements == proposed.elements && manual.secondHalfStartIndex == proposed.secondHalfStartIndex) trial
            else try {
                client.post<RecoveryEvaluation>("/api/v1/scoring/recovery", evaluationPayload(manual, profile, recovery = true))
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // A failed reference trial must not present a delta or block a verified new draft.
                null
            }
        } else null
        check(api === client && version == localEditVersion && state.value.recoveryBody == manual &&
            state.value.recoverySaved == snapshot.recoverySaved && state.value.draft.planId == sourceId) {
            "方案在核对期间有修改，请重新预览。"
        }
        pendingRecoveryMerge.value = PendingRecoveryMerge(version, manual, snapshot.recoverySaved, source, refreshed, result, trial, beforeTrial)
    }

    internal fun applyRecoveryUpdate() = operation("正在确认预案来源") {
        val ticket = pendingRecoveryMerge.value ?: return@operation
        val client = requireApi()
        check(ticket.canApply) { "存在待核对的改动，旧预案未被修改。" }
        val sourceId = ticket.source.id
        val latestSource = client.get<PlanView>("/api/v1/plans/$sourceId")
        val prior = ticket.originalSaved
        val latestPrior = prior?.let { client.get<PlanView>("/api/v1/plans/${it.id}") }
        val st = state.value
        if (api !== client || pendingRecoveryMerge.value != ticket || localEditVersion != ticket.editVersion ||
            st.recoveryBody != ticket.original || st.recoverySaved != prior || st.draft.planId != sourceId ||
            latestSource.revision != ticket.source.revision || latestSource.contextInvalidated ||
            (prior != null && (latestPrior?.revision != prior.revision || latestPrior?.contextInvalidated != false))
        ) {
            pendingRecoveryMerge.value = null
            error("主编排或原预案已变更，请重新预览。")
        }
        val merged = ticket.refreshed.copy(
            elements = ticket.result.elements, secondHalfStartIndex = ticket.result.secondHalfStartIndex,
        )
        localEditVersion++
        pendingRecoveryMerge.value = null
        mutableState.update {
            it.copy(
                recoveryBody = merged, recoverySaved = null, solvedRecovery = null,
                recoveryManuallyEdited = true, recoveryEvaluation = null,
                recoveryReviewReasons = emptyList(), notice = "已生成待保存的新预案，原预案保留。",
            )
        }
        checkpoint(newScenario = true)
        evaluate(true)
    }

    fun solveRecovery(failureElementId: String? = null, failureMode: String = "MISSED_COMBO", continuation: Boolean = false, actual: String? = null, avoidAddedLoad: Boolean = false) =
        operation("正在求解补救预案") {
            val client = requireApi()
            val snapshot = state.value
            val review = snapshot.pendingVideoReview
            val reviewVersion = videoReviewVersion
            if (review != null) mutableState.update { it.copy(pendingVideoReview = null) }
            try {
                solveRecoveryInternal(client, failureElementId, failureMode, review?.let { ReviewRef(it.id, it.revision) }, continuation, actual, avoidAddedLoad)
            } catch (e: Exception) {
                if (e !is CancellationException && review != null && api === client && reviewVersion == videoReviewVersion) {
                    mutableState.update {
                        if (it.draft == snapshot.draft && it.pendingVideoReview == null) it.copy(pendingVideoReview = review) else it
                    }
                }
                throw e
            }
        }

    private suspend fun solveRecoveryInternal(
        client: CoachApi,
        failureElementId: String?,
        failureMode: String,
        videoReview: ReviewRef? = null,
        continuation: Boolean = false,
        actual: String? = null,
        avoidAddedLoad: Boolean = false,
    ) {
        val snapshot = state.value
        val draft = snapshot.draft
        val previous = if (continuation) requireNotNull(snapshot.recoveryBody) { "请先建立失误预案。" } else null
        val source = previous?.elements ?: draft.elements
        if (source.isEmpty()) error("请先建立主编排后再生成失误预案。")
        val frozen = previous?.completedPrefix.orEmpty()
        if (previous != null) {
            check(source.take(frozen.size) == frozen) { "已完成动作与预案不一致。" }
            check(source.drop(frozen.size).any { it.id == failureElementId }) { "请选择尚未完成的跳跃。" }
        }
        val reported = actual?.let { checkNotNull(explicitFailureSingle(it)) { "请填写实际单跳代码。" } }
        if (failureMode in setOf("POPPED_TO_SINGLE", "FALL_NO_COMBO")) check(reported != null) { "请明确记录实际单跳。" }
        val targetIndex = source.indexOfFirst { it.id == failureElementId }
        if (reported != null) check(targetIndex >= frozen.size) { "请选择尚未完成的失误动作。" }
        val version = localEditVersion
        val profile = previous?.let(snapshot::profileForBody) ?: snapshot.activeRuleProfile
        val split = snapshot.effectiveSplitIndex(continuation)
        val sel = if (previous != null) previous.selection else optionalSelection()
        val rules = if (previous != null) previous.ruleSet ?: profile.ruleSet else draft.ruleSet ?: profile.ruleSet
        try {
            val payload = buildJsonObject {
                put("elements", json.encodeToJsonElement(source))
                put("ruleProfileId", profile.id)
                rules?.let { put("ruleSet", it) }
                put("secondHalfStartIndex", split)
                put("selection", sel?.let { json.encodeToJsonElement(it) } ?: JsonNull)
                put("failureElementId", failureElementId?.let(::JsonPrimitive) ?: JsonNull)
                put("failureMode", failureMode)
                if (avoidAddedLoad) put("avoidAddedLoad", true)
                reported?.let { put("customActualJumps", it) }
            }
            val solved = client.post<SolvedRecovery>("/api/v1/scoring/solve-recovery", payload)
            check(version == localEditVersion) { "编排已在求解期间修改，请基于当前编排重新求解。" }
            check(solved.avoidAddedLoad == avoidAddedLoad) { "当前服务未确认体力限制，请更新服务后再计算。" }
            val scenario = checkNotNull(solved.scenario) {
                solved.instruction.ifBlank { "无法自动确定失误情景，请手动选择动作。" }
            }
            if (reported != null) {
                check(scenario.elementId == failureElementId &&
                    solved.completedPrefix == source.take(targetIndex) + source[targetIndex].copy(type = "SINGLE", jumps = listOf(reported)) &&
                    solved.proposedElements.take(solved.completedPrefix.size) == solved.completedPrefix) {
                    "求解结果与实际记录不一致，请重新求解。"
                }
            }
            if (previous != null) {
                check(solved.completedPrefix.size > frozen.size &&
                    solved.completedPrefix.take(frozen.size) == frozen &&
                    solved.proposedElements.take(solved.completedPrefix.size) == solved.completedPrefix) {
                    "求解结果未保留已完成动作，请重试。"
                }
            }
            val recBody = PlanBody(
                elements = solved.proposedElements,
                ruleSet = rules,
                completedPrefix = solved.completedPrefix,
                sourcePlanId = previous?.sourcePlanId ?: draft.planId,
                sourcePlanRevision = previous?.sourcePlanRevision ?: draft.planRevision,
                notes = listOfNotNull(previous?.notes?.takeIf { it.isNotBlank() },
                    previous?.failureDescription?.takeIf { it.isNotBlank() },
                    scenario.description.takeIf { it.isNotBlank() }).distinct().joinToString("；"),
                videoReview = videoReview ?: previous?.videoReview,
                failureDescription = solved.instruction.ifBlank { scenario.description },
                selection = sel,
                ruleProfileId = profile.id,
                secondHalfStartIndex = solved.secondHalfStartIndex ?: split,
                recoveryBaseline = solved.recordBaseline(continuation),
            )
            val recordedBase = if (continuation) null else recBody.captureRecoveryMergeBase(solved, failureMode)
            localEditVersion++
            mutableState.update {
                it.copy(
                    recoveryMode = true,
                    recoveryFailureMode = failureMode,
                    solvedRecovery = solved,
                    recoveryBody = recBody.copy(recoveryMergeBase = recordedBase),
                    recoveryManuallyEdited = continuation || videoReview != null,
                    recoveryReviewReasons = if (continuation) snapshot.recoveryReviewReasons else emptyList(),
                    recoveryFrozenCount = solved.completedPrefix.size,
                    recoveryDescription = solved.instruction.ifBlank { scenario.description },
                    recoveryEvaluation = solved.evaluation,
                    recoverySaved = null,
                )
            }
            checkpoint(newScenario = true)
            if (solved.evaluation == null) evaluate(true)
        } catch (e: ApiException) {
            if (!client.isRecoverySolverMissing(e)) throw e
            check(!avoidAddedLoad) { "当前服务不支持体力限制求解，请更新服务。" }
            check(!continuation) { "当前服务不支持连续失误求解，请使用自定义失误记录。" }
            check(failureMode == "MISSED_COMBO") { "当前服务仅支持默认连跳漏接情景，请用自定义失误记录所选情景。" }
            defaultRecoveryLegacy(client, draft, sel, split, videoReview, failureElementId, version)
        }
    }

    private suspend fun defaultRecoveryLegacy(
        client: CoachApi,
        draft: LocalDraft,
        sel: Selection?,
        split: Int,
        videoReview: ReviewRef?,
        failureElementId: String?,
        version: Long,
    ) {
        val scenario = client.post<FailureScenario>("/api/v1/scoring/default-failure", buildJsonObject {
            put("elements", json.encodeToJsonElement(draft.elements))
            put("ruleProfileId", draft.ruleProfileId)
            put("ruleSet", draft.ruleSet ?: JsonNull)
            put("selection", sel?.let { json.encodeToJsonElement(it) } ?: JsonNull)
        })
        check(failureElementId == null || failureElementId == scenario.elementId) {
            "当前服务的默认情景与所选跳跃不同，请用自定义失误记录该跳跃。"
        }
        check(version == localEditVersion) { "编排已在求解期间修改，请基于当前编排重新求解。" }
        localEditVersion++
        val recovery = PlanBody(
            elements = scenario.completedPrefix + scenario.unchangedSuffix,
            ruleSet = draft.ruleSet,
            completedPrefix = scenario.completedPrefix,
            sourcePlanId = draft.planId,
            sourcePlanRevision = draft.planRevision,
            videoReview = videoReview,
            failureDescription = scenario.description,
            selection = sel,
            ruleProfileId = draft.ruleProfileId,
            secondHalfStartIndex = split,
        )
        mutableState.update {
            it.copy(
                recoveryMode = true,
                recoveryBody = recovery,
                recoveryManuallyEdited = videoReview != null,
                recoveryReviewReasons = emptyList(),
                solvedRecovery = null,
                recoveryFrozenCount = scenario.completedPrefix.size,
                recoveryDescription = scenario.description,
                recoverySaved = null,
                recoveryEvaluation = null,
            )
        }
        checkpoint(newScenario = true)
        evaluate(true)
    }

    fun createRecovery(index: Int, actual: String, description: String, continuation: Boolean = false) {
        val snapshot = state.value
        val draft = snapshot.draft
        val previous = if (continuation) snapshot.recoveryBody ?: return else null
        val source = previous?.elements ?: draft.elements
        val frozen = previous?.completedPrefix.orEmpty()
        if (index !in source.indices || index < frozen.size || source.take(frozen.size) != frozen) return
        val rawParts = actual.split('+').map(String::trim).filter(String::isNotBlank)
        val explicitSeq = rawParts.lastOrNull()?.equals("SEQ", ignoreCase = true) == true
        val codes = if (explicitSeq) rawParts.dropLast(1) else rawParts
        val performed = source[index].copy(
            jumps = codes,
            type = if (explicitSeq) "SEQUENCE" else LocalSkatingReference.elementTypeForJumps(codes),
        )
        val elements = source.take(index) + performed + source.drop(index + 1)
        localEditVersion++
        val reference = state.value.pendingVideoReview?.let { ReviewRef(it.id, it.revision) } ?: previous?.videoReview
        val split = state.value.effectiveSplitIndex(continuation)
        mutableState.update {
            it.copy(
                recoveryMode = true,
                recoveryManuallyEdited = true,
                recoveryReviewReasons = if (continuation) snapshot.recoveryReviewReasons else emptyList(),
                recoveryBody = PlanBody(
                    elements = elements,
                    ruleSet = if (previous != null) previous.ruleSet else draft.ruleSet ?: it.activeRuleProfile.ruleSet,
                    notes = listOfNotNull(previous?.notes?.takeIf { it.isNotBlank() },
                        previous?.failureDescription?.takeIf { it.isNotBlank() }, description).distinct().joinToString("；"),
                    completedPrefix = elements.take(index + 1),
                    sourcePlanId = previous?.sourcePlanId ?: draft.planId,
                    sourcePlanRevision = previous?.sourcePlanRevision ?: draft.planRevision,
                    failureDescription = description,
                    selection = if (previous != null) previous.selection else optionalSelection(),
                    videoReview = reference,
                    ruleProfileId = previous?.ruleProfileId ?: draft.ruleProfileId,
                    secondHalfStartIndex = split,
                ),
                recoveryFrozenCount = index + 1,
                recoveryDescription = description,
                recoverySaved = null,
                recoveryEvaluation = null,
                solvedRecovery = null,
                pendingVideoReview = null,
            )
        }
        checkpoint(newScenario = true)
        evaluate(true)
    }

    fun updateRecoveryElement(id: String, jumps: String, time: String) {
        val body = state.value.recoveryBody ?: return
        if (body.elements.indexOfFirst { it.id == id } < state.value.recoveryFrozenCount) return
        val rawParts = jumps.split('+').map(String::trim).filter(String::isNotBlank)
        val explicitSeq = rawParts.lastOrNull()?.equals("SEQ", ignoreCase = true) == true
        val codes = if (explicitSeq) rawParts.dropLast(1) else rawParts
        editRecovery { elements ->
            elements.map { row ->
                if (row.id == id) {
                    row.copy(
                        jumps = codes,
                        type = if (explicitSeq) "SEQUENCE" else LocalSkatingReference.elementTypeForJumps(codes, row.type),
                        plannedStartSeconds = parsePlanTime(time),
                    )
                } else row
            }
        }
    }

    fun addRecoveryElement(initialJumps: List<String> = emptyList()) {
        val el = PlanElement(
            id = UUID.randomUUID().toString(),
            type = LocalSkatingReference.elementTypeForJumps(initialJumps),
            jumps = initialJumps,
        )
        editRecovery { it + el }
    }

    fun removeRecoveryElement(index: Int) {
        if (index < state.value.recoveryFrozenCount) return
        editRecovery { it.filterIndexed { position, _ -> position != index } }
    }

    fun moveRecoveryElement(from: Int, to: Int) {
        val body = state.value.recoveryBody ?: return
        val frozen = state.value.recoveryFrozenCount
        if (from < frozen || to < frozen || from !in body.elements.indices || to !in body.elements.indices) return
        editRecovery { elements -> elements.toMutableList().apply { add(to, removeAt(from)) } }
    }

    private fun editRecovery(
        split: Int? = state.value.recoveryBody?.secondHalfStartIndex,
        transform: (List<PlanElement>) -> List<PlanElement>,
    ) {
        val current = state.value
        val body = current.recoveryBody ?: return
        val next = current.withRecoveryLayout(transform(body.elements), split)
        if (next === current) return
        localEditVersion++
        mutableState.value = next
        checkpoint()
    }

    fun addMemory(statement: String, confirmed: () -> Unit) = operation("正在保存档案") {
        val client = requireApi()
        val saved = submitWrite("/api/v1/memory", statement) { id ->
            client.post<MemoryItem>("/api/v1/memory", buildJsonObject {
                put("statement", statement)
                put("scopeType", "global")
                put("requestId", id)
            })
        }
        mutableState.update { it.copy(memories = listOf(saved) + it.memories.filterNot { item -> item.id == saved.id }) }
        confirmed()
        refreshAfterWrite(client, "已记入个人档案")
    }

    fun correctMemory(item: MemoryItem, statement: String, confirmed: () -> Unit) = operation("正在更新档案") {
        val client = requireApi()
        val saved = client.patch<MemoryItem>("/api/v1/memory/${item.id}", buildJsonObject {
            put("statement", statement)
            put("expectedRevision", item.revision)
        })
        mutableState.update { it.copy(memories = it.memories.map { item -> if (item.id == saved.id) saved else item }) }
        confirmed()
        refreshAfterWrite(client, "档案记录已更新")
    }

    fun forgetMemory(item: MemoryItem) = operation("正在移除记录") {
        val client = requireApi()
        client.delete("/api/v1/memory/${item.id}?expectedRevision=${item.revision}")
        mutableState.update { it.copy(memories = it.memories.filterNot { row -> row.id == item.id }, memorySource = null) }
        refreshAfterWrite(client, "已停止使用这条记录")
    }

    fun readMemorySource(id: String) = operation("正在读取来源") {
        val source = requireApi().get<MemorySource>("/api/v1/memory/$id/source")
        mutableState.update { it.copy(memorySource = source) }
    }

    fun addKnowledge(title: String, text: String, confirmed: () -> Unit) = operation("正在保存资料") {
        val client = requireApi()
        val competition = state.value.draft.competition
        val saved = submitWrite("/api/v1/knowledge/text", title.ifBlank { "我的资料" }, text, competition) { id ->
            client.post<KnowledgeItem>("/api/v1/knowledge/text", buildJsonObject {
                put("title", title.ifBlank { "我的资料" })
                put("text", text)
                put("competitionKey", competition)
                put("requestId", id)
            })
        }
        clearKnowledgeSearch()
        mutableState.update { it.copy(knowledge = listOf(saved) + it.knowledge.filterNot { row -> row.id == saved.id }) }
        confirmed()
        refreshAfterWrite(client, "资料已提交处理")
    }

    fun uploadKnowledge(uri: Uri) = operation("正在上传资料") {
        val resolver = getApplication<Application>().contentResolver
        val fileName = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: "资料"
        val mimeType = resolver.getType(uri) ?: "application/octet-stream"
        val body = object : RequestBody() {
            override fun contentType() = mimeType.toMediaTypeOrNull()
            override fun writeTo(sink: BufferedSink) {
                resolver.openInputStream(uri)?.use { input -> sink.writeAll(input.source()) }
                    ?: error("无法读取所选文件，请重新选择。")
            }
        }
        val client = requireApi()
        val competition = state.value.draft.competition
        val contentHash = withContext(Dispatchers.IO) {
            val digest = MessageDigest.getInstance("SHA-256")
            resolver.openInputStream(uri)?.use { stream ->
                val buffer = ByteArray(16384)
                var count = stream.read(buffer)
                while (count >= 0) {
                    digest.update(buffer, 0, count)
                    count = stream.read(buffer)
                }
            } ?: error("无法读取所选文件，请重新选择。")
            digest.digest().joinToString("") { "%02x".format(it) }
        }
        val saved = submitWrite("/api/v1/knowledge/upload", uri.toString(), contentHash, fileName, mimeType, competition) { id ->
            client.upload(fileName, fileName, mimeType, body, competition, id)
        }
        clearKnowledgeSearch()
        mutableState.update { it.copy(knowledge = listOf(saved) + it.knowledge.filterNot { row -> row.id == saved.id }) }
        refreshAfterWrite(client, "资料已上传")
    }

    fun readKnowledge(id: String) = operation("正在读取原文") {
        val detail = requireApi().get<KnowledgeDetail>("/api/v1/knowledge/$id")
        mutableState.update { it.copy(knowledgeDetail = detail) }
    }

    fun deleteKnowledge(id: String) = operation("正在撤回资料") {
        val client = requireApi()
        client.delete("/api/v1/knowledge/$id")
        clearKnowledgeSearch()
        mutableState.update {
            it.copy(knowledge = it.knowledge.filterNot { row -> row.id == id }, knowledgeDetail = null, searchResult = null)
        }
        refreshAfterWrite(client, "资料已撤回")
    }

    fun searchKnowledge(query: String) = operation("正在搜索资料") {
        clearKnowledgeSearch()
        val generation = knowledgeSearchGeneration
        val scope = state.value.draft.competition
        val client = requireApi()
        val result = client.get<SearchResult>(
            "/api/v1/knowledge/search?q=${Uri.encode(query)}&competitionKey=${Uri.encode(scope)}"
        )
        if (generation == knowledgeSearchGeneration && api === client && state.value.draft.competition == scope &&
            state.value.destination == Destination.KNOWLEDGE) {
            mutableState.update { it.copy(searchResult = result, searchScope = scope, submittedSearchQuery = query) }
        }
    }

    private fun requireApi(): CoachApi = api ?: error("请先连接服务；当前输入已保存在本地草稿中。")

    private suspend fun <T> submitWrite(path: String, vararg fields: String, send: suspend (String) -> T): T =
        writes.submit("$draftStorageKey.write.${requestFingerprint(path, *fields)}", send)

    private suspend fun refreshAfterWrite(client: CoachApi, confirmed: String) {
        mutableState.update { it.copy(notice = confirmed) }
        val outcome = confirmationAfterRefresh(confirmed) { refreshAll(client) }
        if (outcome != confirmed) mutableState.update { it.copy(notice = outcome) }
    }

    private fun operation(label: String, block: suspend () -> Unit) {
        if (state.value.busy != null) return
        mutableState.update { it.copy(busy = label, error = null) }
        viewModelScope.launch {
            try {
                block()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (e is ApiException && e.code == "STALE_VERSION") {
                    runCatching { requireApi().get<List<PlanView>>("/api/v1/plans") }
                        .onSuccess { plans -> mutableState.update { it.copy(plans = plans) } }
                }
                mutableState.update { it.copy(error = e.message ?: "操作未完成，请重试。") }
            } finally {
                mutableState.update { it.copy(busy = null) }
            }
        }
    }
}
