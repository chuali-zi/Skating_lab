package com.skatingcoach.coach;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.skatingcoach.knowledge.Evidence;
import com.skatingcoach.scoring.ScoringModels.AwardOrder;
import com.skatingcoach.scoring.ScoringModels.BonusRule;
import com.skatingcoach.scoring.ScoringModels.CountLimit;
import com.skatingcoach.scoring.ScoringModels.Element;
import com.skatingcoach.scoring.ScoringModels.ElementType;
import com.skatingcoach.scoring.ScoringModels.Limits;
import com.skatingcoach.scoring.ScoringModels.RuleSet;
import com.skatingcoach.scoring.ScoringModels.SelectionPolicy;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ResilientPlanNormalizerTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final ResilientPlanNormalizer normalizer = new ResilientPlanNormalizer(mapper);

    @Test
    void extractsFencedJsonHealsMissingIdsTypesAndStripsFabricatedCitationsWithoutCrashing() {
        Evidence realNote = new Evidence(UUID.randomUUID(), UUID.randomUUID(), "教练体能笔记",
                "90秒后腿软，连跳宜前置", "kb-pace-01", null, 1, "coaching_library");
        Map<String, Evidence> aliases = Map.of(
                realNote.id().toString(), realNote,
                "kb-pace-01", realNote
        );

        String messyReply = """
                <think>先帮她把3S+2T放前面，后面放2A求稳。</think>
                好的！根据你的体能情况，我为你准备了以下两套定制方案：
                ```json
                {
                  "summary": "将高负荷连跳前置，后半程保留最稳的2A兑现质量。",
                  "plans": [
                    {
                      "name": "前置冲分版",
                      "elements": [
                        {"jumps": "3s＋2t", "time": "25s"},
                        {"type": "SINGLE", "jumps": ["2A"], "plannedStartSeconds": 130}
                      ],
                      "why": "趁开场体力充沛完成3S+2T",
                      "citations": ["kb-pace-01", "hallucinated-uuid-999"]
                    },
                    {
                      "name": "包含未选四周跳的瑕疵候选",
                      "elements": [
                        {"jumps": ["4Lz"], "plannedStartSeconds": 30}
                      ]
                    }
                  ]
                }
                ```
                祝你比赛顺利！
                """;

        SelectionPolicy selection = new SelectionPolicy(Set.of("2A", "2T", "3S"), Set.of("3S+2T"), Set.of(), Set.of("4Lz"));
        RuleSet rules = new RuleSet("test-fs", "1.0", "unit-test",
                Map.of("3S", new BigDecimal("4.30"), "2T", new BigDecimal("1.30"), "2A", new BigDecimal("3.30")),
                new BonusRule(true, new BigDecimal("120"), true, new BigDecimal("1.1"),
                        Set.of(ElementType.SINGLE, ElementType.COMBINATION, ElementType.SEQUENCE), Set.of(), 3, 3, AwardOrder.LAST),
                BigDecimal.ONE,
                new Limits(CountLimit.atMost(7), CountLimit.atMost(3), CountLimit.atMost(1), CountLimit.atMost(3), Map.of(), true, Set.of()),
                2, RoundingMode.HALF_UP, true, List.of());

        var outcome = normalizer.normalize(messyReply, aliases, List.of(realNote), rules, null, null, selection, null, List.of());

        assertThat(outcome.needsAgentRefinement()).isFalse();
        assertThat(outcome.result()).isNotNull();
        // Partial candidate rescue: Candidate 1 is kept and scored, while Candidate 2 (with 4Lz) is cleanly filtered out!
        assertThat(outcome.result().path("candidates")).hasSize(1);
        var cand = outcome.result().path("candidates").get(0);
        assertThat(cand.path("title").asText()).isEqualTo("前置冲分版");
        assertThat(cand.path("body").path("elements").get(0).path("type").asText()).isEqualTo("COMBINATION");
        assertThat(cand.path("body").path("elements").get(0).path("jumps").get(0).asText()).isEqualTo("3S");
        // Short key kb-pace-01 resolved to real UUID, hallucinated-uuid-999 stripped!
        assertThat(cand.path("evidenceIds")).hasSize(1);
        assertThat(cand.path("evidenceIds").get(0).asText()).isEqualTo(realNote.id().toString());
        // 3S+2T (5.60) + 2A*1.1 (3.63) = 9.23!
        assertThat(cand.path("evaluation").path("scoreComplete").asBoolean()).isTrue();
        assertThat(cand.path("evaluation").path("evaluatedTotal").decimalValue()).isEqualByComparingTo("9.23");
    }

    @Test
    void deterministicallyPrependsFrozenRecoveryPrefixEvenWhenModelReturnsOnlySuffix() {
        List<Element> prefix = List.of(new Element("actual-1", ElementType.SINGLE, List.of("3S"), new BigDecimal("25")));
        String suffixOnlyReply = """
                {
                  "explanation": "第一跳3S单跳完成后，后半程把连跳补在2A上。",
                  "candidates": [
                    {
                      "title": "后程补连跳预案",
                      "body": {
                        "elements": [
                          {"id": "next-1", "type": "COMBINATION", "jumps": ["2A", "2T"], "plannedStartSeconds": 95}
                        ]
                      }
                    }
                  ]
                }
                """;
        UUID planId = UUID.randomUUID();
        var outcome = normalizer.normalize(suffixOnlyReply, Map.of(), List.of(), null, prefix, planId, null, null, List.of());

        assertThat(outcome.needsAgentRefinement()).isFalse();
        var cand = outcome.result().path("candidates").get(0);
        assertThat(cand.path("kind").asText()).isEqualTo("RECOVERY");
        assertThat(cand.path("body").path("elements")).hasSize(2);
        assertThat(cand.path("body").path("elements").get(0).path("id").asText()).isEqualTo("actual-1");
        assertThat(cand.path("body").path("elements").get(0).path("jumps").get(0).asText()).isEqualTo("3S");
        assertThat(cand.path("body").path("elements").get(1).path("jumps").get(0).asText()).isEqualTo("2A");
    }
}
