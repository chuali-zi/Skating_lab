package com.skatingcoach.android.data

import kotlinx.serialization.json.*
import java.util.Locale

internal fun RuleProfile.catalogBv(singleJump: String?, catalogValue: Double?): Double? {
    if (segment != "CUSTOM") return catalogValue
    val values = (ruleSet as? JsonObject)?.get("baseValues") as? JsonObject
    return singleJump?.let { (values?.get(it) as? JsonPrimitive)?.doubleOrNull }
}

internal fun RuleProfile.previewBv(jumps: List<String>): Double? =
    catalogBv(jumps.singleOrNull(), LocalSkatingReference.baseValueOfElement(jumps, id))

internal fun RuleProfile.formatBv(value: Double): String {
    val scale = if (segment == "CUSTOM") {
        (((ruleSet as? JsonObject)?.get("scoreScale") as? JsonPrimitive)?.intOrNull ?: 2).coerceIn(0, 15)
    } else 2
    return String.format(Locale.ROOT, "%.${scale}f", value)
}

/** Selects the display metadata accompanying a stored scoring snapshot. */
internal fun profileForSnapshot(
    profiles: List<RuleProfile>,
    requestedId: String?,
    snapshot: JsonElement?,
    defaultId: String = DEFAULT_RULE_PROFILE_ID,
): RuleProfile {
    val fallback = profiles.firstOrNull { it.id == defaultId } ?: profiles.firstOrNull()
        ?: LocalSkatingReference.defaultRuleProfiles.first()
    val requested = profiles.firstOrNull { it.id == requestedId }
    val rules = snapshot as? JsonObject ?: return requested ?: fallback
    val id = (rules["id"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) ?: return requested ?: fallback
    val known = profiles.firstOrNull { it.id == id || it.displayName == id || it.shortLabel == id }
    if (known != null) return requested ?: known
    val bonus = rules["bonus"] as? JsonObject ?: return requested ?: fallback
    val complete = !(rules["baseValues"] as? JsonObject).isNullOrEmpty() &&
        (rules["sequenceMultiplier"] as? JsonPrimitive)?.doubleOrNull != null &&
        (rules["scoreScale"] as? JsonPrimitive)?.intOrNull != null &&
        (rules["roundingMode"] as? JsonPrimitive)?.contentOrNull != null &&
        (rules["allApplicableRulesRepresented"] as? JsonPrimitive)?.booleanOrNull == true &&
        (rules["unresolvedClauses"] as? JsonArray).isNullOrEmpty()
    if (!complete) return requested ?: fallback

    val limits = rules["limits"] as? JsonObject
    fun maximum(field: String, otherwise: Int): Int {
        val limit = limits?.get(field) as? JsonObject ?: return otherwise
        if ((limit["unrestricted"] as? JsonPrimitive)?.booleanOrNull == true) return otherwise
        return (limit["maximum"] as? JsonPrimitive)?.intOrNull?.coerceAtLeast(0) ?: otherwise
    }
    val slots = maximum("elements", fallback.maxElements)
    val zayak = rules["zayak"] as? JsonObject
    val groups = if ((zayak?.get("enabled") as? JsonPrimitive)?.booleanOrNull == true) {
        (zayak?.get("maxGroups") as? JsonPrimitive)?.intOrNull ?: slots
    } else {
        (maximum("combinations", slots).toLong() + maximum("sequences", slots)).coerceAtMost(slots.toLong()).toInt()
    }
    val hasBonus = (bonus["enabled"] as? JsonPrimitive)?.booleanOrNull == true
    val window = (bonus["lastElementsWindow"] as? JsonPrimitive)?.intOrNull ?: slots
    val cap = (bonus["maximumAwards"] as? JsonPrimitive)?.intOrNull ?: slots
    return RuleProfile(
        id = id, displayName = id, shortLabel = id, segment = "CUSTOM", segmentLabel = "自定义规则",
        summary = (rules["sourceReference"] as? JsonPrimitive)?.contentOrNull ?: "自定义规则",
        maxElements = slots, maxGroups = groups.coerceIn(0, slots),
        bonusLastElements = if (hasBonus) minOf(window, cap).coerceIn(0, slots) else 0,
        bonusMultiplier = if (hasBonus) (bonus["multiplier"] as? JsonPrimitive)?.doubleOrNull ?: 1.0 else 1.0,
        ruleSet = snapshot,
    )
}
