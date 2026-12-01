package com.skatingcoach.scoring;

import static com.skatingcoach.scoring.ScoringModels.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.skatingcoach.api.ScoringController;
import com.skatingcoach.competition.CompetitionEncyclopediaService;
import com.skatingcoach.knowledge.ExpertCorpus;
import com.skatingcoach.planning.RecoverySolver;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RuleProfileAndIsuScoringTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final RuleProfileRegistry registry = new RuleProfileRegistry();
    private final ScoringService scoring = new ScoringService();
    private final ScoringController controller = new ScoringController(registry, new RecoverySolver(registry));

    @Test
    void providesAllSixteenAuthoritativeIsuProfilesAndResolvesLegacyScopeLabels() throws Exception {
        var response = registry.response();
        assertThat(response.defaultProfileId()).isEqualTo("isu-2026-27-senior-women-fs");
        assertThat(response.items()).hasSize(16);

        // Must resolve exact legacy ISU_SCOPE_LABEL AND typo variant from user feedback video!
        assertThat(registry.find("2026/27 ISU 成年女子单人自由滑")).isPresent()
                .get().extracting(RuleProfileRegistry.RuleProfile::id).isEqualTo("isu-2026-27-senior-women-fs");
        assertThat(registry.find("2026/27 ISU 成人女子单人自由滑")).isPresent()
                .get().extracting(RuleProfileRegistry.RuleProfile::id).isEqualTo("isu-2026-27-senior-women-fs");

        ExpertCorpus corpus = new ExpertCorpus(mapper);
        CompetitionEncyclopediaService encyclopedia = new CompetitionEncyclopediaService(mapper, corpus, registry);
        assertThat(encyclopedia.executableRuleSet("2026/27 ISU 成年女子单人自由滑")).isPresent()
                .get().satisfies(rs -> {
                    assertThat(RuleProfileRegistry.isCompleteExecutable(rs)).isTrue();
                    assertThat(rs.bonus()).isNotNull();
                    assertThat(rs.zayak()).isNotNull();
                });

        // Every profile must have complete executable RuleSet (zero "待核算" traps!)
        for (var profile : response.items()) {
            assertThat(RuleProfileRegistry.isCompleteExecutable(profile.ruleSet()))
                    .as(profile.id()).isTrue();
        }
    }

    @Test
    void scoringControllerNeverReturnsUnscoredWhenRuleSetOrTimestampsOmitted() {
        List<Element> elements = List.of(
                new Element("e1", ElementType.COMBINATION, List.of("3Lz", "3T")),
                new Element("e2", ElementType.COMBINATION, List.of("3F", "3T")),
                new Element("e3", ElementType.SINGLE, List.of("2A")),
                new Element("e4", ElementType.SINGLE, List.of("3Lz")),
                new Element("e5", ElementType.SINGLE, List.of("3Lo")),
                new Element("e6", ElementType.SINGLE, List.of("3S"))
        );

        // Omitting BOTH ruleSet AND ruleProfileId AND plannedStartSeconds -> ESTIMATED_DEFAULT, full exact BV 39.51!
        Evaluation eval = controller.evaluate(new EvaluationRequest(elements, null, null, null, null));
        assertThat(eval.scoreComplete()).isTrue();
        assertThat(eval.scoreMode()).isEqualTo("ESTIMATED_DEFAULT");
        Comparison comparison = controller.compare(new ComparisonRequest(elements, elements, null, null));
        assertThat(comparison.before()).isEqualTo(eval);
        assertThat(comparison.after()).isEqualTo(eval);
        assertThat(eval.effectiveSecondHalfStartIndex()).isEqualTo(3);
        assertThat(eval.evaluatedTotal()).isEqualByComparingTo("39.51");
        assertThat(eval.zayakLedger()).isNotNull();
        assertThat(eval.zayakLedger().summaryLine()).contains("6/6跳", "2/2连跳", "含2A", "3Lz", "3T", "(2/2)");
        assertThat(eval.checks().stream().filter(c -> c.status() == CheckStatus.UNKNOWN)).isEmpty();
    }

    @Test
    void dividerLineControlsBonusAndRespectsLastThreeCap() {
        List<Element> elements = List.of(
                new Element("e1", ElementType.SINGLE, List.of("3S")),
                new Element("e2", ElementType.SINGLE, List.of("2A")),
                new Element("e3", ElementType.SINGLE, List.of("3Lo")),
                new Element("e4", ElementType.COMBINATION, List.of("3Lz", "3T")),
                new Element("e5", ElementType.COMBINATION, List.of("3F", "3T")),
                new Element("e6", ElementType.SINGLE, List.of("3Lz"))
        );

        // Divider at index 3 -> last 3 elements get 1.1x -> 40.55
        Evaluation at3 = controller.evaluate(new EvaluationRequest(elements, null, null, "isu-2026-27-senior-women-fs", 3));
        assertThat(at3.scoreMode()).isEqualTo("OFFICIAL_RULES");
        assertThat(at3.evaluatedTotal()).isEqualByComparingTo("40.55");
        assertThat(at3.elements().stream().map(ElementScore::bonusApplied).toList())
                .containsExactly(false, false, false, true, true, true);

        // Drag divider to index 4 -> only last 2 elements get 1.1x -> 3Lz+3T loses 1.01 -> 39.54
        Evaluation at4 = controller.evaluate(new EvaluationRequest(elements, null, null, "isu-2026-27-senior-women-fs", 4));
        assertThat(at4.evaluatedTotal()).isEqualByComparingTo("39.54");
        assertThat(at4.elements().stream().map(ElementScore::bonusApplied).toList())
                .containsExactly(false, false, false, false, true, true);

        // Drag divider to index 2 (4 jumps below line) -> ISU Rule 353 caps at last 3 jumps only!
        Evaluation at2 = controller.evaluate(new EvaluationRequest(elements, null, null, "isu-2026-27-senior-women-fs", 2));
        assertThat(at2.evaluatedTotal()).isEqualByComparingTo("40.55");
        assertThat(at2.elements().stream().map(ElementScore::bonusApplied).toList())
                .containsExactly(false, false, false, true, true, true);
        assertThat(at2.elements().get(2).bonusStatus()).isEqualTo("SECOND_HALF_OVER_CAP");
        assertThat(at2.elements().get(3).bonusStatus()).isEqualTo("SECOND_HALF_BONUS");
        assertThat(at2.elements().get(3).jumpBaseValues()).containsExactly(new BigDecimal("5.90"), new BigDecimal("4.20"));
        assertThat(at2.checks()).anyMatch(c -> c.code().equals("SECOND_HALF_CAP_NOTE"));
    }

    @Test
    void enforcesIsuZayakCountingComboRepeatsSoloRepAndThirdRepeatZeroing() {
        RuleSet fs2627 = registry.defaultProfile().ruleSet();

        // Video case: 3F+3T and 3Lo+3T -> 3T repeated INSIDE combos MUST count as 1 of 2 Zayak slots!
        List<Element> twoRepeats = List.of(
                new Element("e1", ElementType.COMBINATION, List.of("3F", "3T")),
                new Element("e2", ElementType.SINGLE, List.of("3S")),
                new Element("e3", ElementType.SINGLE, List.of("2A")),
                new Element("e4", ElementType.COMBINATION, List.of("3Lo", "3T")),
                new Element("e5", ElementType.SINGLE, List.of("3Lz")),
                new Element("e6", ElementType.SINGLE, List.of("3F"))
        );
        Evaluation eval = scoring.evaluate(new EvaluationRequest(twoRepeats, fs2627, null, "isu-2026-27-senior-women-fs", 3));
        assertThat(eval.hasViolations()).isFalse();
        assertThat(eval.evaluatedTotal()).isEqualByComparingTo("39.43");
        assertThat(eval.zayakLedger().repeatedHighJumps()).containsExactly("3T", "3F");
        assertThat(eval.zayakLedger().highRepeatUsed()).isEqualTo(2);
        assertThat(eval.zayakLedger().highRepeatMax()).isEqualTo(2);

        // Adding a 3rd repeated triple (3Lz twice in addition to 3T and 3F) -> 2nd 3Lz MUST be zeroed!
        List<Element> thirdRepeat = List.of(
                new Element("e1", ElementType.COMBINATION, List.of("3F", "3T")),
                new Element("e2", ElementType.SINGLE, List.of("3Lz")),
                new Element("e3", ElementType.SINGLE, List.of("2A")),
                new Element("e4", ElementType.COMBINATION, List.of("3Lo", "3T")),
                new Element("e5", ElementType.SINGLE, List.of("3F")),
                new Element("e6", ElementType.SINGLE, List.of("3Lz"))
        );
        Evaluation eval3 = scoring.evaluate(new EvaluationRequest(thirdRepeat, fs2627, null, "isu-2026-27-senior-women-fs", 3));
        assertThat(eval3.hasViolations()).isTrue();
        assertThat(eval3.checks()).anyMatch(c -> c.code().equals("ZAYAK_HIGH_REPEAT_QUOTA") && c.status() == CheckStatus.VIOLATED);
        assertThat(eval3.elements().get(5).evaluatedValue()).isEqualByComparingTo("0.00");

        // Solo repeat (+REP 70%): two solo 3Lz (neither in combo) -> 2nd 3Lz = 5.90 * 0.70 * 1.1 = 4.54!
        List<Element> soloRep = List.of(
                new Element("e1", ElementType.SINGLE, List.of("3Lz")),
                new Element("e2", ElementType.COMBINATION, List.of("3F", "3T")),
                new Element("e3", ElementType.SINGLE, List.of("2A")),
                new Element("e4", ElementType.SINGLE, List.of("3Lo")),
                new Element("e5", ElementType.SINGLE, List.of("3S")),
                new Element("e6", ElementType.SINGLE, List.of("3Lz"))
        );
        Evaluation repEval = scoring.evaluate(new EvaluationRequest(soloRep, fs2627, null, "isu-2026-27-senior-women-fs", 3));
        assertThat(repEval.zayakLedger().repPenaltyElementIds()).containsExactly("e6");
        assertThat(repEval.elements().get(5).repPenaltyApplied()).isTrue();
        assertThat(repEval.elements().get(5).evaluatedValue()).isEqualByComparingTo("4.54");
    }

    @Test
    void enforcesCombinedGroupQuotaEulerSequenceConflictAndAllowsAxelSequenceWithEmptySelectedSequences() {
        RuleSet fs2627 = registry.defaultProfile().ruleSet();

        // 2 combos + 1 sequence = 3 groups > maxGroups(2) -> GROUP_QUOTA violated!
        List<Element> threeGroups = List.of(
                new Element("e1", ElementType.COMBINATION, List.of("3Lz", "3T")),
                new Element("e2", ElementType.COMBINATION, List.of("3F", "2T")),
                new Element("e3", ElementType.SEQUENCE, List.of("3Lo", "2A")),
                new Element("e4", ElementType.SINGLE, List.of("3S")),
                new Element("e5", ElementType.SINGLE, List.of("3Lz")),
                new Element("e6", ElementType.SINGLE, List.of("3F"))
        );
        Evaluation gEval = scoring.evaluate(new EvaluationRequest(threeGroups, fs2627, null, "isu-2026-27-senior-women-fs", 3));
        assertThat(gEval.checks()).anyMatch(c -> c.code().equals("GROUP_QUOTA") && c.status() == CheckStatus.VIOLATED);

        // 26/27: 1Eu combo + Axel SEQUENCE conflict!
        List<Element> eulerSeq = List.of(
                new Element("e1", ElementType.COMBINATION, List.of("3F", "1Eu", "3S")),
                new Element("e2", ElementType.SINGLE, List.of("3Lo")),
                new Element("e3", ElementType.SINGLE, List.of("3S")),
                new Element("e4", ElementType.SEQUENCE, List.of("3Lz", "2A")),
                new Element("e5", ElementType.SINGLE, List.of("3Lz")),
                new Element("e6", ElementType.SINGLE, List.of("3F"))
        );
        Evaluation esEval = scoring.evaluate(new EvaluationRequest(eulerSeq, fs2627, null, "isu-2026-27-senior-women-fs", 3));
        assertThat(esEval.zayakLedger().eulerSequenceConflict()).isTrue();
        assertThat(esEval.checks()).anyMatch(c -> c.code().equals("EULER_SEQUENCE_CONFLICT") && c.status() == CheckStatus.VIOLATED);

        // SelectionPolicy with selectedSequences=[] must NOT reject valid 3Lz+2A+2A sequence when 3Lz and 2A are selected singles!
        SelectionPolicy emptySeqSelection = new SelectionPolicy(
                Set.of("3Lz", "3F", "3Lo", "3S", "3T", "2A"),
                Set.of("3F+3T"),
                Set.of(),
                Set.of());
        List<Element> validSeqPlan = List.of(
                new Element("e1", ElementType.COMBINATION, List.of("3F", "3T")),
                new Element("e2", ElementType.SINGLE, List.of("3S")),
                new Element("e3", ElementType.SINGLE, List.of("3Lo")),
                new Element("e4", ElementType.SEQUENCE, List.of("3Lz", "2A", "2A")),
                new Element("e5", ElementType.SINGLE, List.of("3Lz")),
                new Element("e6", ElementType.SINGLE, List.of("3F"))
        );
        Evaluation seqEval = scoring.evaluate(new EvaluationRequest(validSeqPlan, fs2627, emptySeqSelection, "isu-2026-27-senior-women-fs", 3));
        assertThat(seqEval.hasViolations()).isFalse();
        assertThat(seqEval.scoreComplete()).isTrue();
        assertThat(seqEval.evaluatedTotal()).isEqualByComparingTo("44.77"); // 9.50 + 4.30 + 4.90 + 13.75 + 6.49 + 5.83
    }
}
