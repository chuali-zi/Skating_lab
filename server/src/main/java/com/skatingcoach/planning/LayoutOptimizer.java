package com.skatingcoach.planning;

import static com.skatingcoach.scoring.ScoringModels.*;

import com.skatingcoach.api.ApiException;
import com.skatingcoach.scoring.PlannedJumpGroup;
import com.skatingcoach.scoring.RuleProfileRegistry;
import com.skatingcoach.scoring.RuleProfileRegistry.RuleProfile;
import com.skatingcoach.scoring.ScoringService;
import java.math.BigDecimal;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Deterministic search over a bounded repertoire, grouped by the number of late combinations.
 * Candidates are re-scored with the selected rules before publication.
 */
@Service
public class LayoutOptimizer {
    private static final Pattern JUMP_TOKEN = Pattern.compile("(?i)(?<![a-z0-9])([1-4](?:lz|lo|[atsf])(?:\\s*\\+\\s*(?:1?eu|[1-4](?:lz|lo|[atsf])))*)(?![a-z0-9])");
    private static final Pattern POSITION = Pattern.compile("第\\s*([0-9]{1,3}|[一二三四五六七八九十])\\s*[跳组]");

    private final RuleProfileRegistry ruleProfiles;
    private final RecoverySolver recoverySolver;
    private final ScoringService scoring = new ScoringService();

    public record Constraints(
            Set<String> mustInclude,
            Set<String> avoidJumps,
            Set<String> preferEarly,
            Set<String> preferLate,
            Map<Integer, String> fixedPositions
    ) {
        public Constraints(Set<String> mustInclude, Set<String> avoidJumps, Set<String> preferEarly, Set<String> preferLate) {
            this(mustInclude, avoidJumps, preferEarly, preferLate, Map.of());
        }

        public static Constraints empty() {
            return new Constraints(Set.of(), Set.of(), Set.of(), Set.of());
        }
    }

    public record TierCandidate(
            String id,
            String tier,
            String tierLabel,
            String title,
            String shortTag,
            String oneLiner,
            BigDecimal totalBv,
            BigDecimal deltaBvFromConservative,
            int secondHalfStartIndex,
            int secondHalfComboCount,
            String zayakSummary,
            List<Element> elements,
            Evaluation evaluation,
            SolveRecoveryResponse defaultRecovery
    ) { }

    public record OptimizationResult(
            RuleProfile profile,
            List<TierCandidate> candidates
    ) { }

    @Autowired
    public LayoutOptimizer(RuleProfileRegistry ruleProfiles, RecoverySolver recoverySolver) {
        this.ruleProfiles = ruleProfiles;
        this.recoverySolver = recoverySolver;
    }

    public LayoutOptimizer() {
        this(new RuleProfileRegistry(), new RecoverySolver());
    }

    public OptimizationResult optimize(RuleProfile profile, SelectionPolicy selection, Constraints constraints) {
        RuleProfile activeProfile = profile != null ? profile : ruleProfiles.defaultProfile();
        Constraints effectiveConstraints = constraints != null ? constraints : Constraints.empty();
        RuleSet rules = activeProfile.ruleSet();
        boolean custom = ruleProfiles.isCustomSnapshot(rules);
        ZayakPolicy zp = custom ? rules.zayak()
                : (rules.zayak() != null ? rules.zayak() : ZayakPolicy.isu202627Fs());
        Map<String, BigDecimal> sov = rules.baseValues();

        Set<String> excluded = new HashSet<>(effectiveConstraints.avoidJumps());
        if (selection != null && selection.globallyExcludedJumps() != null) {
            selection.globallyExcludedJumps().forEach(j -> excluded.add(ScoringService.normalizeJumpCode(j)));
        }

        List<SingleOption> soloPool = buildSoloPool(selection, sov, zp, excluded, custom);
        List<GroupOption> groupPool = buildGroupPool(selection, soloPool, sov, zp, excluded);

        // Bound the optimizer's search, not the supplied rule or the editor's scoring limit.
        int maxElements = custom ? Math.min(activeProfile.maxElements(), 32) : activeProfile.maxElements();
        var pins = effectiveConstraints.fixedPositions();
        if (maxElements == 0 || pins.keySet().stream().anyMatch(p -> p < 1 || p > maxElements)) {
            return new OptimizationResult(activeProfile, List.of());
        }
        Set<String> available = new HashSet<>();
        soloPool.forEach(s -> available.add(s.code()));
        groupPool.forEach(g -> available.add(g.key()));
        if (!available.containsAll(pins.values())) return new OptimizationResult(activeProfile, List.of());
        groupPool.forEach(g -> available.addAll(g.jumps()));
        if (!available.containsAll(effectiveConstraints.mustInclude())) return new OptimizationResult(activeProfile, List.of());
        int bonusWindow = Math.min(maxElements, activeProfile.bonusLastElements());
        int splitIndex = Math.max(0, maxElements - bonusWindow);

        // Prefer a full set of groups when the repertoire and pins allow one.
        int maxGroups = groupPool.isEmpty() ? 0 : Math.min(maxElements, activeProfile.maxGroups());
        List<TierSpec> specs = new ArrayList<>();
        int chosenGroupCount = 0;
        Solution probe = null;
        // Opposite-half pins can leave only an intermediate tier feasible.
        for (int k = maxGroups; k >= 0 && probe == null; k--) {
            for (int late = Math.max(0, k - splitIndex); late <= Math.min(k, bonusWindow); late++) {
                probe = solveTier(k, late, maxElements, splitIndex,
                        groupPool, soloPool, rules, selection, effectiveConstraints);
                if (probe != null) {
                    chosenGroupCount = k;
                    break;
                }
            }
        }

        // Build distinct tiers based on chosenGroupCount and rule segment
        int maxSecondHalfGroups = Math.min(chosenGroupCount, bonusWindow);
        if (chosenGroupCount == 0) {
            specs.add(new TierSpec("cand-conservative", "CONSERVATIVE", "稳健版", "稳健单跳版",
                    "全单跳排布 · 稳步兑现", 0));
        } else if (maxSecondHalfGroups == 0) {
            specs.add(new TierSpec("cand-conservative", "CONSERVATIVE", "稳健版", "自定义规则方案", "按已选动作生成", 0));
        } else if ((zp != null && zp.shortProgram()) || maxSecondHalfGroups == 1) {
            specs.add(new TierSpec("cand-conservative", "CONSERVATIVE", "稳健版", "稳健兑现版",
                    "连跳前置 · 末跳单跳×1.1", 0));
            specs.add(new TierSpec("cand-aggressive", "AGGRESSIVE", "进取版", "进取争分版",
                    "连跳后置 · 吃满 1.1× 加成", 1));
        } else {
            String consTag = chosenGroupCount == 2 ? "双连跳前置 · 后半纯单跳" : "全连跳前置 · 后半纯单跳";
            String aggTag = "后半安排 " + maxSecondHalfGroups + " 组连跳 · 试算 1.1×";
            int balanced = probe != null && probe.secondHalfGroupCount() > 0
                    && probe.secondHalfGroupCount() < maxSecondHalfGroups ? probe.secondHalfGroupCount() : 1;
            specs.add(new TierSpec("cand-conservative", "CONSERVATIVE", "稳健版", "稳健兑现版", consTag, 0));
            specs.add(new TierSpec("cand-balanced", "BALANCED", "均衡版", "均衡配置版",
                    "前半 " + (chosenGroupCount - balanced) + " 组连跳 · 后半 " + balanced + " 组", balanced));
            specs.add(new TierSpec("cand-aggressive", "AGGRESSIVE", "进取版", "进取冲分版", aggTag, maxSecondHalfGroups));
        }

        List<SolvedTier> solvedTiers = new ArrayList<>();
        Set<String> seenSignatures = new HashSet<>();
        for (TierSpec spec : specs) {
            Solution sol = probe != null && probe.secondHalfGroupCount() == spec.secondHalfGroups() ? probe
                    : solveTier(chosenGroupCount, spec.secondHalfGroups(), maxElements, splitIndex,
                    groupPool, soloPool, rules, selection, effectiveConstraints);
            if (sol == null) continue;
            String sig = sol.elements().stream().map(ScoringService::elementKey).reduce((a, b) -> a + "|" + b).orElse("")
                    + "@" + sol.splitIndex();
            if (seenSignatures.add(sig)) {
                solvedTiers.add(new SolvedTier(spec, sol));
            }
        }

        // Fallback if very tiny selection couldn't fill maxElements: fill whatever legal subset is possible
        if (solvedTiers.isEmpty() && pins.isEmpty() && (zp == null || !zp.shortProgram())) {
            Solution fallback = buildMinimalFallback(soloPool, groupPool, activeProfile, rules, selection, maxElements);
            if (fallback != null && fallback.eval().scoreComplete() && fallback.eval().checksComplete()
                    && !fallback.eval().hasViolations() && includesRequired(fallback.elements(), effectiveConstraints)) {
                solvedTiers.add(new SolvedTier(
                        new TierSpec("cand-conservative", "CONSERVATIVE", "稳健版", "当前可用编排",
                                "按已选动作生成", fallback.secondHalfGroupCount()),
                        fallback));
            }
        }

        BigDecimal baseBv = solvedTiers.isEmpty() ? BigDecimal.ZERO : solvedTiers.get(0).solution().bv();
        List<TierCandidate> candidates = new ArrayList<>();
        for (SolvedTier st : solvedTiers) {
            Solution sol = st.solution();
            BigDecimal totalBv = sol.bv().setScale(rules.scoreScale(), rules.roundingMode());
            BigDecimal delta = totalBv.subtract(baseBv).setScale(rules.scoreScale(), rules.roundingMode());
            String zayakSummary = sol.eval().zayakLedger() != null
                    ? sol.eval().zayakLedger().summaryLine() : "";
            String oneLiner = buildOneLiner(sol, delta, solvedTiers.get(0).spec().tierLabel());

            SolveRecoveryResponse defaultRec = null;
            if (sol.elements().stream().anyMatch(e -> e.jumps().size() >= 2)) {
                defaultRec = recoverySolver.solve(new SolveRecoveryRequest(
                        sol.elements(), rules, activeProfile.id(), sol.splitIndex(),
                        selection, null, "MISSED_COMBO", null, null, null, pins), excluded);
            }

            candidates.add(new TierCandidate(
                    st.spec().id(),
                    st.spec().tier(),
                    st.spec().tierLabel(),
                    st.spec().title(),
                    custom ? activeProfile.shortLabel() : st.spec().shortTag(),
                    oneLiner,
                    totalBv,
                    delta,
                    sol.splitIndex(),
                    sol.secondHalfGroupCount(),
                    zayakSummary,
                    sol.elements(),
                    custom ? sol.eval().withScoreMode("CUSTOM_RULES") : sol.eval(),
                    defaultRec
            ));
        }

        return new OptimizationResult(activeProfile, List.copyOf(candidates));
    }


    /** Extracts lightweight deterministic constraints from freeform Chinese skating notes. */
    public static Constraints parseConstraintsFromText(String text) {
        if (text == null || text.isBlank()) return Constraints.empty();
        Set<String> must = new LinkedHashSet<>();
        Set<String> avoid = new LinkedHashSet<>();
        Set<String> early = new LinkedHashSet<>();
        Set<String> late = new LinkedHashSet<>();
        Map<Integer, String> pins = new TreeMap<>();

        for (String clause : text.split("[，。；！？\\n,;.!?]+")) {
            String c = clause.strip();
            if (c.isEmpty()) continue;
            List<String> jumps = extractJumpTokens(c);
            if (jumps.isEmpty()) continue;

            // Ignore future aspiration statements like "希望明年学会3A" / "目标学会3A"
            if (c.matches(".*(以后|明年|未来|希望学|想学|还没学会|不会|目前不会|暂未掌握).*")) {
                if (c.matches(".*(还没学会|不会|目前不会|暂未掌握).*")) {
                    avoid.addAll(jumps);
                }
                continue;
            }
            if (c.matches(".*(不要|禁用|禁止|排除|不用|别排|去掉|不想跳|不跳).*")) {
                avoid.addAll(jumps);
                continue;
            }
            Matcher position = POSITION.matcher(c);
            if (jumps.size() == 1 && c.contains("固定") && !c.matches(".*(不固定|不必固定|不一定|希望|想要).*")
                    && position.find()) {
                String number = position.group(1);
                int index = "一二三四五六七八九十".indexOf(number) + 1;
                if (index == 0) index = Integer.parseInt(number);
                String previous = pins.putIfAbsent(index, jumps.get(0));
                if (previous != null && !previous.equals(jumps.get(0))) {
                    throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                            "FIXED_POSITION_CONFLICT", "同一跳位指定了两个不同动作。");
                }
            } else if (c.matches(".*(必须|一定|必用|保留|务必).*") && !c.matches(".*(不一定|不必|不是必须).*")) {
                must.addAll(jumps);
            }
            if (c.matches(".*(前半|开场|前置|放前面|第一跳).*")) {
                early.addAll(jumps);
            }
            if (c.matches(".*(后半|后置|放后面|末跳|压轴).*")) {
                late.addAll(jumps);
            }
        }
        return new Constraints(Set.copyOf(must), Set.copyOf(avoid), Set.copyOf(early), Set.copyOf(late),
                Collections.unmodifiableMap(pins));
    }

    private static List<String> extractJumpTokens(String text) {
        List<String> out = new ArrayList<>();
        Matcher m = JUMP_TOKEN.matcher(text.replace('＋', '+'));
        while (m.find()) {
            String raw = m.group(1).replaceAll("\\s+", "");
            String normalized = Arrays.stream(raw.split("\\+"))
                    .map(ScoringService::normalizeJumpCode)
                    .filter(s -> !s.isBlank())
                    .reduce((a, b) -> a + "+" + b).orElse("");
            if (!normalized.isBlank()) out.add(normalized);
        }
        return out;
    }

    private record SingleOption(String code, int rev, String family, BigDecimal bv) { }

    private record GroupOption(String key, ElementType type, List<String> jumps, BigDecimal bv,
                               boolean hasEuler, boolean isThreeJump, boolean hasAxel) { }

    private record TierSpec(String id, String tier, String tierLabel, String title, String shortTag, int secondHalfGroups) { }

    private record SolvedTier(TierSpec spec, Solution solution) { }

    private record Solution(
            List<Element> elements,
            Evaluation eval,
            BigDecimal bv,
            int splitIndex,
            int secondHalfGroupCount,
            int distinctGroupCount,
            int distinctJumpCount,
            int preferenceScore
    ) { }

    private Solution solveTier(int kGroups, int secondHalfGroups, int maxElements, int splitIndex,
                               List<GroupOption> groupPool, List<SingleOption> soloPool,
                               RuleSet rules, SelectionPolicy selection,
                               Constraints constraints) {
        int firstHalfGroups = kGroups - secondHalfGroups;
        int firstHalfSlots = splitIndex;
        int secondHalfSlots = maxElements - splitIndex;
        if (firstHalfGroups > firstHalfSlots || secondHalfGroups > secondHalfSlots) return null;
        int freeEarlyGroups = firstHalfGroups, freeLateGroups = secondHalfGroups;
        int freeEarlySolos = firstHalfSlots - firstHalfGroups, freeLateSolos = secondHalfSlots - secondHalfGroups;
        for (var pin : constraints.fixedPositions().entrySet()) {
            if (pin.getKey() <= splitIndex) {
                if (pin.getValue().contains("+")) freeEarlyGroups--; else freeEarlySolos--;
            } else {
                if (pin.getValue().contains("+")) freeLateGroups--; else freeLateSolos--;
            }
        }
        if (freeEarlyGroups < 0 || freeLateGroups < 0 || freeEarlySolos < 0 || freeLateSolos < 0) return null;
        int solosNeeded = maxElements - kGroups;
        if (solosNeeded < 0) return null;

        ZayakPolicy zp = rules.zayak() != null && rules.zayak().enabled() ? rules.zayak() : null;
        Set<String> required = new HashSet<>(constraints.mustInclude());
        required.addAll(constraints.fixedPositions().values());
        if (required.stream().filter(s -> s.contains("+")).count() > kGroups) return null;
        List<GroupOption> topGroups = new ArrayList<>(groupPool.subList(0, Math.min(16, groupPool.size())));
        for (int i = 16; i < groupPool.size(); i++) {
            if (required.contains(groupPool.get(i).key())) topGroups.add(groupPool.get(i));
        }
        List<SingleOption> topSolos = selectSearchSolos(soloPool, 14, required);

        BestHolder best = new BestHolder(scoring.layoutEvaluator(rules, selection, splitIndex));
        boolean custom = ruleProfiles.isCustomSnapshot(rules);
        if (custom) best.remainingNodes = 5000;
        List<GroupOption> pickedGroups = new ArrayList<>(kGroups);
        searchGroups(0, kGroups, custom, pickedGroups, topGroups, topSolos, solosNeeded,
                secondHalfGroups, maxElements, splitIndex, rules, zp, constraints, best);
        if (!custom && best.solution == null && kGroups > 0 && !topGroups.isEmpty()) {
            searchGroups(0, kGroups, true, pickedGroups, topGroups, topSolos, solosNeeded,
                    secondHalfGroups, maxElements, splitIndex, rules, zp, constraints, best);
        }
        return best.solution;
    }

    private static final class BestHolder {
        final Function<List<Element>, Evaluation> evaluate;
        Solution solution;
        double bestRawEstimate = -1.0;
        int remainingNodes = Integer.MAX_VALUE;

        BestHolder(Function<List<Element>, Evaluation> evaluate) {
            this.evaluate = evaluate;
        }

        void offer(Solution candidate) {
            if (solution == null || isBetter(candidate, solution)) {
                solution = candidate;
                bestRawEstimate = candidate.bv().doubleValue();
            }
        }

        private static boolean isBetter(Solution a, Solution b) {
            int bvCmp = a.bv().compareTo(b.bv());
            if (bvCmp != 0) return bvCmp > 0;
            if (a.distinctGroupCount() != b.distinctGroupCount()) return a.distinctGroupCount() > b.distinctGroupCount();
            if (a.preferenceScore() != b.preferenceScore()) return a.preferenceScore() > b.preferenceScore();
            return a.distinctJumpCount() > b.distinctJumpCount();
        }
    }

    private void searchGroups(int startIdx, int remainingGroups, boolean allowSameCombo, List<GroupOption> picked,
                              List<GroupOption> groupPool, List<SingleOption> soloPool, int solosNeeded,
                              int secondHalfGroups, int maxElements, int splitIndex,
                              RuleSet rules,
                              ZayakPolicy zp, Constraints constraints, BestHolder best) {
        if (best.remainingNodes <= 0) return;
        best.remainingNodes--;
        if (remainingGroups == 0) {
            for (String key : constraints.mustInclude()) {
                if (key.contains("+") && picked.stream().noneMatch(g -> g.key().equals(key))) return;
            }
            for (String pin : constraints.fixedPositions().values()) {
                if (pin.contains("+") && picked.stream().noneMatch(g -> g.key().equals(pin))) return;
            }
            // Build initial Zayak counts from picked groups and branch-and-bound solos
            ZayakState state = ZayakState.fromGroups(picked, zp);
            if (state == null) return;
            List<SingleOption> pickedSolos = new ArrayList<>(solosNeeded);
            var requiredSolos = new ArrayList<String>();
            for (String pin : constraints.fixedPositions().values()) if (!pin.contains("+")) requiredSolos.add(pin);
            for (String key : constraints.mustInclude()) {
                if (!key.contains("+") && !requiredSolos.contains(key) && picked.stream().noneMatch(g -> g.jumps().contains(key))) {
                    requiredSolos.add(key);
                }
            }
            if (requiredSolos.size() > solosNeeded) return;
            for (String key : requiredSolos) {
                var solo = soloPool.stream().filter(s -> s.code().equals(key)).findFirst().orElse(null);
                if (solo == null || (zp != null && !state.canAddSolo(solo, zp))) return;
                state.pushSolo(solo);
                pickedSolos.add(solo);
            }
            searchSolos(0, solosNeeded - pickedSolos.size(), pickedSolos, picked, soloPool, state,
                    secondHalfGroups, maxElements, splitIndex, rules, zp, constraints, best);
            return;
        }
        for (int i = startIdx; i < groupPool.size(); i++) {
            GroupOption opt = groupPool.get(i);
            picked.add(opt);
            if (zp == null || ZayakState.groupsCompatible(picked, zp)) {
                searchGroups(allowSameCombo ? i : i + 1, remainingGroups - 1, allowSameCombo, picked, groupPool, soloPool, solosNeeded,
                        secondHalfGroups, maxElements, splitIndex, rules, zp, constraints, best);
            }
            picked.remove(picked.size() - 1);
        }
    }

    private void searchSolos(int startIdx, int remainingSolos, List<SingleOption> pickedSolos,
                             List<GroupOption> pickedGroups, List<SingleOption> soloPool, ZayakState state,
                             int secondHalfGroups, int maxElements, int splitIndex,
                             RuleSet rules,
                             ZayakPolicy zp, Constraints constraints, BestHolder best) {
        if (best.remainingNodes <= 0) return;
        best.remainingNodes--;
        if (remainingSolos == 0) {
            if (zp != null && zp.axelRequired() && !state.hasAxel) return;
            evaluateArrangement(pickedGroups, pickedSolos, secondHalfGroups, splitIndex, constraints, best);
            return;
        }

        // Branch-and-bound upper bound check (with generous 1.1x margin)
        if (best.bestRawEstimate > 0 && startIdx < soloPool.size()) {
            double maxPossible = state.rawBvSum + remainingSolos * soloPool.get(startIdx).bv().doubleValue();
            double multiplier = rules.bonus().enabled() && rules.bonus().multiplier() != null
                    ? Math.max(1, rules.bonus().multiplier().doubleValue()) : 1;
            multiplier *= Math.max(1, rules.sequenceMultiplier().doubleValue());
            if (maxPossible * multiplier + maxElements * Math.pow(10, -rules.scoreScale()) < best.bestRawEstimate) return;
        }

        boolean mustPickAxelNow = zp != null && zp.axelRequired() && !state.hasAxel && remainingSolos == 1;

        for (int i = startIdx; i < soloPool.size(); i++) {
            SingleOption s = soloPool.get(i);
            if (mustPickAxelNow && !"A".equals(s.family())) continue;
            if (zp != null && !state.canAddSolo(s, zp)) continue;

            state.pushSolo(s);
            pickedSolos.add(s);
            // Allow repeating a solo code only if Zayak permits (rev <= 2 or already in a group)
            boolean canRepeatNext = zp == null || (!zp.shortProgram() && (s.rev() <= 2 || state.inGroupHighCodes.contains(s.code())));
            searchSolos(canRepeatNext ? i : i + 1, remainingSolos - 1, pickedSolos, pickedGroups, soloPool, state,
                    secondHalfGroups, maxElements, splitIndex, rules, zp, constraints, best);
            pickedSolos.remove(pickedSolos.size() - 1);
            state.popSolo(s);
        }
    }

    private void evaluateArrangement(List<GroupOption> groups, List<SingleOption> solos,
                                     int secondHalfGroups, int splitIndex,
                                     Constraints constraints, BestHolder best) {
        // Order groups descending by BV (prefer late-preferred groups in 2nd half, early-preferred in 1st half)
        List<GroupOption> orderedGroups = new ArrayList<>(groups);
        orderedGroups.sort(Comparator.comparing(GroupOption::bv).reversed()
                .thenComparingInt(g -> constraints.preferLate().contains(g.key()) ? -1 : (constraints.preferEarly().contains(g.key()) ? 1 : 0)));

        int lateGroupCount = secondHalfGroups;
        int secondHalfSolosCount = (groups.size() + solos.size() - splitIndex) - secondHalfGroups;
        List<SingleOption> orderedSolos = new ArrayList<>(solos);
        orderedSolos.sort(Comparator.comparing(SingleOption::bv).reversed()
                .thenComparingInt(s -> constraints.preferLate().contains(s.code()) ? -1 : (constraints.preferEarly().contains(s.code()) ? 1 : 0)));

        // Reserve exact rows first, then distribute the remaining jumps within each half.
        var pinned = new TreeMap<Integer, Element>();
        for (var pin : constraints.fixedPositions().entrySet()) {
            int slot = pin.getKey();
            String key = pin.getValue();
            if (key.contains("+")) {
                var match = orderedGroups.stream().filter(g -> g.key().equals(key)).findFirst().orElse(null);
                if (match == null) return;
                orderedGroups.remove(match);
                pinned.put(slot, new Element("e" + slot, match.type(), match.jumps()));
                if (slot > splitIndex) lateGroupCount--;
            } else {
                var match = orderedSolos.stream().filter(s -> s.code().equals(key)).findFirst().orElse(null);
                if (match == null) return;
                orderedSolos.remove(match);
                pinned.put(slot, new Element("e" + slot, ElementType.SINGLE, List.of(key)));
                if (slot > splitIndex) secondHalfSolosCount--;
            }
        }
        if (lateGroupCount < 0 || lateGroupCount > orderedGroups.size()
                || secondHalfSolosCount < 0 || secondHalfSolosCount > orderedSolos.size()) return;
        List<GroupOption> lateGroups = orderedGroups.subList(0, lateGroupCount);
        List<GroupOption> earlyGroups = orderedGroups.subList(lateGroupCount, orderedGroups.size());
        List<SingleOption> lateSolos = new ArrayList<>(orderedSolos.subList(0, secondHalfSolosCount));
        List<SingleOption> earlySolos = new ArrayList<>(orderedSolos.subList(secondHalfSolosCount, orderedSolos.size()));

        // Natural figure skating choreography order:
        // First half: combos first (fresh legs), then first-half solos descending by BV
        // Second half: combos right after half-way, then second-half solos descending by BV
        List<Element> elements = new ArrayList<>(groups.size() + solos.size());
        int idCounter = 1;
        for (GroupOption g : earlyGroups) {
            elements.add(new Element("e" + (idCounter++), g.type(), g.jumps(), null));
        }
        for (SingleOption s : earlySolos) {
            elements.add(new Element("e" + (idCounter++), ElementType.SINGLE, List.of(s.code()), null));
        }
        for (GroupOption g : lateGroups) {
            elements.add(new Element("e" + (idCounter++), g.type(), g.jumps(), null));
        }
        for (SingleOption s : lateSolos) {
            elements.add(new Element("e" + (idCounter++), ElementType.SINGLE, List.of(s.code()), null));
        }
        if (!pinned.isEmpty()) {
            pinned.forEach((position, row) -> elements.add(position - 1, row));
            for (int i = 0; i < elements.size(); i++) {
                Element row = elements.get(i);
                elements.set(i, new Element("e" + (i + 1), row.type(), row.jumps()));
            }
        }
        if (!includesRequired(elements, constraints)) return;

        Evaluation eval = best.evaluate.apply(elements);
        if (!eval.scoreComplete() || !eval.checksComplete() || eval.evaluatedTotal() == null || eval.hasViolations()) {
            return;
        }

        int distinctGroups = (int) groups.stream().map(GroupOption::key).distinct().count();
        Set<String> allJumps = new HashSet<>();
        for (Element e : elements) allJumps.addAll(e.jumps());

        int prefScore = 0;
        for (int i = 0; i < elements.size(); i++) {
            String key = ScoringService.elementKey(elements.get(i));
            boolean isLate = i >= splitIndex;
            if (!isLate && constraints.preferEarly().contains(key)) prefScore += 2;
            if (isLate && constraints.preferLate().contains(key)) prefScore += 2;
            if (isLate && constraints.preferEarly().contains(key)) prefScore -= 2;
            if (!isLate && constraints.preferLate().contains(key)) prefScore -= 2;
        }
        best.offer(new Solution(List.copyOf(elements), eval, eval.evaluatedTotal(), splitIndex,
                secondHalfGroups, distinctGroups, allJumps.size(), prefScore));
    }

    private static boolean includesRequired(List<Element> elements, Constraints constraints) {
        for (String req : constraints.mustInclude()) {
            if (elements.stream().noneMatch(e -> e.jumps().contains(req) || ScoringService.elementKey(e).equals(req))) {
                return false;
            }
        }
        return true;
    }

    private Solution buildMinimalFallback(List<SingleOption> soloPool, List<GroupOption> groupPool,
                                          RuleProfile profile, RuleSet rules, SelectionPolicy selection, int maxElements) {
        List<Element> elements = new ArrayList<>();
        int idx = 1;
        for (GroupOption g : groupPool) {
            if (elements.size() >= maxElements) break;
            elements.add(new Element("e" + (idx++), g.type(), g.jumps(), null));
            break;
        }
        for (SingleOption s : soloPool) {
            if (elements.size() >= maxElements) break;
            elements.add(new Element("e" + (idx++), ElementType.SINGLE, List.of(s.code()), null));
        }
        if (elements.isEmpty()) return null;
        int split = Math.max(0, elements.size() - profile.bonusLastElements());
        Evaluation eval = scoring.evaluate(new EvaluationRequest(elements, rules, selection, profile.id(), split));
        BigDecimal bv = eval.evaluatedTotal() != null ? eval.evaluatedTotal() : eval.knownSubtotal();
        int lateGroups = 0;
        for (int i = split; i < elements.size(); i++) {
            if (elements.get(i).jumps().size() >= 2) lateGroups++;
        }
        return new Solution(List.copyOf(elements), eval, bv, split, lateGroups, 1, elements.size(), 0);
    }

    private static final class ZayakState {
        final Map<String, Integer> codeCount = new HashMap<>();
        final Map<String, Integer> familyCount = new HashMap<>();
        final Set<String> inGroupHighCodes = new HashSet<>();
        final Set<String> spGroupCodes = new HashSet<>();
        final Set<String> repeatedHigh = new HashSet<>();
        int quadRepeats = 0;
        boolean hasAxel = false;
        double rawBvSum = 0.0;

        static boolean groupsCompatible(List<GroupOption> groups, ZayakPolicy zp) {
            int seqCount = 0;
            int eulerCount = 0;
            int threeCount = 0;
            for (GroupOption g : groups) {
                if (g.type() == ElementType.SEQUENCE) seqCount++;
                if (g.hasEuler()) eulerCount++;
                if (g.isThreeJump()) threeCount++;
            }
            if (seqCount > (zp.shortProgram() ? 0 : 1)) return false;
            if (eulerCount > zp.eulerMax()) return false;
            if (threeCount > zp.maxThreeJumpGroups()) return false;
            if (zp.eulerSequenceExclusive() && seqCount > 0 &&
                    groups.stream().anyMatch(g -> g.hasEuler() && g.type() != ElementType.SEQUENCE)) return false;
            return fromGroups(groups, zp) != null;
        }

        static ZayakState fromGroups(List<GroupOption> groups, ZayakPolicy zp) {
            ZayakState st = new ZayakState();
            for (GroupOption g : groups) {
                st.rawBvSum += g.bv().doubleValue();
                if (zp == null) continue;
                for (String code : g.jumps()) {
                    if (ScoringService.isEuler(code)) continue;
                    int rev = ScoringService.revolutionsOf(code);
                    String fam = ScoringService.familyOf(code);
                    if (zp.shortProgram()) {
                        st.spGroupCodes.add(code);
                        continue;
                    }
                    if ("A".equals(fam)) st.hasAxel = true;
                    int occ = st.codeCount.merge(code, 1, Integer::sum);
                    int famOcc = st.familyCount.merge(fam, 1, Integer::sum);
                    if (zp.sameFamilyMax() != null && famOcc > zp.sameFamilyMax()) return null;
                    if (rev >= 2 && occ > zp.sameJumpMax()) return null;
                    if (rev >= 3) {
                        st.inGroupHighCodes.add(code);
                        if (occ == 2) {
                            if (!st.repeatedHigh.contains(code)) {
                                if (st.repeatedHigh.size() >= zp.highRepeatMax()) return null;
                                if (rev >= 4 && st.quadRepeats >= zp.quadRepeatMax()) return null;
                                st.repeatedHigh.add(code);
                                if (rev >= 4) st.quadRepeats++;
                            }
                        }
                    }
                }
            }
            return st;
        }

        boolean canAddSolo(SingleOption s, ZayakPolicy zp) {
            if (zp.shortProgram()) {
                if (spGroupCodes.contains(s.code())) return false;
                if (codeCount.getOrDefault(s.code(), 0) >= 1) return false;
                var sp = zp.shortProgramRequirements();
                if (sp != null && !sp.axels().contains(s.code()) && !sp.otherSolos().contains(s.code())) return false;
                return true;
            }
            int occ = codeCount.getOrDefault(s.code(), 0) + 1;
            int famOcc = familyCount.getOrDefault(s.family(), 0) + 1;
            if (zp.sameFamilyMax() != null && famOcc > zp.sameFamilyMax()) return false;
            if (s.rev() >= 2 && occ > zp.sameJumpMax()) return false;
            if (s.rev() >= 3 && occ == 2) {
                // Never create a +REP solo-only repeat when searching optimal layouts
                if (!inGroupHighCodes.contains(s.code())) return false;
                if (!repeatedHigh.contains(s.code())) {
                    if (repeatedHigh.size() >= zp.highRepeatMax()) return false;
                    if (s.rev() >= 4 && quadRepeats >= zp.quadRepeatMax()) return false;
                }
            }
            return true;
        }

        void pushSolo(SingleOption s) {
            int occ = codeCount.merge(s.code(), 1, Integer::sum);
            familyCount.merge(s.family(), 1, Integer::sum);
            if ("A".equals(s.family())) hasAxel = true;
            if (s.rev() >= 3 && occ == 2 && repeatedHigh.add(s.code()) && s.rev() >= 4) {
                quadRepeats++;
            }
            rawBvSum += s.bv().doubleValue();
        }

        void popSolo(SingleOption s) {
            rawBvSum -= s.bv().doubleValue();
            int prevOcc = codeCount.getOrDefault(s.code(), 0);
            if (s.rev() >= 3 && prevOcc == 2 && repeatedHigh.remove(s.code()) && s.rev() >= 4) {
                quadRepeats--;
            }
            if (prevOcc <= 1) codeCount.remove(s.code()); else codeCount.put(s.code(), prevOcc - 1);
            int fOcc = familyCount.getOrDefault(s.family(), 0);
            if (fOcc <= 1) familyCount.remove(s.family()); else familyCount.put(s.family(), fOcc - 1);
            hasAxel = familyCount.getOrDefault("A", 0) > 0;
        }
    }

    private List<SingleOption> buildSoloPool(SelectionPolicy selection, Map<String, BigDecimal> sov,
                                             ZayakPolicy zp, Set<String> excluded, boolean custom) {
        Set<String> rawSet = new LinkedHashSet<>();
        if (selection != null && selection.selectedSingles() != null && !selection.selectedSingles().isEmpty()) {
            rawSet.addAll(selection.selectedSingles());
        } else if (selection == null) {
            rawSet.addAll(custom ? sov.keySet() : List.of("3Lz", "3F", "3Lo", "3S", "3T", "2A", "2Lz", "2F", "2Lo", "2S", "2T"));
        }
        List<SingleOption> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String raw : rawSet) {
            String code = ScoringService.normalizeJumpCode(raw);
            if (code.isBlank() || ScoringService.isEuler(code) || excluded.contains(code)) continue;
            if (!custom && !ScoringService.isPlannedJump(code)) continue;
            BigDecimal bv = sov.get(code);
            if (bv == null) continue;
            int rev = ScoringService.revolutionsOf(code);
            if (zp != null && zp.enabled() && !zp.quadAllowed() && rev >= 4) continue;
            if (seen.add(code)) {
                out.add(new SingleOption(code, rev, ScoringService.familyOf(code), bv));
            }
        }
        out.sort(Comparator.comparing(SingleOption::bv).reversed().thenComparing(SingleOption::code));
        return out;
    }

    private List<GroupOption> buildGroupPool(SelectionPolicy selection, List<SingleOption> soloPool,
                                             Map<String, BigDecimal> sov, ZayakPolicy zp, Set<String> excluded) {
        Map<String, GroupOption> map = new LinkedHashMap<>();
        if (selection != null) {
            if (selection.selectedCombinations() != null) {
                for (String raw : selection.selectedCombinations()) {
                    addGroupOption(map, raw, null, sov, zp, excluded);
                }
            }
            if (selection.selectedSequences() != null) {
                for (String raw : selection.selectedSequences()) {
                    addGroupOption(map, raw, ElementType.SEQUENCE, sov, zp, excluded);
                }
            }
        } else {
            // Default repertoire combos when no explicit selection provided
            for (String def : List.of("3Lz+3T", "3F+3T", "3Lo+3T", "3S+3T", "3Lz+2T", "2A+2T")) {
                addGroupOption(map, def, null, sov, zp, excluded);
            }
        }
        return map.values().stream()
                .sorted(Comparator.comparing(GroupOption::bv).reversed().thenComparing(GroupOption::key))
                .toList();
    }

    private void addGroupOption(Map<String, GroupOption> map, String raw, ElementType forcedType,
                                Map<String, BigDecimal> sov, ZayakPolicy zp, Set<String> excluded) {
        if (raw == null || raw.isBlank()) return;
        var group = PlannedJumpGroup.parse(raw, forcedType);
        List<String> jumps = group.jumps();
        ElementType type = group.type();
        if (jumps.size() < 2 || PlannedJumpGroup.issue(jumps, type, zp).isPresent()) return;

        boolean hasEuler = false;
        boolean hasAxel = false;
        int listedCount = 0;
        BigDecimal bv = BigDecimal.ZERO;
        for (String j : jumps) {
            if (excluded.contains(j)) return;
            BigDecimal v = sov.get(j);
            if (v == null) return;
            bv = bv.add(v);
            if (ScoringService.isEuler(j)) {
                hasEuler = true;
                if (zp != null && zp.eulerCountsAsListedJump()) listedCount++;
            } else {
                listedCount++;
                if (zp != null && zp.enabled() && !zp.quadAllowed() && ScoringService.revolutionsOf(j) >= 4) return;
                if (ScoringService.isAxel(j)) hasAxel = true;
            }
        }
        String key = String.join("+", jumps);
        if (excluded.contains(key)) return;
        boolean isThree = listedCount >= 3;
        map.putIfAbsent(key, new GroupOption(key, type, List.copyOf(jumps), bv, hasEuler, isThree, hasAxel));
    }

    private static List<SingleOption> selectSearchSolos(List<SingleOption> soloPool, int limit, Set<String> required) {
        if (soloPool.size() <= limit) return soloPool;
        List<SingleOption> trimmed = new ArrayList<>(soloPool.subList(0, limit));
        for (int i = limit; i < soloPool.size(); i++) {
            if ("A".equals(soloPool.get(i).family()) || required.contains(soloPool.get(i).code())) {
                trimmed.add(soloPool.get(i));
            }
        }
        return trimmed;
    }

    private static String buildOneLiner(Solution sol, BigDecimal delta, String baseline) {
        long groups = sol.elements().stream().filter(e -> e.type() != ElementType.SINGLE).count();
        String placement = groups == 0 ? "全套为单跳" : "连跳或连续跳前半 " +
                (groups - sol.secondHalfGroupCount()) + " 组、后半 " + sol.secondHalfGroupCount() + " 组";
        if (delta.signum() == 0) return placement + "。";
        return placement + "，试算 BV 比" + baseline + (delta.signum() > 0 ? "高 " : "低 ") + delta.abs().toPlainString() + "。";
    }
}
