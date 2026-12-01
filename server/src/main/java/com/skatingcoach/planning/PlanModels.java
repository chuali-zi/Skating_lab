package com.skatingcoach.planning;

import com.fasterxml.jackson.databind.JsonNode;
import com.skatingcoach.scoring.ScoringModels;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import com.skatingcoach.video.VideoJobs.ReviewRef;

public final class PlanModels {
    private PlanModels() {}
    public enum Kind { MAIN, RECOVERY }
    public record PlanInput(@NotBlank String title, @NotNull Kind kind, @NotNull JsonNode body, Long expectedRevision, UUID requestId) {
        public PlanInput(String title, Kind kind, JsonNode body, Long expectedRevision) {
            this(title, kind, body, expectedRevision, null);
        }
    }

    public record PlanView(UUID id, String title, Kind kind, long revision, JsonNode body, Instant createdAt, Instant updatedAt,
                           boolean contextInvalidated) {}
    public record RecoveryInput(long expectedRevision, String title, List<ScoringModels.Element> completedPrefix,
                                List<ScoringModels.Element> proposedElements, ScoringModels.RuleSet ruleSet,
                                ScoringModels.SelectionPolicy selection, String failureDescription, ReviewRef videoReview, UUID requestId, String notes) {

        public RecoveryInput(long expectedRevision, String title, List<ScoringModels.Element> completedPrefix,
                             List<ScoringModels.Element> proposedElements, ScoringModels.RuleSet ruleSet,
                             ScoringModels.SelectionPolicy selection, String failureDescription, ReviewRef videoReview) {
            this(expectedRevision, title, completedPrefix, proposedElements, ruleSet, selection, failureDescription,
                    videoReview, null, null);
        }
        public RecoveryInput(long expectedRevision,String title,List<ScoringModels.Element> completedPrefix,List<ScoringModels.Element> proposedElements,
                ScoringModels.RuleSet ruleSet,ScoringModels.SelectionPolicy selection,String failureDescription) {
            this(expectedRevision,title,completedPrefix,proposedElements,ruleSet,selection,failureDescription,null);
        }
    }
    public record RecoveryView(PlanView plan, ScoringModels.Evaluation evaluation) {}
}
