package com.skatingcoach.planning;

import static com.skatingcoach.planning.ConstrainedLayoutSolver.*;
import static com.skatingcoach.scoring.ScoringModels.*;
import static org.assertj.core.api.Assertions.*;

import com.skatingcoach.api.ApiException;
import com.skatingcoach.api.JumpCatalogController;
import com.skatingcoach.scoring.RuleProfileRegistry;
import com.skatingcoach.scoring.ScoringService;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;

class LayoutAuditTest {
    private final RuleProfileRegistry registry = new RuleProfileRegistry();
    private final LayoutOptimizer optimizer = new LayoutOptimizer(registry, new RecoverySolver(registry));
    private final ConstrainedLayoutSolver solver = new ConstrainedLayoutSolver(registry);
    private static final String ID = RuleProfileRegistry.DEFAULT_PROFILE_ID;
    private static final SelectionPolicy CHOICES = new SelectionPolicy(
            Set.of("3Lz", "3F", "3Lo", "3S", "3T", "2A", "2Lz", "2F", "2Lo", "2S", "2T"),
            Set.of("3Lz+3T", "3F+3T", "3Lo+3T", "3S+3T"), Set.of(), Set.of());

    private List<LayoutOptimizer.TierCandidate> recommend(String note, SelectionPolicy selection) {
        return optimizer.optimize(registry.defaultProfile(), selection, LayoutOptimizer.parseConstraintsFromText(note)).candidates();
    }

    @Test void mainRouteNeverRelaxesExplicitRequirementsOrRecommendsAnIllegalFallback() {
        for (var situation : List.of("必须用4T", "必须3Lz+3T，同时禁用3Lz+3T", "把3A固定在第二跳", "2A固定在第7跳")) {
            assertThat(recommend(situation, CHOICES)).as(situation).isEmpty();
        }
        assertThat(recommend("", new SelectionPolicy(Set.of("3S"), Set.of(), Set.of(), Set.of()))).isEmpty();
        assertThat(recommend("必须用 2T", CHOICES)).isNotEmpty().allSatisfy(t ->
                assertThat(t.elements()).extracting(ScoringService::elementKey).contains("2T"));
    }

    @Test void pinsSurviveAllReturnedTiersAndTheDefaultRecoveryButPreferencesStaySoft() {
        var tiers = recommend("把 2A 固定在第一跳，3Lz＋3T 固定在第 2 跳，第六跳固定 3S", CHOICES);
        assertThat(tiers).isNotEmpty().allSatisfy(t -> {
            assertThat(t.elements()).extracting(ScoringService::elementKey)
                    .startsWith("2A", "3Lz+3T").endsWith("3S");
            assertThat(t.evaluation().hasViolations()).isFalse();
            assertThat(t.defaultRecovery().proposedElements()).extracting(ScoringService::elementKey)
                    .startsWith("2A").endsWith("3S");
            var score = new ScoringService().evaluate(new EvaluationRequest(t.elements(),
                    registry.defaultProfile().ruleSet(), CHOICES, ID, t.secondHalfStartIndex()));
            assertThat(score.evaluatedTotal()).isEqualByComparingTo(t.totalBv());
        });
        assertThat(recommend("第一跳想放 4T", CHOICES)).isNotEmpty();
        assertThat(recommend("把 3Lz+3T 固定在第一跳，3F+3T 固定在第六跳", CHOICES))
                .hasSize(1).allMatch(t -> t.secondHalfComboCount() == 1);
    }

    @Test void everyDivisionCanReplayItsDefaultTypicalAndFullRosterRecommendations() {
        var catalog = new JumpCatalogController(registry);
        var full = catalog.jumps().stream().map(JumpCatalogController.JumpOption::code).toList();
        for (var profile : registry.list()) {
            checkRecommendations(profile, null);
            for (var singles : List.of(CHOICES.selectedSingles().stream().sorted().toList(), full)) {
                var combinations = new LinkedHashSet<String>();
                var sequences = new LinkedHashSet<String>();
                var request = new JumpCatalogController.CombinationSuggestRequest(singles, profile.id(), null);
                for (var item : catalog.suggestCombinations(request).items()) {
                    var check = catalog.validateCombination(
                            new JumpCatalogController.CombinationValidateRequest(item.key(), profile.id()));
                    assertThat(check.valid()).as("%s %s", profile.id(), item.key()).isTrue();
                    assertThat(check.type()).isEqualTo(item.type());
                    assertThat(check.baseValue()).isEqualByComparingTo(item.baseValue());
                    (item.type() == ElementType.SEQUENCE ? sequences : combinations).add(item.key());
                }
                checkRecommendations(profile, new SelectionPolicy(Set.copyOf(singles), combinations, sequences, Set.of()));
            }
        }
    }

    private void checkRecommendations(RuleProfileRegistry.RuleProfile profile, SelectionPolicy selection) {
        var tiers = optimizer.optimize(profile, selection, null).candidates();
        assertThat(tiers).as(profile.id()).isNotEmpty().allSatisfy(t -> {
            assertThat(t.elements()).hasSize(profile.maxElements());
            var replay = new ScoringService().evaluate(new EvaluationRequest(t.elements(), profile.ruleSet(),
                    selection, profile.id(), t.secondHalfStartIndex()));
            assertThat(replay.hasViolations()).isFalse();
            assertThat(replay.scoreComplete()).isTrue();
            assertThat(replay.checksComplete()).isTrue();
            assertThat(replay.evaluatedTotal()).isEqualByComparingTo(t.totalBv());
        });
    }

    @Test void smallSearchMatchesIndependentEnumerationOfAllOrdersAndTies() {
        // Integer hundredths, with no calls into ScoringService for either legality or arithmetic.
        // One solo Axel required. A second same solo triple would be +REP. Doubles have a limit of two.
        var codes = List.of("2A", "2Lo", "3S", "3S+2T");
        int[] base = {330, 170, 430, 560};
        for (int mask = 1; mask < 16; mask++) {
            var solos = new TreeSet<String>();
            for (int n = 0; n < 3; n++) if ((mask & 1 << n) != 0) solos.add(codes.get(n));
            var combos = (mask & 8) != 0 ? Set.of("3S+2T") : Set.<String>of();
            var selection = new SelectionPolicy(solos, combos, Set.of(), Set.of());
            for (int split = 0; split <= 3; split++) {
                for (int pin : new int[]{-1, 0, 3}) {
                    if (pin >= 0 && (mask & 1 << pin) == 0) continue;
                    var fixed = pin < 0 ? Map.<Integer,String>of() : Map.of(2, codes.get(pin));
                    var condition = new Conditions(null, null, null, fixed);
                    var result = solver.solve(new Input(ID, null, selection, 3, split, condition));
                    var expected = new ArrayList<Integer>();
                    for (int a = 0; a < 4; a++) for (int b = 0; b < 4; b++) for (int c = 0; c < 4; c++) {
                        if (pin >= 0 && b != pin) continue;
                        if ((mask & 1 << a) == 0 || (mask & 1 << b) == 0 || (mask & 1 << c) == 0) continue;
                        var order = List.of(a, b, c);
                        if (!order.contains(0) || Collections.frequency(order, 0) > 2
                                || Collections.frequency(order, 2) > 1) continue;
                        int total = 0;
                        for (int i = 0; i < 3; i++) total += base[order.get(i)] * (i < split ? 10 : 11) / 10;
                        expected.add(total);
                    }
                    expected.sort(Comparator.reverseOrder());
                    String label = mask + " split=" + split + " pin=" + pin;
                    assertThat(result.searchComplete()).as(label).isTrue();
                    assertThat(result.outcome()).as(label).isEqualTo(expected.isEmpty() ? Outcome.NO_LEGAL_LAYOUT : Outcome.FOUND);
                    assertThat(result.candidates()).as(label).extracting(c -> c.evaluation().evaluatedTotal().movePointRight(2).intValueExact())
                            .containsExactlyElementsOf(expected.stream().limit(3).toList());
                }
            }
        }
    }

    @Test void threeGroupSeasonCanRequireExactlyTwoGroupsInTheSecondHalf() {
        var profile = registry.find("isu-2025-26-senior-women-fs").orElseThrow();
        var selection = new SelectionPolicy(Set.of("3S", "3F", "3Lo", "2A", "2Lo", "2T"),
                Set.of("3Lz+3T", "3F+2T", "3S+2Lo"), Set.of(), Set.of());
        var pins = LayoutOptimizer.parseConstraintsFromText("第一跳固定3Lz+3T，第5跳固定3F+2T，第6跳固定3S+2Lo，第7跳固定2A");
        var result = optimizer.optimize(profile, selection, pins).candidates();
        assertThat(result).hasSize(1).allSatisfy(t -> {
            assertThat(t.secondHalfComboCount()).isEqualTo(2);
            assertThat(t.elements()).extracting(ScoringService::elementKey)
                    .startsWith("3Lz+3T").endsWith("3F+2T", "3S+2Lo", "2A");
            assertThat(t.evaluation().hasViolations()).isFalse();
        });
    }

    @Test void recoveryRejectsStaleTargetsAndNeverGuessesAnUnknownHighestScoringGroup() {
        var rows = List.of(new Element("a", ElementType.COMBINATION, List.of("3Lz", "3T"), BigDecimal.TEN),
                new Element("b", ElementType.COMBINATION, List.of("3F", "3T")),
                new Element("c", ElementType.SINGLE, List.of("2A"), BigDecimal.valueOf(150)));
        var recovery = new RecoverySolver(registry);
        var unknown = recovery.solve(new SolveRecoveryRequest(rows, null, ID, 1, CHOICES, null,
                "MISSED_COMBO", null, null, null));
        assertThat(unknown.scenario()).isNull();
        assertThat(unknown.recoveryDeltaBv()).isNull();
        assertThat(unknown.proposedElements()).isEqualTo(rows);
        assertThatThrownBy(() -> recovery.solve(new SolveRecoveryRequest(rows, null, ID, 1, CHOICES,
                "deleted", "MISSED_COMBO", null, null, null)))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("FAILURE_ELEMENT_NOT_FOUND"));
        var manual = recovery.solve(new SolveRecoveryRequest(rows, null, ID, 1, CHOICES, "b",
                "MISSED_COMBO", null, null, null));
        assertThat(manual.scenario().position()).isEqualTo(2);
        assertThat(manual.recoveryDeltaBv()).isNull();
    }

    @Test void incompleteOrMalformedRulesAndUnconfirmedSequencesCannotLeakIntoCandidates() {
        var bad = new SelectionPolicy(Set.of("2A", "3F"), Set.of(), Set.of("3F+2T+SEQ"), Set.of());
        assertThat(solver.solve(new Input(ID, null, bad, 2, 1, null)).outcome()).isEqualTo(Outcome.INPUT_CONFLICT);
        var soloSeq = new SelectionPolicy(Set.of("2A+SEQ", "3F"), Set.of(), Set.of(), Set.of());
        assertThat(solver.solve(new Input(ID, null, soloSeq, 2, 1, null)).outcome()).isEqualTo(Outcome.INPUT_CONFLICT);
        var missingBase = new HashMap<String,BigDecimal>();
        missingBase.put("2A", null);
        var incomplete = new RuleSet("club", "v1", "club", missingBase, BonusRule.none(), BigDecimal.ONE,
                null, 2, java.math.RoundingMode.HALF_UP, true, List.of());
        var selection = new SelectionPolicy(Set.of("2A"), Set.of(), Set.of(), Set.of());
        assertThat(solver.solve(new Input(null, incomplete, selection, 1, 0, null)).outcome())
                .isEqualTo(Outcome.RULES_UNRESOLVED);
    }

    @Test void plannedConnectionsAgreeAcrossCatalogStructuredSearchAndRecommendations() {
        var catalog = new JumpCatalogController();
        var valid = Set.of("3Lz+2T", "3Lz+1Eu+2S", "3Lz+2A+SEQ", "3Lz+1Eu+2A");
        for (String key : List.of("3Lz+3F", "3Lz+2S", "3Lz+1Eu+2T", "3Lz+1Eu+2A+SEQ",
                "3Lz+2T+SEQ", "3Lz+2T", "3Lz+1Eu+2S", "3Lz+2A+SEQ", "3Lz+1Eu+2A")) {
            var check = catalog.validateCombination(new JumpCatalogController.CombinationValidateRequest(key, ID));
            assertThat(check.valid()).as(key).isEqualTo(valid.contains(key));
            boolean sequence = key.endsWith("+SEQ");
            var selection = new SelectionPolicy(CHOICES.selectedSingles(), sequence ? Set.of() : Set.of(key),
                    sequence ? Set.of(key) : Set.of(), Set.of());
            var pins = new Conditions(null, null, null, Map.of(1, "2A", 2, key));
            var result = solver.solve(new Input(ID, null, selection, 2, 1, pins));
            assertThat(result.outcome()).as(key).isEqualTo(check.valid() ? Outcome.FOUND : Outcome.INPUT_CONFLICT);
            assertThat(recommend("第2跳固定" + key, selection).isEmpty()).as(key).isEqualTo(!check.valid());
        }
    }

    @Test void recoveryWillNotAddAnUnplannableOrMarkedTail() {
        var rows = List.of(new Element("a", ElementType.COMBINATION, List.of("3S", "2T")),
                new Element("b", ElementType.SINGLE, List.of("2A")));
        var selection = new SelectionPolicy(Set.of("3S", "2A"), Set.of("3S+2T", "2A+3F", "2A+3T<", "2A+2T"),
                Set.of(), Set.of());
        var solved = new RecoverySolver(registry).solve(new SolveRecoveryRequest(rows, null, ID, 1, selection,
                null, "MISSED_COMBO", null, null, null));
        assertThat(solved.proposedElements()).extracting(ScoringService::elementKey).containsExactly("3S", "2A+2T");
    }
}
