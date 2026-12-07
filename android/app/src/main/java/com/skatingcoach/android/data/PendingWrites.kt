package com.skatingcoach.android.data

import java.security.MessageDigest
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

internal fun requestFingerprint(vararg fields: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (field in fields) {
        val bytes = field.toByteArray(Charsets.UTF_8)
        digest.update(bytes.size.toString().toByteArray(Charsets.US_ASCII))
        digest.update(':'.code.toByte())
        digest.update(bytes)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

internal fun ApiException.definitivelyRejected() = status in 400..499 && status !in setOf(401, 403, 408, 425, 429)

private fun canonicalJson(value: JsonElement): JsonElement = when (value) {
    is JsonObject -> JsonObject(value.toSortedMap().mapValues { canonicalJson(it.value) })
    is JsonArray -> JsonArray(value.map(::canonicalJson))
    is JsonPrimitive -> if (value.isString) value else value.content.toBigDecimalOrNull()?.let {
        JsonPrimitive(it.stripTrailingZeros())
    } ?: value
}

internal fun draftFingerprint(draft: LocalDraft): String {
    val ordered = draft.copy(
        selectedSingles = draft.selectedSingles.toSortedSet(),
        selectedCombinations = draft.selectedCombinations.toSortedSet(),
        selectedSequences = draft.selectedSequences.toSortedSet(),
        globallyExcludedJumps = draft.globallyExcludedJumps.toSortedSet(),
        excludedDefaults = draft.excludedDefaults.toSortedSet(),
        excludedCombinationDefaults = draft.excludedCombinationDefaults.toSortedSet(),
    )
    return requestFingerprint(canonicalJson(Json.encodeToJsonElement(ordered)).toString())
}

internal class PendingWrites(
    private val load: (String) -> String?,
    private val store: (String, String?) -> Unit,
) {
    suspend fun <T> submit(key: String, send: suspend (String) -> T): T {
        val id = load(key) ?: UUID.randomUUID().toString().also { store(key, it) }
        try {
            val received = send(id)
            store(key, null)
            return received
        } catch (e: ApiException) {
            if (e.definitivelyRejected()) store(key, null)
            throw e
        } catch (e: IOException) {
            throw IOException("尚未收到服务器的写入确认。请使用相同内容重试。", e)
        }
    }
}

internal suspend fun confirmationAfterRefresh(confirmed: String, refresh: suspend () -> Unit): String =
    try {
        refresh()
        confirmed
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        "$confirmed。列表刷新失败，可稍后刷新查看。"
    }

@Serializable
internal data class PendingRecommendation(
    val draftFingerprint: String,
    val sessionId: String,
    val requestId: String = UUID.randomUUID().toString(),
    val runId: String? = null,
)

internal val RecommendationRun.inProgress get() = status in setOf("PENDING", "QUEUED", "RUNNING")

internal suspend fun pollRecommendation(
    initial: RecommendationRun,
    isCurrent: () -> Boolean,
    next: suspend (String) -> RecommendationRun,
    progress: (RecommendationRun) -> Unit,
    maxPolls: Int = 150,
): RecommendationRun? {
    var run = initial
    repeat(maxPolls) {
        if (!isCurrent()) return null
        if (!run.inProgress) return run
        run = next(run.id)
        if (!isCurrent()) return null
        progress(run)
    }
    return run.takeIf { isCurrent() }
}
