package com.skatingcoach.android

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.skatingcoach.android.data.ElementScore
import com.skatingcoach.android.data.PlanElement
import com.skatingcoach.android.ui.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RinkPresentationTest {
    @Test fun onlyAnEmptyGuestSessionShowsTheFirstRunScreen() {
        val empty = CoachUiState()
        assertTrue(empty.showWelcome())
        assertFalse(empty.copy(connected = true).showWelcome())
        assertFalse(empty.copy(accountScope = "synthetic-account").showWelcome())
        assertFalse(empty.copy(destination = Destination.PLAN).showWelcome())
        assertFalse(empty.copy(draft = empty.draft.copy(title = "月光")).showWelcome())
        val first = PlanElement("jump", jumps = listOf("3Lz"), plannedStartSeconds = 12.0)
        assertFalse(empty.copy(draft = empty.draft.copy(elements = listOf(first))).showWelcome())
        assertFalse(empty.copy(recoveryBody = com.skatingcoach.android.data.PlanBody(elements = listOf(first))).showWelcome())
    }

    @Test fun clockRetainsFractionsAndDoesNotInventTimes() {
        for (absent in listOf(null, Double.NaN, Double.POSITIVE_INFINITY, -1.0)) {
            assertEquals("待定", planClock(absent))
        }
        assertEquals("0:00", planClock(0.0))
        assertEquals("0:03.5", planClock(3.5))
        assertEquals("1:59.999", planClock(119.999))
        assertEquals("2:00", planClock(120.0))
        assertEquals("2:00.01", planClock(120.01))
        assertEquals("2:42", planClock(162.0))
    }

    @Test fun draftClocksCompareSavedIdentityEvenAfterReorderAndDoNotInventEdits() {
        val combo = PlanElement("a", jumps = listOf("3S", "2T"), plannedStartSeconds = 167.0)
        val axel = PlanElement("b", jumps = listOf("2A"), plannedStartSeconds = 160.0)
        val saved = listOf(combo, axel)
        val edit = combo.copy(plannedStartSeconds = 171.0)
        assertTrue(draftTimeChanges(saved, saved.reversed()).isEmpty())
        assertTrue(draftTimeChanges(emptyList(), listOf(edit)).isEmpty())
        assertTrue(draftTimeChanges(saved, listOf(edit.copy(id = "new"))).isEmpty())
        assertTrue(draftTimeChanges(saved + combo, listOf(edit)).isEmpty())
        assertTrue(draftTimeChanges(saved, listOf(edit, edit)).isEmpty())
        assertEquals(
            listOf("第 1 跳 · 2A\n2:40 → 2:42", "第 2 跳 · 3S+2T\n2:47 → 2:51"),
            draftTimeChanges(saved, listOf(axel.copy(plannedStartSeconds = 162.0), edit)),
        )
        assertEquals(
            listOf("第 1 跳 · 3S+2T\n2:47 → 待定"),
            draftTimeChanges(saved, listOf(combo.copy(plannedStartSeconds = null))),
        )
    }

    @Test fun phasesRequireServerEvidenceNotThePositionOfTheDraftLine() {
        val first = ElementScore("a", bonusApplied = false, bonusStatus = "FIRST_HALF")
        val second = ElementScore("b", bonusApplied = true, bonusStatus = "SECOND_HALF_BONUS")
        val capped = ElementScore("c", bonusApplied = false, bonusStatus = "SECOND_HALF_OVER_CAP")
        val a = PlanElement("a", plannedStartSeconds = 20.0)
        val b = PlanElement("b", plannedStartSeconds = 150.0)
        val monotone = hasOrderedClock(listOf(a, b))
        assertEquals("前半", jumpPhase(true, monotone, first))
        assertEquals("后半", jumpPhase(true, monotone, second))
        assertEquals("后半", jumpPhase(true, monotone, capped))
        assertEquals("待核", jumpPhase(true, hasOrderedClock(listOf(b, a)), capped))
        assertEquals("待核", jumpPhase(true, hasOrderedClock(listOf(a, PlanElement("c"))), first))
        assertEquals("待核", jumpPhase(true, monotone, null))
        assertEquals("试算", jumpPhase(false, false, second))
    }

    @Test fun notationRetainsSequencesAndTechnicalCalls() {
        assertEquals("3Lz+2A+SEQ", jumpNotation(PlanElement("a", "SEQUENCE", listOf("3Lz", "2A"))))
        assertEquals("2A+2A+Eu+2S+SEQ", jumpNotation(PlanElement("b", "SEQUENCE", listOf("2A", "2A", "Eu", "2S", "SEQ"))))
        assertEquals("3T<", jumpNotation(PlanElement("c", jumps = listOf("3T<"))))
    }

    @Test fun headerNeverBecomesAJumpAndTheDividerIsIncludedInMoves() {
        val elements = listOf(
            PlanElement("a", jumps = listOf("3S", "2T"), plannedStartSeconds = 20.0),
            PlanElement("b", jumps = listOf("2A"), plannedStartSeconds = 150.0),
        )
        val size = ProgramReorderHelper.buildRows(elements, 1).size
        assertNull(boardRowIndex(0, size))
        assertNull(boardRowIndex(size + 1, size))
        fun move(from: Int, to: Int, frozen: Int = 0) = ProgramReorderHelper.moveRow(
            elements, 1, boardRowIndex(from, size)!!, boardRowIndex(to, size)!!, frozen,
        )
        assertEquals(elements.reversed(), move(1, 3)!!.elements)
        assertEquals(0, move(2, 1)!!.secondHalfStartIndex)
        assertEquals(2, move(2, 3)!!.secondHalfStartIndex)
        assertNull(move(1, 3, frozen = 1))
        assertNull(move(3, 1, frozen = 1))
    }

    private fun contrast(foreground: Color, background: Color, min: Float = 4.5f) {
        val a = foreground.luminance()
        val b = background.luminance()
        val ratio = (maxOf(a, b) + .05f) / (minOf(a, b) + .05f)
        assertTrue("$foreground on $background = $ratio", ratio >= min)
    }

    @Test fun textAndNonTextContrastAcrossBothPalettes() {
        listOf(LightColors to LightExtendedColors, DarkColors to DarkExtendedColors).forEach { (scheme, ext) ->
            val paper = listOf(scheme.surface, scheme.background, scheme.surfaceVariant,
                ext.frozenBg, ext.iceAccentSoft, ext.amberSoft)
            for (surface in paper) {
                listOf(scheme.onSurface, scheme.onSurfaceVariant, ext.iceAccent, ext.amber, ext.rose)
                    .forEach { contrast(it, surface) }
                contrast(ext.iceDivider, surface, 3f)
            }
            contrast(scheme.onPrimary, scheme.primary)
            contrast(scheme.onPrimaryContainer, scheme.primaryContainer)
            contrast(scheme.onSecondaryContainer, scheme.secondaryContainer)
            contrast(ext.validGreen, ext.validGreenSoft)
            contrast(ext.rose, ext.roseSoft)
            contrast(scheme.outline, scheme.surface, 3f)
            listOf(ext.rev1, ext.rev2, ext.rev3, ext.rev4).forEach { contrast(it, scheme.surface) }
        }
        // Grip marks stay visible in the opaque fallback and over the darkest rail.
        contrast(Rink.board, Rink.ice)
        contrast(Rink.board, Color(0xFF9DCFDA))
        for (background in listOf(Rink.board, Rink.inset)) {
            listOf(Rink.ink, Rink.secondary, Rink.ice, Rink.mint, Rink.amber, Rink.rose)
                .forEach { contrast(it, background) }
        }
    }
}
