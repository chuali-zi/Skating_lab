package com.skatingcoach.planning;

import static com.skatingcoach.planning.PlanEditPreview.*;
import static com.skatingcoach.scoring.ScoringModels.*;
import static org.assertj.core.api.Assertions.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import com.skatingcoach.api.ApiException;
import com.skatingcoach.scoring.RuleProfileRegistry;
import org.junit.jupiter.api.Test;

class PlanEditPreviewTest {
    private static final UUID ID = UUID.fromString("1bfb9c03-a28a-4669-9fd3-69073d3c9613");
    private final RuleProfileRegistry registry = new RuleProfileRegistry();
    private final RuleProfileRegistry.ResolvedRule rules =
            registry.resolveForScoring(RuleProfileRegistry.DEFAULT_PROFILE_ID, null);

    @Test void previewMovesByStableIdWithoutEditingTheSourceOrCreatingTimes() {
        var a = new Element("sal", ElementType.SINGLE, List.of("3S"));
        var b = new Element("ax", ElementType.SINGLE, List.of("2A"));
        var original = List.of(a, b);
        var result = preview(ID, 3, original, List.of(), rules, null, 1,
                new Input(3L, Action.MOVE, "ax", 1, null, null));
        assertThat(result.sourceRevision()).isEqualTo(3);
        assertThat(result.proposedElements()).containsExactly(b, a);
        assertThat(original).containsExactly(a,b);
        assertThat(result.change()).isEqualTo(new Change("ax",2,1,"2A","2A"));
        assertThat(result.bvDelta()).isEqualByComparingTo("0.10");
        assertThat(result.proposedElements()).allMatch(e -> e.plannedStartSeconds()==null);
    }

    @Test void keepsFrozenTakeoffAndTimestampWhileEvaluatingAChosenTail() {
        var done = new Element("sal", ElementType.SINGLE, List.of("3S"), new BigDecimal("20"));
        var ax = new Element("ax", ElementType.SINGLE, List.of("2A"), new BigDecimal("150"));
        var result = preview(ID, 3, List.of(done, ax), List.of(done), rules, null, 1,
                new Input(3L, Action.REPLACE, "ax", null, ElementType.COMBINATION, List.of("2A","2T")));
        assertThat(result.frozenCount()).isEqualTo(1);
        assertThat(result.proposedElements()).containsExactly(done,
                new Element("ax", ElementType.COMBINATION, List.of("2A","2T"), new BigDecimal("150")));
        assertThat(result.before().evaluatedTotal()).isEqualByComparingTo("7.93");
        assertThat(result.bvDelta()).isEqualByComparingTo("1.43");
    }

    @Test void blocksEditingOrCrossingTheFrozenPrefix() {
        var done = new Element("sal", ElementType.SINGLE, List.of("3S"));
        var later = new Element("ax", ElementType.SINGLE, List.of("2A"));
        for (var command : List.of(new Input(3L, Action.REPLACE, "sal", null, ElementType.SINGLE, List.of("3Lo")),
                new Input(3L, Action.MOVE, "ax", 1, null, null))) {
            assertThatThrownBy(() -> preview(ID, 3, List.of(done, later), List.of(done), rules, null, 1, command))
                    .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("ACTUAL_PREFIX_LOCKED"));
        }
    }

    @Test void editPreservesExactFuturePinsEvenWhenMovingAnotherJumpWouldShiftThem() {
        var sal = new Element("sal", ElementType.SINGLE, List.of("3S"));
        var ax = new Element("ax", ElementType.SINGLE, List.of("2A"));
        var loop = new Element("loop", ElementType.SINGLE, List.of("2Lo"));
        var original = List.of(sal, ax, loop);
        var fixed = java.util.Map.of(2, "2A");
        for (var command : List.of(
                new Input(3L, Action.MOVE, "loop", 1, null, null, fixed),
                new Input(3L, Action.REPLACE, "ax", null, ElementType.COMBINATION, List.of("2A","2T"), fixed))) {
            assertThatThrownBy(() -> preview(ID, 3, original, List.of(), rules, null, 1, command))
                    .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("FIXED_POSITION_CONFLICT"));
        }
        var allowed = preview(ID, 3, original, List.of(sal), rules, null, 1,
                new Input(3L, Action.REPLACE, "loop", null, ElementType.SINGLE, List.of("2S"),
                        java.util.Map.of(1, "3S+2T", 2, "2A")));
        assertThat(allowed.proposedElements().subList(0, 2)).containsExactly(sal, ax);
        assertThat(allowed.proposedElements().get(2).jumps()).containsExactly("2S");
        assertThat(original).containsExactly(sal, ax, loop);
    }

    @Test void doesNotCallAViolatingMoveAConfirmedGain() {
        var a = new Element("sal", ElementType.SINGLE, List.of("3S"), new BigDecimal("20"));
        var b = new Element("ax", ElementType.SINGLE, List.of("2A"), new BigDecimal("150"));
        var result = preview(ID, 3, List.of(a,b), List.of(), rules, null, 1,
                new Input(3L, Action.MOVE, "ax", 1, null, null));
        assertThat(result.after().hasViolations()).isTrue();
        assertThat(result.bvDelta()).isNull();
    }
}
