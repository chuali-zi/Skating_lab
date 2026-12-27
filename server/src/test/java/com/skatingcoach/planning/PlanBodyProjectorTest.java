package com.skatingcoach.planning;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.skatingcoach.api.ApiException;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class PlanBodyProjectorTest {
    private final ObjectMapper mapper = new ObjectMapper().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    private final PlanBodyProjector projector = new PlanBodyProjector(mapper);

    @Test void stripsUnmanagedNestedCopiesOfPrivateEvidence() throws Exception {
        var input = mapper.readTree("""
                {"elements":[{"id":"e1","type":"SINGLE","jumps":["2A"],"plannedStartSeconds":30,
                "privateEvidence":{"statement":"should not persist"}}],
                "selection":{"selectedSingles":["2A"],"privateTrainingNotes":"do not persist"},
                "ruleSet":{"id":"r","version":"1","privateDocument":"do not persist"},
                "evidence":{"fullSource":"do not persist"},"notes":"user note"}
                """);
        var projected = projector.project(input);
        assertThat(projected.has("evidence")).isFalse();
        assertThat(projected.path("elements").get(0).has("privateEvidence")).isFalse();
        assertThat(projected.path("selection").has("privateTrainingNotes")).isFalse();
        assertThat(projected.path("ruleSet").has("privateDocument")).isFalse();
        assertThat(projected.path("notes").asText()).isEqualTo("user note");
    }

    @Test void projectsOnlyTypedHistoricalBaselineFields() throws Exception {
        var projected = projector.project(mapper.readTree("""
                {"elements":[],"recoveryBaseline":{"originalBv":12.0,"unchangedFailureBv":10.0,
                "ruleSetId":"r","ruleVersion":"1","continuation":true,"avoidAddedLoad":true,"timingBasis":"TIMED_V1","privateEvidence":"discard"}}
                """));
        var baseline = projected.path("recoveryBaseline");
        assertThat(baseline.path("originalBv").asDouble()).isEqualTo(12.0);
        assertThat(baseline.path("continuation").asBoolean()).isTrue();
        assertThat(baseline.path("avoidAddedLoad").asBoolean()).isTrue();
        assertThat(baseline.path("timingBasis").asText()).isEqualTo("TIMED_V1");
        assertThat(baseline.has("privateEvidence")).isFalse();
        assertThatThrownBy(() -> projector.project(mapper.readTree("{\"elements\":[],\"recoveryBaseline\":{\"originalBv\":-1}}")))
                .isInstanceOf(ApiException.class);
    }

    @Test void storesOnlyBoundedTypedSolverSuffix() throws Exception {
        var input = mapper.readTree("""
                {"elements":[],"sourcePlanId":"00000000-0000-0000-0000-000000000001","sourcePlanRevision":3,
                "completedPrefix":[{"id":"a","type":"SINGLE","jumps":["2T"]}],
                "recoveryMergeBase":{"failureElementId":"a","failureMode":"MISSED_COMBO","failurePlannedKey":"3S+2T","secondHalfStartIndex":1,
                "generatedSuffix":[{"id":"b","type":"SINGLE","jumps":["2A"],"privateEvidence":"discard"}],
                "privateEvidence":"discard"}}
                """);
        var stored = projector.project(input).path("recoveryMergeBase");
        assertThat(stored.path("generatedSuffix").get(0).path("id").asText()).isEqualTo("b");
        assertThat(stored.path("failurePlannedKey").asText()).isEqualTo("3S+2T");
        assertThat(stored.path("generatedSuffix").get(0).has("privateEvidence")).isFalse();
        assertThat(stored.has("privateEvidence")).isFalse();
        var invalid = (com.fasterxml.jackson.databind.node.ObjectNode) input.path("recoveryMergeBase");
        invalid.put("failureElementId", "unrelated");
        assertThatThrownBy(() -> projector.project(input)).isInstanceOf(ApiException.class);
        invalid.put("failureElementId", "a").put("secondHalfStartIndex", 99);
        assertThatThrownBy(() -> projector.project(input)).isInstanceOf(ApiException.class);
    }

    @Test void revokedPlanCannotEnterRecommendationOrRecoveryContext() {
        var plan = new PlanModels.PlanView(UUID.randomUUID(), "plan", PlanModels.Kind.MAIN, 2,
                mapper.createObjectNode(), Instant.now(), Instant.now(), true);
        assertThatThrownBy(() -> PlanService.requireCurrentContext(plan))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("SOURCE_REVOKED"));
    }

    @Test void acceptsCanonicalRecoveryPrefixAndRejectsUnstructuredPlanBody() throws Exception {
        var projected = projector.project(mapper.readTree("{\"elements\":[],\"actualPrefix\":[],\"sourcePlanId\":\"00000000-0000-0000-0000-000000000001\",\"ruleProfileId\":\"isu-2026-27-senior-women-fs\",\"secondHalfStartIndex\":3}"));
        assertThat(projected.has("completedPrefix")).isTrue();
        assertThat(projected.has("actualPrefix")).isFalse();
        assertThat(projected.path("ruleProfileId").asText()).isEqualTo("isu-2026-27-senior-women-fs");
        assertThat(projected.path("secondHalfStartIndex").asInt()).isEqualTo(3);
        assertThatThrownBy(() -> projector.project(mapper.createArrayNode())).isInstanceOf(ApiException.class);
    }
}
