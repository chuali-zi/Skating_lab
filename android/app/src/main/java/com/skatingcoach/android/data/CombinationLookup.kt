package com.skatingcoach.android.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

internal suspend fun lookupComboSuggestions(
    client: CoachApi?,
    singles: Set<String>,
    ruleProfileId: String,
    query: String,
): List<ComboSuggestion> {
    if (client != null) {
        delay(120)
        try {
            val payload = buildJsonObject {
                put("selectedSingles", client.json.encodeToJsonElement(singles.toList()))
                put("ruleProfileId", ruleProfileId)
                put("query", query)
            }
            return client.post<ComboSuggestEnvelope>("/api/v1/catalog/combinations/suggest", payload).items
        } catch (e: Exception) {
            if (e is CancellationException) throw e
        }
    }
    return LocalSkatingReference.fallbackSuggestCombos(singles, query, ruleProfileId)
}

internal suspend fun validateCombination(client: CoachApi?, input: String, profile: RuleProfile): ComboValidationResult {
    // The validation endpoint resolves a known profile ID. A private rule snapshot is only available locally.
    if (client != null && profile.segment != "CUSTOM") {
        delay(120)
        try {
            val payload = buildJsonObject {
                put("input", input)
                put("ruleProfileId", profile.id)
            }
            return client.post<ComboValidationResult>("/api/v1/catalog/combinations/validate", payload)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
        }
    }
    val result = LocalSkatingReference.fallbackValidateCombo(input, profile.id)
    return if (result.valid) result.copy(message = "本机格式检查通过 · 比赛规则待核验") else result
}
