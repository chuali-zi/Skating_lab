package com.skatingcoach.coach;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.skatingcoach.access.CurrentActor;
import com.skatingcoach.competition.CompetitionEncyclopediaService;
import com.skatingcoach.competition.CompetitionModels.CompetitionDetail;
import com.skatingcoach.competition.CompetitionModels.CompetitionSearchResponse;
import com.skatingcoach.competition.CompetitionModels.CompetitionSummary;
import com.skatingcoach.knowledge.CoachingLibraryService;
import com.skatingcoach.knowledge.CoachingLibraryService.AgentKnowledgeItem;
import com.skatingcoach.knowledge.CoachingLibraryService.AgentKnowledgeSearchResult;
import com.skatingcoach.knowledge.CoachingLibraryService.LibraryEntry;
import com.skatingcoach.knowledge.Evidence;
import com.skatingcoach.scoring.ScoringModels.RuleSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Forgiving, agent-friendly bridge between CoachingAgent and the Competition & Knowledge engines.
 * Automatically falls back to top search hits when an agent supplies a broad or fuzzy key,
 * ensuring tool calls never hit brittle empty dead-ends.
 */
@Component
public class DefaultAgentKnowledgePort implements AgentKnowledgePort {
    private final ObjectMapper mapper;
    private final CompetitionEncyclopediaService competitions;
    private final CoachingLibraryService library;

    public DefaultAgentKnowledgePort(ObjectMapper mapper,
                                     CompetitionEncyclopediaService competitions,
                                     CoachingLibraryService library) {
        this.mapper = mapper;
        this.competitions = competitions;
        this.library = library;
    }

    @Override
    public RetrievalBundle searchCompetitions(String query, String discipline, String level, String programType, int limit) {
        CompetitionSearchResponse response = competitions.search(query, discipline, level, programType, limit);
        List<Evidence> evidence = new ArrayList<>();
        for (CompetitionSummary item : response.items()) {
            competitions.detail(item.key()).ifPresent(detail -> evidence.add(competitions.toEvidence(detail)));
        }
        return new RetrievalBundle(mapper.valueToTree(response), List.copyOf(evidence), Optional.empty());
    }

    @Override
    public RetrievalBundle getCompetitionDetails(String competitionKeyOrQuery) {
        Optional<CompetitionDetail> exact = competitions.detail(competitionKeyOrQuery);
        if (exact.isPresent()) {
            CompetitionDetail detail = exact.get();
            Evidence ev = competitions.toEvidence(detail);
            ObjectNode node = mapper.valueToTree(detail);
            node.put("evidenceId", ev.id().toString());
            return new RetrievalBundle(node, List.of(ev), Optional.ofNullable(detail.executableRuleSet()));
        }
        // Forgiving fallback: if broad name matched multiple divisions (e.g. "中国杯" or "世锦赛"), return top match + alternatives
        CompetitionSearchResponse fallback = competitions.search(competitionKeyOrQuery, "", "", "", 4);
        if (!fallback.items().isEmpty()) {
            CompetitionSummary best = fallback.items().get(0);
            Optional<CompetitionDetail> bestDetail = competitions.detail(best.key());
            if (bestDetail.isPresent()) {
                CompetitionDetail detail = bestDetail.get();
                Evidence ev = competitions.toEvidence(detail);
                ObjectNode node = mapper.valueToTree(detail);
                node.put("evidenceId", ev.id().toString());
                node.put("resolvedFromFuzzyQuery", competitionKeyOrQuery);
                node.set("otherMatchingDivisions", mapper.valueToTree(fallback.items()));
                return new RetrievalBundle(node, List.of(ev), Optional.ofNullable(detail.executableRuleSet()));
            }
        }
        ObjectNode miss = mapper.createObjectNode();
        miss.put("status", "not_found");
        miss.put("hint", "未找到精确匹配的赛事，可改用更宽泛的关键词调用 search_competitions，或按通用训练/自定义规程编排。");
        miss.set("availableCompetitions", mapper.valueToTree(competitions.search("", "", "", "", 6).items()));
        return new RetrievalBundle(miss, List.of(), Optional.empty());
    }

    @Override
    public Optional<RuleSet> resolveExplicitCompetitionRules(String competitionKeyOrName) {
        if (competitionKeyOrName == null || competitionKeyOrName.isBlank()) {
            return Optional.empty();
        }
        return competitions.executableRuleSet(competitionKeyOrName);
    }

    @Override
    public RetrievalBundle searchKnowledge(CurrentActor actor, String query, String category,
                                           String skillLevel, String jumpTag, String competitionKey, int limit) {
        AgentKnowledgeSearchResult result = library.search(actor, query, category, skillLevel, jumpTag, competitionKey, limit);
        List<Evidence> evidence = new ArrayList<>();
        for (AgentKnowledgeItem item : result.items()) {
            library.readEntry(actor, item.id())
                    .or(() -> library.findEvidence(item.evidenceId()).map(ev -> new LibraryEntry(
                            item.id(), item.title(), item.category(), "", item.skillLevels(), item.jumpTags(),
                            List.of(), List.of(), item.summary(), ev.text(), "", ev)))
                    .ifPresent(entry -> evidence.add(entry.evidence()));
        }
        return new RetrievalBundle(mapper.valueToTree(result), List.copyOf(evidence), Optional.empty());
    }

    @Override
    public RetrievalBundle readKnowledgeEntry(CurrentActor actor, String idOrKey) {
        Optional<LibraryEntry> entry = library.readEntry(actor, idOrKey);
        if (entry.isEmpty() && idOrKey != null && !idOrKey.isBlank()) {
            AgentKnowledgeSearchResult fallback = library.search(actor, idOrKey, "", "", "", null, 1);
            if (!fallback.items().isEmpty()) {
                entry = library.readEntry(actor, fallback.items().get(0).id());
            }
        }
        if (entry.isPresent()) {
            LibraryEntry found = entry.get();
            ObjectNode node = mapper.createObjectNode();
            node.put("id", found.id());
            node.put("evidenceId", found.evidence().id().toString());
            node.put("title", found.title());
            node.put("category", found.category());
            node.put("authorOrSource", found.authorOrSource());
            node.set("skillLevels", mapper.valueToTree(found.skillLevels()));
            node.set("jumpTags", mapper.valueToTree(found.jumpTags()));
            node.put("summary", found.summary());
            node.put("content", found.content());
            node.put("agentHints", found.agentHints());
            return new RetrievalBundle(node, List.of(found.evidence()), Optional.empty());
        }
        ObjectNode miss = mapper.createObjectNode();
        miss.put("status", "not_found");
        miss.put("hint", "未找到该条目，请先调用 search_skating_knowledge 获取有效 id。");
        return new RetrievalBundle(miss, List.of(), Optional.empty());
    }
}
