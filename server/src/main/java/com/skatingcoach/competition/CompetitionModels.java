package com.skatingcoach.competition;

import com.fasterxml.jackson.databind.JsonNode;
import com.skatingcoach.scoring.ScoringModels.RuleSet;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

public final class CompetitionModels {
    private CompetitionModels() {}

    public record CompetitionSummary(
            String key, String name, String series, String discipline, String level, String programType,
            Integer durationSeconds, BigDecimal secondHalfStartSeconds, String ruleSummary,
            String championPreview, int referenceLayoutCount) {}

    public record CompetitionSearchResponse(
            int matchedCount, List<CompetitionSummary> items, List<String> suggestedQueries,
            Map<String, List<String>> availableFacets) {}

    /** Keep the editorial rows intact, including season-specific fields outside the calculator. */
    public record CompetitionDetail(
            String key, String name, String englishName, List<String> aliases, String series,
            String organizer, String sourceUrl, String discipline, String level, String programType, Integer durationSeconds,
            BigDecimal secondHalfStartSeconds, String overview, String pacingProfile, String ruleSummary,
            JsonNode ruleSpec, String zayakSummary, List<String> specialRequirements,
            List<JsonNode> historicalEditions, List<JsonNode> referenceLayouts, RuleSet executableRuleSet) {}
}
