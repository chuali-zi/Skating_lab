package com.skatingcoach.coach;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.skatingcoach.access.CurrentActor;
import com.skatingcoach.coach.AgentKnowledgePort.RetrievalBundle;
import com.skatingcoach.coach.RecommendationModels.RecommendationInput;
import com.skatingcoach.gateway.AgentChatModels.AgentTurnReply;
import com.skatingcoach.gateway.AgentChatModels.ChatMessage;
import com.skatingcoach.gateway.AgentChatModels.ToolCall;
import com.skatingcoach.gateway.AgentChatModels.ToolSpec;
import com.skatingcoach.gateway.LanguageModelGateway;
import com.skatingcoach.gateway.ModelReply;
import com.skatingcoach.knowledge.CoachContext;
import com.skatingcoach.knowledge.Evidence;
import com.skatingcoach.memory.MemoryModels.Snapshot;
import com.skatingcoach.memory.MemoryService;
import com.skatingcoach.scoring.ScoringModels.SelectionPolicy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class CoachingAgentTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void executesMultiTurnToolLoopSelfReflectsAndProducesGroundedTailoredPlan() throws Exception {
        MemoryService memory = mock(MemoryService.class);
        AgentKnowledgePort port = mock(AgentKnowledgePort.class);

        CurrentActor actor = new CurrentActor(UUID.randomUUID(), UUID.randomUUID());
        when(memory.forContext(any(), anyString(), any())).thenReturn(new Snapshot(1, 0, List.of()));
        when(port.resolveExplicitCompetitionRules(any())).thenReturn(Optional.empty());

        Evidence compEv = new Evidence(UUID.randomUUID(), UUID.randomUUID(),
                "世界花样滑冰锦标赛 · 成年女单自由滑", "历届冠军坂本花织常采用开场2A与后半程连跳布局",
                "/api/v1/competitions/worlds", null, 1, "competition_reference");
        ObjectNode compPayload = mapper.createObjectNode();
        compPayload.putArray("items").addObject().put("key", "isu-worlds-senior-women-fs").put("name", "世锦赛成年女单自由滑");
        when(port.searchCompetitions(any(), any(), any(), any(), anyInt()))
                .thenReturn(new RetrievalBundle(compPayload, List.of(compEv), Optional.empty()));

        Evidence blogEv = new Evidence(UUID.randomUUID(), UUID.randomUUID(),
                "3S+2T 后半程疲劳应对指南", "90秒后腿部乳酸堆积时，应将3S+2T前置，后段保留稳健2A",
                "kb-pace-3s2t", null, 1, "coaching_library");
        ObjectNode kbPayload = mapper.createObjectNode();
        kbPayload.putArray("items").addObject()
                .put("id", "kb-pace-3s2t")
                .put("evidenceId", blogEv.id().toString())
                .put("title", "3S+2T 后半程疲劳应对指南");
        when(port.searchKnowledge(any(), any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(new RetrievalBundle(kbPayload, List.of(blogEv), Optional.empty()));

        AtomicInteger turnCounter = new AtomicInteger();
        LanguageModelGateway fakeAgentGateway = new LanguageModelGateway() {
            @Override public boolean available() { return true; }
            @Override public boolean supportsToolLoop() { return true; }
            @Override public ModelReply generate(String s, String u) { throw new UnsupportedOperationException(); }

            @Override
            public AgentTurnReply chat(List<ChatMessage> messages, List<ToolSpec> tools, boolean preferJsonObject) {
                int step = turnCounter.incrementAndGet();
                if (step == 1) {
                    // Turn 1: Agent searches competitions & coaching knowledge in parallel!
                    return new AgentTurnReply("", List.of(
                            new ToolCall("c1", "search_competitions", "{\"query\":\"世锦赛女单\"}"),
                            new ToolCall("c2", "search_skating_knowledge", "{\"query\":\"3S+2T 后半程疲劳\"}")
                    ), "test-agent-model", "tool_calls", 200, 40, 10, 120);
                }
                if (step == 2) {
                    // Turn 2: Agent tests a candidate plan in the deterministic sandbox!
                    return new AgentTurnReply("", List.of(
                            new ToolCall("c3", "evaluate_candidate_plan", """
                                    {"title":"稳健体能分配版","rationale":"前置3S+2T保质量","elements":[
                                      {"id":"e1","type":"COMBINATION","jumps":["3S","2T"],"plannedStartSeconds":25},
                                      {"id":"e2","type":"SINGLE","jumps":["2A"],"plannedStartSeconds":110}
                                    ]}
                                    """)
                    ), "test-agent-model", "tool_calls", 350, 60, 15, 140);
                }
                if (step == 3) {
                    // Turn 3: Suppose model initially makes a mistake (uses unselected 3Lz), triggering self-reflection!
                    return new AgentTurnReply("""
                            {"explanation":"初稿","candidates":[{"title":"越界初稿","body":{"elements":[{"jumps":["3Lz"],"plannedStartSeconds":20}]}}]}
                            """, List.of(), "test-agent-model", "stop", 400, 50, 10, 110);
                }
                // Turn 4 (Self-Reflection): Model fixes to clean tailored candidates citing short key kb-pace-3s2t!
                return new AgentTurnReply("""
                        ```json
                        {
                          "explanation": "结合你的体能节奏，将3S+2T放在开场25秒体力充沛区，后半程保留最稳的2A与2T收尾。",
                          "candidates": [
                            {
                              "title": "方案A · 前置连跳稳健版",
                              "body": {
                                "elements": [
                                  {"jumps": ["3S", "2T"], "plannedStartSeconds": 25},
                                  {"jumps": ["2A"], "plannedStartSeconds": 75},
                                  {"jumps": ["2T"], "plannedStartSeconds": 125}
                                ],
                                "notes": "第一跳3S注意滑出节奏"
                              },
                              "rationale": "避免90秒后疲劳导致漏接",
                              "evidenceIds": ["kb-pace-3s2t", "%s"]
                            }
                          ],
                          "unknowns": ["具体上冰热身状态待赛前确认"]
                        }
                        ```
                        """.formatted(compEv.id()), List.of(), "test-agent-model", "stop", 450, 120, 30, 180);
            }
        };

        CoachingAgent agent = new CoachingAgent(mapper, fakeAgentGateway, memory, port, new ResilientPlanNormalizer(mapper));
        List<ObjectNode> progressSnapshots = new ArrayList<>();
        RecommendationInput input = new RecommendationInput(
                "req-1", UUID.randomUUID(), "我90秒后容易累，帮我用2A、2T和3S+2T排3组跳跃",
                null, null, null,
                new SelectionPolicy(Set.of("2A", "2T", "3S"), Set.of("3S+2T"), Set.of(), Set.of()),
                "训练赛");
        CoachContext initialCtx = new CoachContext(1, 0, 1, "个人档案：[m1] 90秒后容易疲惫", List.of());

        var outcome = agent.run(actor, input, initialCtx, null, null, null, progressSnapshots::add);

        assertThat(outcome.llmTurns()).isEqualTo(4);
        assertThat(progressSnapshots).isNotEmpty();
        assertThat(outcome.observability().path("toolCallCount").asInt()).isEqualTo(3);
        assertThat(outcome.observability().path("totalPromptTokens").asLong()).isEqualTo(1400L);
        assertThat(outcome.result().path("candidates")).hasSize(1);
        var cand = outcome.result().path("candidates").get(0);
        assertThat(cand.path("title").asText()).contains("方案A");
        assertThat(cand.path("evidenceIds")).extracting( n -> n.asText() )
                .contains(blogEv.id().toString(), compEv.id().toString());
        assertThat(outcome.collectedEvidence()).extracting(Evidence::id)
                .contains(blogEv.id(), compEv.id());
    }
}
