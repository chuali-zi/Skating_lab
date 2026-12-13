package com.skatingcoach.android.ui

import com.skatingcoach.android.data.PlanElement
import com.skatingcoach.android.data.PlanBody
import com.skatingcoach.android.data.SolvedRecovery
import kotlinx.serialization.json.*
import kotlin.math.round

/** A reading aid. Only the evaluation endpoint awards a bonus. */
internal data class HalfMark(val seconds: Double, val inclusive: Boolean) {
    fun phase(time: Double): String =
        if (time > seconds || inclusive && time == seconds) "后半" else "前半"
}

internal fun halfMark(snapshot: JsonElement?): HalfMark? {
    val rule = (snapshot as? JsonObject)?.get("bonus") as? JsonObject ?: return null
    if ((rule["enabled"] as? JsonPrimitive)?.booleanOrNull != true) return null
    val seconds = (rule["startsAtSeconds"] as? JsonPrimitive)?.doubleOrNull
        ?.takeIf { it.isFinite() && it >= 0 } ?: return null
    return HalfMark(seconds, (rule["includeBoundary"] as? JsonPrimitive)?.booleanOrNull ?: return null)
}

internal data class ClockWindow(val first: Double, val last: Double, val current: Double?) {
    val start get() = current?.coerceIn(first, last) ?: first + (last - first) / 2
    fun constrain(seconds: Double) = seconds.coerceIn(first, last)
    fun drag(seconds: Double): Double {
        // Preserve fractional neighbours and an exact hand-entered time on a round trip.
        if (seconds <= first || seconds >= last) return constrain(seconds)
        if (current != null && kotlin.math.abs(seconds - current) < .5) return current
        return constrain(round(seconds))
    }
}

internal data class JumpClock(
    val owner: String, val source: String, val revision: Long?, val recovery: Boolean,
    val recoveryId: String?, val recoveryRevision: Long?, val frozen: Int,
    val rows: List<PlanElement>, val half: HalfMark?,
) {
    // The right edge is a viewport, never an inferred regulation or program length.
    val scale = maxOf(half?.seconds?.times(2)?.takeIf { it.isFinite() && it > 0 } ?: 240.0,
        rows.mapNotNull { it.plannedStartSeconds }.maxOrNull() ?: 0.0)

    fun window(index: Int): ClockWindow? {
        if (index !in rows.indices || index < frozen) return null
        val row = rows[index]
        if (row.id.isBlank() || rows.count { it.id == row.id } != 1) return null
        val before = rows.take(index).mapNotNull { it.plannedStartSeconds }.maxOrNull() ?: 0.0
        val after = rows.drop(index + 1).mapNotNull { it.plannedStartSeconds }.minOrNull() ?: scale
        if (!before.isFinite() || !after.isFinite() || before < 0 || after < before) return null
        return ClockWindow(before, after, row.plannedStartSeconds)
    }

    fun changed(index: Int, seconds: Double): List<PlanElement>? {
        val range = window(index) ?: return null
        if (!seconds.isFinite() || seconds !in range.first..range.last || seconds == range.current) return null
        return rows.mapIndexed { i, el -> if (i == index) el.copy(plannedStartSeconds = seconds) else el }
    }
}

internal fun CoachUiState.jumpClock(): JumpClock {
    val body = recoveryBody.takeIf { recoveryMode }
    val profile = body?.let(::profileForBody) ?: activeRuleProfile
    val profileId = body?.ruleProfileId ?: draft.ruleProfileId
    val fallback = profile.ruleSet.takeIf { profileId == null || profile.id == profileId }
    val rules = if (recoveryMode) body?.ruleSet ?: fallback else draft.ruleSet ?: fallback
    return JumpClock(accountScope, draft.sourceKey(), draft.planRevision, recoveryMode,
        if (recoveryMode) recoveryDraftId ?: recoverySaved?.id else null,
        if (recoveryMode) recoverySaved?.revision else null,
        if (recoveryMode) maxOf(recoveryFrozenCount, body?.completedPrefix?.size ?: 0) else 0,
        if (recoveryMode) body?.elements.orEmpty() else draft.elements, halfMark(rules))
}

/** An undo is scoped to one local write, never a rollback of the account or server state. */
internal data class RecoveryClockUndo(
    val version: Long, val after: JumpClock, val written: RecoveryDraft, val previous: RecoveryDraft?,
    val draftId: String?, val body: PlanBody, val solved: SolvedRecovery?, val manual: Boolean, val description: String,
) {
    fun restore(state: CoachUiState, editVersion: Long): CoachUiState? {
        if (editVersion != version || state.jumpClock() != after || state.busy != null ||
            state.recoveryDraftId != written.id || state.recoveryBody != written.body ||
            written !in state.localRecoveries || state.recoverySaved != written.saved) return null
        val siblings = state.localRecoveries.filterNot { it.id == written.id }
        return state.copy(
            recoveryBody = body, solvedRecovery = solved, recoveryEvaluation = null,
            recoveryManuallyEdited = manual, recoveryDescription = description,
            recoveryDraftId = draftId, localRecoveries = listOfNotNull(previous) + siblings,
        )
    }
}
