package com.skatingcoach.planning;

import static com.skatingcoach.planning.ConstrainedLayoutSolver.*;
import static com.skatingcoach.scoring.ScoringModels.*;
import static org.assertj.core.api.Assertions.*;

import com.skatingcoach.scoring.RuleProfileRegistry;
import com.skatingcoach.scoring.ScoringService;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.*;

class ConstrainedLayoutSolverTest {
    private final RuleProfileRegistry rules = new RuleProfileRegistry();
    private final ConstrainedLayoutSolver solver = new ConstrainedLayoutSolver(rules);
    private static final String PROFILE = RuleProfileRegistry.DEFAULT_PROFILE_ID;
    private static final SelectionPolicy CHOICES =
            new SelectionPolicy(Set.of("2A", "3S", "2Lo"), Set.of("3S+2T"), Set.of(), Set.of());

    private static Input input(SelectionPolicy choices, Conditions hard) {
        return new Input(PROFILE, null, choices, 3, 1, hard);
    }

    @Test void requiresAGivenElementAndPinsAnAxelWithoutCreatingTimestamps() {
        var result = solver.solve(input(CHOICES, new Conditions(
                Set.of("3S+2T"), Set.of("3S"), Set.of(), Map.of(1,"2a"))));
        assertThat(result.outcome()).isEqualTo(Outcome.FOUND);
        assertThat(result.searchComplete()).isTrue();
        assertThat(result.candidates()).allSatisfy(c -> {
            assertThat(c.elements()).extracting(ScoringService::elementKey)
                    .startsWith("2A").contains("3S+2T").doesNotContain("3S");
            assertThat(c.elements()).allMatch(e -> e.plannedStartSeconds() == null);
            assertThat(c.evaluation().hasViolations()).isFalse();
            var rescore = new ScoringService().evaluate(new EvaluationRequest(
                    c.elements(), rules.defaultProfile().ruleSet(), CHOICES, PROFILE, 1));
            assertThat(c.evaluation().evaluatedTotal()).isEqualByComparingTo(rescore.evaluatedTotal());
        });
    }

    @Test void distinguishesUnselectedRequiredActionsFromDirectContradictions() {
        var unselected = solver.solve(input(CHOICES, new Conditions(Set.of("4T"), null, null, null)));
        assertThat(unselected.outcome()).isEqualTo(Outcome.INPUT_CONFLICT);
        assertThat(unselected.issues()).containsExactly(new Issue("REQUIRED_OR_FIXED_ACTION_NOT_SELECTED", "4T"));
        var conflict = solver.solve(input(CHOICES, new Conditions(Set.of("3S+2T"), null, Set.of("2T"), null)));
        assertThat(conflict.outcome()).isEqualTo(Outcome.INPUT_CONFLICT);
        assertThat(conflict.issues()).containsExactly(new Issue("REQUIRED_OR_FIXED_ACTION_FORBIDDEN", "3S+2T"));
        assertThat(conflict.visitedNodes()).isZero();
    }

    @Test void cannotFallbackToIllegalNoAxelAndDoesNotConfuseBudgetWithExhaustiveSearch() {
        var onlySalchow = new SelectionPolicy(Set.of("3S"), null, null, null);
        var noAxel = solver.solve(input(onlySalchow, null));
        assertThat(noAxel.outcome()).isEqualTo(Outcome.NO_LEGAL_LAYOUT);
        assertThat(noAxel.searchComplete()).isTrue();
        assertThat(noAxel.candidates()).isEmpty();
        var timedOut = solver.solve(input(CHOICES, null), 1);
        assertThat(timedOut.outcome()).isEqualTo(Outcome.SEARCH_BUDGET_EXHAUSTED);
        assertThat(timedOut.searchComplete()).isFalse();
    }

    @Test void rejectsUnknownRulesInsteadOfUsingEstimatedDefault() {
        assertThat(solver.solve(new Input("not-a-rule", null, CHOICES, 3, 1, null)).outcome())
                .isEqualTo(Outcome.RULES_UNRESOLVED);
        assertThat(solver.solve(new Input(PROFILE, null, null, 3, 1, null)).outcome())
                .isEqualTo(Outcome.INPUT_CONFLICT);
    }

    @Test void findsAValidFullProgramWithinABoundedLargeSearch() {
        var choices = new SelectionPolicy(Set.of("3Lz","3F","3Lo","3S","3T","2A","2Lz","2F","2Lo","2S","2T"),
                Set.of("3Lz+3T","3F+3T","3Lo+3T","3S+3T"), Set.of(), Set.of());
        var result = solver.solve(new Input(PROFILE, null, choices, null, 3,
                new Conditions(Set.of("3S+3T"), null, null, Map.of(1,"2A"))));
        assertThat(result.outcome()).isEqualTo(Outcome.FOUND);
        assertThat(result.searchComplete()).isFalse();
        assertThat(result.visitedNodes()).isEqualTo(MAX_NODES);
        assertThat(result.candidates()).allSatisfy(c -> {
            assertThat(c.elements()).hasSize(6).extracting(ScoringService::elementKey).startsWith("2A").contains("3S+3T");
            assertThat(c.evaluation().hasViolations()).isFalse();
        });
    }

    @Test void lateFatigueCanSurfaceLowerBvBeforeTheCutWithoutMovingThePin() {
        var hard = new Conditions(null, null, null, Map.of(1, "2A"));
        var bv = solver.solve(input(CHOICES, hard));
        assertThat(bv.candidates()).hasSize(3).allSatisfy(c -> {
            assertThat(c.preferenceFit()).isNull();
            assertThat(c.elements().subList(1, 3)).anyMatch(e -> !ScoringService.elementKey(e).equals("2Lo"));
        });
        var prefs = new Preferences(Set.of(), Set.of("2a", "3s", "3s+2t"));
        var preferred = solver.solve(new Input(PROFILE, null, CHOICES, 3, 1, hard, prefs));
        assertThat(preferred.outcome()).isEqualTo(Outcome.FOUND);
        assertThat(preferred.searchComplete()).isTrue();
        assertThat(preferred.candidates()).allSatisfy(c -> {
            assertThat(c.elements()).extracting(ScoringService::elementKey).startsWith("2A");
            assertThat(c.evaluation().hasViolations()).isFalse();
        });
        var best = preferred.candidates().get(0);
        assertThat(best.elements()).extracting(ScoringService::elementKey).containsExactly("2A", "2Lo", "2Lo");
        assertThat(best.preferenceFit()).isEqualTo(new PreferenceFit(0, 0));
        assertThat(best.evaluation().evaluatedTotal()).isLessThan(bv.candidates().get(0).evaluation().evaluatedTotal());
        assertThat(bv.candidates()).noneMatch(c -> c.elements().equals(best.elements()));
        assertThat(solver.solve(new Input(PROFILE, null, CHOICES, 3, 1, hard,
                new Preferences(Set.of(), Set.of())))).isEqualTo(bv);
    }

    @Test void aStabilityPreferenceNeverOverridesRequiredOrExactGroupMatching() {
        var hard = new Conditions(Set.of("3S+2T"), null, null, Map.of(1, "2A"));
        var preferred = solver.solve(new Input(PROFILE, null, CHOICES, 3, 1, hard,
                new Preferences(Set.of("3S", "2Lo"), Set.of())));
        assertThat(preferred.candidates()).isNotEmpty();
        var best = preferred.candidates().get(0);
        assertThat(best.elements()).extracting(ScoringService::elementKey).startsWith("2A").contains("3S+2T");
        assertThat(best.preferenceFit().lessStableCount()).isZero();
        var malformed = solver.solve(new Input(PROFILE, null, CHOICES, 3, 1, hard,
                new Preferences(Set.of("not-a-jump"), null)));
        assertThat(malformed.issues()).containsExactly(new Issue("INVALID_PREFERENCE_ACTION", "not-a-jump"));
    }

    @Test void explainsTheExactPositionsAndActionsWithoutInventingTimes() {
        var hard = new Conditions(null, null, null, Map.of(1, "2A", 2, "3S+2T", 3, "2Lo"));
        var result = solver.solve(new Input(PROFILE, null, CHOICES, 3, 1, hard,
                new Preferences(Set.of("3s+2t", "3s"), Set.of("2a", "3s+2t"))));
        assertThat(result.outcome()).isEqualTo(Outcome.FOUND);
        var candidate = result.candidates().get(0);
        var match = new PreferenceMatch(2, "3S+2T");
        assertThat(candidate.preferenceDetails()).isEqualTo(new PreferenceDetails(List.of(match), List.of(match)));
        assertThat(candidate.preferenceFit()).isEqualTo(new PreferenceFit(1, 1));
        assertThat(candidate.elements()).allMatch(e -> e.plannedStartSeconds() == null);
        assertThat(solver.solve(input(CHOICES, hard)).candidates().get(0).preferenceDetails()).isNull();
        var soloOnly = solver.solve(new Input(PROFILE, null, CHOICES, 3, 1, hard,
                new Preferences(Set.of("3S"), Set.of("2A"))));
        assertThat(soloOnly.candidates().get(0).preferenceDetails())
                .isEqualTo(new PreferenceDetails(List.of(), List.of()));
    }

    @Test void prunesOnlyDominatedPreferencePrefixesAndKeepsExhaustiveTopThree() {
        var choices = new SelectionPolicy(Set.of("3Lz", "3F", "3Lo", "3S", "3T", "2A", "2Lz", "2Lo", "2S"),
                Set.of(), Set.of(), Set.of());
        var hard = new Conditions(null, null, null, Map.of(1, "2A"));
        var prefs = new Preferences(Set.of("3Lz", "3F", "3Lo", "3S", "3T", "2Lz"), Set.of("2A"));
        var request = new Input(PROFILE, null, choices, 5, 2, hard, prefs);
        var reference = solver.solve(request, MAX_NODES, false);
        var pruned = solver.solve(request);
        assertThat(reference.searchComplete()).isTrue();
        assertThat(pruned.searchComplete()).isTrue();
        assertThat(pruned.candidates()).hasSize(3).isEqualTo(reference.candidates());
        assertThat(pruned.visitedNodes()).isLessThan(reference.visitedNodes() / 2);
        assertThat(pruned.candidates()).allSatisfy(c -> assertThat(ScoringService.elementKey(c.elements().get(0))).isEqualTo("2A"));
        var noPreference = new Input(PROFILE, null, choices, 5, 2, hard);
        assertThat(solver.solve(noPreference)).isEqualTo(solver.solve(noPreference, MAX_NODES, false));
    }

    @Test void accountsForUpcomingLockedPenaltiesWithoutChangingExhaustiveWinners() {
        var choices = new SelectionPolicy(Set.of("3Lz", "3F", "3Lo", "3S", "3T", "2A", "2Lz", "2Lo", "2S"),
                Set.of(), Set.of(), Set.of());
        var hard = new Conditions(null, null, null, Map.of(1, "2A", 5, "3Lz"));
        var prefs = new Preferences(Set.of("3Lz", "3F", "3Lo"), Set.of("2A", "3Lz", "3S"));
        var input = new Input(PROFILE, null, choices, 5, 2, hard, prefs);
        var exhaustive = solver.solve(input, MAX_NODES, false);
        var optimized = solver.solve(input);
        assertThat(exhaustive.searchComplete()).isTrue();
        assertThat(optimized.searchComplete()).isTrue();
        assertThat(optimized.candidates()).hasSize(3).isEqualTo(exhaustive.candidates());
        assertThat(optimized.visitedNodes()).isLessThan(exhaustive.visitedNodes() / 2);
        var fixedMatch = new PreferenceMatch(5, "3Lz");
        assertThat(optimized.candidates()).allSatisfy(c -> {
            assertThat(ScoringService.elementKey(c.elements().get(0))).isEqualTo("2A");
            assertThat(c.preferenceFit()).isEqualTo(new PreferenceFit(1, 1));
            assertThat(c.preferenceDetails()).isEqualTo(
                    new PreferenceDetails(List.of(fixedMatch), List.of(fixedMatch)));
        });
    }

    @Test void preferredActionSurfacesLowerBvBeforeCutAndCannotOverrideOtherPreferencesOrHardRules() {
        var choices = new SelectionPolicy(Set.of("2A", "3S", "2Lo", "2F", "2Lz"), Set.of("3S+2T"), Set.of(), Set.of());
        var hard = new Conditions(null, null, null, Map.of(1, "2A"));
        var base = solver.solve(new Input(PROFILE, null, choices, 2, 1, hard));
        var positive = new Preferences(null, null, Set.of("2lo"));
        var requested = new Input(PROFILE, null, choices, 2, 1, hard, positive);
        var result = solver.solve(requested);
        assertThat(result.searchComplete()).isTrue();
        var best = result.candidates().get(0);
        assertThat(best.elements()).extracting(ScoringService::elementKey).containsExactly("2A", "2Lo");
        assertThat(best.evaluation().evaluatedTotal()).isLessThan(base.candidates().get(0).evaluation().evaluatedTotal());
        assertThat(best.preferenceFit()).isEqualTo(new PreferenceFit(0, 0, 1, 1));
        assertThat(best.preferenceDetails().preferredActions()).containsExactly(new PreferenceMatch(2, "2Lo"));
        assertThat(base.candidates()).noneMatch(c -> c.elements().equals(best.elements()));
        var unstable = solver.solve(new Input(PROFILE, null, choices, 2, 1, hard,
                new Preferences(Set.of("2Lo"), null, Set.of("2Lo"))));
        assertThat(unstable.candidates().get(0).preferenceFit()).isEqualTo(new PreferenceFit(0, 0, 0, 1));
        var banned = solver.solve(new Input(PROFILE, null, choices, 2, 1,
                new Conditions(null, null, Set.of("2Lo"), Map.of(1,"2A")), positive));
        assertThat(banned.candidates()).allSatisfy(c -> {
            assertThat(c.elements()).extracting(ScoringService::elementKey).doesNotContain("2Lo");
            assertThat(c.preferenceFit().preferredActionCount()).isZero();
            assertThat(c.preferenceFit().preferredActionTotal()).isEqualTo(1);
        });
    }

    @Test void preferredFullActionsCountOnlyOnceAndDoNotMatchComponents() {
        var pins = new Conditions(null, null, null, Map.of(1, "2A", 2, "2Lo", 3, "2Lo"));
        var repeated = solver.solve(new Input(PROFILE, null, CHOICES, 3, 1, pins,
                new Preferences(null, null, Set.of("2Lo")))).candidates().get(0);
        assertThat(repeated.preferenceFit()).isEqualTo(new PreferenceFit(0, 0, 1, 1));
        assertThat(repeated.preferenceDetails().preferredActions()).containsExactly(new PreferenceMatch(2, "2Lo"));
        var combination = new Conditions(null, null, null, Map.of(1, "2A", 2, "3S+2T"));
        var exact = solver.solve(new Input(PROFILE, null, CHOICES, 2, 1, combination,
                new Preferences(null, null, Set.of("3S", "3S+2T")))).candidates().get(0);
        assertThat(exact.preferenceFit()).isEqualTo(new PreferenceFit(0, 0, 1, 2));
        assertThat(exact.preferenceDetails().preferredActions()).containsExactly(new PreferenceMatch(2, "3S+2T"));
    }

    @Test void positivePreferencePrefixBoundAgreesWithExhaustiveSearch() {
        var choices = new SelectionPolicy(Set.of("3Lz","3F","3Lo","3S","3T","2A","2Lz","2Lo","2S"),
                Set.of(), Set.of(), Set.of());
        var hard = new Conditions(null, null, null, Map.of(1,"2A", 5,"3Lz"));
        var request = new Input(PROFILE, null, choices, 5, 2, hard,
                new Preferences(Set.of("3F"), Set.of("3Lo"), Set.of("2Lo","2S","3Lz")));
        var reference = solver.solve(request, MAX_NODES, false);
        var result = solver.solve(request);
        assertThat(reference.searchComplete()).isTrue();
        assertThat(result.searchComplete()).isTrue();
        assertThat(result.candidates()).isEqualTo(reference.candidates());
        assertThat(result.visitedNodes()).isLessThan(reference.visitedNodes());
    }

    @Test void equalsIndependentExhaustiveOracleAndIsStableAcrossInputOrder() {
        var singles = List.of("2A", "3S", "2Lo");
        var selection = new SelectionPolicy(new LinkedHashSet<>(singles), Set.of(), Set.of(), Set.of());
        var scoring = new ScoringService();
        BigDecimal best = BigDecimal.ZERO;
        for (String a : singles) for (String b : singles) for (String c : singles) {
            var rows = List.of(new Element("a", ElementType.SINGLE, List.of(a)),
                               new Element("b", ElementType.SINGLE, List.of(b)),
                               new Element("c", ElementType.SINGLE, List.of(c)));
            var ev = scoring.evaluate(new EvaluationRequest(rows, rules.defaultProfile().ruleSet(), selection, PROFILE, 1));
            if (!ev.hasViolations() && ev.scoreComplete() && ev.checksComplete()) best = best.max(ev.evaluatedTotal());
        }
        var first = solver.solve(input(selection, null));
        var reversed = new SelectionPolicy(new LinkedHashSet<>(List.of("2Lo","3S","2A")), Set.of(), Set.of(), Set.of());
        assertThat(first.outcome()).isEqualTo(Outcome.FOUND);
        assertThat(first.searchComplete()).isTrue();
        assertThat(first.candidates().get(0).evaluation().evaluatedTotal()).isEqualByComparingTo(best);
        assertThat(solver.solve(input(reversed, null))).isEqualTo(first);
    }
}
