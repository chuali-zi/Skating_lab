package com.skatingcoach.scoring;

import static com.skatingcoach.scoring.ScoringModels.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.skatingcoach.api.ScoringController;
import com.skatingcoach.knowledge.ExpertCorpus;
import com.skatingcoach.planning.RecoverySolver;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * All jumps in the 2026 Skate Canada women's FS judges' protocol in execution order.
 * PDF SHA-256 0d475f51aaff8001213cb44bac462db41d936f513bac1cc11aa8fc89e44345a1.
 * "x" is observed, not inferred. Synthetic times exercise the timed path without fabricating a real takeoff time.
 * No names, GOE, PCS or non-jump elements. See docs/scoring-implementation.md for the source.
 */
class CanadaProtocolTest {
    private static final List<String> PROGRAMS = List.of(
            "3A:8.00 4T<:7.60 3Lz+3T:10.10 3F!+3T+2A+SEQ:14.08x 3Lo:5.39x 3Lz:6.49x",
            "3S:4.30 3Lz+3T:10.10 3Lo:4.90 3F!+2A+2A+SEQ:13.09x 3Lz:6.49x 3F!:5.83x",
            "3S:4.30 3Lz+3T:10.10 3Lo:4.90 3F+2A+2Aq+SEQ:13.09x 3Lz:6.49x 3F!:5.83x",
            "3A:8.00 3T+3T:8.40 3Lz!:5.90 3F!:5.83x 3Lo+2A+2A+SEQ:12.65x 3S:4.73x",
            "2A:3.30 3Lz+3T:10.10 3F:5.30 3F+Eu+3S+2A+SEQ:14.19x 3Lz:6.49x 3Lo:5.39x",
            "3Lz+3Lo:10.80 2A:3.30 3T:4.20 3F+Eu+3S+2A+SEQ:14.19x 1Lz:0.66x 3Fq:5.83x",
            "3F:5.30 3T+3T:8.40 3Lo:4.90 2Lo+2A+2A+SEQ:9.13x 3Lz:6.49x 3S:4.73x",
            "3A<+3T:10.60 3A<:6.40 3Lo<:3.92 3Lz+Eu+3S<+2Aq+SEQ:13.90x 3Lz<:5.19x 3F!q:5.83x",
            "3F!:5.30 3Lo:4.90 3Lz:5.90 3F!+2T:7.26x 3Lo+2A+2A<+SEQ:11.92x 3Sq:4.73x",
            "3Lo:4.90 3S:4.30 3F:5.30 3Fq+3Tq:10.45x 3Loq+2Aq+2Aq+SEQ:12.65x 3Lz!<<:2.31x",
            "3F:5.30 2A+2A+Eu+2S+SEQ:7.90 2Lz:2.10 2T:1.30 3Lz<+2T:6.62x 3S:4.73x",
            "3A:8.00 3Lz<:4.72 3F!:5.30 3Lo+1A+1A+SEQ:7.81x 2Lz:2.31x 2Lo+2T:3.30x"
    );

    @Test void reproducesAllTwelveProgramsIncludingMarkedJumpsAndEulerSequences() throws Exception {
        var registry = new RuleProfileRegistry(new ExpertCorpus(new ObjectMapper()));
        var api = new ScoringController(registry, new RecoverySolver(registry));
        var failures = new ArrayList<String>();
        int rowCount = 0, bonusCount = 0;
        for (var program : PROGRAMS) {
            var rows = new ArrayList<Element>();
            var expected = new ArrayList<BigDecimal>();
            for (var token : program.split(" ")) {
                var parts = token.split(":");
                String key = parts[0];
                boolean bonus = parts[1].endsWith("x");
                if (bonus) bonusCount++;
                var jumps = List.of(key.replace("+SEQ", "").split("\\+"));
                var type = key.endsWith("+SEQ") ? ElementType.SEQUENCE
                        : jumps.size() == 1 ? ElementType.SINGLE : ElementType.COMBINATION;
                rows.add(new Element("e" + ++rowCount, type, jumps, BigDecimal.valueOf((bonus ? 125 : 15) + rows.size() * 10)));
                expected.add(new BigDecimal(parts[1].replace("x", "")));
            }
            assertThat(rows).hasSize(6);
            var result = api.evaluate(new EvaluationRequest(rows, null, null, RuleProfileRegistry.DEFAULT_PROFILE_ID, 0));
            for (int i = 0; i < rows.size(); i++) {
                var actual = result.elements().get(i);
                if (!expected.get(i).equals(actual.evaluatedValue())) {
                    failures.add(actual.elementId() + " " + actual.elementKey() + ": expected " + expected.get(i)
                            + " got " + actual.evaluatedValue());
                }
            }
            if (result.hasViolations() || !result.checksComplete() || !result.scoreComplete()
                    || !expected.stream().reduce(BigDecimal.ZERO, BigDecimal::add).equals(result.evaluatedTotal())) {
                failures.add("Program " + rowCount / 6 + ": " + result.checks().stream()
                        .filter(c -> c.status() != CheckStatus.SATISFIED).map(CheckResult::code).toList());
            }
        }
        assertThat(rowCount).isEqualTo(72);
        assertThat(bonusCount).isEqualTo(35);
        assertThat(failures).isEmpty();
    }
}
