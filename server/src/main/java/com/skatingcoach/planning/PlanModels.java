package com.skatingcoach.planning;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.skatingcoach.scoring.ScoringModels;
import com.skatingcoach.video.VideoJobs.ReviewRef;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class PlanModels {
    private PlanModels() {}
    public enum Kind { MAIN, RECOVERY }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PlanInput(@NotBlank String title, @NotNull Kind kind, @NotNull JsonNode body, Long expectedRevision, UUID requestId) {
        public PlanInput(String title, Kind kind, JsonNode body, Long expectedRevision) {
            this(title, kind, body, expectedRevision, null);
        }
    }

    public record PlanView(UUID id, String title, Kind kind, long revision, JsonNode body, Instant createdAt, Instant updatedAt,
                           boolean contextInvalidated) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RecoveryInput(long expectedRevision, String title, List<ScoringModels.Element> completedPrefix,
                                List<ScoringModels.Element> proposedElements, ScoringModels.RuleSet ruleSet,
                                ScoringModels.SelectionPolicy selection, String failureDescription, ReviewRef videoReview,
                                String ruleProfileId, Integer secondHalfStartIndex, UUID requestId, String notes, JsonNode recoveryBaseline,
                                JsonNode recoveryMergeBase) {
        public RecoveryInput(long expectedRevision, String title, List<ScoringModels.Element> completedPrefix,
                             List<ScoringModels.Element> proposedElements, ScoringModels.RuleSet ruleSet,
                             ScoringModels.SelectionPolicy selection, String failureDescription, ReviewRef videoReview,
                             String ruleProfileId, Integer secondHalfStartIndex, UUID requestId, String notes, JsonNode recoveryBaseline) {
            this(expectedRevision, title, completedPrefix, proposedElements, ruleSet, selection, failureDescription,
                    videoReview, ruleProfileId, secondHalfStartIndex, requestId, notes, recoveryBaseline, null);
        }
        public RecoveryInput(long expectedRevision, String title, List<ScoringModels.Element> completedPrefix,
                             List<ScoringModels.Element> proposedElements, ScoringModels.RuleSet ruleSet,
                             ScoringModels.SelectionPolicy selection, String failureDescription, ReviewRef videoReview,
                             String ruleProfileId, Integer secondHalfStartIndex, UUID requestId, String notes) {
            this(expectedRevision, title, completedPrefix, proposedElements, ruleSet, selection, failureDescription,
                    videoReview, ruleProfileId, secondHalfStartIndex, requestId, notes, null);
        }
        public RecoveryInput(long expectedRevision, String title, List<ScoringModels.Element> completedPrefix,
                             List<ScoringModels.Element> proposedElements, ScoringModels.RuleSet ruleSet,
                             ScoringModels.SelectionPolicy selection, String failureDescription, ReviewRef videoReview,
                             String ruleProfileId, Integer secondHalfStartIndex) {
            this(expectedRevision, title, completedPrefix, proposedElements, ruleSet, selection, failureDescription,
                    videoReview, ruleProfileId, secondHalfStartIndex, null, null);
        }
        public RecoveryInput(long expectedRevision, String title, List<ScoringModels.Element> completedPrefix,
                             List<ScoringModels.Element> proposedElements, ScoringModels.RuleSet ruleSet,
                             ScoringModels.SelectionPolicy selection, String failureDescription, ReviewRef videoReview) {
            this(expectedRevision, title, completedPrefix, proposedElements, ruleSet, selection, failureDescription, videoReview, null, null);
        }

        public RecoveryInput(long expectedRevision, String title, List<ScoringModels.Element> completedPrefix,
                             List<ScoringModels.Element> proposedElements, ScoringModels.RuleSet ruleSet,
                             ScoringModels.SelectionPolicy selection, String failureDescription) {
            this(expectedRevision, title, completedPrefix, proposedElements, ruleSet, selection, failureDescription, null, null, null);
        }
    }

    public record RecoveryView(PlanView plan, ScoringModels.Evaluation evaluation) {}
}
