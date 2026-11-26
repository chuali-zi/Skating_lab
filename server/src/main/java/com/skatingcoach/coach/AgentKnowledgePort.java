package com.skatingcoach.coach;

import com.fasterxml.jackson.databind.JsonNode;
import com.skatingcoach.access.CurrentActor;
import com.skatingcoach.knowledge.Evidence;
import com.skatingcoach.scoring.ScoringModels.RuleSet;
import java.util.List;
import java.util.Optional;

/**
 * Agent-native retrieval port exposing competition encyclopedia and skating knowledge library
 * to the multi-turn CoachingAgent without coupling to underlying storage details.
 */
public interface AgentKnowledgePort {

    record RetrievalBundle(JsonNode payload, List<Evidence> evidence, Optional<RuleSet> matchedRuleSet) {}

    RetrievalBundle searchCompetitions(String query, String discipline, String level, String programType, int limit);

    RetrievalBundle getCompetitionDetails(String competitionKeyOrQuery);

    Optional<RuleSet> resolveExplicitCompetitionRules(String competitionKeyOrName);

    RetrievalBundle searchKnowledge(CurrentActor actor, String query, String category,
                                    String skillLevel, String jumpTag, String competitionKey, int limit);

    RetrievalBundle readKnowledgeEntry(CurrentActor actor, String idOrKey);
}
