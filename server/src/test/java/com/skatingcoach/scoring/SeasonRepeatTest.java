package com.skatingcoach.scoring;

import static com.skatingcoach.scoring.ScoringModels.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.skatingcoach.api.ScoringController;
import com.skatingcoach.knowledge.ExpertCorpus;
import com.skatingcoach.planning.RecoverySolver;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

class SeasonRepeatTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final RuleProfileRegistry registry = new RuleProfileRegistry();
    private final ScoringController controller = new ScoringController(registry, new RecoverySolver(registry));

    private static Element jump(String id, String... codes) {
        return new Element(id, codes.length == 1 ? ElementType.SINGLE : ElementType.COMBINATION,
                List.of(codes), id.equals("a") ? new BigDecimal("20") : new BigDecimal("60"));
    }

    private Evaluation score(String profile, Element... elements) {
        return controller.evaluate(new EvaluationRequest(List.of(elements), null, null, profile, 0));
    }

    @Test void allEightFreeSkatingProfilesReduceOnlyTheSecondSoloTripleOrQuad() {
        for (var profile : registry.list()) {
            if (!profile.segment().equals("FS")) continue;
            String id = profile.id();
            boolean current = profile.season().equals("2026/27");
            for (String first : List.of("3T", "3T<")) {
                var result = score(id, jump("a", first), jump("b", "3T<"));
                assertThat(result.scoreComplete()).as(id).isTrue();
                assertThat(result.ruleVersion()).isEqualTo(profile.ruleSet().version());
                assertThat(result.elements().get(0).repPenaltyApplied()).isFalse();
                var second = result.elements().get(1);
                assertThat(second.bonusApplied()).isFalse();
                assertThat(second.repPenaltyApplied()).isTrue();
                assertThat(second.baseValue()).isEqualByComparingTo("3.36");
                assertThat(second.evaluatedValue()).isEqualByComparingTo(current ? "2.69" : "2.35");
                assertThat(result.zayakLedger().repPenaltyElementIds()).containsExactly("b");
                assertThat(result.zayakLedger().repeatedHighJumps()).containsExactly("3T");
                assertThat(result.checks()).anyMatch(c -> c.code().equals("SOLO_REPEAT_REP") &&
                        c.message().contains(current ? "80%" : "70%") && c.elementId().equals("b"));
            }
            var quad = score(id, jump("a", "4T"), jump("b", "4T"));
            assertThat(quad.elements().get(1).evaluatedValue()).isEqualByComparingTo(current ? "7.60" : "6.65");
            var axels = score(id, jump("a", "2A"), jump("b", "2A"));
            assertThat(axels.evaluatedTotal()).isEqualByComparingTo("6.60");
            assertThat(axels.zayakLedger().repPenaltyElementIds()).isEmpty();
            var combo = score(id, jump("a", "3T"), jump("b", "3T", "2T"));
            assertThat(combo.elements().get(1).evaluatedValue()).isEqualByComparingTo("5.50");
            assertThat(combo.zayakLedger().repPenaltyElementIds()).isEmpty();
            var reversed = score(id, jump("a", "3T", "2T"), jump("b", "3T<"));
            assertThat(reversed.elements().get(1).evaluatedValue()).isEqualByComparingTo("3.36");
            assertThat(reversed.zayakLedger().repPenaltyElementIds()).isEmpty();
        }
    }

    @Test void underRotationRowsMatchVerifiedScaleWithoutExpandingTheCleanPlanningCatalog() throws Exception {
        var corpus = new ExpertCorpus(mapper);
        var live = new RuleProfileRegistry(corpus);
        var table = corpus.verifiedBaseValues();
        for (var profile : live.list()) {
            if (!profile.segment().equals("FS")) continue;
            var calls = profile.ruleSet().baseValues().entrySet().stream()
                    .filter(e -> e.getKey().matches("[34](T|S|Lo|F|Lz|A)<")).toList();
            assertThat(calls).hasSize(12);
            for (var entry : calls) {
                assertThat(entry.getValue()).as(entry.getKey()).isEqualByComparingTo(table.get(entry.getKey()));
            }
        }
        assertThat(live.sov202627()).doesNotContainKey("3T<");
        table.forEach((raw, expected) -> {
            var code = ScoringService.normalizeJumpCode(raw);
            if (ScoringService.revolutionsOf(code) <= 4) {
                assertThat(live.defaultProfile().ruleSet().baseValues().get(code)).as(raw).isEqualByComparingTo(expected);
            }
        });
        assertThat(live.defaultProfile().ruleSet().version()).isNotEqualTo(corpus.revision());
    }

    @Test void previousSeasonSinglesValuesRemainPinnedToCommunication2707() throws Exception {
        // Independently extracted from the 2707 BASE column for 1–4 rotation singles
        // including q, !, e, <, << and Euler. The PDF uses Cyrillic А in 3A and 3Aq.
        for (var profile : registry.list()) {
            if (!profile.season().equals("2025/26")) continue;
            var table = new TreeMap<>(profile.ruleSet().baseValues());
            assertThat(table.remove("A")).isEqualByComparingTo("0"); // no-value attempt, not a SOV entry
            assertThat(table).hasSize(162);
            var text = new StringBuilder();
            table.forEach((k, v) -> text.append(k).append('=').append(v.setScale(2).toPlainString()).append('\n'));
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8));
            assertThat(HexFormat.of().formatHex(digest)).as(profile.id())
                    .isEqualTo("b5ff20e2f71fac30f415ba10349476dca5139222e00376453a7512ff79f61f62");
        }
    }

    @Test void extraThirdAttemptCannotRemoveEarlierPenaltyAndShortProgramStaysSeparate() {
        var result = score(RuleProfileRegistry.DEFAULT_PROFILE_ID,
                jump("a", "3T"), jump("b", "3T<"), jump("c", "3T", "2T"));
        assertThat(result.elements().get(1).evaluatedValue()).isEqualByComparingTo("2.69");
        // The 2T is also the fourth toe-loop family jump in this case, so it too gets zero.
        assertThat(result.elements().get(2).evaluatedValue()).isEqualByComparingTo("0");
        assertThat(result.checks()).anyMatch(c -> c.code().equals("JUMP_REPETITION"));
        assertThat(result.checks()).anyMatch(c -> c.code().equals("JUMP_FAMILY_LIMIT"));
        var distinctFamily = score(RuleProfileRegistry.DEFAULT_PROFILE_ID,
                jump("a", "3S"), jump("b", "3S<"), jump("c", "3S", "2T"));
        assertThat(distinctFamily.elements().get(1).evaluatedValue()).isEqualByComparingTo("2.75");
        assertThat(distinctFamily.elements().get(2).evaluatedValue()).isEqualByComparingTo("1.30");
        var sp = score("isu-2026-27-senior-women-sp", jump("a", "3T"), jump("b", "3T"));
        assertThat(sp.elements().get(1).evaluatedValue()).isEqualByComparingTo("0");
        assertThat(sp.zayakLedger().repPenaltyElementIds()).isEmpty();
    }

    @Test void historicalReplayRetainsOldGroupLookupEvenForAnInvalidThirdOccurrence() throws Exception {
        var rows = List.of(jump("a", "3S"), jump("b", "3S"), jump("c", "3S", "2T"));
        for (var profile : registry.list()) {
            if (!profile.segment().equals("FS")) continue;
            boolean current = profile.season().equals("2026/27");
            ObjectNode previous = mapper.valueToTree(profile.ruleSet());
            previous.put("version", current ? "isu-2026-27" : "isu-2025-26-comm-2708");
            var policy = (ObjectNode) previous.path("zayak");
            policy.remove("repetitionByExecution");
            policy.put("soloRepFactor", new BigDecimal("0.70"));
            var snapshot = mapper.treeToValue(previous, RuleSet.class);
            assertThat(snapshot.zayak().repetitionByExecution()).isFalse();
            assertThat(mapper.valueToTree(snapshot).path("zayak").has("repetitionByExecution")).isFalse();
            var replay = controller.evaluate(new EvaluationRequest(rows, snapshot, null, profile.id(), 0));
            assertThat(replay.scoreMode()).isEqualTo("HISTORICAL_RULES");
            assertThat(replay.evaluatedTotal()).isEqualByComparingTo("9.90");
            assertThat(replay.elements().get(1).repPenaltyApplied()).isFalse();
            assertThat(replay.hasViolations()).isTrue();
            var live = controller.evaluate(new EvaluationRequest(rows, null, null, profile.id(), 0));
            assertThat(live.evaluatedTotal()).isEqualByComparingTo(current ? "9.04" : "8.61");
            assertThat(live.elements().get(1).repPenaltyApplied()).isTrue();
            assertThat(live.hasViolations()).isTrue();
        }
    }

    @Test void onlyKnownHistoricalVersionsReplayAndOfficialParametersStayServerControlled() throws Exception {
        var corpus = new ExpertCorpus(mapper);
        var live = new RuleProfileRegistry(corpus);
        var api = new ScoringController(live, new RecoverySolver(live));
        var rows = List.of(jump("a", "3Lz"), jump("b", "3Lz"));
        var current = live.defaultProfile().ruleSet();
        ObjectNode snapshot = mapper.valueToTree(current);
        ((ObjectNode) snapshot.path("zayak")).put("soloRepFactor", 0.99);
        ((ObjectNode) snapshot.path("baseValues")).put("3Lz", 100);
        var forged = mapper.treeToValue(snapshot, RuleSet.class);
        assertThat(api.evaluate(new EvaluationRequest(rows, forged, null, null, 0))
                .elements().get(1).evaluatedValue()).isEqualByComparingTo("4.72");

        snapshot.put("version", corpus.revision());
        var previous = mapper.treeToValue(snapshot, RuleSet.class);
        var old = api.evaluate(new EvaluationRequest(rows, previous, null, current.id(), 0));
        assertThat(old.ruleVersion()).isEqualTo(corpus.revision());
        assertThat(old.scoreMode()).isEqualTo("HISTORICAL_RULES");
        assertThat(old.elements().get(1).evaluatedValue()).isEqualByComparingTo("4.13");
        var recovered = api.recovery(new RecoveryRequest(rows.subList(0, 1), rows, previous, null, null, 0));
        assertThat(recovered.evaluation().evaluatedTotal()).isEqualByComparingTo(old.evaluatedTotal());
        assertThat(recovered.evaluation().ruleVersion()).isEqualTo(old.ruleVersion());
        var separate = api.evaluate(new EvaluationRequest(rows, previous, null, "isu-2026-27-junior-men-fs", 0));
        assertThat(separate.elements().get(1).evaluatedValue()).isEqualByComparingTo("4.72");
    }
}
