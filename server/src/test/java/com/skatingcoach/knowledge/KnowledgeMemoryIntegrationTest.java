package com.skatingcoach.knowledge;

import com.skatingcoach.access.CurrentActor;
import com.skatingcoach.api.ApiException;
import com.skatingcoach.video.*;
import com.skatingcoach.gateway.LanguageModelGateway;
import com.skatingcoach.gateway.ModelReply;
import com.skatingcoach.memory.MemoryModels;
import com.skatingcoach.memory.MemoryService;
import com.skatingcoach.persistence.TenantJdbc;
import com.skatingcoach.planning.PlanService;
import com.skatingcoach.planning.PlanModels.Kind;
import com.skatingcoach.planning.PlanModels.PlanInput;
import com.skatingcoach.planning.PlanModels.RecoveryInput;
import com.skatingcoach.scoring.ScoringModels.Element;
import com.skatingcoach.scoring.ScoringModels.ElementType;
import com.skatingcoach.scoring.ScoringModels.*;
import com.skatingcoach.scoring.RuleProfileRegistry;
import com.skatingcoach.coach.RecommendationModels.RecommendationInput;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.ByteArrayInputStream;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties={"skating.knowledge.worker-enabled=false","skating.video.worker-enabled=false","KNOWLEDGE_STORAGE_PATH=./target/integration-storage"})
@Testcontainers
class KnowledgeMemoryIntegrationTest {
    @Container static final PostgreSQLContainer<?> DATABASE=new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("skating_test").withUsername("postgres").withPassword("test-admin-only")
            .withInitScript("db/test-roles.sql");
    @DynamicPropertySource static void database(DynamicPropertyRegistry p) {
        p.add("spring.datasource.url",DATABASE::getJdbcUrl);
        p.add("spring.datasource.username",()->"skating_test_app");
        p.add("spring.datasource.password",()->"integration-only-password");
        p.add("spring.flyway.url",DATABASE::getJdbcUrl);
        p.add("spring.flyway.user",DATABASE::getUsername);
        p.add("spring.flyway.password",DATABASE::getPassword);
    }
    @Autowired MemoryService memory; @Autowired KnowledgeService knowledge;
    @Autowired CoachContextService contexts; @Autowired TenantJdbc tenant;
    @Autowired PlanService plans; @Autowired ObjectMapper mapper;
    @Autowired RuleProfileRegistry profiles;
    @Autowired ExpertCorpus officialCorpus;
    @Autowired com.skatingcoach.api.ScoringController scoringApi;
    @Autowired JdbcTemplate jdbc; @Autowired DocumentParser parser; @Autowired SourceStorage storage;
    @Autowired com.skatingcoach.coach.RecommendationService recommendations;
    @Autowired com.skatingcoach.conversation.ConversationService conversations;
    @MockitoBean LanguageModelGateway model; @MockitoBean EmbeddingGateway embeddings;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean FrameObserver observer;
    @Autowired VideoJobs videos;
    CurrentActor alice,bob;

    @BeforeEach void createAthletes() {
        reset(model,embeddings);
        JdbcTemplate admin=new JdbcTemplate(new DriverManagerDataSource(DATABASE.getJdbcUrl(),DATABASE.getUsername(),DATABASE.getPassword()));
        alice=new CurrentActor(UUID.randomUUID(),UUID.randomUUID());bob=new CurrentActor(UUID.randomUUID(),UUID.randomUUID());
        for(CurrentActor actor:List.of(alice,bob)) {
            admin.update("insert into sc_actor(id,display_name) values(?,'Integration fixture')",actor.actorId());
            admin.update("insert into sc_athlete(id,actor_id) values(?,?)",actor.athleteId(),actor.actorId());
        }
    }
    MemoryModels.MemoryItem note(CurrentActor actor,String text,String scope,String scopeId) {
        return memory.create(actor,new MemoryModels.Create(text,"note",null,scope,scopeId,UUID.randomUUID().toString()));
    }
    KnowledgeModels.Source document(CurrentActor actor,String text,String competition) {
        return knowledge.createText(actor,new KnowledgeModels.TextInput("Test source",text,null,competition,UUID.randomUUID().toString(),null));
    }

    @Test void retryingAPlanCreationReturnsTheCommittedPlanWithinTheAthleteScope() throws Exception {
        var body = mapper.readTree("{\"elements\":[]}");
        var mainInput = new PlanInput("Main", Kind.MAIN, body, null, UUID.randomUUID());
        var main = plans.create(alice, mainInput);
        assertThat(plans.create(alice, mainInput).id()).isEqualTo(main.id());
        assertThat(plans.create(bob, mainInput).id()).isNotEqualTo(main.id());
        var recoveryInput = mapper.readValue("""
                {"expectedRevision":1,"title":"Recovery","completedPrefix":[],"proposedElements":[],
                 "failureDescription":"手工编排 · 无后续跳跃","notes":"开场漏接第二跳","requestId":"%s"}
                """.formatted(UUID.randomUUID()), RecoveryInput.class);
        var recovery = plans.recovery(alice, main.id(), recoveryInput);
        plans.update(alice, main.id(), new PlanInput("Renamed", Kind.MAIN, body, main.revision()));
        var replay = plans.recovery(alice, main.id(), recoveryInput);
        assertThat(replay.plan().id()).isEqualTo(recovery.plan().id());
        assertThat(replay.plan().body().path("notes").asText()).isEqualTo("开场漏接第二跳");
        assertThat(plans.list(alice)).hasSize(2);
    }

    @Test void successiveRecoverySavesRemainSeparateAndReopenAgainstMainSource() throws Exception {
        var main = plans.create(alice, new PlanInput("Main", Kind.MAIN, mapper.readTree("""
                {"elements":[{"id":"a","type":"COMBINATION","jumps":["3S","2T"]},
                             {"id":"b","type":"SINGLE","jumps":["2A"]}]}
                """), null));
        var first = new Element("a", ElementType.SINGLE, List.of("3S"));
        var planned = new Element("b", ElementType.SINGLE, List.of("2A"));
        var actual = new Element("b", ElementType.SINGLE, List.of("1A"));
        var firstSaved = plans.recovery(alice, main.id(), new RecoveryInput(main.revision(), "First",
                List.of(first), List.of(first, planned), null, null, "漏接")).plan();
        var secondInput = new RecoveryInput(main.revision(), "Second",
                List.of(first, actual), List.of(first, actual), null, null, "跳空", null, null, null,
                UUID.randomUUID(), "漏接；跳空", mapper.readTree("{\"originalBv\":12.0,\"unchangedFailureBv\":10.0,\"ruleSetId\":\"r\",\"ruleVersion\":\"1\",\"continuation\":true}"));
        var secondSaved = plans.recovery(alice, main.id(), secondInput).plan();
        var reopened = plans.get(alice, secondSaved.id());
        assertThat(reopened.id()).isNotEqualTo(firstSaved.id());
        assertThat(reopened.body().path("sourcePlanId").asText()).isEqualTo(main.id().toString());
        assertThat(reopened.body().path("recoveryBaseline").path("continuation").asBoolean()).isTrue();
        assertThat(reopened.body().path("recoveryBaseline").path("unchangedFailureBv").asDouble()).isEqualTo(10.0);
        assertThat(reopened.body().path("completedPrefix").size()).isEqualTo(2);
        assertThat(reopened.body().path("completedPrefix").get(0).path("jumps").get(0).asText()).isEqualTo("3S");
        assertThat(reopened.body().path("completedPrefix").get(1).path("jumps").get(0).asText()).isEqualTo("1A");
        assertThat(reopened.body().path("notes").asText()).isEqualTo("漏接；跳空");
        assertThat(plans.get(alice, firstSaved.id()).body().path("completedPrefix").size()).isEqualTo(1);
        assertThatThrownBy(() -> plans.recovery(alice, firstSaved.id(), secondInput))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("MAIN_PLAN_REQUIRED"));
    }

    @Test void staleRecoveryOrSourceCannotOverwriteRemoteAfterOfflineEdits() throws Exception {
        var main = plans.create(alice, new PlanInput("Main", Kind.MAIN, mapper.readTree("""
                {"elements":[{"id":"a","type":"COMBINATION","jumps":["3S","2T"]},
                             {"id":"b","type":"SINGLE","jumps":["2A"],"plannedStartSeconds":160}]}
                """), null));
        var actual = new Element("a", ElementType.SINGLE, List.of("3S"));
        var next = new Element("b", ElementType.SINGLE, List.of("2A"), new BigDecimal("160"));
        var original = plans.recovery(alice, main.id(), new RecoveryInput(main.revision(), "Original",
                List.of(actual), List.of(actual, next), null, null, "漏接")).plan();
        ObjectNode offline = original.body().deepCopy();
        ((ObjectNode) offline.path("elements").get(1)).put("plannedStartSeconds", 162);
        var remote = plans.update(alice, original.id(), new PlanInput("Other device", Kind.RECOVERY,
                original.body(), original.revision()));
        assertThatThrownBy(() -> plans.update(alice, original.id(),
                new PlanInput("Offline", Kind.RECOVERY, offline, original.revision())))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("STALE_VERSION"));
        var changed = plans.update(alice, main.id(), new PlanInput("Changed", Kind.MAIN, main.body(), main.revision()));
        offline.put("sourcePlanRevision", changed.revision());
        assertThatThrownBy(() -> plans.update(alice, original.id(),
                new PlanInput("Offline", Kind.RECOVERY, offline, remote.revision())))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("STALE_VERSION"));
        var unchanged = plans.get(alice, original.id());
        assertThat(unchanged.revision()).isEqualTo(remote.revision());
        assertThat(unchanged.body().path("elements").get(1).path("plannedStartSeconds").asInt()).isEqualTo(160);
    }

    @Test void storedSeventyPercentVersionAndRecoveryBaselineSurviveTheEightyPercentRelease() {
        var latest = profiles.defaultProfile().ruleSet();
        ObjectNode prior = mapper.valueToTree(latest);
        prior.put("version", officialCorpus.revision());
        ((ObjectNode) prior.path("zayak")).put("soloRepFactor", new BigDecimal("0.70"));
        ((ObjectNode) prior.path("zayak")).remove("repetitionByExecution");
        ObjectNode values = (ObjectNode) prior.path("baseValues");
        values.remove(latest.baseValues().keySet().stream().filter(k -> k.endsWith("<")).toList());
        var rows = List.of(new Element("a", ElementType.SINGLE, List.of("3Lz"), new BigDecimal("20")),
                new Element("b", ElementType.SINGLE, List.of("3Lz"), new BigDecimal("60")));
        var body = mapper.createObjectNode().put("ruleProfileId", latest.id());
        body.set("elements", mapper.valueToTree(rows));
        body.set("ruleSet", prior);
        var plan = plans.create(alice, new PlanInput("Previous revision", Kind.MAIN, body, null));
        var stored = plans.get(alice, plan.id());
        var rules = mapper.convertValue(stored.body().path("ruleSet"), RuleSet.class);
        var historical = scoringApi.evaluate(new EvaluationRequest(rows, rules, null, latest.id(), 0));
        assertThat(historical.evaluatedTotal()).isEqualByComparingTo("10.03");
        assertThat(historical.ruleVersion()).isEqualTo(officialCorpus.revision());
        var fresh = scoringApi.evaluate(new EvaluationRequest(rows, null, null, latest.id(), 0));
        assertThat(fresh.evaluatedTotal()).isEqualByComparingTo("10.62");
        assertThat(fresh.ruleVersion()).isNotEqualTo(historical.ruleVersion());

        var baseline = mapper.createObjectNode().put("originalBv", historical.evaluatedTotal())
                .put("unchangedFailureBv", new BigDecimal("9.23")).put("ruleSetId", latest.id())
                .put("ruleVersion", historical.ruleVersion()).put("timingBasis", "TIMED_V1");
        var request = new RecoveryInput(plan.revision(), "Keep history", rows.subList(0, 1), rows,
                null, null, "synthetic", null, latest.id(), 0, UUID.randomUUID(), "", baseline);
        var recovery = plans.recovery(alice, plan.id(), request);
        var replay = plans.recovery(alice, plan.id(), request);
        assertThat(replay.plan().id()).isEqualTo(recovery.plan().id());
        assertThat(replay.evaluation().evaluatedTotal()).isEqualByComparingTo("10.03");
        var oldBody = plans.get(alice, replay.plan().id()).body();
        assertThat(oldBody.at("/recoveryBaseline/originalBv").decimalValue()).isEqualByComparingTo("10.03");
        assertThat(oldBody.at("/recoveryBaseline/ruleVersion").asText()).isEqualTo(historical.ruleVersion());
        assertThat(oldBody.at("/ruleSet/version").asText()).isEqualTo(historical.ruleVersion());
        assertThat(plans.get(alice, plan.id())).isEqualTo(stored);
    }

    @Test void savedRecoveryCanBeEditedWhenFrozenTimeHasTheSameValue() throws Exception {
        var main = plans.create(alice, new PlanInput("Main", Kind.MAIN, mapper.readTree("""
                {"elements":[{"id":"first","type":"COMBINATION","jumps":["3S","2T"],"plannedStartSeconds":30}]}
                """), null));
        var first = new Element("first", ElementType.SINGLE, List.of("2S"), new BigDecimal("30"));
        var recovery = plans.recovery(alice, main.id(), new RecoveryInput(main.revision(), "Recovery",
                List.of(first), List.of(first), null, null, "降周")).plan();
        ObjectNode edited = (ObjectNode) mapper.readTree("""
                {"completedPrefix":[{"id":"first","type":"SINGLE","jumps":["2S"],"plannedStartSeconds":30.0}],
                 "elements":[{"id":"first","type":"SINGLE","jumps":["2S"],"plannedStartSeconds":30.0},
                             {"id":"next","type":"SINGLE","jumps":["2A"],"plannedStartSeconds":60}]}
                """);
        edited.put("sourcePlanId", main.id().toString());
        edited.put("sourcePlanRevision", 999);
        var saved = plans.update(alice, recovery.id(), new PlanInput("Edited", Kind.RECOVERY, edited, recovery.revision()));
        assertThat(saved.body().path("sourcePlanRevision").asLong()).isEqualTo(main.revision());
        assertThat(saved.body().path("elements").size()).isEqualTo(2);
        ((ObjectNode) edited.path("completedPrefix").get(0)).put("plannedStartSeconds", 31);
        ((ObjectNode) edited.path("elements").get(0)).put("plannedStartSeconds", 31);
        assertThatThrownBy(() -> plans.update(alice, saved.id(), new PlanInput("Edited", Kind.RECOVERY, edited, saved.revision())))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("ACTUAL_PREFIX_LOCKED"));
    }

    @Test void rejectedCitationIsRepairedWithFeedbackAndNotPublishedAsEvidence() throws Exception {
        var payloads=new java.util.concurrent.CopyOnWriteArrayList<String>();
        when(model.available()).thenReturn(true);
        String valid="""
                {"explanation":"Training fixture","candidates":[{"title":"Plan","body":{"elements":[
                {"id":"e1","type":"SINGLE","jumps":["2A"],"plannedStartSeconds":20}]},"evidenceIds":[]}]}
                """;
        String rejected=valid.replace("\"evidenceIds\":[]","\"evidenceIds\":[\"fabricated-private-source\"]");
        when(model.generate(anyString(),anyString())).thenAnswer(call->{
            if(((String)call.getArgument(0)).startsWith("Extract only")) return new ModelReply("{\"items\":[]}","fixture",0,0);
            payloads.add(call.getArgument(1));
            return new ModelReply(payloads.size()==1?rejected:valid,"fixture",0,0);
        });
        var run=runRecommendation();
        assertThat(run.status()).isEqualTo("SUCCEEDED");
        assertThat(payloads).hasSize(2);
        var json=new com.fasterxml.jackson.databind.ObjectMapper();
        assertThat(json.readTree(payloads.get(0)).has("rejectedAttempt")).isFalse();
        assertThat(json.readTree(payloads.get(1)).path("rejectedAttempt").asText()).isEqualTo(rejected);
        assertThat(json.readTree(payloads.get(1)).path("validationFeedback").asText()).contains("完整id");
        assertThat(run.result().path("validationAttempts").asInt()).isEqualTo(2);
        assertThat(run.result().path("repairReasons").get(0).asText()).isEqualTo("EVIDENCE_NOT_ALLOWED");
        assertThat(run.result().toString()).doesNotContain("fabricated-private-source","rejectedAttempt");
    }

    @Test void repeatedInvalidOutputStopsAfterOneRepairWithSafeReason() throws Exception {
        var attempts=new java.util.concurrent.atomic.AtomicInteger();
        when(model.available()).thenReturn(true);
        when(model.generate(anyString(),anyString())).thenAnswer(call->{
            if(((String)call.getArgument(0)).startsWith("Extract only")) return new ModelReply("{\"items\":[]}","fixture",0,0);
            attempts.incrementAndGet();
            return new ModelReply("private-invalid-response","fixture",0,0);
        });
        var run=runRecommendation();
        assertThat(run.status()).isEqualTo("FAILED");
        assertThat(run.errorCode()).isEqualTo("INVALID_MODEL_OUTPUT_JSON_SYNTAX");
        assertThat(run.result()).isNull();
        assertThat(attempts.get()).isEqualTo(2);
    }

    private com.skatingcoach.coach.RecommendationModels.RunView runRecommendation() throws Exception {
        var session=conversations.create(alice);
        return runRecommendation(new RecommendationInput(UUID.randomUUID().toString(),session.id(),"Give me a training plan",null,null,null,null,null));
    }

    private com.skatingcoach.coach.RecommendationModels.RunView runRecommendation(RecommendationInput input) throws Exception {
        var run=recommendations.submit(alice,input);
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        while(Set.of("QUEUED","RUNNING").contains(run.status())&&System.nanoTime()<deadline) {
            Thread.sleep(25);
            run=recommendations.get(alice,run.id());
        }
        assertThat(run.status()).isNotIn("QUEUED","RUNNING");
        return run;
    }

    @Test void solverDoesNotPublishALooserLayoutAfterConflictingInstructions() throws Exception {
        for (var attempt : Map.of("第一跳固定2A，第一跳固定3F", "FIXED_POSITION_CONFLICT",
                "必须使用4T", "LAYOUT_CONSTRAINTS_UNSATISFIED").entrySet()) {
            var input = new RecommendationInput(UUID.randomUUID().toString(), conversations.create(alice).id(),
                    attempt.getKey(), null, null, null,
                    new SelectionPolicy(Set.of("3F", "2A", "3S"), Set.of("3F+2T"), Set.of(), Set.of()), null);
            var run = runRecommendation(input);
            assertThat(run.status()).isEqualTo("FAILED");
            assertThat(run.errorCode()).isEqualTo(attempt.getValue());
            assertThat(run.result()).isNull();
        }
    }

    @Test void recoveryRecommendationWithIncompleteTimingKeepsUnknownTotalsAndLeavesSourceAlone() throws Exception {
        var id = RuleProfileRegistry.DEFAULT_PROFILE_ID;
        var rows = List.of(new Element("a", ElementType.COMBINATION, List.of("3S", "2T"), BigDecimal.TEN),
                new Element("b", ElementType.SINGLE, List.of("2A")));
        var body = mapper.createObjectNode().put("ruleProfileId", id);
        body.set("elements", mapper.valueToTree(rows));
        var source = plans.create(alice, new PlanInput("Incomplete timing", Kind.MAIN, body, null));
        var actual = List.of(new Element("a", ElementType.SINGLE, List.of("3S"), BigDecimal.TEN));
        var run = runRecommendation(new RecommendationInput(UUID.randomUUID().toString(), conversations.create(alice).id(),
                "", source.id(), null, actual, null, id));
        assertThat(run.status()).as("Recommendation error %s", run.errorCode()).isEqualTo("SUCCEEDED");
        var candidate = run.result().at("/candidates/0");
        assertThat(candidate.path("totalBv").isNull()).isTrue();
        assertThat(candidate.path("deltaBvFromConservative").isNull()).isTrue();
        assertThat(candidate.path("shortTag").asText()).contains("待核算");
        assertThat(candidate.at("/body/completedPrefix/0/jumps/0").asText()).isEqualTo("3S");
        assertThat(plans.get(alice, source.id()).revision()).isEqualTo(source.revision());
    }

    @Test void customRuleSnapshotControlsGenerationSavedLegacyPlansAndRecoveryScoring() throws Exception {
        var limits = new Limits(CountLimit.atMost(3), CountLimit.atMost(1), CountLimit.atMost(0),
                CountLimit.atMost(2), Map.of("2S", 2), true, Set.of("2S"));
        var rules = new RuleSet("club-2026-fs", "v3", "Club test regulations",
                Map.of("2S", new BigDecimal("7.123"), "2T", new BigDecimal("2.111")),
                BonusRule.none(), BigDecimal.ONE, limits, 3, java.math.RoundingMode.HALF_UP, true, List.of());
        var selection = new SelectionPolicy(Set.of("2S", "2T"), Set.of("2S+2T"), Set.of(), Set.of());
        String oldId = RuleProfileRegistry.DEFAULT_PROFILE_ID;
        var run = runRecommendation(new RecommendationInput(UUID.randomUUID().toString(), conversations.create(alice).id(),
                "", null, null, null, selection, null, null, oldId, null, "", rules, null));
        assertThat(run.status()).isEqualTo("SUCCEEDED");
        var candidate = run.result().path("candidates").get(0);
        var body = (ObjectNode)candidate.path("body");
        assertThat(body.path("ruleProfileId").asText()).isEqualTo(rules.id());
        assertThat(body.path("ruleSet").path("zayak").isObject()).isFalse();
        assertThat(body.path("elements").size()).isEqualTo(3);
        assertThat(candidate.path("totalBv").decimalValue()).isEqualByComparingTo("18.468");
        assertThat(candidate.path("evaluation").path("scoreMode").asText()).isEqualTo("CUSTOM_RULES");
        assertThat(candidate.at("/defaultRecovery/evaluation/ruleSetId").asText()).isEqualTo(rules.id());

        var main = plans.create(alice, new PlanInput("Club plan", Kind.MAIN, body, null));
        // Simulate the exact persisted shape written by the previous solver.
        tenant.write(alice, () -> jdbc.update("update saved_plan set body=jsonb_set(body,'{ruleProfileId}',to_jsonb(?::text)) where id=?",
                oldId, main.id()));
        var legacy = plans.get(alice, main.id());
        assertThat(legacy.body().path("ruleProfileId").asText()).isEqualTo(rules.id());
        List<Element> rows = mapper.convertValue(legacy.body().get("elements"), new com.fasterxml.jackson.core.type.TypeReference<>() {});
        var controller = new com.skatingcoach.api.ScoringController();
        var edit = controller.evaluate(new EvaluationRequest(rows, rules, selection, oldId, 3));
        assertThat(edit.evaluatedTotal()).isEqualByComparingTo("18.468");
        var recoveryInput = new RecoveryInput(main.revision(), "Club recovery", rows.subList(0, 1), rows,
                null, selection, "test", null, null, null, UUID.randomUUID(), null);
        var saved = plans.recovery(alice, main.id(), recoveryInput);
        assertThat(saved.evaluation().ruleSetId()).isEqualTo(rules.id());
        assertThat(saved.evaluation().evaluatedTotal()).isEqualByComparingTo("18.468");
        assertThat(saved.plan().body().path("ruleProfileId").asText()).isEqualTo(rules.id());
        var retry = plans.recovery(alice, main.id(), recoveryInput);
        assertThat(retry.plan().id()).isEqualTo(saved.plan().id());
        assertThat(retry.evaluation().scoreMode()).isEqualTo(saved.evaluation().scoreMode()).isEqualTo("CUSTOM_RULES");
        assertThat(retry.evaluation().evaluatedTotal()).isEqualByComparingTo("18.468");
    }

    @Test void actualDatabaseRoleEnforcesIsolationAndPoolScopeDoesNotLeak() {
        var item=note(alice,"Alice private capability","global",null);
        assertThat(memory.snapshot(bob,null).items()).isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from memory_claim",Long.class)).isZero();
        assertThatThrownBy(()->memory.edit(bob,item.id(),new MemoryModels.Edit("stolen",1,null,null))).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->tenant.read(new CurrentActor(bob.actorId(),alice.athleteId()),()->"denied")).isInstanceOf(ApiException.class);
        assertThat(jdbc.queryForObject("select rolsuper or rolbypassrls from pg_roles where rolname=current_user",Boolean.class)).isFalse();
    }
    @Test void correctionTakesEffectWithoutReembeddingAndRejectsStaleEdits() {
        var item=note(alice,"3Lz earlier description","global",null);
        var before=contexts.build(alice,"jump",null,null);
        var edited=memory.edit(alice,item.id(),new MemoryModels.Edit("Correction: 3Lo",1,null,null));
        assertThat(edited.revision()).isEqualTo(2);
        assertThat(contexts.isCurrent(alice,before)).isFalse();
        assertThat(contexts.build(alice,"jump",null,null).text()).contains("Correction: 3Lo").doesNotContain("3Lz earlier description");
        assertThatThrownBy(()->memory.edit(alice,item.id(),new MemoryModels.Edit("late write",1,null,null))).isInstanceOf(ApiException.class);
    }
    @Test void contextIncludesOnlyCurrentSessionAndCompetition() {
        note(alice,"long term preference","global",null);note(alice,"today tired","session","session-a");
        note(alice,"old event state","competition","event-old");note(alice,"this event goal","competition","event-new");
        String context=contexts.build(alice,"goal","session-a","event-new").text();
        assertThat(context).contains("long term preference","today tired","this event goal").doesNotContain("old event state");
        assertThat(contexts.build(alice,"goal",null,null).text()).doesNotContain("today tired","this event goal");
    }
    @Test void forgettingRemovesDerivedHistoryAndStopsOldSourceExtraction() {
        var item=note(alice,"private training fact","global",null);
        memory.edit(alice,item.id(),new MemoryModels.Edit("corrected private training fact",1,null,null));
        var prior=contexts.build(alice,"training",null,null);
        memory.forget(alice,item.id(),2);
        assertThat(contexts.isCurrent(alice,prior)).isFalse();
        assertThat(memory.snapshot(alice,null).items()).isEmpty();
        assertThat(memory.extractInput(alice,item.sourceId()).status()).isEqualTo("unchanged");
        tenant.read(alice,()-> {
            assertThat(jdbc.queryForObject("select count(*) from memory_claim_history where athlete_id=?",Long.class,alice.athleteId())).isZero();
            assertThat(jdbc.queryForObject("select content from memory_source where id=?",String.class,item.sourceId())).isNull();return null;
        });
    }
    @Test void missingProviderKeepsOriginalWithoutInventingMemories() {
        UUID source=UUID.randomUUID();memory.captureInput(alice,source,"I want to learn 3A","session-a");
        assertThat(memory.extractInput(alice,source).status()).isEqualTo("provider_unavailable");
        assertThat(memory.snapshot(alice,null).items()).isEmpty();verify(model,never()).generate(anyString(),anyString());
    }
    @Test void extractionIsIdempotentAndRequiresAnExactSourceQuote() {
        when(model.available()).thenReturn(true);
        when(model.generate(anyString(),anyString())).thenReturn(new ModelReply("""
            {"items":[{"statement":"Goal: learn 3A","quote":"want to learn 3A","kind":"goal","scopeType":"global","durable":true,"modality":"reported"},
            {"statement":"Mastered 4A","quote":"not present","kind":"capability","modality":"reported"}]}
            ""","fixture",1L,1L));
        UUID source=UUID.randomUUID();memory.captureInput(alice,source,"I want to learn 3A","s1");
        assertThat(memory.extractInput(alice,source).saved()).isEqualTo(1);
        assertThat(memory.extractInput(alice,source).saved()).isZero();
        assertThat(memory.snapshot(alice,null).items()).singleElement().satisfies(m->assertThat(m.kind()).isEqualTo("goal"));
    }
    @Test void privateChineseKnowledgeIsSearchableButNeverCrossesAthletes() {
        document(alice,"3S+3T 后半程疲劳，保留脚注和完整表格。",null);
        var result=knowledge.search(alice,"后半程疲劳",null,10);
        assertThat(result.mode()).isEqualTo("lexical");assertThat(result.items()).isNotEmpty();
        assertThat(knowledge.search(bob,"后半程疲劳",null,10).items()).isEmpty();
        assertThat(result.items().get(0).locator()).contains("text;part=");
    }
    @Test void blankCompetitionDocumentsRemainGlobalAcrossSearchAndCoachContext() {
        var source=document(alice,"稳定落冰训练反馈", " \t ");
        assertThat(source.competitionKey()).isNull();
        assertThat(source.sourceKind()).isEqualTo("user_document");
        document(alice,"另一个赛事的稳定落冰条款", "event-other");
        for(String scope:Arrays.asList(null,""," \t ","event-current")) {
            assertThat(knowledge.search(alice,"稳定落冰",scope,10).items()).extracting(Evidence::sourceId).containsExactly(source.id());
        }
        assertThat(contexts.build(alice,"稳定落冰",null,null).text()).contains("稳定落冰训练反馈").doesNotContain("另一个赛事");
        assertThat(knowledge.search(bob,"稳定落冰",null,10).items()).isEmpty();
        // Compatibility with rows written before blank scopes were normalized.
        tenant.write(alice,()->{jdbc.update("update knowledge_source set competition_key='',source_kind='private_rule' where id=?",source.id());return null;});
        assertThat(knowledge.search(alice,"稳定落冰",null,10).items()).singleElement().satisfies(e->assertThat(e.sourceKind()).isEqualTo("user_document"));
        assertThat(knowledge.detail(alice,source.id()).source().competitionKey()).isNull();
    }
    @Test void blankUploadScopeIsGlobalAndItsPendingStatusReachesTheCoach() throws Exception {
        var source=knowledge.upload(alice,"blank scope upload","text/plain","  ",UUID.randomUUID().toString(),new ByteArrayInputStream("training evidence".getBytes(StandardCharsets.UTF_8)));
        assertThat(source.competitionKey()).isNull();
        assertThat(source.sourceKind()).isEqualTo("user_document");
        assertThat(knowledge.unresolved(alice,null)).contains("blank scope upload：queued");
        assertThat(knowledge.unresolved(bob,null)).isEmpty();
    }
    @Test void concurrentUploadRetryReturnsTheSameSourceAndRemovesItsExtraFile(
            @TempDir Path directory) throws Exception {
        var isolatedStorage=spy(new SourceStorage(directory.toString()));
        var service=new KnowledgeService(jdbc,tenant,isolatedStorage,embeddings,memory);
        byte[] bytes="training evidence".getBytes(StandardCharsets.UTF_8);
        var slowInput=new ByteArrayInputStream(bytes);
        var fileStored=new CountDownLatch(1);
        var resume=new CountDownLatch(1);
        doAnswer(call->{
            Object object=call.callRealMethod();
            fileStored.countDown();
            if(!resume.await(10,TimeUnit.SECONDS))throw new AssertionError("Upload did not resume");
            return object;
        }).when(isolatedStorage).put(same(slowInput));
        var pool=Executors.newSingleThreadExecutor();
        String requestId=UUID.randomUUID().toString();
        try {
            var slow=pool.submit(()->service.upload(alice,"Training","text/plain",null,requestId,slowInput));
            assertThat(fileStored.await(10,TimeUnit.SECONDS)).isTrue();
            var winner=service.upload(alice,"Training","text/plain",null,requestId,new ByteArrayInputStream(bytes));
            resume.countDown();
            assertThat(slow.get(10,TimeUnit.SECONDS).id()).isEqualTo(winner.id());
            try(var files=Files.list(directory)) {
                assertThat(files.toList()).hasSize(1);
            }
            String key=tenant.read(alice,()->jdbc.queryForObject(
                    "select storage_key from knowledge_source where id=?",String.class,winner.id()));
            assertThat(Files.readAllBytes(directory.resolve(key))).isEqualTo(bytes);
            service.delete(alice,winner.id());
            assertThatThrownBy(()->service.upload(alice,"Training","text/plain",null,requestId,new ByteArrayInputStream(bytes)))
                    .isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("SOURCE_DELETED"));
        } finally {
            resume.countDown();
            pool.shutdownNow();
        }
    }
    @Test void explicitNaturalCorrectionSupersedesAndForgettingTraversesItsSources() {
        var old=memory.create(alice,new MemoryModels.Create("3Lz was unstable","capability","jump:3Lz","global",null,"old"));
        when(model.available()).thenReturn(true);
        when(model.generate(anyString(),anyString())).thenReturn(new ModelReply("""
            {"items":[{"statement":"3Lz is stable now","quote":"3Lz is stable now","kind":"capability","subjectKey":"jump:3Lz",
            "scopeType":"global","durable":true,"modality":"reported","relation":"corrects","relatedId":"%s"}]}
            """.formatted(old.id()),"fixture",1L,1L));
        UUID input=UUID.randomUUID();memory.captureInput(alice,input,"Correction: 3Lz is stable now","s1");
        memory.extractInput(alice,input);
        var current=memory.snapshot(alice,null).items();
        assertThat(current).hasSize(1);assertThat(current.get(0).statement()).isEqualTo("3Lz is stable now");
        memory.forget(alice,current.get(0).id(),1);
        assertThat(memory.snapshot(alice,null).items()).isEmpty();
        tenant.read(alice,()-> {
            assertThat(jdbc.queryForObject("select content from memory_source where id=?",String.class,old.sourceId())).isNull();
            assertThat(jdbc.queryForObject("select content from memory_source where id=?",String.class,input)).isNull();return null;
        });
    }
    @Test void lateExtractionCannotOverrideAConcurrentUserCorrection() {
        UUID input=UUID.randomUUID();memory.captureInput(alice,input,"I prefer 3Lz","s1");
        when(model.available()).thenReturn(true);
        when(model.generate(anyString(),anyString())).thenAnswer(call->{
            note(alice,"Current preference is 3Lo","global",null);
            return new ModelReply("""
                {"items":[{"statement":"Prefers 3Lz","quote":"prefer 3Lz","kind":"preference","subjectKey":"preferred-jump",
                "scopeType":"global","durable":true,"modality":"reported"}]}
                ""","fixture",1L,1L);
        });
        memory.extractInput(alice,input);
        assertThat(memory.snapshot(alice,null).items()).filteredOn(i->i.statement().equals("Prefers 3Lz"))
                .singleElement().satisfies(i->assertThat(i.status()).isEqualTo("candidate"));
    }
    @Test void wrongCompetitionNeverEntersMandatoryOrSemanticContext() {
        document(alice,"3Lz special rule event A","event-a");document(alice,"3Lz different rule event B","event-b");
        assertThat(contexts.build(alice,"3Lz",null,"event-a").text()).contains("special rule event A").doesNotContain("different rule event B");
    }
    @Test void sourceVersionReplacementAndDeletionDoNotResurrectOldRules() {
        var first=document(alice,"obsolete 3Lz rule","event-a");
        var second=knowledge.createText(alice,new KnowledgeModels.TextInput("Revised rule","current 3Lz rule",null,"event-a",UUID.randomUUID().toString(),first.id()));
        assertThat(second.revision()).isEqualTo(2);
        assertThat(knowledge.search(alice,"3Lz","event-a",10).items()).allSatisfy(e->assertThat(e.text()).doesNotContain("obsolete"));
        assertThat(knowledge.delete(alice,first.id()).get("status")).isEqualTo("deleted");
        var before=contexts.build(alice,"3Lz",null,"event-a");knowledge.delete(alice,second.id());
        assertThat(contexts.isCurrent(alice,before)).isFalse();assertThat(knowledge.search(alice,"3Lz","event-a",10).items()).isEmpty();
    }
    @Test void actualPgvectorQueryCombinesLexicalAndSameModelVectors() {
        var source=document(alice,"different vocabulary",null);
        tenant.write(alice,()-> {jdbc.update("update knowledge_block set embedding='[1,0,0]'::vector,embedding_model='fixture-space',embedding_dimensions=3 where source_id=?",source.id());return null;});
        when(embeddings.available()).thenReturn(true);when(embeddings.model()).thenReturn("fixture-space");
        when(embeddings.query("semantic paraphrase")).thenReturn(new double[]{1,0,0});
        var result=knowledge.search(alice,"semantic paraphrase",null,10);
        assertThat(result.mode()).isEqualTo("hybrid");assertThat(result.items()).hasSize(1);
    }
    @Test void videoQueueFramesAndVersionedHumanReviewStayPrivate(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        var bytes=FrameObserverTest.syntheticClip(dir);
        var source=knowledge.upload(alice,"geometry","video/mp4",null,UUID.randomUUID().toString(),new ByteArrayInputStream(bytes));
        assertThatThrownBy(()->videos.requireConsent(null)).isInstanceOf(ApiException.class);
        doReturn(true).when(observer).available();
        doAnswer(invocation->{
            VideoSampler.Clip clip=invocation.getArgument(0);
            var result=mapper.createObjectNode().put("duration_seconds",clip.duration()).put("model","test").put("max_sampling_gap_seconds",clip.maxGap());
            result.set("frame_timestamps_seconds",mapper.valueToTree(clip.timestamps()));
            result.set("model_output",mapper.readTree("""
                {"observations":[{"frame_indices":[0,2],"visible_evidence":"画面中的物体向右移动。","confidence":"high"}],"pending_review":["未见滑冰者，技术待核。"]}
                """));
            return result;
        }).when(observer).observe(any(VideoSampler.Clip.class));
        videos.requireConsent("1");
        var id=(UUID)videos.fromSource(alice,source.id()).get("id");
        assertThatThrownBy(()->videos.enqueue(alice,bytes)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->videos.fromSource(bob,source.id())).isInstanceOf(ApiException.class);
        assertThat(videos.processOne()).isTrue();
        assertThat(videos.processOne()).isFalse();
        assertThat(videos.detail(alice,id).get("status")).isEqualTo("completed");
        assertThat(videos.frame(alice,id,0)).startsWith((byte)0xff,(byte)0xd8);
        assertThatThrownBy(()->videos.frame(bob,id,0)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->videos.detail(bob,id)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->videos.review(alice,id,0,new VideoJobs.Review("accept",false,"未确认"))).isInstanceOf(ApiException.class);
        var accepted=videos.review(alice,id,0,new VideoJobs.Review("accept",true,"只见方块。"));
        var first=new VideoJobs.ReviewRef((UUID)accepted.get("id"),1);
        assertThat(videos.reviewedEvidence(alice,first).locator()).contains("0.0 秒","1.0 秒");
        assertThatThrownBy(()->videos.reviewedEvidence(bob,first)).isInstanceOf(ApiException.class);
        var plan=plans.create(alice,new PlanInput("fixture",Kind.MAIN,mapper.readTree("{\"elements\":[]}"),null));
        var row=new Element("row",ElementType.SINGLE,List.of("2T"),null);
        var saved=plans.recovery(alice,plan.id(),new RecoveryInput(plan.revision(),"fixture scenario",List.of(row),List.of(row),
                null,null,"手选失误",first)).plan();
        videos.review(alice,id,0,new VideoJobs.Review("correct",true,"只限该次片段"));
        assertThat(plans.get(alice,saved.id()).contextInvalidated()).isTrue();
        assertThat(plans.get(alice,plan.id()).contextInvalidated()).isFalse();
        assertThatThrownBy(()->videos.reviewedEvidence(alice,first)).isInstanceOf(ApiException.class);
        assertThat(videos.reviewedEvidence(alice,new VideoJobs.ReviewRef(first.id(),2)).text()).contains("只限该次片段");
        videos.review(alice,id,0,new VideoJobs.Review("ignore",true,null));
        assertThatThrownBy(()->videos.reviewedEvidence(alice,new VideoJobs.ReviewRef(first.id(),3))).isInstanceOf(ApiException.class);
        tenant.write(alice,()->jdbc.update("update video_evidence set result=jsonb_set(result,'{model_output,observations,0,visible_evidence}','\"unreviewed technical verdict\"') where id=?",id));
        assertThat(videos.detail(alice,id).get("reviews")).isEqualTo(List.of());
        assertThat(videos.detail(alice,id).toString()).doesNotContain("unreviewed technical verdict");
        knowledge.delete(alice,source.id());
        assertThatThrownBy(()->videos.detail(alice,id)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->videos.frame(alice,id,0)).isInstanceOf(ApiException.class);
        verify(observer,times(1)).observe(any());
    }
    @Test void mislabeledVideoWaitsForVisualAnalysisAndCannotEnterRetrieval()throws Exception {
        var source=knowledge.upload(alice,"mislabeled training.txt","text/plain",null,UUID.randomUUID().toString(),
                new ByteArrayInputStream(DocumentParserTest.syntheticVideo()));
        jdbc.update("update knowledge_job set status='done' where source_id<>?",source.id());
        new KnowledgeWorker(jdbc,tenant,storage,parser,knowledge,embeddings).tick();
        var detail=knowledge.detail(alice,source.id());
        assertThat(detail.source().status()).isEqualTo("awaiting_visual");
        assertThat(detail.source().errorCode()).isEqualTo("VISUAL_PROVIDER_REQUIRED");
        assertThat(detail.blocks()).isEmpty();
        assertThat(knowledge.search(alice,"Synthetic MCP upload test",null,10).items()).isEmpty();
        assertThat(contexts.build(alice,"training",null,null).text()).contains("awaiting_visual");
        verify(embeddings,never()).embed(anyList());
        knowledge.delete(alice,source.id());
    }
    @Test void uploadIsDurableAndWorkerParsesActualBytes()throws Exception {
        var source=knowledge.upload(alice,"training.txt","text/plain",null,UUID.randomUUID().toString(),
                new ByteArrayInputStream("3S+3T training context".getBytes(StandardCharsets.UTF_8)));
        // Isolate the dispatcher fixture from other tests' text-index jobs.
        jdbc.update("update knowledge_job set status='done' where source_id<>?",source.id());
        new KnowledgeWorker(jdbc,tenant,storage,parser,knowledge,embeddings).tick();
        var detail=knowledge.detail(alice,source.id());
        assertThat(detail.source().status()).isEqualTo("partial");assertThat(detail.blocks()).isNotEmpty();
        assertThat(detail.blocks().get(0).text()).contains("3S+3T");
        assertThat(knowledge.unresolved(alice,null)).contains("training.txt：partial");
        assertThat(knowledge.unresolved(bob,null)).isEmpty();
        var context=contexts.build(alice,"training context",null,null);
        assertThat(context.text()).contains("3S+3T training context","training.txt：partial","不能把部分内容视为完整规则");
        knowledge.delete(alice,source.id());
        assertThat(knowledge.unresolved(alice,null)).doesNotContain("training.txt：partial");
    }
}
