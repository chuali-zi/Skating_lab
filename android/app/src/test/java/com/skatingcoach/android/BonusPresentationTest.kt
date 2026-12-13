package com.skatingcoach.android

import com.skatingcoach.android.data.ElementScore
import com.skatingcoach.android.data.Evaluation
import com.skatingcoach.android.ui.bonusDividerCaption
import org.junit.Assert.assertEquals
import org.junit.Test

class BonusPresentationTest {
    private fun caption(vararg awarded: Boolean?) = bonusDividerCaption(
        true, Evaluation(elements = awarded.mapIndexed { i, value ->
            ElementScore("row-$i", bonusApplied = value, repPenaltyApplied = i == 1)
        }), 3, 0, 3, 1.1,
    )

    @Test fun timedRepetitionsUseActualAwardsEvenWhenAllJumpsAreUnderTheDraftDivider() {
        assertEquals("计划线 · 按时间加成 0 跳", caption(false, false, false))
        assertEquals("计划线 · 按时间加成 1 跳", caption(false, false, true))
        assertEquals("计划线 · 时间加成待核", caption(false, null, true))
        assertEquals("计划线 · 时间加成待核", caption(false))
        assertEquals("计划线 · 时间加成待核", bonusDividerCaption(true, null, 3, 0, 3, 1.1))
    }

    @Test fun layoutOnlyRemainsAnExplicitEstimate() {
        assertEquals("后半程试算 ×1.1（2/3跳）", bonusDividerCaption(false, null, 3, 1, 3, 1.1))
    }
}
