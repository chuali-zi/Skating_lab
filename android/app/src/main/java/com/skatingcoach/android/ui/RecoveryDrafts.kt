package com.skatingcoach.android.ui

import com.skatingcoach.android.data.ActorIdentity
import com.skatingcoach.android.data.LocalDraft
import com.skatingcoach.android.data.PlanBody
import com.skatingcoach.android.data.PlanView
import com.skatingcoach.android.data.requestFingerprint
import kotlinx.serialization.Serializable
import java.util.UUID

internal const val GUEST_DRAFT = "draft.unassigned"

// An opaque local session pointer survives process death. No credential is persisted.
internal fun accountDraftKey(base: String, identity: ActorIdentity): String {
    require(identity.actorId.isNotBlank() && identity.athleteId.isNotBlank())
    return "draft.v2." + requestFingerprint(base.trim().trimEnd('/'), identity.actorId, identity.athleteId)
}

internal fun activeDraftKey(pointer: String?): String =
    pointer?.takeIf { it.matches(Regex("draft\\.v2\\.[a-f0-9]{64}")) } ?: GUEST_DRAFT

internal fun LocalDraft.sourceKey() = planId?.let { "saved.$it" } ?: "local.$localSourceId"

internal fun recoveryKey(owner: String, draft: LocalDraft) =
    "$owner.recoveries.v1." + requestFingerprint(draft.sourceKey())

/** The solver's original baseline is part of body. Live evaluations, sessions and prompts are not a cache. */
@Serializable
data class RecoveryDraft(
    val id: String,
    val body: PlanBody,
    val saved: PlanView?,
    val manual: Boolean,
    val description: String,
    val reviewReasons: List<String>,
    val failureMode: String,
) {
    internal fun belongsTo(source: LocalDraft): Boolean =
        body.sourcePlanId == source.planId &&
            body.elements.take(body.completedPrefix.size) == body.completedPrefix &&
            (saved == null || (saved.kind == "RECOVERY" && saved.body.sourcePlanId == source.planId &&
                saved.body.completedPrefix == body.completedPrefix))

    internal fun bindTo(savedMain: PlanView): RecoveryDraft {
        require(savedMain.kind == "MAIN" && saved == null && body.sourcePlanId == null)
        return copy(body = body.copy(sourcePlanId = savedMain.id, sourcePlanRevision = savedMain.revision))
    }

    internal fun afterSave(ack: PlanView): RecoveryDraft = copy(saved = ack, body = body.copy(
        sourcePlanId = ack.body.sourcePlanId, sourcePlanRevision = ack.body.sourcePlanRevision,
        recoveryBaseline = ack.body.recoveryBaseline, recoveryMergeBase = ack.body.recoveryMergeBase,
    ))
}

internal fun CoachUiState.checkpointRecovery(newScenario: Boolean = false): CoachUiState {
    val body = recoveryBody ?: return this
    val id = if (newScenario) null else recoveryDraftId ?: recoverySaved?.id
    val entry = RecoveryDraft(id ?: UUID.randomUUID().toString(), body, recoverySaved, recoveryManuallyEdited,
        recoveryDescription, recoveryReviewReasons, recoveryFailureMode)
    require(entry.belongsTo(draft)) { "预案来源或已完成动作不一致，已保留本机原稿。" }
    return copy(recoveryDraftId = entry.id, localRecoveries = listOf(entry) + localRecoveries.filterNot { it.id == entry.id })
}

internal fun CoachUiState.restoreRecovery(entry: RecoveryDraft): CoachUiState {
    require(entry.belongsTo(draft) && entry in localRecoveries)
    return copy(
        destination = Destination.PLAN, recoveryMode = true, recoveryDraftId = entry.id,
        recoveryBody = entry.body, recoverySaved = entry.saved, recoveryManuallyEdited = entry.manual,
        recoveryFrozenCount = entry.body.completedPrefix.size, recoveryDescription = entry.description,
        recoveryFailureMode = entry.failureMode, recoveryReviewReasons = entry.reviewReasons,
        solvedRecovery = null, recoveryEvaluation = null, evaluatingRecovery = false,
    )
}

internal fun CoachUiState.clearRecovery() = copy(
    recoveryMode = false, recoveryDraftId = null, recoveryBody = null, recoverySaved = null,
    recoveryManuallyEdited = false, recoveryFrozenCount = 0, recoveryDescription = "",
    recoveryFailureMode = "MISSED_COMBO", recoveryReviewReasons = emptyList(), solvedRecovery = null,
    recoveryEvaluation = null, evaluatingRecovery = false,
)

// Only remove the exact submitted checkpoint. If a newer edit arrived while waiting for the
// server, keep it and advance just its write target, including the first POST -> PATCH transition.
internal fun List<RecoveryDraft>.acknowledgeRecovery(submitted: CoachUiState, saved: PlanView): List<RecoveryDraft> {
    val id = submitted.recoveryDraftId ?: submitted.recoverySaved?.id ?: return this
    val sent = submitted.localRecoveries.find { it.id == id }
    return mapNotNull { entry ->
        when {
            entry.id != id -> entry
            entry == sent -> null
            entry.saved?.revision == submitted.recoverySaved?.revision -> entry.afterSave(saved)
            else -> entry
        }
    }
}

internal fun CoachUiState.recoveryConflict(): String? {
    if (!connected || recoveryBody == null) return null
    if (draft.contextInvalidated) return "主编排的资料已撤回，请先核对主编排。"
    recoverySaved?.let { target ->
        val remote = plans.firstOrNull { it.kind == "RECOVERY" && it.id == target.id }
        if (remote == null || remote.revision != target.revision || remote.contextInvalidated) {
            return "原预案有更新或不可用。本机修改保留，可另存新预案。"
        }
    }
    if (draft.planId == null) return "请先保存主编排，再保存关联的失误预案。"
    return recoverySourceWarning()
}


// The fall/pop picker records a single actual jump; never infer it from the planned action.
internal fun explicitFailureSingle(raw: String): String? {
    val code = raw.trim()
    return (1..4).asSequence().flatMap { turns ->
        listOf("T", "S", "Lo", "F", "Lz", "A").asSequence().map { "$turns$it" }
    }.firstOrNull { it.equals(code, ignoreCase = true) }
}
