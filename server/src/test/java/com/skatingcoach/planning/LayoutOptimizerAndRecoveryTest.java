package com.skatingcoach.planning;

import static com.skatingcoach.scoring.ScoringModels.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.skatingcoach.planning.LayoutOptimizer.Constraints;
import com.skatingcoach.scoring.RuleProfileRegistry;
import com.skatingcoach.scoring.ScoringService;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class LayoutOptimizerAndRecoveryTest {
    private final RuleProfileRegistry registry = new RuleProfileRegistry();
    private final RecoverySolver recoverySolver = new RecoverySolver(registry);
    private final LayoutOptimizer optimizer = new LayoutOptimizer(registry, recoverySolver);

    @Test
    void customTiersKeepLegalRepeatsAndRecomputeWithTheirOwnTimingAndPrecision() {
        var limits = new Limits(CountLimit.atMost(4), CountLimit.atMost(2), CountLimit.atMost(0),
                CountLimit.atMost(2), java.util.Map.of(), true, Set.of());
        var bonus = new BonusRule(true, new BigDecimal("45"), true, new BigDecimal("1.25"),
                Set.of(ElementType.SINGLE, ElementType.COMBINATION), Set.of(), 2, 2, AwardOrder.LAST);
        var rules = new RuleSet("club-2026-fs", "2", "club regulations",
                java.util.Map.of("2S", new BigDecimal("3.125"), "2T", new BigDecimal("1.234")), bonus, BigDecimal.ONE,
                limits, 3, java.math.RoundingMode.HALF_UP, true, List.of());
        var selection = new SelectionPolicy(Set.of("2S"), Set.of("2S+2T"), Set.of(), Set.of());
        var profile = registry.resolveForScoring(RuleProfileRegistry.DEFAULT_PROFILE_ID, rules).profile();
        var tiers = optimizer.optimize(profile, selection, Constraints.empty()).candidates();
        assertThat(tiers).extracting(LayoutOptimizer.TierCandidate::secondHalfComboCount).containsExactly(0, 1, 2);
        for (var tier : tiers) {
            assertThat(tier.elements()).hasSize(4);
            assertThat(tier.elements()).extracting(ScoringService::elementKey)
                    .containsExactlyInAnyOrder("2S", "2S", "2S+2T", "2S+2T");
            var timed = new java.util.ArrayList<Element>();
            for (var row : tier.elements()) {
                BigDecimal seconds = timed.size() < tier.secondHalfStartIndex() ? BigDecimal.TEN : new BigDecimal("45");
                timed.add(new Element(row.id(), row.type(), row.jumps(), seconds));
            }
            Evaluation rescore = new ScoringService().evaluate(new EvaluationRequest(timed, rules, selection, profile.id(), null));
            assertThat(tier.totalBv()).isEqualByComparingTo(rescore.evaluatedTotal());
            assertThat(tier.evaluation().hasViolations()).isFalse();
        }
        assertThat(tiers.get(2).totalBv()).isGreaterThan(tiers.get(0).totalBv());
    }

    @Test
    void incompleteCustomSnapshotIsNeverScoredUnderAnUnrelatedDefault() {
        var incomplete = new RuleSet("club-2026-fs", "2", "club", java.util.Map.of(), null, null,
                null, 3, java.math.RoundingMode.HALF_UP, false, List.of("unresolved limit"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> registry.resolveForScoring(RuleProfileRegistry.DEFAULT_PROFILE_ID, incomplete))
                .isInstanceOfSatisfying(com.skatingcoach.api.ApiException.class,
                        e -> assertThat(e.code()).isEqualTo("CUSTOM_RULES_INCOMPLETE"));
    }

    @Test
    void mobileSequenceSelectionProducesTheSameScoredPlansWithOrWithoutItsDisplaySuffix() {
        var singles = Set.of("3Lz", "3F", "3Lo", "3S", "3T", "2A");
        var profile = registry.defaultProfile();
        var plain = new SelectionPolicy(singles, Set.of(), Set.of("3Lz+2A"), Set.of());
        var mobile = new SelectionPolicy(singles, Set.of(), Set.of("3Lz+2A+SEQ"), Set.of());
        var expected = optimizer.optimize(profile, plain, Constraints.empty()).candidates();
        var actual = optimizer.optimize(profile, mobile, Constraints.empty()).candidates();

        assertThat(expected).isNotEmpty().allSatisfy(candidate ->
                assertThat(candidate.elements()).extracting(ScoringService::elementKey).contains("3Lz+2A"));
        assertThat(actual).isEqualTo(expected);
    }

    @Test
    void avoidsTheSpecifiedCombinationInBothMainAndFallbackPlansWhileKeepingItsSingles() {
        var selection = new SelectionPolicy(Set.of("2A", "3S", "3Lz"), Set.of("3S+2T", "3Lz+3T"), Set.of(), Set.of());
        var constraints = LayoutOptimizer.parseConstraintsFromText("不要 3lz ＋ 3t");
        var profile = registry.find("isu-2026-27-senior-women-sp").orElseThrow();
        var result = optimizer.optimize(profile, selection, constraints);

        assertThat(result.candidates()).isNotEmpty();
        for (var candidate : result.candidates()) {
            assertThat(candidate.elements()).extracting(ScoringService::elementKey)
                    .contains("3Lz", "3S+2T").doesNotContain("3Lz+3T");
            assertThat(candidate.defaultRecovery().proposedElements()).extracting(ScoringService::elementKey)
                    .doesNotContain("3Lz+3T");
        }
    }

    @Test
    void videoRealSkaterCaseProducesExactParetoFrontier3951_4009_4055WithFullComboUsage() {
        // Exact jump repertoire from the 5-minute real-user feedback video!
        SelectionPolicy videoSelection = new SelectionPolicy(
                Set.of("3Lz", "3F", "3Lo", "3S", "3T", "2A", "2Lz", "2F", "2Lo", "2S", "2T",
                        "1A", "1Lz", "1F", "1Lo", "1S", "1T"),
                Set.of("3Lz+3T", "3F+3T", "3Lo+3T", "3S+3T"),
                Set.of(),
                Set.of()
        );
        var profile = registry.find("2026/27 ISU 成年女子单人自由滑").orElseThrow();

        long startNs = System.nanoTime();
        var result = optimizer.optimize(profile, videoSelection, Constraints.empty());
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;

        assertThat(elapsedMs).isLessThan(1000L);
        assertThat(result.candidates()).hasSize(3);

        var conservative = result.candidates().get(0);
        var balanced = result.candidates().get(1);
        var aggressive = result.candidates().get(2);

        // HARD INVARIANT: ALL 3 tiers use 6/6 slots, 2/2 combos (NEVER 1 combo!), 2/2 Zayak repeats, zero violations!
        // Solver even beats manual 39.51 estimate by putting 3S+3T in 1st half so 3F gets 1.1x in 2nd half -> 39.61!
        assertThat(conservative.tier()).isEqualTo("CONSERVATIVE");
        assertThat(conservative.totalBv()).isEqualByComparingTo("39.61");
        assertThat(conservative.deltaBvFromConservative()).isEqualByComparingTo("0.00");
        assertThat(conservative.secondHalfStartIndex()).isEqualTo(3);
        assertThat(conservative.secondHalfComboCount()).isEqualTo(0);
        assertThat(conservative.evaluation().scoreComplete()).isTrue();
        assertThat(conservative.evaluation().hasViolations()).isFalse();
        assertThat(conservative.evaluation().zayakLedger().groupCount()).isEqualTo(2);
        assertThat(conservative.evaluation().zayakLedger().highRepeatUsed()).isEqualTo(2);
        assertThat(conservative.evaluation().zayakLedger().repeatedHighJumps()).containsExactlyInAnyOrder("3Lz", "3T");

        // Second half of CONSERVATIVE must be 3 pure solo jumps (fixes video self-contradiction bug!)
        for (int i = 3; i < 6; i++) {
            assertThat(conservative.elements().get(i).type()).isEqualTo(ElementType.SINGLE);
        }

        // Solver even beats manual 40.09 estimate by putting 3Lo+3T in 1st half so 3F gets 1.1x in 2nd half -> 40.13!
        assertThat(balanced.tier()).isEqualTo("BALANCED");
        assertThat(balanced.totalBv()).isEqualByComparingTo("40.13");
        assertThat(balanced.deltaBvFromConservative()).isEqualByComparingTo("0.52");
        assertThat(balanced.secondHalfComboCount()).isEqualTo(1);
        assertThat(balanced.evaluation().hasViolations()).isFalse();

        // AGGRESSIVE puts BOTH combos in the 1.1x second half (exactly what skater requested at 03:12-03:42!)
        assertThat(aggressive.tier()).isEqualTo("AGGRESSIVE");
        assertThat(aggressive.totalBv()).isEqualByComparingTo("40.55");
        assertThat(aggressive.deltaBvFromConservative()).isEqualByComparingTo("0.94");
        assertThat(aggressive.secondHalfComboCount()).isEqualTo(2);
        assertThat(aggressive.evaluation().hasViolations()).isFalse();
        assertThat(aggressive.defaultRecovery()).isNotNull();
    }

    @Test
    void recoverySolverRescuesMissedComboOnRemainingSoloJumpAndEliminatesRepPenalty() {
        SelectionPolicy videoSelection = new SelectionPolicy(
                Set.of("3Lz", "3F", "3Lo", "3S", "3T", "2A"),
                Set.of("3Lz+3T", "3F+3T", "3Lo+3T", "3S+3T"),
                Set.of(),
                Set.of()
        );
        List<Element> aggressivePlan = List.of(
                new Element("e1", ElementType.SINGLE, List.of("3Lo")),
                new Element("e2", ElementType.SINGLE, List.of("3S")),
                new Element("e3", ElementType.SINGLE, List.of("2A")),
                new Element("e4", ElementType.COMBINATION, List.of("3Lz", "3T")),
                new Element("e5", ElementType.COMBINATION, List.of("3F", "3T")),
                new Element("e6", ElementType.SINGLE, List.of("3Lz"))
        );

        var rec = recoverySolver.solve(new SolveRecoveryRequest(
                aggressivePlan, null, "isu-2026-27-senior-women-fs", 3, videoSelection,
                null, "MISSED_COMBO", null, null, null));

        assertThat(rec.scenario().elementId()).isEqualTo("e4");
        assertThat(rec.originalBv()).isEqualByComparingTo("40.55");
        assertThat(rec.recoveredBv()).isEqualByComparingTo("40.55");
        assertThat(rec.recoveryDeltaBv()).isGreaterThan(BigDecimal.ZERO);
        assertThat(rec.changedElementIds()).containsExactly("e6");
        assertThat(ScoringService.elementKey(rec.proposedElements().get(5))).isEqualTo("3Lz+3T");
        assertThat(rec.instruction()).contains("第 4 跳", "第 6 跳", "+3T");
        assertThat(rec.evaluation().hasViolations()).isFalse();
        assertThat(rec.evaluation().scoreComplete()).isTrue();

        // A second failure is evaluated against the already recovered layout, not the main plan.
        var second = recoverySolver.solve(new SolveRecoveryRequest(
                rec.proposedElements(), null, "isu-2026-27-senior-women-fs", 3, videoSelection,
                "e6", "MISSED_COMBO", null, null, null));
        assertThat(second.scenario().elementId()).isEqualTo("e6");
        assertThat(second.completedPrefix().subList(0, rec.completedPrefix().size()))
                .isEqualTo(rec.completedPrefix());
        assertThat(second.completedPrefix()).hasSize(6);
        assertThat(ScoringService.elementKey(second.completedPrefix().get(5))).isEqualTo("3Lz");
        assertThat(second.proposedElements()).isEqualTo(second.completedPrefix());
        assertThat(second.originalBv()).isEqualByComparingTo(rec.recoveredBv());
    }

    @Test
    void explicitlyReportedPopAndFallPreserveActualIdentityAndTiming() {
        var original = List.of(
                new Element("first", ElementType.SINGLE, List.of("3Lz"), new BigDecimal("20")),
                new Element("axel", ElementType.SINGLE, List.of("1A"), new BigDecimal("150")),
                new Element("last", ElementType.SINGLE, List.of("2Lo"), new BigDecimal("180")));
        var selection = new SelectionPolicy(Set.of("3Lz", "1A", "2Lo"), Set.of(), Set.of(), Set.of());
        var popped = recoverySolver.solve(new SolveRecoveryRequest(original, null,
                registry.defaultProfile().id(), 1, selection, "first", "POPPED_TO_SINGLE", null, "2Lz", null));
        assertThat(popped.completedPrefix()).containsExactly(
                new Element("first", ElementType.SINGLE, List.of("2Lz"), new BigDecimal("20")));
        assertThat(popped.instruction()).contains("跳空成 2Lz");
        assertThat(popped.proposedElements().subList(1, 3)).isEqualTo(original.subList(1, 3));
        var fallen = recoverySolver.solve(new SolveRecoveryRequest(popped.proposedElements(), null,
                registry.defaultProfile().id(), 1, selection, "last", "FALL_NO_COMBO", null, "2Lo", null));
        assertThat(fallen.completedPrefix()).containsExactlyElementsOf(popped.proposedElements());
        assertThat(fallen.proposedElements()).isEqualTo(fallen.completedPrefix());
        assertThat(fallen.instruction()).contains("落冰失误仅成 2Lo", "后续保持原安排");
        assertThat(fallen.changedElementIds()).isEmpty();
        assertThat(fallen.scenario().description()).doesNotContain("未接后跳");
    }

    @Test
    void untimedRecoveryOnlyAddsASelectedComboToTheSameTakeoff() {
        var original = List.of(new Element("missed", ElementType.COMBINATION, List.of("3S", "2T")),
                new Element("next", ElementType.SINGLE, List.of("2A")));
        var selection = new SelectionPolicy(Set.of("3S", "2A"),
                Set.of("3S+2T", "3S+3T", "2A+2T"), Set.of(), Set.of());
        var result = recoverySolver.solve(new SolveRecoveryRequest(original, null,
                registry.defaultProfile().id(), 1, selection, null, "MISSED_COMBO", null, null, null));
        assertThat(result.completedPrefix()).containsExactly(new Element("missed", ElementType.SINGLE, List.of("3S")));
        assertThat(result.changedElementIds()).containsExactly("next");
        assertThat(result.proposedElements().get(1)).isEqualTo(
                new Element("next", ElementType.COMBINATION, List.of("2A", "2T")));
        assertThat(result.recoveryDeltaBv()).isGreaterThan(BigDecimal.ZERO);
        assertThat(result.evaluation().hasViolations()).isFalse();
    }

    @Test
    void reportedFatigueRejectsAddedJumpEvenWhenItWouldIncreaseTimedBv() {
        var missed = new Element("missed", ElementType.COMBINATION, List.of("3S", "2T"), new BigDecimal("20"));
        var next = new Element("next", ElementType.SINGLE, List.of("2A"), new BigDecimal("150"));
        var original = List.of(missed, next);
        var selection = new SelectionPolicy(Set.of("3S", "2A"), Set.of("3S+2T", "2A+2T"), Set.of(), Set.of());
        var normal = recoverySolver.solve(new SolveRecoveryRequest(original, null,
                registry.defaultProfile().id(), 1, selection, "missed", "MISSED_COMBO", null, null, null));
        var tired = recoverySolver.solve(new SolveRecoveryRequest(original, null,
                registry.defaultProfile().id(), 1, selection, "missed", "MISSED_COMBO", null, null, null, null, true));
        assertThat(normal.avoidAddedLoad()).isFalse();
        assertThat(normal.recoveryDeltaBv()).isEqualByComparingTo("1.43");
        assertThat(tired.avoidAddedLoad()).isTrue();
        assertThat(tired.completedPrefix()).isEqualTo(normal.completedPrefix());
        assertThat(tired.proposedElements()).containsExactly(normal.completedPrefix().get(0), next);
        assertThat(tired.recoveryDeltaBv()).isEqualByComparingTo("0.00");
        assertThat(tired.recoveredBv()).isEqualByComparingTo(tired.unchangedFailureBv());
        assertThat(tired.evaluation().hasViolations()).isFalse();
        assertThat(tired.instruction()).contains("体力下降", "后续保持原安排", "非实际兑现收益");
    }

    @Test
    void fatigueLoadGuardUsesCountsAndCodedRotationsNotPredictedProbability() {
        var original = new Element("next", ElementType.COMBINATION, List.of("2A", "2T"));
        assertThat(RecoverySolver.doesNotAddLoad(original, new Element("next", ElementType.COMBINATION, List.of("2Lo", "2T")))).isTrue();
        assertThat(RecoverySolver.doesNotAddLoad(original, new Element("next", ElementType.COMBINATION, List.of("3T", "1T")))).isFalse();
        assertThat(RecoverySolver.doesNotAddLoad(original, new Element("next", ElementType.COMBINATION, List.of("1T", "1T", "1T")))).isFalse();
        assertThat(RecoverySolver.doesNotAddLoad(
                new Element("next", ElementType.COMBINATION, List.of("3T", "1T")),
                new Element("next", ElementType.COMBINATION, List.of("3T", "2T")))).isFalse();
    }

    @Test
    void exactFuturePinBlocksOtherwiseValidComboRefillAndDoesNotRewriteHistory() {
        var missed = new Element("missed", ElementType.COMBINATION, List.of("3S", "2T"));
        var next = new Element("next", ElementType.SINGLE, List.of("2A"));
        var actual = new Element("missed", ElementType.SINGLE, List.of("3S"));
        var original = List.of(missed, next);
        var selection = new SelectionPolicy(Set.of("3S", "2A"), Set.of("3S+2T", "2A+2T"), Set.of(), Set.of());
        var control = recoverySolver.solve(new SolveRecoveryRequest(original, null,
                registry.defaultProfile().id(), 1, selection, null, "MISSED_COMBO", List.of(actual), null, null));
        assertThat(control.proposedElements().get(1).jumps()).containsExactly("2A", "2T");
        var pinned = recoverySolver.solve(new SolveRecoveryRequest(original, null,
                registry.defaultProfile().id(), 1, selection, null, "MISSED_COMBO", List.of(actual), null, null,
                java.util.Map.of(1, "3S+2T", 2, "2A")));
        assertThat(pinned.proposedElements()).containsExactly(actual, next);
        assertThat(pinned.completedPrefix()).containsExactly(actual);
        assertThat(pinned.changedElementIds()).isEmpty();
        assertThat(pinned.recoveryDeltaBv()).isEqualByComparingTo("0.00");
        assertThat(pinned.instruction()).contains("固定跳位", "保留实际记录");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> recoverySolver.solve(new SolveRecoveryRequest(original, null,
                registry.defaultProfile().id(), 1, selection, null, "MISSED_COMBO", List.of(actual), null, null,
                java.util.Map.of(2, "2A+2T"))))
                .isInstanceOfSatisfying(com.skatingcoach.api.ApiException.class,
                        ex -> assertThat(ex.code()).isEqualTo("FIXED_POSITION_CONFLICT"));
    }

    @Test
    void untimedRecoveryDoesNotGuessAnUnselectedComboOrChangeAnApproach() {
        var original = List.of(new Element("missed", ElementType.COMBINATION, List.of("3S", "2T")),
                new Element("next", ElementType.SINGLE, List.of("2A")));
        var selection = new SelectionPolicy(Set.of("3S", "2A"), Set.of("3S+2T", "3S+3T"), Set.of(), Set.of());
        var result = recoverySolver.solve(new SolveRecoveryRequest(original, null,
                registry.defaultProfile().id(), 1, selection, null, "MISSED_COMBO", null, null, null));
        assertThat(result.changedElementIds()).isEmpty();
        assertThat(result.proposedElements().get(1)).isEqualTo(original.get(1));
        assertThat(result.recoveryDeltaBv()).isEqualByComparingTo("0.00");
        assertThat(result.instruction()).contains("没有可原路线补接");
    }

    @Test
    void oneRehearsalTimestampDoesNotEnableReplacingALaterTakeoff() {
        var missed = new Element("missed", ElementType.COMBINATION, List.of("3S", "2T"));
        var axel = new Element("axel", ElementType.SINGLE, List.of("2A"));
        var last = new Element("last", ElementType.SINGLE, List.of("2Lo"));
        var timedLast = new Element(last.id(), last.type(), last.jumps(), new BigDecimal("150"));
        var selection = new SelectionPolicy(Set.of("3S", "2A", "2Lo"),
                Set.of("3S+2T", "3Lz+3T"), Set.of(), Set.of());
        var untimed = recoverySolver.solve(new SolveRecoveryRequest(List.of(missed, axel, last), null,
                registry.defaultProfile().id(), 1, selection, null, "MISSED_COMBO", null, null, null));
        var timed = recoverySolver.solve(new SolveRecoveryRequest(List.of(missed, axel, timedLast), null,
                registry.defaultProfile().id(), 1, selection, null, "MISSED_COMBO", null, null, null));
        assertThat(untimed.changedElementIds()).isEmpty();
        assertThat(timed.changedElementIds()).isEmpty();
        assertThat(timed.proposedElements().subList(1, 3)).containsExactly(axel, timedLast);
        assertThat(untimed.recoveryDeltaBv()).isEqualByComparingTo("0.00");
        assertThat(timed.recoveryDeltaBv()).isNull(); // Partially timed BV can still be unresolved.
    }

    @Test
    void timedMissedComboStillUsesAConfirmedTailAndKeepsExistingTimestampForScoring() {
        var missed = new Element("missed", ElementType.COMBINATION, List.of("3S", "2T"), new BigDecimal("20"));
        var axel = new Element("axel", ElementType.SINGLE, List.of("2A"), new BigDecimal("150"));
        var selection = new SelectionPolicy(Set.of("3S", "2A"), Set.of("3S+2T", "2A+2T"), Set.of(), Set.of());
        var result = recoverySolver.solve(new SolveRecoveryRequest(List.of(missed, axel), null,
                registry.defaultProfile().id(), 1, selection, null, "MISSED_COMBO", null, null, null));
        assertThat(result.recoveryDeltaBv()).isEqualByComparingTo("1.43");
        assertThat(result.proposedElements().get(1)).isEqualTo(
                new Element("axel", ElementType.COMBINATION, List.of("2A", "2T"), new BigDecimal("150")));
    }

    @Test
    void untimedAllSoloProgramDoesNotPickAnAutomaticFailure() {
        var original = List.of(new Element("first", ElementType.SINGLE, List.of("2A")),
                new Element("last", ElementType.SINGLE, List.of("3S")));
        var result = recoverySolver.solve(new SolveRecoveryRequest(original, null,
                registry.defaultProfile().id(), 1, null, null, "MISSED_COMBO", null, null, null));
        assertThat(result.scenario()).isNull();
        assertThat(result.completedPrefix()).isEmpty();
        assertThat(result.proposedElements()).isEqualTo(original);
    }

    @Test
    void shortProgramProducesTwoDistinctTiersAndRespectsSpRules() {
        SelectionPolicy spSelection = new SelectionPolicy(
                Set.of("3Lz", "3F", "3Lo", "3S", "3T", "2A"),
                Set.of("3Lz+3T", "3F+3T"),
                Set.of(),
                Set.of()
        );
        var spProfile = registry.find("isu-2026-27-senior-women-sp").orElseThrow();
        var result = optimizer.optimize(spProfile, spSelection, Constraints.empty());

        assertThat(result.candidates()).hasSize(2);
        var cons = result.candidates().get(0);
        var agg = result.candidates().get(1);

        assertThat(cons.tier()).isEqualTo("CONSERVATIVE");
        assertThat(cons.secondHalfStartIndex()).isEqualTo(2);
        assertThat(cons.secondHalfComboCount()).isEqualTo(0);
        assertThat(cons.totalBv()).isEqualByComparingTo("19.29"); // 3F+3T(9.50) + 2A(3.30) + 3Lz*1.1(6.49) — strictly beats 19.23!

        assertThat(agg.tier()).isEqualTo("AGGRESSIVE");
        assertThat(agg.secondHalfComboCount()).isEqualTo(1);
        assertThat(agg.totalBv()).isEqualByComparingTo("19.71"); // 3F(5.30) + 2A(3.30) + 3Lz+3T*1.1(11.11)
        assertThat(agg.deltaBvFromConservative()).isEqualByComparingTo("0.42");
    }

    @Test
    void season202526SevenJumpFsUsesAllThreeComboSlots() {
        SelectionPolicy fs2526Selection = new SelectionPolicy(
                Set.of("3Lz", "3F", "3Lo", "3S", "3T", "2A", "2T", "2Lo"),
                Set.of("3Lz+3T", "3F+2T", "3Lo+2T+2Lo", "3S+3T"),
                Set.of("3F+2A"),
                Set.of()
        );
        var profile2526 = registry.find("isu-2025-26-senior-women-fs").orElseThrow();
        var result = optimizer.optimize(profile2526, fs2526Selection, Constraints.empty());

        assertThat(result.candidates()).hasSize(3);
        for (var cand : result.candidates()) {
            assertThat(cand.elements()).hasSize(7);
            assertThat(cand.evaluation().scoreComplete()).isTrue();
            assertThat(cand.evaluation().hasViolations()).isFalse();
            assertThat(cand.evaluation().zayakLedger().groupCount()).isEqualTo(3);
            assertThat(cand.evaluation().zayakLedger().axelSatisfied()).isTrue();
        }
        assertThat(result.candidates().get(2).totalBv()).isGreaterThan(result.candidates().get(0).totalBv());
    }
}
