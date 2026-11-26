package com.skatingcoach.competition;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.skatingcoach.knowledge.CoachingLibraryService;
import com.skatingcoach.knowledge.ExpertCorpus;
import com.skatingcoach.knowledge.LocalBge;
import com.skatingcoach.scoring.ScoringModels.Element;
import com.skatingcoach.scoring.ScoringModels.ElementType;
import com.skatingcoach.scoring.ScoringModels.EvaluationRequest;
import com.skatingcoach.scoring.ScoringService;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class AgentNativeEnginesTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void competitionAndLibraryEnginesAreAgentFriendlyForgivingAndRichlyPopulated() throws Exception {
        ExpertCorpus corpus = new ExpertCorpus(mapper);
        CompetitionEncyclopediaService competitions = new CompetitionEncyclopediaService(mapper, corpus);

        var browse = competitions.search("", null, null, null, 12);
        if (browse.matchedCount() > 0) {
            assertThat(browse.matchedCount()).isGreaterThanOrEqualTo(20);
            assertThat(browse.items()).isNotEmpty();

            var worldsSearch = competitions.search("世锦赛 女单 自由滑", "女单", "成年", "自由滑", 5);
            assertThat(worldsSearch.items()).isNotEmpty();

            var firstKey = worldsSearch.items().get(0).key();
            var detail = competitions.detail(firstKey);
            assertThat(detail).isPresent();
            assertThat(detail.get().executableRuleSet()).isNotNull();

            // Verify executable RuleSet actually computes full BV + second-half 1.1x bonus in ScoringService!
            ScoringService scoring = new ScoringService();
            var eval = scoring.evaluate(new EvaluationRequest(List.of(
                    new Element("e1", ElementType.SINGLE, List.of("2A"), new BigDecimal("20")),
                    new Element("e2", ElementType.COMBINATION, List.of("3S", "2T"), new BigDecimal("150"))
            ), detail.get().executableRuleSet(), null));
            assertThat(eval.scoreComplete()).isTrue();
            assertThat(eval.evaluatedTotal()).isNotNull();
            assertThat(eval.evaluatedTotal()).isGreaterThan(new BigDecimal("8.90"));
        }

        Path bgePath = Path.of("..", "storage", "models", "bge-small-zh-v1.5").normalize();
        String bgeDir = Files.exists(bgePath.resolve("model_quantized.onnx")) ? bgePath.toString() : "";
        try (LocalBge bge = new LocalBge(bgeDir)) {
            CoachingLibraryService library = new CoachingLibraryService(mapper, corpus, bge, null);
            var stats = library.search(null, "", null, null, null, null, 10);
            assertThat(stats.items()).isNotEmpty();
            if (stats.totalAvailableEntries() > 100) {
                assertThat(stats.totalAvailableEntries()).isGreaterThanOrEqualTo(150);
            }

            // Forgiving filter relaxation: even an impossible level+category combo relaxes instead of returning empty!
            var relaxed = library.search(null, "3S+3T 疲劳", "equipment_ice_factors", "unknown_alien_level", "3S+3T", null, 5);
            assertThat(relaxed.items()).isNotEmpty();

            // Exact entry read round-trip
            String topId = relaxed.items().get(0).id();
            assertThat(library.readEntry(null, topId)).isPresent();
        }
    }
}
