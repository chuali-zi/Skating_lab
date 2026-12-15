package com.skatingcoach.scoring;

import static com.skatingcoach.scoring.ScoringModels.*;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** Standard connections offered by the planner. Executed calls are scored separately. */
public record PlannedJumpGroup(List<String> jumps, ElementType type) {
    public static PlannedJumpGroup parse(String code, ElementType hint) {
        String key = code.strip().replace('＋', '+');
        var jumps = Arrays.stream(key.replaceFirst("(?i)\\+?SEQ$", "").split("\\+", -1))
                .map(ScoringService::normalizeJumpCode).toList();
        boolean sequence = hint == ElementType.SEQUENCE || key.toUpperCase(Locale.ROOT).endsWith("SEQ")
                || ScoringService.isSequenceJumps(jumps);
        return new PlannedJumpGroup(jumps, sequence ? ElementType.SEQUENCE : ElementType.COMBINATION);
    }

    public static Optional<String> issue(List<String> jumps, ElementType type, ZayakPolicy rules) {
        if (rules == null || !rules.enabled()) return Optional.empty();
        if (jumps.size() < 2) return Optional.of("连跳至少需要包含 2 个动作。");
        if (jumps.stream().anyMatch(j -> !ScoringService.isPlannedJump(j) && !"1Eu".equals(j))) {
            return Optional.of("编排时请使用未附加技术判定标记的跳跃代码。");
        }
        if (type == ElementType.SEQUENCE && !ScoringService.isSequenceJumps(jumps)) {
            return Optional.of("连续跳（+SEQ）的后续跳跃须包含 Axel。");
        }
        if (type == ElementType.SEQUENCE && rules.shortProgram()) {
            return Optional.of("短节目不允许使用 Axel 连续跳（+SEQ），请使用标准二连跳。");
        }
        long eulers = jumps.stream().filter(ScoringService::isEuler).count();
        if (eulers > 0) {
            if (rules.shortProgram() || rules.eulerMax() == 0) return Optional.of("本组不允许使用 1Eu 连接跳。");
            if (eulers > 1) return Optional.of("一组连跳中最多只能包含 1 个 1Eu 连接跳。");
            if (ScoringService.isEuler(jumps.get(0)) || ScoringService.isEuler(jumps.get(jumps.size() - 1))) {
                return Optional.of("1Eu 只能作为中间连接跳，放在两个动作之间（例如 3F+1Eu+3S）。");
            }
        }
        if (rules.shortProgram() && jumps.size() > 2) return Optional.of("短节目连跳最多包含 2 个跳跃。");
        if (rules.shortProgramRequirements() != null && !rules.shortProgramRequirements().permitsPair(
                ScoringService.revolutionsOf(jumps.get(0)), ScoringService.revolutionsOf(jumps.get(1)), rules.quadAllowed())) {
            return Optional.of("连跳周数组合不满足本组短节目要求。");
        }
        long listed = jumps.size() - (rules.eulerCountsAsListedJump() ? 0 : eulers);
        if (!rules.shortProgram() && listed > 3) return Optional.of("自由滑单组连跳最多包含 3 个计数跳跃。");

        for (int i = 1; i < jumps.size(); i++) {
            String prev = jumps.get(i - 1);
            String curr = jumps.get(i);
            String family = ScoringService.familyOf(curr);
            if (ScoringService.isEuler(prev)) {
                if (!"S".equals(family) && !"F".equals(family) && !"A".equals(family)) {
                    return Optional.of("1Eu 后可接 S、F，或同足三转后接 Axel。");
                }
            } else if (!"T".equals(family) && !"Lo".equals(family) && !ScoringService.isEuler(curr)
                    && !(type == ElementType.SEQUENCE && "A".equals(family))) {
                return Optional.of(prev + " 后不能直接接 " + curr + "。可选择 T、Lo，或经 1Eu 连接 S、F。");
            }
        }
        return Optional.empty();
    }
}
