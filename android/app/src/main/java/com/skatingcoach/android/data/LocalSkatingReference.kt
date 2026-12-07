package com.skatingcoach.android.data

/**
 * Local ISU reference catalog used as instant UI fallback prior to server connection
 * or when browsing offline. Authoritative scoring and validation always come from server APIs.
 */
object LocalSkatingReference {
    val defaultJumps: List<JumpOption> = listOf(
        // 1-rev (no 1Eu in solo jumps)
        JumpOption("1T", "后外点冰", 1, 0.40),
        JumpOption("1S", "后内结环", 1, 0.40),
        JumpOption("1Lo", "后外结环", 1, 0.50),
        JumpOption("1F", "后内点冰", 1, 0.50),
        JumpOption("1Lz", "勾手", 1, 0.60),
        JumpOption("1A", "阿克塞尔", 1, 1.10),
        // 2-rev
        JumpOption("2T", "后外点冰", 2, 1.30),
        JumpOption("2S", "后内结环", 2, 1.30),
        JumpOption("2Lo", "后外结环", 2, 1.70),
        JumpOption("2F", "后内点冰", 2, 1.80),
        JumpOption("2Lz", "勾手", 2, 2.10),
        JumpOption("2A", "阿克塞尔", 2, 3.30),
        // 3-rev
        JumpOption("3T", "后外点冰", 3, 4.20),
        JumpOption("3S", "后内结环", 3, 4.30),
        JumpOption("3Lo", "后外结环", 3, 4.90),
        JumpOption("3F", "后内点冰", 3, 5.30),
        JumpOption("3Lz", "勾手", 3, 5.90),
        JumpOption("3A", "阿克塞尔", 3, 8.00),
        // 4-rev
        JumpOption("4T", "后外点冰", 4, 9.50),
        JumpOption("4S", "后内结环", 4, 9.70),
        JumpOption("4Lo", "后外结环", 4, 10.50),
        JumpOption("4F", "后内点冰", 4, 11.00),
        JumpOption("4Lz", "勾手", 4, 11.50),
        JumpOption("4A", "阿克塞尔", 4, 12.50),
    )

    val jumpOrderIndex: Map<String, Int> = defaultJumps.mapIndexed { idx, j -> j.code to idx }.toMap()

    // 2026/27 ISU SOV assigns 1Eu = 0.00 (connector jump); 2025/26 assigns 1Eu = 0.50.
    private val soloBaseValues: Map<String, Double> =
        defaultJumps.associate { it.code to (it.baseValue ?: 0.0) }

    fun eulerBaseValue(ruleProfileId: String? = null): Double =
        if (ruleProfileId?.contains("2025-26") == true) 0.50 else 0.00

    fun baseValueOf(code: String, ruleProfileId: String? = null): Double? {
        if (ruleProfileId != null && defaultRuleProfiles.none { it.id == ruleProfileId }) return null
        val trimmed = code.trim()
        if (trimmed.equals("1Eu", ignoreCase = true)) return eulerBaseValue(ruleProfileId)
        return soloBaseValues[trimmed]
    }

    fun baseValueOfElement(jumps: List<String>, ruleProfileId: String? = null): Double? {
        if (jumps.isEmpty()) return null
        var sum = 0.0
        for (j in jumps) {
            val clean = j.removeSuffix("+SEQ").trim()
            val bv = baseValueOf(clean, ruleProfileId) ?: return null
            sum += bv
        }
        return sum
    }

    val defaultRuleProfiles: List<RuleProfile> = buildList {
        val seasons = listOf("2026/27", "2025/26")
        val levels = listOf("成年" to "senior", "青年" to "junior")
        val disciplines = listOf("女单" to "women", "男单" to "men")
        val segments = listOf(Triple("FS", "自由滑", "fs"), Triple("SP", "短节目", "sp"))
        for (season in seasons) {
            val sKey = season.replace('/', '-')
            for ((lvlLabel, lvlKey) in levels) {
                for ((discLabel, discKey) in disciplines) {
                    for ((segCode, segLabel, segKey) in segments) {
                        val isFs = segCode == "FS"
                        val maxElements = when {
                            !isFs -> 3
                            season == "2026/27" -> 6
                            else -> 7
                        }
                        val maxGroups = when {
                            !isFs -> 1
                            season == "2026/27" -> 2
                            else -> 3
                        }
                        val bonusLast = if (isFs) 3 else 1
                        val shortSeason = season.removePrefix("20")
                        add(
                            RuleProfile(
                                id = "isu-$sKey-$lvlKey-$discKey-$segKey",
                                season = season,
                                level = lvlLabel,
                                discipline = discLabel,
                                segment = segCode,
                                segmentLabel = segLabel,
                                displayName = "$season ISU · $lvlLabel$discLabel · $segLabel",
                                shortLabel = "$shortSeason $lvlLabel$discLabel $segCode",
                                summary = "${maxElements}跳 · 至多${maxGroups}连跳 · 后${bonusLast}跳×1.1",
                                maxElements = maxElements,
                                maxGroups = maxGroups,
                                bonusLastElements = bonusLast,
                                bonusMultiplier = 1.1,
                            )
                        )
                    }
                }
            }
        }
    }

    fun isSequenceKey(key: String): Boolean {
        val normalized = key.trim().uppercase()
        if (normalized.endsWith("+SEQ")) return true
        val parts = key.split('+').map(String::trim).filter(String::isNotBlank)
        return parts.size > 1 && parts.drop(1).any { it.endsWith("A", ignoreCase = true) }
    }

    fun elementTypeForJumps(jumps: List<String>, existingType: String = "SINGLE"): String {
        if (jumps.size <= 1) return "SINGLE"
        val hasTrailingAxel = jumps.drop(1).any { it.endsWith("A", ignoreCase = true) }
        return if (hasTrailingAxel || existingType == "SEQUENCE") "SEQUENCE" else "COMBINATION"
    }

    internal fun selectedComboLeads(selectedSingles: Set<String>, profile: RuleProfile?): List<String> {
        val singles = selectedSingles.filterNot { it.equals("1Eu", ignoreCase = true) }
        val multiRotation = singles.filter { (it.firstOrNull()?.digitToIntOrNull() ?: 0) >= 2 }
        val leads = if (multiRotation.isEmpty() && profile?.segment != "SP") singles else multiRotation
        return leads.sortedByDescending { profile?.catalogBv(it, soloBaseValues[it]) ?: soloBaseValues[it] ?: 0.0 }
    }

    internal fun singleRotationTails(selectedSingles: Set<String>): List<String> =
        listOf("1T", "1Lo").filter { it in selectedSingles }

    /** Offline/instant combo suggestions derived dynamically from selected singles. */
    fun fallbackSuggestCombos(
        selectedSingles: Set<String>,
        query: String = "",
        ruleProfileId: String? = null,
    ): List<ComboSuggestion> {
        val profile = defaultRuleProfiles.find { it.id == ruleProfileId }
        val leads = selectedComboLeads(selectedSingles, profile)
        if (leads.isEmpty()) return emptyList()
        val followersCombo = if (leads.all { it.startsWith("1") }) singleRotationTails(selectedSingles)
            else listOf("3T", "3Lo", "2T", "2Lo").filter { it in selectedSingles }
        val followersSeq = listOf("3A", "2A").filter { it in selectedSingles }
        val eulerTargets = listOf("3S", "3F", "2S", "2F").filter { it in selectedSingles }
        val eulerBv = eulerBaseValue(ruleProfileId)
        val out = LinkedHashMap<String, ComboSuggestion>()

        for (lead in leads) {
            val leadBv = soloBaseValues[lead] ?: continue
            val leadRev = lead.firstOrNull()?.digitToIntOrNull() ?: 1
            for (f in followersCombo) {
                val key = "$lead+$f"
                val bv = leadBv + (soloBaseValues[f] ?: 0.0)
                out.putIfAbsent(key, ComboSuggestion(key, "COMBINATION", listOf(lead, f), bv, "二连跳"))
            }
            for (a in followersSeq) {
                val key = "$lead+$a+SEQ"
                val bv = leadBv + (soloBaseValues[a] ?: 0.0)
                out.putIfAbsent(key, ComboSuggestion(key, "SEQUENCE", listOf(lead, a), bv, "连续跳"))
            }
            if (leadRev >= 2) {
                for (t in eulerTargets) {
                    val tRev = t.firstOrNull()?.digitToIntOrNull() ?: 1
                    if (tRev > leadRev && lead != "2A") continue
                    val key = "$lead+1Eu+$t"
                    val bv = leadBv + eulerBv + (soloBaseValues[t] ?: 0.0)
                    out.putIfAbsent(key, ComboSuggestion(key, "COMBINATION", listOf(lead, "1Eu", t), bv, "三连跳"))
                }
            }
            if ("2T" in selectedSingles && "2Lo" in selectedSingles && leadRev >= 2) {
                val key = "$lead+2T+2Lo"
                val bv = leadBv + 1.30 + 1.70
                out.putIfAbsent(key, ComboSuggestion(key, "COMBINATION", listOf(lead, "2T", "2Lo"), bv, "三连跳"))
            }
        }
        val q = query.trim()
        return out.values
            .filter { q.isBlank() || it.key.contains(q, ignoreCase = true) }
            .filter { shortProgramIssue(profile, it.jumps, it.type == "SEQUENCE") == null }
            .sortedByDescending { it.baseValue }
            .take(40)
    }

    /** Offline/instant combo validator matching standard ISU combination/sequence syntax. */
    fun fallbackValidateCombo(rawInput: String, ruleProfileId: String? = null): ComboValidationResult {
        val cleaned = rawInput.trim().replace(" ", "").replace("＋", "+")
        if (cleaned.isBlank()) return ComboValidationResult(false, message = "请输入连跳或连续跳，如 3Lz+3T")
        val rawParts = cleaned.split('+').filter { it.isNotBlank() }
        val hasExplicitSeq = rawParts.lastOrNull()?.equals("SEQ", ignoreCase = true) == true
        val jumpParts = if (hasExplicitSeq) rawParts.dropLast(1) else rawParts
        if (jumpParts.size < 2 || jumpParts.size > 3) {
            return ComboValidationResult(false, message = "连跳/连续跳需包含 2 或 3 个跳跃动作")
        }
        val allCodes = soloBaseValues.keys + "1Eu"
        val normalized = jumpParts.map { token ->
            val match = allCodes.firstOrNull { it.equals(token, ignoreCase = true) }
            match ?: return ComboValidationResult(false, message = "未识别的动作代码：$token")
        }
        if (normalized.first() == "1Eu") {
            return ComboValidationResult(false, message = "1Eu 不能作为第一跳，只能作为三连跳中间连接跳")
        }
        if (normalized.last() == "1Eu") {
            return ComboValidationResult(false, message = "1Eu 不能作为最后一跳，需后接 S 或 F")
        }
        val isSeq = hasExplicitSeq || normalized.drop(1).any { it.endsWith("A") }
        val profile = defaultRuleProfiles.find { it.id == ruleProfileId }
        shortProgramIssue(profile, normalized, isSeq)?.let { return ComboValidationResult(false, message = it) }
        if (isSeq) {
            val tail = normalized.drop(1)
            val validTail = tail.all { it.endsWith("A") || it.endsWith("T") || it.endsWith("Lo") || it == "1Eu" }
            if (!tail.any { it.endsWith("A") } || !validTail) {
                return ComboValidationResult(false, message = "连续跳（+SEQ）后续需包含 Axel（如 +2A+SEQ）")
            }
            val bv = baseValueOfElement(normalized, ruleProfileId) ?: 0.0
            val key = normalized.joinToString("+") + "+SEQ"
            return ComboValidationResult(true, key, "SEQUENCE", normalized, bv, "合法连续跳 · BV ${"%.2f".format(java.util.Locale.ROOT, bv)}")
        }
        if (normalized.size == 2) {
            val second = normalized[1]
            if (!second.endsWith("T") && !second.endsWith("Lo")) {
                return ComboValidationResult(false, message = "二连跳第二跳须为点冰（T）或外结环（Lo），例如 ${normalized[0]}+3T")
            }
        } else {
            val second = normalized[1]
            val third = normalized[2]
            if (second == "1Eu") {
                if (!third.endsWith("S") && !third.endsWith("F")) {
                    return ComboValidationResult(false, message = "1Eu 后须接后内结环（S）或后内点冰（F）")
                }
            } else {
                if ((!second.endsWith("T") && !second.endsWith("Lo")) || (!third.endsWith("T") && !third.endsWith("Lo"))) {
                    return ComboValidationResult(false, message = "无 1Eu 的三连跳后续须为 T 或 Lo")
                }
            }
        }
        val bv = baseValueOfElement(normalized, ruleProfileId) ?: 0.0
        val key = normalized.joinToString("+")
        val tag = if (normalized.size == 3) "三连跳" else "二连跳"
        return ComboValidationResult(true, key, "COMBINATION", normalized, bv, "合法$tag · BV ${"%.2f".format(java.util.Locale.ROOT, bv)}")
    }

    private fun shortProgramIssue(profile: RuleProfile?, jumps: List<String>, sequence: Boolean): String? {
        if (profile?.segment != "SP") return null
        if (sequence) return "当前短节目不允许 Axel 连续跳"
        if (jumps.size != 2) return "当前短节目连跳须由两个动作组成"
        if (jumps.any { it.startsWith("4") } && (profile.level != "成年" || profile.discipline != "男单")) {
            return "当前短节目不允许四周跳"
        }
        return null
    }
}
