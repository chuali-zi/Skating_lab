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

    internal fun groupKey(code: String): String = code.trim().removeSuffix("+SEQ")

    internal fun isCombinationSelected(selected: Set<String>, code: String): Boolean =
        selected.any { groupKey(it) == groupKey(code) }

    fun restorePlanSelection(draft: LocalDraft, selection: Selection?): LocalDraft {
        val combos = selection?.selectedCombinations.orEmpty()
        val sequences = selection?.selectedSequences.orEmpty() + combos.filter(LocalSkatingReference::isSequenceKey)
        return draft.copy(
            selectedSingles = selection?.selectedSingles.orEmpty().filterNot { it.equals("1Eu", ignoreCase = true) }.toSet(),
            selectedCombinations = (combos + sequences).distinctBy(::groupKey).toSet(),
            selectedSequences = sequences.distinctBy(::groupKey).toSet(),
            excludedDefaults = emptySet(),
            excludedCombinationDefaults = emptySet(),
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
        val revolutions = eligibleCatalog.firstOrNull { it.code == code }?.revolutions
            ?: code.firstOrNull()?.digitToIntOrNull()
            ?: 0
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
        return if (allSelected) {
            val groupCodes = group.map { it.code }.toSet()
            val remaining = draft.selectedSingles - groupCodes
            val hasHigherRemaining = remaining.any { code ->
                val rev = eligibleCatalog.firstOrNull { it.code == code }?.revolutions ?: 0
                rev > revolutions
            }
            draft.copy(
                selectedSingles = remaining,
                // Only remember exclusions when a higher-rev jump stays selected; clearing down resets cleanly.
                excludedDefaults = if (remaining.isEmpty() || !hasHigherRemaining) emptySet() else draft.excludedDefaults + groupCodes,
            )
        } else {
            val activeExclusions = if (draft.selectedSingles.isEmpty()) emptySet() else draft.excludedDefaults
            val groupCodes = group.map { it.code }.toSet()
            val lowerCodes = eligibleCatalog.filter { it.revolutions < revolutions }.map { it.code }.toSet()
            draft.copy(
                selectedSingles = draft.selectedSingles + groupCodes + (lowerCodes - activeExclusions),
                excludedDefaults = activeExclusions - groupCodes,
            )
        }
    }

    fun toggleCombination(draft: LocalDraft, code: String): LocalDraft {
        val trimmed = code.trim()
        if (trimmed.isBlank()) return draft
        val isSeq = LocalSkatingReference.isSequenceKey(trimmed)
        if (isCombinationSelected(draft.selectedCombinations, trimmed)) {
            val key = groupKey(trimmed)
            return draft.copy(
                selectedCombinations = draft.selectedCombinations.filterNot { groupKey(it) == key }.toSet(),
                selectedSequences = draft.selectedSequences.filterNot { groupKey(it) == key }.toSet(),
                excludedCombinationDefaults = draft.excludedCombinationDefaults + trimmed,
            )
        }
        val defaults = lowerComboDefaults(trimmed)
        val addedCombos = setOf(trimmed) + (defaults - draft.excludedCombinationDefaults)
        val nextSequences = if (isSeq) draft.selectedSequences + trimmed else draft.selectedSequences
        return draft.copy(
            selectedCombinations = draft.selectedCombinations + addedCombos,
            selectedSequences = nextSequences,
            excludedCombinationDefaults = draft.excludedCombinationDefaults - trimmed,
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
