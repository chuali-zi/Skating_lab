package com.skatingcoach.api;

import com.skatingcoach.planning.ConstrainedLayoutSolver;
import com.skatingcoach.planning.RecoverySolver;
import com.skatingcoach.scoring.RuleProfileRegistry;
import com.skatingcoach.scoring.RuleProfileRegistry.ResolvedRule;
import com.skatingcoach.scoring.ScoringModels;
import com.skatingcoach.scoring.ScoringService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import java.util.concurrent.Semaphore;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/scoring")
public class ScoringController {
    private final ScoringService scoring = new ScoringService();
    private final RuleProfileRegistry ruleProfiles;
    private final RecoverySolver recoverySolver;
    private final ConstrainedLayoutSolver layoutSolver;
    private final Semaphore layoutSlots = new Semaphore(2);

    @Autowired
    public ScoringController(RuleProfileRegistry ruleProfiles, RecoverySolver recoverySolver) {
        this.ruleProfiles = ruleProfiles;
        this.recoverySolver = recoverySolver;
        this.layoutSolver = new ConstrainedLayoutSolver(ruleProfiles);
    }

    public ScoringController() {
        this(new RuleProfileRegistry(), new RecoverySolver());
    }

    @PostMapping("/evaluate")
    public ScoringModels.Evaluation evaluate(@RequestBody ScoringModels.EvaluationRequest input) {
        ResolvedRule resolved = ruleProfiles.resolveForScoring(input.ruleProfileId(), input.ruleSet());
        ScoringModels.Evaluation eval = scoring.evaluate(new ScoringModels.EvaluationRequest(
                input.elements(), resolved.ruleSet(), input.selection(),
                resolved.profile().id(), input.secondHalfStartIndex()));
        return eval.withScoreMode(resolved.scoreMode());
    }

    @PostMapping("/recovery")
    public ScoringModels.RecoveryEvaluation recovery(@RequestBody ScoringModels.RecoveryRequest input) {
        ResolvedRule resolved = ruleProfiles.resolveForScoring(input.ruleProfileId(), input.ruleSet());
        ScoringModels.RecoveryEvaluation rec = scoring.evaluateRecovery(new ScoringModels.RecoveryRequest(
                input.completedPrefix(), input.proposedElements(), resolved.ruleSet(), input.selection(),
                resolved.profile().id(), input.secondHalfStartIndex()));
        return new ScoringModels.RecoveryEvaluation(
                rec.prefixPreserved(), rec.frozenElementCount(),
                rec.evaluation().withScoreMode(resolved.scoreMode()));
    }

    @PostMapping("/compare")
    public ScoringModels.Comparison compare(@RequestBody ScoringModels.ComparisonRequest input) {
        ResolvedRule resolved = ruleProfiles.resolveForScoring(input.ruleProfileId(), input.ruleSet());
        var comparison = scoring.compare(new ScoringModels.ComparisonRequest(
                input.before(), input.after(), resolved.ruleSet(), input.selection(),
                resolved.profile().id(), input.secondHalfStartIndex()));
        return new ScoringModels.Comparison(comparison.before().withScoreMode(resolved.scoreMode()),
                comparison.after().withScoreMode(resolved.scoreMode()), comparison.evaluatedBvDelta(), comparison.changes());
    }

    @PostMapping("/default-failure")
    public ResponseEntity<ScoringModels.FailureScenario> defaultFailure(@RequestBody ScoringModels.EvaluationRequest input) {
        ResolvedRule resolved = ruleProfiles.resolveForScoring(input.ruleProfileId(), input.ruleSet());
        return ResponseEntity.of(scoring.defaultFailureScenario(new ScoringModels.EvaluationRequest(
                input.elements(), resolved.ruleSet(), input.selection(),
                resolved.profile().id(), input.secondHalfStartIndex())));
    }

    @PostMapping("/solve-layout")
    public ConstrainedLayoutSolver.Result solveLayout(@RequestBody ConstrainedLayoutSolver.Input input) {
        if (!layoutSlots.tryAcquire()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "LAYOUT_BUSY", "编排求解繁忙，请稍后再试。");
        }
        try {
            return layoutSolver.solve(input);
        } finally {
            layoutSlots.release();
        }
    }

    @PostMapping("/solve-recovery")
    public ScoringModels.SolveRecoveryResponse solveRecovery(@RequestBody ScoringModels.SolveRecoveryRequest input) {
        return recoverySolver.solve(input);
    }
}
