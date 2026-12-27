package com.skatingcoach.planning;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.skatingcoach.api.ApiException;
import com.skatingcoach.scoring.ScoringModels;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Prevent unknown nested fields from becoming an unmanaged copy of private source data. */
@Component
public class PlanBodyProjector {
    private final ObjectMapper mapper;
    public PlanBodyProjector(ObjectMapper mapper) { this.mapper = mapper; }

    public ObjectNode project(JsonNode proposed) {
        if (proposed == null || !proposed.isObject()) throw invalid();
        try {
            ObjectNode clean = mapper.createObjectNode();
            clean.set("elements", mapper.valueToTree(elements(proposed.path("elements"))));
            clean.set("ruleSet", mapper.valueToTree(proposed.path("ruleSet").isNull() || proposed.path("ruleSet").isMissingNode()
                    ? null : mapper.convertValue(proposed.path("ruleSet"), ScoringModels.RuleSet.class)));
            clean.set("selection", mapper.valueToTree(proposed.path("selection").isNull() || proposed.path("selection").isMissingNode()
                    ? null : mapper.convertValue(proposed.path("selection"), ScoringModels.SelectionPolicy.class)));
            JsonNode prefix = proposed.has("completedPrefix") ? proposed.get("completedPrefix") : proposed.get("actualPrefix");
            if (prefix != null && !prefix.isNull()) clean.set("completedPrefix", mapper.valueToTree(elements(prefix)));
            for (String field : List.of("notes", "failureDescription", "ruleProfileId")) {
                if (proposed.path(field).isTextual()) clean.put(field, proposed.path(field).asText());
            }
            if (proposed.path("secondHalfStartIndex").isIntegralNumber()) {
                clean.put("secondHalfStartIndex", proposed.path("secondHalfStartIndex").asInt());
            }
            if (proposed.path("sourcePlanId").isTextual()) clean.put("sourcePlanId", UUID.fromString(proposed.path("sourcePlanId").asText()).toString());
            if (proposed.path("sourcePlanRevision").isIntegralNumber()) clean.put("sourcePlanRevision", proposed.path("sourcePlanRevision").asLong());
            if (proposed.hasNonNull("recoveryBaseline")) {
                JsonNode baseline = proposed.get("recoveryBaseline");
                if (!baseline.isObject()) throw invalid();
                ObjectNode snapshot = mapper.createObjectNode();
                for (String field : List.of("originalBv", "unchangedFailureBv")) {
                    if (baseline.hasNonNull(field)) {
                        JsonNode value = baseline.get(field);
                        if (!value.isNumber() || !Double.isFinite(value.asDouble()) || value.asDouble() < 0) throw invalid();
                        snapshot.set(field, value);
                    }
                }
                for (String field : List.of("ruleSetId", "ruleVersion")) {
                    if (baseline.path(field).isTextual()) snapshot.put(field, baseline.path(field).asText());
                }
                if (baseline.path("continuation").isBoolean()) snapshot.put("continuation", baseline.path("continuation").asBoolean());
                if (baseline.path("avoidAddedLoad").isBoolean()) snapshot.put("avoidAddedLoad", baseline.path("avoidAddedLoad").asBoolean());
                if (baseline.path("timingBasis").isTextual()) {
                    String timing = baseline.path("timingBasis").asText();
                    if (timing.equals("TIMED_V1") || timing.matches("DRAFT_[0-9]{1,3}")) snapshot.put("timingBasis", timing);
                }
                clean.set("recoveryBaseline", snapshot);
            }
            if (proposed.hasNonNull("recoveryMergeBase")) {
                clean.set("recoveryMergeBase", recoveryMergeBase(proposed.get("recoveryMergeBase"), clean));
            }
            if (proposed.hasNonNull("videoReview")) clean.set("videoReview",mapper.valueToTree(mapper.convertValue(proposed.get("videoReview"),com.skatingcoach.video.VideoJobs.ReviewRef.class)));
            return clean;
        } catch (IllegalArgumentException error) { throw invalid(); }
    }

    private ObjectNode recoveryMergeBase(JsonNode input, ObjectNode body) {
        if (!input.isObject()) throw invalid();
        JsonNode prefix = body.path("completedPrefix"), suffix = input.path("generatedSuffix");
        JsonNode id = input.path("failureElementId"), mode = input.path("failureMode");
        if (!body.path("sourcePlanId").isTextual() || body.path("sourcePlanRevision").asLong(0) < 1
                || !prefix.isArray() || prefix.isEmpty() || !suffix.isArray() || prefix.size() + suffix.size() > 24
                || !id.isTextual() || id.asText().isBlank() || id.asText().length() > 128
                || !id.equals(prefix.get(prefix.size() - 1).path("id"))
                || !mode.isTextual() || !List.of("MISSED_COMBO", "POPPED_TO_SINGLE", "FALL_NO_COMBO").contains(mode.asText())) throw invalid();
        var ids = new java.util.HashSet<String>();
        for (JsonNode row : prefix) {
            if (!row.path("id").isTextual() || row.path("id").asText().isBlank() || !ids.add(row.path("id").asText())) throw invalid();
        }
        for (JsonNode row : suffix) {
            JsonNode rowId = row.path("id"), jumps = row.path("jumps"), start = row.path("plannedStartSeconds");
            String type = row.path("type").asText();
            if (!row.isObject() || !rowId.isTextual() || rowId.asText().isBlank() || rowId.asText().length() > 128
                    || !ids.add(rowId.asText()) || !List.of("SINGLE", "COMBINATION", "SEQUENCE").contains(type)
                    || !jumps.isArray() || jumps.size() > 8
                    || (!start.isMissingNode() && !start.isNull()
                        && (!start.isNumber() || !Double.isFinite(start.asDouble()) || start.asDouble() < 0))) throw invalid();
            for (JsonNode jump : jumps) if (!jump.isTextual() || jump.asText().length() > 32) throw invalid();
        }
        var clean = mapper.createObjectNode();
        clean.set("failureElementId", id);
        clean.set("failureMode", mode);
        if (input.hasNonNull("failurePlannedKey")) {
            JsonNode key = input.get("failurePlannedKey");
            if (!key.isTextual() || key.asText().isBlank() || key.asText().length() > 128) throw invalid();
            clean.set("failurePlannedKey", key);
        }
        clean.set("generatedSuffix", mapper.valueToTree(elements(suffix)));
        if (input.hasNonNull("secondHalfStartIndex")) {
            JsonNode split = input.get("secondHalfStartIndex");
            if (!split.isIntegralNumber() || !split.canConvertToInt() || split.asInt() < 0
                    || split.asInt() > prefix.size() + suffix.size()) throw invalid();
            clean.set("secondHalfStartIndex", split);
        }
        return clean;
    }

    private List<ScoringModels.Element> elements(JsonNode value) {
        if (!value.isArray()) throw invalid();
        return mapper.convertValue(value, new TypeReference<>() {});
    }

    private ApiException invalid() { return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PLAN", "方案数据暂时无法处理，请刷新后重试。"); }
}
