package com.skatingcoach.api;

import com.skatingcoach.scoring.RuleProfileRegistry;
import com.skatingcoach.scoring.RuleProfileRegistry.RuleProfilesResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/rule-profiles")
public class RuleProfileController {
    private final RuleProfileRegistry registry;

    public RuleProfileController(RuleProfileRegistry registry) {
        this.registry = registry;
    }

    @GetMapping
    public RuleProfilesResponse list() {
        return registry.response();
    }
}
