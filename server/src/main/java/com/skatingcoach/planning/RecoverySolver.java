package com.skatingcoach.planning;

import static com.skatingcoach.scoring.ScoringModels.*;

import com.skatingcoach.api.ApiException;
import com.skatingcoach.scoring.PlannedJumpGroup;
import com.skatingcoach.scoring.RuleProfileRegistry;
import com.skatingcoach.scoring.RuleProfileRegistry.ResolvedRule;
import com.skatingcoach.scoring.ScoringService;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Deterministic Plan B (in-program failure recovery) solver.
 * Freezes the actual prefix and compares one-slot changes to the remaining jumps.
 */
@Service
public class RecoverySolver {
    private final RuleProfileRegistry ruleProfiles;
    private final ScoringService scoring = new ScoringService();

    @Autowired
    public RecoverySolver(RuleProfileRegistry ruleProfiles) {
        this.ruleProfiles = ruleProfiles;
    }

    public RecoverySolver() {
        this(new RuleProfileRegistry());
    }

    public SolveRecoveryResponse solve(SolveRecoveryRequest request) {
        return solve(request, Set.of());
    }

    SolveRecoveryResponse solve(SolveRecoveryRequest request, Set<String> additionalExclusions) {
        Objects.requireNonNull(request, "solve recovery request");
        List<Element> original = request.elements() == null ? List.of() : request.elements();
        validateRows(original);
        if (request.completedPrefix() != null) {
            validateRows(request.completedPrefix());
            if (request.completedPrefix().size() > original.size()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_COMPLETED_PREFIX", "已完成动作超过原编排长度。");
            }
        }
        if (request.failureElementId() != null && !request.failureElementId().isBlank()
                && original.stream().noneMatch(e -> request.failureElementId().equals(e.id()))) {
            throw new ApiException(HttpStatus.CONFLICT, "FAILURE_ELEMENT_NOT_FOUND", "所选失误动作已不存在，请重新选择。");
        }
        ResolvedRule resolved = ruleProfiles.resolveForScoring(request.ruleProfileId(), request.ruleSet());
        RuleSet rules = resolved.ruleSet();
        SelectionPolicy selection = request.selection();
        Map<Integer, String> fixed = FixedJumpPositions.normalize(request.fixedPositions(), original.size());

        Evaluation originalEval = scoring.evaluate(new EvaluationRequest(
                original, rules, selection, resolved.profile().id(), request.secondHalfStartIndex()))
                .withScoreMode(resolved.scoreMode());
        Integer effectiveSplit = originalEval.effectiveSecondHalfStartIndex() != null
                ? originalEval.effectiveSecondHalfStartIndex()
                : Math.max(0, original.size() - resolved.profile().bonusLastElements());

        if (original.isEmpty()) {
            return new SolveRecoveryResponse(
                    null, "当前编排尚无跳跃元素，无法生成失误预案。",
                    BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                    List.of(), List.of(), effectiveSplit, List.of(), originalEval);
        }

        // 1. Build authoritative FailureScenario & completedPrefix
        String mode = request.failureMode() == null || request.failureMode().isBlank()
                ? "MISSED_COMBO" : request.failureMode().strip().toUpperCase(Locale.ROOT);
        // Rehearsal timestamps change scoring, never the recovery policy.
        boolean routeFirst = "MISSED_COMBO".equals(mode);
        boolean automaticScenario = (request.failureElementId() == null || request.failureElementId().isBlank())
                && (request.completedPrefix() == null || request.completedPrefix().isEmpty());
        if (routeFirst && automaticScenario && originalEval.elements().stream()
                .anyMatch(row -> row.jumps().size() > 1 && row.evaluatedValue() == null)) {
            FixedJumpPositions.validateFuture(original, 0, fixed);
            return new SolveRecoveryResponse(null, "连跳分值尚未确定，请手动选择失误动作。",
                    originalEval.evaluatedTotal(), null, null, null,
                    List.of(), List.copyOf(original), effectiveSplit, List.of(), originalEval);
        }
        if (routeFirst && automaticScenario
                && original.stream().noneMatch(row -> row.jumps() != null && row.jumps().size() > 1)) {
            FixedJumpPositions.validateFuture(original, 0, fixed);
            return new SolveRecoveryResponse(null, "当前没有连跳，不需要默认补跳预案。",
                    originalEval.evaluatedTotal(), originalEval.evaluatedTotal(), originalEval.evaluatedTotal(),
                    originalEval.evaluatedTotal() == null ? null : BigDecimal.ZERO.setScale(rules.scoreScale()),
                    List.of(), List.copyOf(original), effectiveSplit, List.of(), originalEval);
        }
        FailureScenario scenario = buildScenario(original, originalEval, request, mode);
        List<Element> prefix = scenario.completedPrefix();
        List<Element> unchangedSuffix = scenario.unchangedSuffix();
        FixedJumpPositions.validateFuture(original, prefix.size(), fixed);
        var departedPins = fixed.entrySet().stream()
                .filter(pin -> pin.getKey() <= prefix.size())
                .filter(pin -> !pin.getValue().equals(FixedJumpPositions.actionKey(prefix.get(pin.getKey() - 1))))
                .map(Map.Entry::getKey).toList();

        List<Element> unchangedFull = new ArrayList<>(prefix.size() + unchangedSuffix.size());
        unchangedFull.addAll(prefix);
        unchangedFull.addAll(unchangedSuffix);

        Evaluation unchangedEval = scoring.evaluateRecovery(new RecoveryRequest(
                prefix, unchangedFull, rules, selection, resolved.profile().id(), effectiveSplit))
                .evaluation().withScoreMode(resolved.scoreMode());
        BigDecimal unchangedBv = unchangedEval.evaluatedTotal() != null
                ? unchangedEval.evaluatedTotal() : unchangedEval.knownSubtotal();

        // 2. Collect candidate recovery suffix plans
        CandidatePlan best = new CandidatePlan(unchangedFull, unchangedEval, unchangedBv, List.of(), 0, true);
        if (!unchangedSuffix.isEmpty()) {
            Set<String> excluded = new HashSet<>(additionalExclusions);
            if (selection != null && selection.globallyExcludedJumps() != null) {
                selection.globallyExcludedJumps().forEach(j -> excluded.add(ScoringService.normalizeJumpCode(j)));
            }
            List<GroupTemplate> groupPool = buildAllowedGroups(rules, selection, original, scenario, excluded, routeFirst);
            List<String> axelPool = buildAllowedAxels(rules, selection, excluded);

            // Strategy A: Upgrade a single remaining SOLO jump by attaching a combo/sequence starting with the SAME first jump
            for (int sIdx = 0; sIdx < unchangedSuffix.size(); sIdx++) {
                if (fixed.containsKey(prefix.size() + sIdx + 1)) continue;
                Element target = unchangedSuffix.get(sIdx);
                if (target.jumps() == null || target.jumps().isEmpty()) continue;
                if (routeFirst && target.jumps().size() != 1) continue;
                String firstJump = ScoringService.normalizeJumpCode(target.jumps().get(0));

                for (GroupTemplate grp : groupPool) {
                    if (grp.jumps().get(0).equals(firstJump)) {
                        if (ScoringService.elementKey(target).equals(grp.key())) continue;
                        Element upgraded = new Element(target.id(), grp.type(), grp.jumps(), target.plannedStartSeconds());
                        best = consider(best, prefix, unchangedSuffix, sIdx, upgraded, true,
                                rules, selection, resolved, effectiveSplit, routeFirst, request.avoidAddedLoad());
                    }
                }
            }

            // A missed-combination preview only appends to the same takeoff.
            // Broader changes are evaluated only in separately chosen failure scenarios.
            if (!routeFirst) {
                // Strategy B: Replace a single remaining slot with any allowed group (e.g. if same takeoff has no combo)
                for (int sIdx = 0; sIdx < unchangedSuffix.size(); sIdx++) {
                    if (fixed.containsKey(prefix.size() + sIdx + 1)) continue;
                    Element target = unchangedSuffix.get(sIdx);
                    for (GroupTemplate grp : groupPool) {
                        if (ScoringService.elementKey(target).equals(grp.key())) continue;
                        Element replaced = new Element(target.id(), grp.type(), grp.jumps(), target.plannedStartSeconds());
                        best = consider(best, prefix, unchangedSuffix, sIdx, replaced,
                                !target.jumps().isEmpty() && grp.jumps().get(0).equals(ScoringService.normalizeJumpCode(target.jumps().get(0))),
                                rules, selection, resolved, effectiveSplit, routeFirst, request.avoidAddedLoad());
                    }
                }

                // Strategy C: If Axel requirement was lost (e.g. popped or failed Axel slot), rescue Axel on a remaining solo slot
                boolean axelMissing = best.eval().zayakLedger() != null && !best.eval().zayakLedger().axelSatisfied();
                if (axelMissing && !axelPool.isEmpty()) {
                    for (int sIdx = 0; sIdx < unchangedSuffix.size(); sIdx++) {
                        if (fixed.containsKey(prefix.size() + sIdx + 1)) continue;
                        Element target = unchangedSuffix.get(sIdx);
                        for (String axel : axelPool) {
                            Element replaced = new Element(target.id(), ElementType.SINGLE, List.of(axel), target.plannedStartSeconds());
                            best = consider(best, prefix, unchangedSuffix, sIdx, replaced, false,
                                    rules, selection, resolved, effectiveSplit, routeFirst, request.avoidAddedLoad());
                        }
                    }
                }
            }
        }

        int scale = rules.scoreScale();
        BigDecimal recoveredBv = best.bv().setScale(scale, rules.roundingMode());
        BigDecimal delta = recoveredBv.subtract(unchangedBv).setScale(scale, rules.roundingMode());

        // If best option offers no BV improvement and baseline has no violations, keep unchanged cleanly
        if (delta.signum() <= 0 && !unchangedEval.hasViolations()) {
            best = new CandidatePlan(unchangedFull, unchangedEval, unchangedBv, List.of(), 0, true);
            recoveredBv = unchangedBv.setScale(scale, rules.roundingMode());
            delta = BigDecimal.ZERO.setScale(scale);
        }

        String instruction = buildInstruction(scenario, mode, unchangedFull, best.elements(), best.changedIds(), routeFirst);
        if (request.avoidAddedLoad()) {
            if (best.changedIds().isEmpty() && routeFirst) {
                instruction = instruction.replace("没有可原路线补接的方案", "未找到符合本次体力限制的原路线补接");
            }
            instruction += " 当前体力下降：不增加后续单组跳数、总周数或最高周数（按动作代码）；BV 为理论分值，非实际兑现收益。";
            if (best.eval().hasViolations()) instruction += " 原安排仍有规则待核对。";
        }
        if (fixed.keySet().stream().anyMatch(pos -> pos > prefix.size())) {
            instruction += " 已保留后续固定跳位。";
        }
        if (!departedPins.isEmpty()) {
            instruction += " 第 " + departedPins + " 跳的实际完成与原固定动作不同，保留实际记录。";
        }
        return new SolveRecoveryResponse(
                scenario,
                instruction,
                originalEval.evaluatedTotal(),
                unchangedEval.evaluatedTotal(),
                best.eval().evaluatedTotal(),
                unchangedEval.evaluatedTotal() != null && best.eval().evaluatedTotal() != null ? delta : null,
                List.copyOf(prefix),
                List.copyOf(best.elements()),
                effectiveSplit,
                List.copyOf(best.changedIds()),
                best.eval(), request.avoidAddedLoad()
        );
    }

    private record GroupTemplate(String key, ElementType type, List<String> jumps, BigDecimal bv) { }

    private static void validateRows(List<Element> rows) {
        var ids = new HashSet<String>();
        for (var row : rows) {
            if (row == null || row.id() == null || row.id().isBlank() || !ids.add(row.id()) ||
                    row.jumps() == null || row.jumps().isEmpty() ||
                    row.jumps().stream().anyMatch(j -> j == null || j.isBlank())) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RECOVERY_LAYOUT", "请检查动作编号和跳跃内容。");
            }
        }
    }

    private record CandidatePlan(
            List<Element> elements,
            Evaluation eval,
            BigDecimal bv,
            List<String> changedIds,
            int editCount,
            boolean keptTakeoff
    ) { }

    private CandidatePlan consider(CandidatePlan currentBest, List<Element> prefix, List<Element> suffix,
                                   int replaceIdx, Element replacement, boolean keptTakeoff,
                                   RuleSet rules, SelectionPolicy selection, ResolvedRule resolved,
                                   Integer effectiveSplit, boolean legalOnly, boolean avoidAddedLoad) {
        if (avoidAddedLoad && !doesNotAddLoad(suffix.get(replaceIdx), replacement)) return currentBest;
        List<Element> candidate = new ArrayList<>(prefix.size() + suffix.size());
        candidate.addAll(prefix);
        for (int i = 0; i < suffix.size(); i++) {
            candidate.add(i == replaceIdx ? replacement : suffix.get(i));
        }
        RecoveryEvaluation rec = scoring.evaluateRecovery(new RecoveryRequest(
                prefix, candidate, rules, selection, resolved.profile().id(), effectiveSplit));
        if (!rec.prefixPreserved()) return currentBest;
        Evaluation eval = rec.evaluation().withScoreMode(resolved.scoreMode());
        if (eval.evaluatedTotal() == null) return currentBest;

        // Ignore candidate if it introduces violations while currentBest is clean
        if (eval.hasViolations() && (legalOnly || !currentBest.eval().hasViolations())) return currentBest;
        // Prefer fixing violations over remaining violated
        boolean fixesViolations = !eval.hasViolations() && currentBest.eval().hasViolations();

        BigDecimal bv = eval.evaluatedTotal();
        int cmp = bv.compareTo(currentBest.bv());
        boolean better = fixesViolations
                || cmp > 0
                || (cmp == 0 && keptTakeoff && !currentBest.keptTakeoff() && currentBest.editCount() >= 1);
        if (!better) return currentBest;

        return new CandidatePlan(candidate, eval, bv, List.of(replacement.id()), 1, keptTakeoff);
    }

    static boolean doesNotAddLoad(Element previous, Element proposed) {
        if (previous.jumps() == null || proposed.jumps() == null
                || previous.jumps().isEmpty() || proposed.jumps().isEmpty()
                || proposed.jumps().size() > previous.jumps().size()
                || previous.jumps().stream().anyMatch(j -> !ScoringService.isPlannedJump(j))
                || proposed.jumps().stream().anyMatch(j -> !ScoringService.isPlannedJump(j))) return false;
        var before = previous.jumps().stream().mapToInt(ScoringService::revolutionsOf).summaryStatistics();
        var after = proposed.jumps().stream().mapToInt(ScoringService::revolutionsOf).summaryStatistics();
        return after.getSum() <= before.getSum() && after.getMax() <= before.getMax();
    }

    private FailureScenario buildScenario(List<Element> original, Evaluation originalEval,
                                          SolveRecoveryRequest request, String mode) {
        if (request.completedPrefix() != null && !request.completedPrefix().isEmpty()) {
            List<Element> prefix = request.completedPrefix();
            int idx = Math.min(prefix.size() - 1, original.size() - 1);
            Element failedOrig = original.get(idx);
            List<Element> suffix = prefix.size() >= original.size()
                    ? List.of() : original.subList(prefix.size(), original.size());
            String desc = request.failureDescription() != null && !request.failureDescription().isBlank()
                    ? request.failureDescription()
                    : "第 " + (idx + 1) + " 跳 " + ScoringService.elementKey(failedOrig)
                      + " 实际完成 " + ScoringService.elementKey(prefix.get(prefix.size() - 1));
            return new FailureScenario(failedOrig.id(), idx + 1, ScoringService.elementKey(failedOrig),
                    List.copyOf(prefix), List.copyOf(suffix), desc);
        }

        int targetIdx = -1;
        if (request.failureElementId() != null && !request.failureElementId().isBlank()) {
            for (int i = 0; i < original.size(); i++) {
                if (request.failureElementId().equals(original.get(i).id())) {
                    targetIdx = i;
                    break;
                }
            }
        }
        if (targetIdx < 0) {
            // Highest evaluated-BV combination/sequence; ties pick earliest
            BigDecimal bestVal = null;
            for (int i = 0; i < original.size(); i++) {
                Element el = original.get(i);
                if (el.jumps() == null || el.jumps().size() < 2) continue;
                BigDecimal val = i < originalEval.elements().size() && originalEval.elements().get(i).evaluatedValue() != null
                        ? originalEval.elements().get(i).evaluatedValue() : BigDecimal.ZERO;
                if (bestVal == null || val.compareTo(bestVal) > 0) {
                    bestVal = val;
                    targetIdx = i;
                }
            }
        }
        if (targetIdx < 0) {
            targetIdx = 0;
        }

        Element failed = original.get(targetIdx);
        String plannedKey = ScoringService.elementKey(failed);
        List<String> actualJumps = computeActualJumps(failed, mode, request.customActualJumps());
        ElementType actualType = actualJumps.size() <= 1 ? ElementType.SINGLE
                : (ScoringService.isSequenceJumps(actualJumps) ? ElementType.SEQUENCE : ElementType.COMBINATION);
        Element actualElement = new Element(failed.id(), actualType, actualJumps, failed.plannedStartSeconds());

        List<Element> prefix = new ArrayList<>(targetIdx + 1);
        prefix.addAll(original.subList(0, targetIdx));
        prefix.add(actualElement);
        List<Element> suffix = targetIdx + 1 >= original.size()
                ? List.of() : original.subList(targetIdx + 1, original.size());

        String actualKey = ScoringService.elementKey(actualElement);
        String desc = request.failureDescription() != null && !request.failureDescription().isBlank()
                ? request.failureDescription()
                : switch (mode) {
                    case "POPPED_TO_SINGLE" -> "假设第 " + (targetIdx + 1) + " 跳 " + plannedKey + " 跳空成 " + actualKey + "。";
                    case "FALL_NO_COMBO" -> "假设第 " + (targetIdx + 1) + " 跳 " + plannedKey + " 落冰失误（实际记录 " + actualKey + "）"
                            + (failed.jumps().size() > actualJumps.size() ? "，未接后跳。" : "。");
                    default -> "假设第 " + (targetIdx + 1) + " 跳 " + plannedKey + " 漏接，实际仅完成 " + actualKey + "。";
                };

        return new FailureScenario(failed.id(), targetIdx + 1, plannedKey,
                List.copyOf(prefix), List.copyOf(suffix), desc);
    }

    private static List<String> computeActualJumps(Element failed, String mode, String customActualJumps) {
        if (customActualJumps != null && !customActualJumps.isBlank()) {
            List<String> parsed = Arrays.stream(customActualJumps.replace('＋', '+').split("\\+"))
                    .map(ScoringService::normalizeJumpCode)
                    .filter(s -> !s.isBlank()).toList();
            if (!parsed.isEmpty()) return parsed;
        }
        String first = failed.jumps() != null && !failed.jumps().isEmpty()
                ? ScoringService.normalizeJumpCode(failed.jumps().get(0)) : "2T";
        if ("POPPED_TO_SINGLE".equals(mode)) {
            String fam = ScoringService.familyOf(first);
            return List.of(fam.isEmpty() ? "1T" : ("1" + fam));
        }
        return List.of(first);
    }

    private List<GroupTemplate> buildAllowedGroups(RuleSet rules, SelectionPolicy selection,
                                                   List<Element> original, FailureScenario scenario, Set<String> excluded, boolean routeFirst) {
        Map<String, BigDecimal> sov = rules.baseValues();
        ZayakPolicy zp = rules.zayak();
        Map<String, GroupTemplate> pool = new LinkedHashMap<>();

        if (selection != null) {
            if (selection.selectedCombinations() != null) {
                for (String raw : selection.selectedCombinations()) {
                    addGroup(pool, raw, null, sov, zp, excluded);
                }
            }
            if (selection.selectedSequences() != null) {
                for (String raw : selection.selectedSequences()) {
                    addGroup(pool, raw, ElementType.SEQUENCE, sov, zp, excluded);
                }
            }
            // If athlete selected 2A and singles, allow standard Axel sequences too when selectedSequences is empty
            if (!routeFirst && zp != null && !zp.shortProgram()
                    && (selection.selectedSequences() == null || selection.selectedSequences().isEmpty())
                    && selection.selectedSingles() != null) {
                Set<String> singles = new HashSet<>();
                selection.selectedSingles().forEach(s -> singles.add(ScoringService.normalizeJumpCode(s)));
                if (singles.contains("2A")) {
                    for (Element el : scenario.unchangedSuffix()) {
                        if (el.jumps() != null && !el.jumps().isEmpty()) {
                            String first = ScoringService.normalizeJumpCode(el.jumps().get(0));
                            if (singles.contains(first)) {
                                addGroup(pool, first + "+2A", ElementType.SEQUENCE, sov, zp, excluded);
                            }
                        }
                    }
                }
            }
        } else {
            // No explicit selection supplied: allow re-attaching the missed combo tail onto remaining solo jumps
            List<String> plannedJumps = Arrays.stream(scenario.plannedElementKey().split("\\+"))
                    .map(ScoringService::normalizeJumpCode).filter(s -> !s.isBlank()).toList();
            if (!routeFirst && plannedJumps.size() >= 2) {
                List<String> tail = plannedJumps.subList(1, plannedJumps.size());
                String tailKey = String.join("+", tail);
                for (Element el : scenario.unchangedSuffix()) {
                    if (el.jumps() != null && el.jumps().size() == 1) {
                        String first = ScoringService.normalizeJumpCode(el.jumps().get(0));
                        addGroup(pool, first + "+" + tailKey, null, sov, zp, excluded);
                        addGroup(pool, first + "+2T", null, sov, zp, excluded);
                    }
                }
            }
            for (Element el : original) {
                if (el.jumps() != null && el.jumps().size() >= 2) {
                    addGroup(pool, ScoringService.elementKey(el), el.type(), sov, zp, excluded);
                }
            }
        }

        return pool.values().stream()
                .sorted(Comparator.comparing(GroupTemplate::bv).reversed().thenComparing(GroupTemplate::key))
                .toList();
    }

    private void addGroup(Map<String, GroupTemplate> out, String rawKey, ElementType explicitType,
                          Map<String, BigDecimal> sov, ZayakPolicy zp, Set<String> excluded) {
        if (rawKey == null || rawKey.isBlank()) return;
        var group = PlannedJumpGroup.parse(rawKey, explicitType);
        List<String> jumps = group.jumps();
        ElementType type = group.type();
        if (jumps.size() < 2 || PlannedJumpGroup.issue(jumps, type, zp).isPresent()) return;
        for (String j : jumps) {
            if (excluded.contains(j) || !sov.containsKey(j)) return;
            if (zp != null && !zp.quadAllowed() && ScoringService.revolutionsOf(j) >= 4) return;
        }
        String key = String.join("+", jumps);
        if (excluded.contains(key) || out.containsKey(key)) return;
        BigDecimal bv = BigDecimal.ZERO;
        for (String j : jumps) bv = bv.add(sov.getOrDefault(j, BigDecimal.ZERO));
        out.put(key, new GroupTemplate(key, type, jumps, bv));
    }

    private List<String> buildAllowedAxels(RuleSet rules, SelectionPolicy selection, Set<String> excluded) {
        Map<String, BigDecimal> sov = rules.baseValues();
        List<String> axels = new ArrayList<>();
        if (selection != null && selection.selectedSingles() != null) {
            for (String s : selection.selectedSingles()) {
                String norm = ScoringService.normalizeJumpCode(s);
                if (ScoringService.isAxel(norm) && ScoringService.isPlannedJump(norm)
                        && !excluded.contains(norm) && sov.containsKey(norm)) {
                    axels.add(norm);
                }
            }
        } else if (!excluded.contains("2A")) {
            axels.add("2A");
        }
        axels.sort(Comparator.comparing((String c) -> sov.getOrDefault(c, BigDecimal.ZERO)).reversed());
        return axels;
    }

    private static String buildInstruction(FailureScenario scenario, String mode,
                                           List<Element> unchangedFull, List<Element> proposedFull,
                                           List<String> changedIds, boolean routeFirst) {
        Element actualFailed = scenario.completedPrefix().get(scenario.completedPrefix().size() - 1);
        String actualKey = ScoringService.elementKey(actualFailed);
        String trigger = switch (mode) {
            case "POPPED_TO_SINGLE" -> "第 " + scenario.position() + " 跳 " + scenario.plannedElementKey() + " 跳空成 " + actualKey;
            case "FALL_NO_COMBO" -> "第 " + scenario.position() + " 跳 " + scenario.plannedElementKey() + " 落冰失误仅成 " + actualKey;
            default -> "第 " + scenario.position() + " 跳 " + scenario.plannedElementKey() + " 漏接仅成 " + actualKey;
        };
        if (changedIds.isEmpty()) {
            return trigger + (routeFirst ? " → 没有可原路线补接的方案，后续保持原安排" : " → 后续保持原安排");
        }
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < proposedFull.size(); i++) {
            Element next = proposedFull.get(i);
            if (!changedIds.contains(next.id())) continue;
            Element prev = i < unchangedFull.size() ? unchangedFull.get(i) : null;
            String prevKey = prev == null ? "" : ScoringService.elementKey(prev);
            String nextKey = ScoringService.elementKey(next);
            if (!prevKey.isEmpty() && nextKey.startsWith(prevKey + "+")) {
                String added = nextKey.substring(prevKey.length());
                parts.add("第 " + (i + 1) + " 跳 " + prevKey + " 补接 " + added);
            } else if (!prevKey.isEmpty()) {
                parts.add("第 " + (i + 1) + " 跳由 " + prevKey + " 改为 " + nextKey);
            } else {
                parts.add("第 " + (i + 1) + " 跳改为 " + nextKey);
            }
        }
        return trigger + " → " + String.join("、", parts) + "，其余保持";
    }
}
