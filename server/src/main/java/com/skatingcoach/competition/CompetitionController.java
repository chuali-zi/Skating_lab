package com.skatingcoach.competition;

import com.skatingcoach.access.CurrentActorService;
import com.skatingcoach.api.ApiException;
import com.skatingcoach.competition.CompetitionModels.CompetitionDetail;
import com.skatingcoach.competition.CompetitionModels.CompetitionSearchResponse;
import com.skatingcoach.knowledge.CoachingLibraryService.CorpusData;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/competitions")
public class CompetitionController {
    private final CurrentActorService actors;
    private final CompetitionEncyclopediaService encyclopedia;

    public CompetitionController(CurrentActorService actors, CompetitionEncyclopediaService encyclopedia) {
        this.actors = actors;
        this.encyclopedia = encyclopedia;
    }

    @GetMapping
    public CompetitionSearchResponse search(@RequestParam(defaultValue = "") String q,
            @RequestParam(required = false) String discipline, @RequestParam(required = false) String level,
            @RequestParam(required = false) String programType, @RequestParam(defaultValue = "8") String limit) {
        actors.requireActor();
        int size;
        try {
            size = Integer.parseInt(CorpusData.normalize(limit));
        } catch (NumberFormatException unknownLimit) {
            size = 8;
        }
        return encyclopedia.search(q, discipline, level, programType, size);
    }

    @GetMapping("/{key}")
    public CompetitionDetail detail(@PathVariable String key) {
        actors.requireActor();
        return encyclopedia.detail(key).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND,
                "COMPETITION_NOT_FOUND", "未找到对应赛事，请先搜索可用赛事。"));
    }
}
