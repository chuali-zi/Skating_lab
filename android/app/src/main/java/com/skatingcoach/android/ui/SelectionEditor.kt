package com.skatingcoach.android.ui

import com.skatingcoach.android.data.JumpOption
import com.skatingcoach.android.data.LocalDraft
import com.skatingcoach.android.data.LocalSkatingReference
import com.skatingcoach.android.data.PlanElement
import com.skatingcoach.android.data.Selection

/**
 * Input convenience & program list reordering logic.
 * Selections express availability without asserting verified mastery or forcing use.
 */
object SelectionEditor {
    private val tripleToeComboRegex = Regex("""^([34][A-Za-z]+)\+3T$""")

    internal fun groupKey(code: String): String {
        val trimmed = code.trim()
        return if (trimmed.endsWith("+SEQ", ignoreCase = true)) trimmed.dropLast(4) else trimmed
    }

    internal fun isCombinationSelected(selected: Set<String>, code: String): Boolean =
        selected.any { groupKey(it) == groupKey(code) }

    private fun revolutionsOf(code: String, catalog: List<JumpOption>): Int? =
        catalog.firstOrNull { it.code == code }?.revolutions ?: code.takeWhile { it.isDigit() }.toIntOrNull()

    private fun Selection.normalizedGroups(): Selection {
        val sequenceKeys = (selectedSequences + selectedCombinations.filter(LocalSkatingReference::isSequenceKey))
            .mapTo(linkedSetOf(), ::groupKey)
        return copy(
            selectedCombinations = selectedCombinations.map(::groupKey).distinct().filterNot { it in sequenceKeys },
            selectedSequences = sequenceKeys.map { "$it+SEQ" },
        )
    }

    fun planSelection(draft: LocalDraft): Selection = Selection(
        selectedSingles = draft.selectedSingles.toList(),
        selectedCombinations = draft.selectedCombinations.toList(),
        selectedSequences = draft.selectedSequences.toList(),
        globallyExcludedJumps = draft.globallyExcludedJumps.toList(),
    ).normalizedGroups()

    fun restorePlanSelection(draft: LocalDraft, selection: Selection?, catalog: List<JumpOption>): LocalDraft {
        val singles = selection?.selectedSingles.orEmpty().filterNot { it.equals("1Eu", ignoreCase = true) }.toSet()
        val highest = singles.mapNotNull { revolutionsOf(it, catalog) }.maxOrNull() ?: 0
        // Saved plans contain the final roster. Missing lower defaults must stay missing on the next edit.
        val excluded = catalog.filter { it.revolutions < highest && !it.code.equals("1Eu", ignoreCase = true) }
            .map { it.code }.toSet() - singles
        val normalized = selection?.normalizedGroups()
        val combos = normalized?.selectedCombinations.orEmpty()
        val sequences = normalized?.selectedSequences.orEmpty()
        return draft.copy(
            selectedSingles = singles,
            selectedCombinations = (combos + sequences).toSet(),
            selectedSequences = sequences.toSet(),
            globallyExcludedJumps = selection?.globallyExcludedJumps.orEmpty().toSet(),
            excludedDefaults = excluded,
            excludedCombinationDefaults = combos.flatMap(::lowerComboDefaults).toSet() - combos.toSet(),
        )
    }

    fun toggleSingle(draft: LocalDraft, code: String, catalog: List<JumpOption>): LocalDraft {
        val eligibleCatalog = catalog.filterNot { it.code.equals("1Eu", ignoreCase = true) }
        if (code in draft.selectedSingles) {
            val remaining = draft.selectedSingles - code
            // If all singles are cleared, reset excludedDefaults so starting fresh
            // never silently blocks lower-revolution auto-linking.
            val nextExcluded = if (remaining.isEmpty()) emptySet() else draft.excludedDefaults + code
            return draft.copy(
                selectedSingles = remaining,
                excludedDefaults = nextExcluded,
            )
        }
        if (code.equals("1Eu", ignoreCase = true)) return draft
        val revolutions = revolutionsOf(code, eligibleCatalog) ?: return draft
        val lower = eligibleCatalog.filter { it.revolutions < revolutions }.map { it.code }.toSet()
        // If starting from an empty selection, stale exclusions should not block lower defaults.
        val activeExclusions = if (draft.selectedSingles.isEmpty()) emptySet() else draft.excludedDefaults
        return draft.copy(
            selectedSingles = draft.selectedSingles + code + (lower - activeExclusions),
            excludedDefaults = activeExclusions - code,
        )
    }

    fun toggleGroup(draft: LocalDraft, revolutions: Int, catalog: List<JumpOption>): LocalDraft {
        val eligibleCatalog = catalog.filterNot { it.code.equals("1Eu", ignoreCase = true) }
        val group = eligibleCatalog.filter { it.revolutions == revolutions }
        if (group.isEmpty()) return draft
        val allSelected = group.all { it.code in draft.selectedSingles }
        if (allSelected) return clearFromGroup(draft, revolutions, eligibleCatalog)
        val activeExclusions = if (draft.selectedSingles.isEmpty()) emptySet() else draft.excludedDefaults
        val groupCodes = group.map { it.code }.toSet()
        val lowerCodes = eligibleCatalog.filter { it.revolutions < revolutions }.map { it.code }.toSet()
        return draft.copy(
            selectedSingles = draft.selectedSingles + groupCodes + (lowerCodes - activeExclusions),
            excludedDefaults = activeExclusions - groupCodes,
        )
    }

    fun clearFromGroup(draft: LocalDraft, revolutions: Int, catalog: List<JumpOption>): LocalDraft {
        if (catalog.none { it.revolutions == revolutions && !it.code.equals("1Eu", ignoreCase = true) }) return draft
        val remaining = draft.selectedSingles.filterNot { code ->
            (revolutionsOf(code, catalog) ?: 0) >= revolutions
        }.toSet()
        return draft.copy(
            selectedSingles = remaining,
            // Only individual removals are exceptions to later automatic selection.
            excludedDefaults = if (remaining.isEmpty()) emptySet() else draft.excludedDefaults,
        )
    }

    fun toggleCombination(draft: LocalDraft, code: String): LocalDraft {
        val key = groupKey(code)
        if (key.isBlank()) return draft
        val isSeq = LocalSkatingReference.isSequenceKey(code)
        val normalized = if (isSeq) "$key+SEQ" else key
        if (isCombinationSelected(draft.selectedCombinations, key)) {
            return draft.copy(
                selectedCombinations = draft.selectedCombinations.filterNot { groupKey(it) == key }.toSet(),
                selectedSequences = draft.selectedSequences.filterNot { groupKey(it) == key }.toSet(),
                excludedCombinationDefaults = draft.excludedCombinationDefaults + key,
            )
        }
        val defaults = lowerComboDefaults(normalized)
        val addedCombos = setOf(normalized) + defaults.filterNot { isCombinationSelected(draft.excludedCombinationDefaults, it) }
        val nextSequences = if (isSeq) draft.selectedSequences + normalized else draft.selectedSequences
        return draft.copy(
            selectedCombinations = draft.selectedCombinations + addedCombos,
            selectedSequences = nextSequences,
            excludedCombinationDefaults = draft.excludedCombinationDefaults.filterNot { groupKey(it) == key }.toSet(),
        )
    }

    private fun lowerComboDefaults(code: String): Set<String> {
        val match = tripleToeComboRegex.matchEntire(code) ?: return emptySet()
        val lead = match.groupValues[1]
        return setOf("$lead+2T")
    }
}

sealed interface ProgramListRow {
    val stableKey: String

    data class JumpRow(val element: PlanElement, val jumpIndex: Int) : ProgramListRow {
        override val stableKey: String get() = element.id
    }

    data object BonusLineRow : ProgramListRow {
        override val stableKey: String get() = BONUS_LINE_KEY
    }

    companion object {
        const val BONUS_LINE_KEY = "__SKATING_BONUS_DIVIDER__"
    }
}

data class ProgramLayoutState(
    val elements: List<PlanElement>,
    val secondHalfStartIndex: Int,
)

/**
 * Pure projection between (elements, secondHalfStartIndex) and a unified reorderable LazyColumn
 * containing both jump rows and the physical "×1.1" second-half divider line.
 */
object ProgramReorderHelper {
    fun effectiveSplitIndex(elementCount: Int, explicitSplit: Int?, bonusLastElements: Int): Int {
        if (elementCount <= 0) return 0
        val defaultSplit = (elementCount - bonusLastElements.coerceAtLeast(0)).coerceAtLeast(0)
        return (explicitSplit ?: defaultSplit).coerceIn(0, elementCount)
    }

    fun buildRows(elements: List<PlanElement>, secondHalfStartIndex: Int): List<ProgramListRow> {
        val split = secondHalfStartIndex.coerceIn(0, elements.size)
        val rows = ArrayList<ProgramListRow>(elements.size + 1)
        elements.forEachIndexed { idx, el ->
            if (idx == split) rows.add(ProgramListRow.BonusLineRow)
            rows.add(ProgramListRow.JumpRow(el, idx))
        }
        if (split == elements.size) {
            rows.add(ProgramListRow.BonusLineRow)
        }
        return rows
    }

    /**
     * Reorders any item (jump row OR the physical 1.1x divider line itself) within the unified list,
     * preserving frozen completed prefix indices in Recovery mode.
     */
    fun moveRow(
        elements: List<PlanElement>,
        secondHalfStartIndex: Int,
        fromDisplayIndex: Int,
        toDisplayIndex: Int,
        frozenCount: Int = 0,
    ): ProgramLayoutState? {
        if (fromDisplayIndex == toDisplayIndex) return null
        val rows = buildRows(elements, secondHalfStartIndex).toMutableList()
        if (fromDisplayIndex !in rows.indices || toDisplayIndex !in rows.indices) return null

        val moving = rows[fromDisplayIndex]
        if (moving is ProgramListRow.JumpRow && moving.jumpIndex < frozenCount) return null

        val moved = rows.removeAt(fromDisplayIndex)
        rows.add(toDisplayIndex, moved)

        val nextElements = rows.filterIsInstance<ProgramListRow.JumpRow>().map { it.element }
        // Guard: frozen prefix elements must remain untouched at positions 0 until frozenCount.
        if (frozenCount > 0 && nextElements.take(frozenCount) != elements.take(frozenCount)) {
            return null
        }
        val nextSplit = rows.indexOfFirst { it is ProgramListRow.BonusLineRow }.coerceIn(0, nextElements.size)
        return ProgramLayoutState(nextElements, nextSplit)
    }
}
