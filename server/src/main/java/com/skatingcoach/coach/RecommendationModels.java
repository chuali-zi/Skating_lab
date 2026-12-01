package com.skatingcoach.coach;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.skatingcoach.scoring.ScoringModels;
import com.skatingcoach.video.VideoJobs.ReviewRef;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class RecommendationModels {
    private RecommendationModels() {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RecommendationInput(
            @NotBlank String requestId,
            @NotNull UUID sessionId,
            String prompt,
            UUID planId,
            String ruleBundleId,
            List<ScoringModels.Element> completedPrefix,
            ScoringModels.SelectionPolicy selection,
            String competitionKey,
            ReviewRef videoReview,
            String ruleProfileId,
            String competition,
            String situation,
            ScoringModels.RuleSet ruleSet,
            Integer secondHalfStartIndex
    ) {
        public RecommendationInput(String requestId, UUID sessionId, String prompt, UUID planId, String ruleBundleId,
                                   List<ScoringModels.Element> completedPrefix, ScoringModels.SelectionPolicy selection,
                                   String competitionKey, ReviewRef videoReview) {
            this(requestId, sessionId, prompt, planId, ruleBundleId, completedPrefix, selection,
                    competitionKey, videoReview, null, null, null, null, null);
        }

        public RecommendationInput(String requestId, UUID sessionId, String prompt, UUID planId, String ruleBundleId,
                                   List<ScoringModels.Element> completedPrefix, ScoringModels.SelectionPolicy selection,
                                   String competitionKey) {
            this(requestId, sessionId, prompt, planId, ruleBundleId, completedPrefix, selection,
                    competitionKey, null, null, null, null, null, null);
        }
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record RunView(UUID id, String status, JsonNode result, String errorCode,
                          Instant createdAt, Instant updatedAt, JsonNode progress) {
        public RunView(UUID id, String status, JsonNode result, String errorCode, Instant createdAt, Instant updatedAt) {
            this(id, status, result, errorCode, createdAt, updatedAt, null);
        }
    }

    record WorkRequest(RecommendationInput input, UUID messageId, long sessionRevision) {}

    record StoredRun(RunView view, JsonNode request) {}
}
