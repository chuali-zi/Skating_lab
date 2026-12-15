package com.skatingcoach.planning;

import static com.skatingcoach.scoring.ScoringModels.*;

import com.skatingcoach.api.ApiException;
import com.skatingcoach.scoring.PlannedJumpGroup;
import com.skatingcoach.scoring.RuleProfileRegistry;
import com.skatingcoach.scoring.RuleProfileRegistry.ResolvedRule;
import com.skatingcoach.scoring.ScoringService;
import java.math.BigDecimal;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;

/** Opt-in structured solve tool. No model, network, account state or saved-plan mutation. */
public final class ConstrainedLayoutSolver {
    private static final int MAX_CHOICES = 64;
    private static final int MAX_SLOTS = 12;
    public static final int MAX_NODES = 20_000;
    private static final int MAX_RESULT = 3;
    private static final Pattern CODE = Pattern.compile("(?i)([1-9][0-9]?(T|S|LO|F|LZ|A)|1?EU)");
    private final RuleProfileRegistry registry;
    private final ScoringService scoring = new ScoringService();

    public ConstrainedLayoutSolver(RuleProfileRegistry registry) {
        this.registry = Objects.requireNonNull(registry);
    }

    public record Input(String ruleProfileId, RuleSet ruleSet, SelectionPolicy selection,
                        Integer slots, Integer secondHalfStartIndex, Conditions conditions) {}
    /** Positions are 1-based; elements describe a solo or full group, never a substring. */
    public record Conditions(Set<String> requiredElements, Set<String> forbiddenElements,
                             Set<String> forbiddenJumpCodes, Map<Integer, String> fixedPositions) {}
    public enum Outcome { FOUND, INPUT_CONFLICT, NO_LEGAL_LAYOUT, SEARCH_BUDGET_EXHAUSTED, RULES_UNRESOLVED }
    public record Issue(String code, String subject) {}
    public record Candidate(List<Element> elements, Evaluation evaluation) {}
    public record Result(Outcome outcome, boolean searchComplete, int visitedNodes,
                         Integer secondHalfStartIndex, List<Issue> issues, List<Candidate> candidates) {}
    private record Option(ElementType type, String key, List<String> jumps, BigDecimal base) {}

    public Result solve(Input input) {
        return solve(input, MAX_NODES);
    }

    Result solve(Input input, int budget) {
        if (input == null || input.selection() == null) return issue(Outcome.INPUT_CONFLICT, "SELECTION_REQUIRED", "");
        var snapshot = input.ruleSet();
        String profileId = input.ruleProfileId();
        if (!registry.hasCustomIdentity(snapshot) &&
                ((profileId == null || profileId.isBlank()) || registry.find(profileId).isEmpty())) {
            return issue(Outcome.RULES_UNRESOLVED, "CONFIRMED_RULE_PROFILE_REQUIRED", profileId);
        }
        final ResolvedRule resolved;
        try {
            resolved = registry.resolveForScoring(profileId, snapshot);
        } catch (ApiException e) {
            if (!"CUSTOM_RULES_INCOMPLETE".equals(e.code())) throw e;
            return issue(Outcome.RULES_UNRESOLVED, e.code(), profileId);
        }
        var profile = resolved.profile();
        var rules = resolved.ruleSet();
        int slots = input.slots() == null ? profile.maxElements() : input.slots();
        if (slots < 1 || slots > profile.maxElements() || slots > MAX_SLOTS)
            return issue(Outcome.INPUT_CONFLICT, "SLOTS_OUT_OF_RANGE", String.valueOf(slots));
        boolean needsPhase = rules.bonus().enabled()
                && (rules.bonus().startsAtSeconds() != null || rules.bonus().lastElementsWindow() != null);
        int split = input.secondHalfStartIndex() == null
                ? (needsPhase ? Math.max(0, slots - profile.bonusLastElements()) : slots) : input.secondHalfStartIndex();
        if (split < 0 || split > slots) return issue(Outcome.INPUT_CONFLICT, "SPLIT_OUT_OF_RANGE", String.valueOf(split));

        var selection = input.selection();
        var cond = input.conditions() == null ? new Conditions(null, null, null, null) : input.conditions();
        var fixed = cond.fixedPositions() == null ? Map.<Integer, String>of() : cond.fixedPositions();
        if (size(selection.selectedSingles()) + size(selection.selectedCombinations()) + size(selection.selectedSequences()) > MAX_CHOICES
                || size(cond.requiredElements()) > MAX_CHOICES || size(cond.forbiddenElements()) > MAX_CHOICES
                || size(cond.forbiddenJumpCodes()) > MAX_CHOICES || size(selection.globallyExcludedJumps()) > MAX_CHOICES
                || fixed.size() > MAX_SLOTS) return issue(Outcome.INPUT_CONFLICT, "INPUT_TOO_LARGE", "");
        final Set<String> required, forbidden, forbiddenJumps;
        final Map<Integer, String> locked = new TreeMap<>();
        final List<Option> options = new ArrayList<>();
        try {
            required = normalized(cond.requiredElements(), false);
            forbidden = normalized(cond.forbiddenElements(), false);
            forbiddenJumps = new TreeSet<>(normalized(cond.forbiddenJumpCodes(), true));
            forbiddenJumps.addAll(normalized(selection.globallyExcludedJumps(), true));
            for (var entry : fixed.entrySet()) {
                if (entry.getKey() == null || entry.getKey() < 1 || entry.getKey() > slots)
                    return issue(Outcome.INPUT_CONFLICT, "FIXED_POSITION_OUT_OF_RANGE", String.valueOf(entry.getKey()));
                locked.put(entry.getKey(), key(entry.getValue(), false));
            }
            addOptions(options, selection.selectedSingles(), ElementType.SINGLE, rules);
            addOptions(options, selection.selectedCombinations(), ElementType.COMBINATION, rules);
            addOptions(options, selection.selectedSequences(), ElementType.SEQUENCE, rules);
        } catch (IllegalArgumentException malformed) {
            return issue(Outcome.INPUT_CONFLICT, "INVALID_ACTION_CODE", malformed.getMessage());
        }
        // Rebuild selection from validated, normalized actions. An absent category is empty,
        // not permission for the tool to introduce unconfirmed jumps.
        SelectionPolicy confirmed = new SelectionPolicy(
                keys(options, ElementType.SINGLE), keys(options, ElementType.COMBINATION),
                keys(options, ElementType.SEQUENCE), forbiddenJumps);
        options.removeIf(o -> forbidden.contains(o.key()) || o.jumps().stream().anyMatch(forbiddenJumps::contains));
        var allowed = new TreeSet<String>();
        options.forEach(o -> allowed.add(o.key()));
        var needed = new TreeSet<>(required);
        needed.addAll(locked.values());
        for (var k : needed) {
            if (forbidden.contains(k) || List.of(k.split("\\+")).stream().anyMatch(forbiddenJumps::contains))
                return issue(Outcome.INPUT_CONFLICT, "REQUIRED_OR_FIXED_ACTION_FORBIDDEN", k);
            if (!allowed.contains(k)) return issue(Outcome.INPUT_CONFLICT, "REQUIRED_OR_FIXED_ACTION_NOT_SELECTED", k);
        }
        var notPinned = new TreeSet<>(required);
        notPinned.removeAll(locked.values());
        if (notPinned.size() > slots - locked.size())
            return issue(Outcome.INPUT_CONFLICT, "NOT_ENOUGH_FREE_POSITIONS", "");
        if (options.isEmpty()) return issue(Outcome.INPUT_CONFLICT, "NO_CONFIRMED_ACTIONS", "");

        options.sort(Comparator.comparing((Option o) -> !notPinned.contains(o.key()))
                .thenComparing(Option::base, Comparator.reverseOrder()).thenComparing(Option::key)
                .thenComparing(o -> o.type().name()));
        var worker = new Search(resolved, confirmed, options, locked, slots, split, Math.max(0, Math.min(MAX_NODES, budget)));
        worker.visit(new ArrayList<>(), notPinned, options.stream().anyMatch(o -> o.jumps().stream().anyMatch(ScoringService::isAxel)), 0);
        boolean complete = !worker.exhausted;
        Outcome outcome = !worker.best.isEmpty() ? Outcome.FOUND : !complete ? Outcome.SEARCH_BUDGET_EXHAUSTED
                : worker.incompleteScoring ? Outcome.RULES_UNRESOLVED : Outcome.NO_LEGAL_LAYOUT;
        return new Result(outcome, complete, worker.nodes, split, List.of(), List.copyOf(worker.best));
    }

    private final class Search {
        final ResolvedRule resolved;
        final Function<List<Element>, Evaluation> evaluate;
        final List<Option> options;
        final Map<Integer, String> locks;
        final int slots, budget;
        final List<Candidate> best = new ArrayList<>();
        boolean exhausted, incompleteScoring;
        int nodes;

        Search(ResolvedRule resolved, SelectionPolicy selection, List<Option> options,
               Map<Integer, String> locks, int slots, int split, int budget) {
            this.resolved = resolved;
            this.evaluate = scoring.layoutEvaluator(resolved.ruleSet(), selection, split);
            this.options = options;
            this.locks = locks;
            this.slots = slots;
            this.budget = budget;
        }

        void visit(List<Element> rows, Set<String> missing, boolean repertoireHasAxel, int groupCount) {
            if (exhausted) return;
            if (nodes >= budget) { exhausted = true; return; }
            nodes++;
            var zayak = resolved.ruleSet().zayak();
            boolean requireAxel = zayak != null && zayak.enabled() && zayak.axelRequired();
            if (requireAxel && !repertoireHasAxel) return;
            int size = rows.size();
            if (missing.size() > slots - size) return;
            if (size == slots) {
                var eval = evaluate.apply(rows).withScoreMode(resolved.scoreMode());
                if (eval.hasViolations()) return;
                if (!eval.scoreComplete() || !eval.checksComplete() || eval.evaluatedTotal() == null) {
                    incompleteScoring = true;
                    return;
                }
                if (best.size() == MAX_RESULT && eval.evaluatedTotal().compareTo(best.get(MAX_RESULT-1).evaluation().evaluatedTotal()) < 0)
                    return;
                best.add(new Candidate(List.copyOf(rows), eval));
                best.sort(Comparator.comparing((Candidate c) -> c.evaluation().evaluatedTotal(), Comparator.reverseOrder())
                        .thenComparing(c -> c.elements().stream().map(e -> e.type().name() + ":" + ScoringService.elementKey(e))
                                                        .reduce("", (a, b) -> a + "/" + b)));
                if (best.size() > MAX_RESULT) best.remove(MAX_RESULT);
                return;
            }
            int next = size + 1;
            String lock = locks.get(next);
            boolean needsAxelAtLast = requireAxel && next == slots
                    && rows.stream().flatMap(e -> e.jumps().stream()).noneMatch(ScoringService::isAxel);
            // First try actions not already in the prefix; cap only monotonic, proven violations.
            Set<String> taken = new HashSet<>();
            for (var row : rows) taken.add(ScoringService.elementKey(row));
            for (int pass = 0; pass < 2; pass++) for (var option : options) {
                if (taken.contains(option.key()) != (pass == 1)) continue;
                if (lock != null && !lock.equals(option.key())) continue;
                if (needsAxelAtLast && option.jumps().stream().noneMatch(ScoringService::isAxel)) continue;
                int nextGroupCount = groupCount + (option.type() == ElementType.SINGLE ? 0 : 1);
                if (zayak != null && zayak.enabled() && (nextGroupCount > zayak.maxGroups()
                        || (!zayak.quadAllowed() && option.jumps().stream().anyMatch(j -> ScoringService.revolutionsOf(j) >= 4)))) continue;
                rows.add(new Element("e" + next, option.type(), option.jumps()));
                boolean met = missing.remove(option.key());
                visit(rows, missing, repertoireHasAxel, nextGroupCount);
                if (met) missing.add(option.key());
                rows.remove(size);
                if (exhausted) return;
            }
        }
    }

    private static int size(Set<String> values) { return values == null ? 0 : values.size(); }
    private static Result issue(Outcome outcome, String code, String subject) {
        return new Result(outcome, false, 0, null, List.of(new Issue(code, subject == null ? "" : subject)), List.of());
    }
    private static Set<String> normalized(Set<String> values, boolean solo) {
        var result = new TreeSet<String>();
        if (values != null) for (var v : values) result.add(key(v, solo));
        return result;
    }
    static String key(String raw, boolean solo) {
        if (raw == null || raw.length() > 60) throw invalid(raw);
        var value = raw.strip().replace('＋','+');
        boolean hasSequenceSuffix = value.toUpperCase(Locale.ROOT).endsWith("+SEQ");
        if (hasSequenceSuffix) value = value.substring(0, value.length() - 4);
        var parts = value.split("\\+", -1);
        if ((solo && parts.length != 1) || (hasSequenceSuffix && parts.length < 2) || parts.length > 5) throw invalid(raw);
        var list = new ArrayList<String>();
        for (var part : parts) {
            var code = part.strip();
            if (!CODE.matcher(code).matches()) throw invalid(raw);
            list.add(ScoringService.normalizeJumpCode(code));
        }
        if (hasSequenceSuffix && !ScoringService.isSequenceJumps(list)) throw invalid(raw);
        return String.join("+", list);
    }
    private static IllegalArgumentException invalid(String raw) {
        return new IllegalArgumentException(raw == null ? "" : raw.substring(0, Math.min(raw.length(), 60)));
    }
    private static void addOptions(List<Option> dest, Set<String> input, ElementType type, RuleSet rules) {
        for (var code : normalized(input, type == ElementType.SINGLE)) {
            var jumps = List.of(code.split("\\+"));
            if ((jumps.size() == 1) != (type == ElementType.SINGLE) || ScoringService.isEuler(jumps.get(0))) throw invalid(code);
            if (type == ElementType.COMBINATION && ScoringService.isSequenceJumps(jumps)) throw invalid(code);
            if (type != ElementType.SINGLE && PlannedJumpGroup.issue(jumps, type, rules.zayak()).isPresent()) {
                throw invalid(code);
            }
            if (jumps.stream().anyMatch(j -> !rules.baseValues().containsKey(j))) throw invalid(code);
            var base = jumps.stream().map(rules.baseValues()::get).reduce(BigDecimal.ZERO, BigDecimal::add);
            dest.add(new Option(type, code, jumps, base));
        }
    }
    private static Set<String> keys(List<Option> options, ElementType type) {
        var result = new TreeSet<String>();
        for (var option : options) if (option.type() == type) result.add(option.key());
        return result;
    }
}
