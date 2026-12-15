package com.skatingcoach.scoring;

import static com.skatingcoach.scoring.ScoringModels.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.skatingcoach.api.ScoringController;
import com.skatingcoach.planning.RecoverySolver;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IsuRuleAuditTest {
    private final RuleProfileRegistry registry = new RuleProfileRegistry();
    private final ScoringController api = new ScoringController(registry, new RecoverySolver(registry));
    private static final String FS = RuleProfileRegistry.DEFAULT_PROFILE_ID;

    private static List<Element> program(String... codes) {
        var rows = new ArrayList<Element>();
        for (String code : codes) {
            var jumps = List.of(code.split("\\+"));
            var type = jumps.size() == 1 ? ElementType.SINGLE
                    : ScoringService.isSequenceJumps(jumps) ? ElementType.SEQUENCE : ElementType.COMBINATION;
            rows.add(new Element("e" + (rows.size() + 1), type, jumps));
        }
        return rows;
    }

    private Evaluation score(String id, String... codes) {
        return api.evaluate(new EvaluationRequest(program(codes), null, null, id, codes.length));
    }

    @Test void allSixteenProfilesRespectTheirClockBoundaryWindowAndDraftSplit() {
        for (var profile : registry.list()) {
            var id = profile.id();
            boolean sp = id.endsWith("-sp");
            int boundary = sp ? 80 : id.contains("junior") ? 105 : 120;
            int window = sp ? 1 : 3;
            var rows = new ArrayList<Element>();
            for (int i = 0; i <= window; i++) {
                rows.add(new Element("r" + i, ElementType.SINGLE, List.of(List.of("3S", "3T", "3Lo", "2A").get(i)),
                        BigDecimal.valueOf(boundary + i)));
            }
            var response = api.evaluate(new EvaluationRequest(rows, null, null, id, rows.size()));
            assertThat(response.elements().get(0).bonusApplied()).as(id).isFalse();
            assertThat(response.elements().subList(1, rows.size())).allMatch(r -> Boolean.TRUE.equals(r.bonusApplied()));
            for (String offset : List.of("-0.001", "0", "0.001")) {
                var start = BigDecimal.valueOf(boundary).add(new BigDecimal(offset));
                var timed = List.of(new Element("a", ElementType.SINGLE, List.of("2A"), start));
                var value = api.evaluate(new EvaluationRequest(timed, null, null, id, 0)).evaluatedTotal();
                assertThat(value).as(id + " " + offset).isEqualByComparingTo(offset.startsWith("-") ? "3.30" : "3.63");
            }
            assertThat(score(id, "2A").evaluatedTotal()).isEqualByComparingTo("3.30");
        }
    }

    @Test void shortProgramRequiresTwoDistinctSoloRolesAndAnEligiblePairForEachDivision() {
        for (var profile : registry.list()) {
            String id = profile.id();
            if (!id.endsWith("-sp")) continue;
            boolean junior = id.contains("junior"), women = id.contains("women");
            var solo = junior ? (id.contains("2026-27") ? "2Lz" : "2Lo") : "3Lo";
            assertThat(score(id, "2A", solo, "3S+2T").hasViolations()).as(id).isFalse();
            assertThat(score(id, "2A", solo, "2F+2T").hasViolations()).as(id).isEqualTo(!(junior && women));
            assertThat(score(id, "2A", solo, "3S+1T").hasViolations()).as(id).isTrue();
            assertThat(score(id, "1A", solo, "3S+2T").hasViolations()).as(id).isTrue();
            assertThat(score(id, "3A", solo, "3S+2T").hasViolations()).as(id).isEqualTo(junior && women);
            assertThat(score(id, "3F", solo, "2A+3T").hasViolations()).as(id).isTrue();
            assertThat(score(id, "2A", "2F", "3S+2T").hasViolations()).as(id).isTrue();
            assertThat(score(id, "2A", "4S", "3F+3T").hasViolations()).as(id).isEqualTo(junior || women);
            if (junior) {
                String previous = solo.equals("2Lz") ? "2Lo" : "2Lz";
                assertThat(score(id, "2A", previous, "3S+2T").hasViolations()).isTrue();
            }
        }
        assertThat(score("isu-2026-27-senior-women-sp", "3A", "2A", "3F+3T").hasViolations()).isFalse();
        assertThat(score("isu-2026-27-senior-women-sp", "2A", "3F!", "3F+3T").checks())
                .anyMatch(c -> c.code().equals("SP_REPETITION"));
    }

    @Test void sameGroupEulerIsLegalButSecondSequenceAndSeparateEulerGroupOnlyCreditTheFirstJump() {
        var legal = score(FS, "3F+Eu+3S+2A", "3Lz+3T");
        assertThat(legal.hasViolations()).isFalse();
        assertThat(legal.evaluatedTotal()).isEqualByComparingTo("23.00");
        for (var other : List.of("3F+2A", "3F+Eu+3S")) {
            var invalid = score(FS, "3T+2A", other);
            assertThat(invalid.hasViolations()).isTrue();
            assertThat(invalid.elements().get(1).evaluatedValue()).isEqualByComparingTo("4.24");
            assertThat(invalid.zayakLedger().repPenaltyElementIds()).containsExactly("e2");
        }
        var reverse = score(FS, "3F+Eu+3S", "3T+2A");
        assertThat(reverse.elements().get(1).evaluatedValue()).isEqualByComparingTo("3.36");
        assertThat(reverse.zayakLedger().axelSatisfied()).isFalse();
        assertThat(score(FS, "3F+Eu+3S+Eu+2F", "2A").elements().get(0).evaluatedValue()).isEqualByComparingTo("9.60");
        assertThat(score(FS, "1Eu", "2A").hasViolations()).isTrue();
        assertThat(score(FS, "3Lz+2T+2T+2Lo", "2A").elements().get(0).evaluatedValue()).isEqualByComparingTo("8.50");
    }

    @Test void callsDoNotCreateNewJumpIdentitiesOrMakeUnknownValuesKnown() {
        var marked = score(FS, "3F!", "3Fq", "2A", "2A<", "2Aq");
        assertThat(marked.elements().get(1).evaluatedValue()).isEqualByComparingTo("4.24");
        assertThat(marked.elements().get(4).evaluatedValue()).isEqualByComparingTo("0");
        assertThat(marked.zayakLedger().repeatedHighJumps()).containsExactly("3F");
        assertThat(score(FS, "2A", "3T???").evaluatedTotal()).isNull();
        assertThat(score(FS, "2A", "3T???").scoreComplete()).isFalse();
    }

    @Test void aMissingAxelOnlyCancelsAFilledFinalFreeSkatingBox() {
        for (var profile : registry.list()) {
            if (!profile.segment().equals("FS")) continue;
            int count = profile.maxElements();
            var jumps = List.of("3F", "3S", "3Lz", "3Lo", "3T", "2Lo", "2T");
            var partial = score(profile.id(), jumps.subList(0, count - 1).toArray(String[]::new));
            var full = score(profile.id(), jumps.subList(0, count).toArray(String[]::new));
            assertThat(partial.evaluatedTotal()).isEqualByComparingTo(full.evaluatedTotal());
            assertThat(partial.checks()).noneMatch(c -> c.code().equals("FS_FINAL_BOX_NO_AXEL"));
            assertThat(full.checks()).anyMatch(c -> c.code().equals("FS_FINAL_BOX_NO_AXEL"));
            assertThat(full.elements().get(count - 1).evaluatedValue()).isEqualByComparingTo("0");
            var withAxel = new ArrayList<>(jumps.subList(0, count));
            withAxel.set(count - 1, "2A");
            var legal = score(profile.id(), withAxel.toArray(String[]::new));
            assertThat(legal.hasViolations()).isFalse();
            assertThat(legal.evaluatedTotal()).isEqualByComparingTo(full.evaluatedTotal().add(new BigDecimal("3.30")));
        }
    }

    @Test void previousSeasonCallsAndSameFootTurnRespectTheActualExecution() throws Exception {
        var id = "isu-2025-26-senior-men-fs";
        var solo = score(id, "3Lo<<", "3Aq", "3F!", "3S<");
        assertThat(solo.evaluatedTotal()).isEqualByComparingTo("18.44");
        assertThat(solo.hasViolations()).isFalse();
        var sequence = score(id, "3A+A");
        assertThat(sequence.evaluatedTotal()).isEqualByComparingTo("8.00");
        assertThat(sequence.elements().get(0).type()).isEqualTo(ElementType.SEQUENCE);
        assertThat(score(id, "3F+1Eu<<+3S").evaluatedTotal()).isEqualByComparingTo("9.60");
        assertThat(score(id, "3S+2A", "3F+2A").elements().get(1).evaluatedValue()).isEqualByComparingTo("3.71");
        for (var season : List.of(id, FS)) {
            var turn = score(season, "3F+Eu+2A");
            assertThat(turn.elements().get(0).type()).isEqualTo(ElementType.COMBINATION);
            assertThat(turn.hasViolations()).isFalse();
            assertThat(turn.evaluatedTotal()).isEqualByComparingTo(id.equals(season) ? "9.10" : "8.60");
        }
        var mapper = new ObjectMapper();
        var snapshot = mapper.valueToTree(registry.find(id).orElseThrow().ruleSet());
        ((com.fasterxml.jackson.databind.node.ObjectNode) snapshot).put("version", "isu-2025-26-comm-2707-rep70-v1");
        var prior = mapper.treeToValue(snapshot, RuleSet.class);
        var old = api.evaluate(new EvaluationRequest(program("3F!"), prior, null, id, 1));
        assertThat(old.scoreMode()).isEqualTo("HISTORICAL_RULES");
        assertThat(old.evaluatedTotal()).isNull();
        var replay = api.evaluate(new EvaluationRequest(program("3F+Eu+2A"), prior, null, id, 1));
        assertThat(replay.elements().get(0).type()).isEqualTo(ElementType.SEQUENCE);
    }

    @Test void replayPreservesBothEarlierFreeSkatingRevisionsAndPreviousSpRules() throws Exception {
        var mapper = new ObjectMapper();
        for (String version : List.of("isu-2026-27", "isu-2026-27-rep80-v1")) {
            var snapshot = mapper.valueToTree(registry.defaultProfile().ruleSet());
            ((com.fasterxml.jackson.databind.node.ObjectNode) snapshot).put("version", version);
            var rules = mapper.treeToValue(snapshot, RuleSet.class);
            var result = api.evaluate(new EvaluationRequest(program("3F+Eu+3S+2A"), rules, null, FS, 1));
            assertThat(result.scoreMode()).isEqualTo("HISTORICAL_RULES");
            assertThat(result.zayakLedger().eulerSequenceConflict()).isTrue();
            assertThat(api.evaluate(new EvaluationRequest(program("3F!"), rules, null, FS, 1)).evaluatedTotal()).isNull();
        }
        var id = "isu-2026-27-junior-women-sp";
        var snapshot = mapper.valueToTree(registry.find(id).orElseThrow().ruleSet());
        ((com.fasterxml.jackson.databind.node.ObjectNode) snapshot).put("version", "isu-2026-27");
        var result = api.evaluate(new EvaluationRequest(program("2A", "3Lo", "3S+2T"),
                mapper.treeToValue(snapshot, RuleSet.class), null, id, 3));
        assertThat(result.scoreMode()).isEqualTo("HISTORICAL_RULES");
        assertThat(result.hasViolations()).isFalse();
        assertThat(score(id, "2A", "3Lo", "3S+2T").hasViolations()).isTrue();
    }
}
