package com.skatingcoach.planning;

import static com.skatingcoach.scoring.ScoringModels.*;

import com.skatingcoach.api.ApiException;
import com.skatingcoach.scoring.RuleProfileRegistry.ResolvedRule;
import com.skatingcoach.scoring.ScoringService;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.http.HttpStatus;

/** Read-only tool. Saved-plan lookup and revision guards live in PlanService. */
public final class PlanEditPreview {
    public enum Action { MOVE, REPLACE }
    public record Input(Long expectedRevision, Action action, String elementId, Integer toPosition,
                        ElementType replacementType, List<String> replacementJumps,
                        Map<Integer, String> fixedPositions) {
        public Input(Long expectedRevision, Action action, String elementId, Integer toPosition,
                     ElementType replacementType, List<String> replacementJumps) {
            this(expectedRevision, action, elementId, toPosition, replacementType, replacementJumps, null);
        }
    }
    public record Change(String elementId, int beforePosition, int afterPosition, String beforeAction, String afterAction) {}
    public record Result(UUID planId, long sourceRevision, int frozenCount,
                         List<Element> proposedElements, Change change,
                         Evaluation before, Evaluation after, BigDecimal bvDelta) {}

    static Result preview(UUID planId, long revision, List<Element> source, List<Element> prefix,
                          ResolvedRule rules, SelectionPolicy selection, Integer split, Input input) {
        if (input == null || input.action() == null || input.elementId() == null || input.elementId().isBlank()) {
            throw invalid("EDIT_ACTION_REQUIRED", "请提供要修改的动作编号和操作类型。");
        }
        if (source == null || source.isEmpty() || prefix == null || prefix.size() > source.size()
                || !source.subList(0, prefix.size()).equals(prefix)) {
            throw invalid("PLAN_LAYOUT_INVALID", "原方案或已完成的动作不完整，无法预览。");
        }
        var seen = new HashSet<String>();
        int from = -1;
        for (int i=0; i<source.size(); i++) {
            var row = source.get(i);
            if (row == null || row.id() == null || row.id().isBlank() || !seen.add(row.id()))
                throw invalid("PLAN_LAYOUT_INVALID", "原方案动作编号缺失或重复，无法预览。");
            if (input.elementId().equals(row.id())) from = i;
        }
        if (from < 0) throw invalid("EDIT_ELEMENT_NOT_FOUND", "方案中没有这个动作编号。");
        if (from < prefix.size()) throw frozen();
        var fixed = FixedJumpPositions.normalize(input.fixedPositions(), source.size());
        FixedJumpPositions.validateFuture(source, prefix.size(), fixed);
        var proposed = new ArrayList<>(source);
        Element edited = source.get(from);
        int to = from;
        if (input.action() == Action.MOVE) {
            if (input.replacementType() != null || input.replacementJumps() != null
                    || input.toPosition() == null || input.toPosition() < 1 || input.toPosition() > source.size()) {
                throw invalid("INVALID_MOVE", "请只提供动作要移到的最终位置（从 1 开始）。");
            }
            to = input.toPosition() - 1;
            if (to < prefix.size()) throw frozen();
            proposed.remove(from);
            proposed.add(to, edited);
        } else {
            if (input.toPosition() != null || input.replacementType() == null || input.replacementJumps() == null
                    || input.replacementJumps().isEmpty() || input.replacementJumps().size() > 5) {
                throw invalid("INVALID_REPLACEMENT", "请只提供完整的替换动作类型和代码。");
            }
            var jumps = input.replacementJumps().stream().map(ScoringService::normalizeJumpCode).toList();
            if (jumps.stream().anyMatch(j -> !rules.ruleSet().baseValues().containsKey(j))
                    || ScoringService.isEuler(jumps.get(0))
                    || ((input.replacementType() == ElementType.SINGLE) != (jumps.size() == 1))
                    || (input.replacementType() == ElementType.COMBINATION && ScoringService.isSequenceJumps(jumps))) {
                throw invalid("INVALID_REPLACEMENT", "替换动作的分值或类型与所选规则不一致。");
            }
            edited = new Element(edited.id(), input.replacementType(), jumps, edited.plannedStartSeconds());
            proposed.set(from, edited);
        }
        // A move can shift a pinned row without directly targeting that row.
        FixedJumpPositions.validateFuture(proposed, prefix.size(), fixed);
        var scoring = new ScoringService();
        Evaluation before = evaluate(scoring, source, prefix, rules, selection, split);
        Evaluation after = evaluate(scoring, proposed, prefix, rules, selection, split);
        BigDecimal delta = !before.checksComplete() || !after.checksComplete()
                || before.hasViolations() || after.hasViolations() || before.evaluatedTotal() == null || after.evaluatedTotal() == null
                ? null : after.evaluatedTotal().subtract(before.evaluatedTotal());
        return new Result(planId, revision, prefix.size(), List.copyOf(proposed),
                new Change(edited.id(), from + 1, to + 1, ScoringService.elementKey(source.get(from)), ScoringService.elementKey(edited)),
                before, after, delta);
    }

    private static Evaluation evaluate(ScoringService scoring, List<Element> rows, List<Element> prefix,
                                       ResolvedRule rules, SelectionPolicy selection, Integer split) {
        var profile = rules.profile().id();
        var eval = prefix.isEmpty() ? scoring.evaluate(new EvaluationRequest(rows, rules.ruleSet(), selection, profile, split))
                : scoring.evaluateRecovery(new RecoveryRequest(prefix, rows, rules.ruleSet(), selection, profile, split)).evaluation();
        return eval.withScoreMode(rules.scoreMode());
    }

    private static ApiException invalid(String code, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, message);
    }
    private static ApiException frozen() {
        return new ApiException(HttpStatus.CONFLICT, "ACTUAL_PREFIX_LOCKED", "已完成的动作不能替换，也不能把后续动作移到它之前。");
    }
}
