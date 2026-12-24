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
                        Integer slots, Integer secondHalfStartIndex, Conditions conditions, Preferences preferences) {
        public Input(String ruleProfileId, RuleSet ruleSet, SelectionPolicy selection,
                     Integer slots, Integer secondHalfStartIndex, Conditions conditions) {
            this(ruleProfileId, ruleSet, selection, slots, secondHalfStartIndex, conditions, null);
        }
    }
    /** Exact action groups rated by the skater, not inferred probabilities. */
    public record Preferences(Set<String> lessStableActions, Set<String> avoidInSecondHalf, Set<String> preferredActions) {
        public Preferences(Set<String> lessStableActions, Set<String> avoidInSecondHalf) {
            this(lessStableActions, avoidInSecondHalf, null);
        }
    }
    public record PreferenceFit(int lessStableCount, int avoidedActionInSecondHalfCount,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            Integer preferredActionCount,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            Integer preferredActionTotal) {
        public PreferenceFit(int lessStableCount, int avoidedActionInSecondHalfCount) {
            this(lessStableCount, avoidedActionInSecondHalfCount, null, null);
        }
    }
    /** Positions are 1-based; elements describe a solo or full group, never a substring. */
    public record Conditions(Set<String> requiredElements, Set<String> forbiddenElements,
                             Set<String> forbiddenJumpCodes, Map<Integer, String> fixedPositions) {}
    public enum Outcome { FOUND, INPUT_CONFLICT, NO_LEGAL_LAYOUT, SEARCH_BUDGET_EXHAUSTED, RULES_UNRESOLVED }
    public record Issue(String code, String subject) {}
    public record PreferenceMatch(int position, String action) {}
    public record PreferenceDetails(List<PreferenceMatch> lessStableActions,
                                    List<PreferenceMatch> avoidedActionsInSecondHalf,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            List<PreferenceMatch> preferredActions) {
        public PreferenceDetails(List<PreferenceMatch> lessStableActions, List<PreferenceMatch> avoidedActionsInSecondHalf) {
            this(lessStableActions, avoidedActionsInSecondHalf, null);
        }
    }
    public record Candidate(List<Element> elements, Evaluation evaluation, PreferenceFit preferenceFit,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            PreferenceDetails preferenceDetails) {
        public Candidate(List<Element> elements, Evaluation evaluation, PreferenceFit preferenceFit) {
            this(elements, evaluation, preferenceFit, null);
        }
    }
    public record Result(Outcome outcome, boolean searchComplete, int visitedNodes,
                         Integer secondHalfStartIndex, List<Issue> issues, List<Candidate> candidates) {}
    private record Option(ElementType type, String key, List<String> jumps, BigDecimal base) {}

    public Result solve(Input input) {
        return solve(input, MAX_NODES);
    }

    Result solve(Input input, int budget) {
        return solve(input, budget, true);
    }

    // Exhaustive reference mode keeps the same ordering and budget for regression checks.
    Result solve(Input input, int budget, boolean prunePreferencePrefixes) {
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

        var preferences = input.preferences();
        final Set<String> lessStable, avoidLate, preferred;
        try {
            if (preferences != null && (size(preferences.lessStableActions()) > MAX_CHOICES
                    || size(preferences.avoidInSecondHalf()) > MAX_CHOICES || size(preferences.preferredActions()) > MAX_CHOICES))
                return issue(Outcome.INPUT_CONFLICT, "PREFERENCES_TOO_LARGE", "");
            lessStable = normalized(preferences == null ? null : preferences.lessStableActions(), false);
            avoidLate = normalized(preferences == null ? null : preferences.avoidInSecondHalf(), false);
            preferred = normalized(preferences == null ? null : preferences.preferredActions(), false);
        } catch (IllegalArgumentException malformed) {
            return issue(Outcome.INPUT_CONFLICT, "INVALID_PREFERENCE_ACTION", malformed.getMessage());
        }
        // Preferences can describe the athlete's full repertoire. They do not unlock actions.
        lessStable.retainAll(allowed);
        avoidLate.retainAll(allowed);
        if (split == slots) avoidLate.clear();
        options.sort(Comparator.comparing((Option o) -> !notPinned.contains(o.key()))
                .thenComparing(Option::base, Comparator.reverseOrder()).thenComparing(Option::key)
                .thenComparing(o -> o.type().name()));
        var worker = new Search(resolved, confirmed, options, locked, slots, split, lessStable, avoidLate, preferred, Math.max(0, Math.min(MAX_NODES, budget)), prunePreferencePrefixes);
        worker.visit(new ArrayList<>(), notPinned, options.stream().anyMatch(o -> o.jumps().stream().anyMatch(ScoringService::isAxel)), 0, 0, 0, new HashSet<>());
        boolean complete = !worker.exhausted;
        Outcome outcome = !worker.best.isEmpty() ? Outcome.FOUND : !complete ? Outcome.SEARCH_BUDGET_EXHAUSTED
                : worker.incompleteScoring ? Outcome.RULES_UNRESOLVED : Outcome.NO_LEGAL_LAYOUT;
        return new Result(outcome, complete, worker.nodes, split, List.of(), worker.best.stream().map(worker::explainPreferences).toList());
    }

    private final class Search {
        final ResolvedRule resolved;
        final Function<List<Element>, Evaluation> evaluate;
        final List<Option> earlyOptions, lateOptions;
        final Set<String> lessStable, avoidLate, preferred;
        final Comparator<Candidate> rank;
        final Map<Integer, String> locks;
        final int slots, split, budget;
        final int[] fixedUnstableRemaining, fixedLateRemaining;
        final List<Candidate> best = new ArrayList<>();
        final boolean prunePreferencePrefixes;
        boolean exhausted, incompleteScoring;
        int nodes;

        Search(ResolvedRule resolved, SelectionPolicy selection, List<Option> options,
               Map<Integer, String> locks, int slots, int split, Set<String> lessStable, Set<String> avoidLate, Set<String> preferred, int budget, boolean prunePreferencePrefixes) {
            this.resolved = resolved;
            this.evaluate = scoring.layoutEvaluator(resolved.ruleSet(), selection, split);
            this.split = split;
            this.lessStable = lessStable;
            this.avoidLate = avoidLate;
            this.preferred = preferred;
            this.earlyOptions = ordered(options, Set.of());
            this.lateOptions = ordered(options, avoidLate);
            this.rank = Comparator.comparingInt((Candidate c) -> c.preferenceFit() == null ? 0 : c.preferenceFit().lessStableCount())
                    .thenComparingInt(c -> c.preferenceFit() == null ? 0 : c.preferenceFit().avoidedActionInSecondHalfCount())
                    .thenComparingInt(c -> -coverage(c.preferenceFit()))
                    .thenComparing(c -> c.evaluation().evaluatedTotal(), Comparator.reverseOrder())
                    .thenComparing(c -> c.elements().stream().map(e -> e.type().name() + ":" + ScoringService.elementKey(e))
                            .reduce("", (a, b) -> a + "/" + b));
            this.locks = locks;
            this.fixedUnstableRemaining = new int[slots + 1];
            this.fixedLateRemaining = new int[slots + 1];
            for (int i = slots - 1; i >= 0; i--) {
                String fixed = locks.get(i + 1);
                fixedUnstableRemaining[i] = fixedUnstableRemaining[i + 1]
                        + (fixed != null && lessStable.contains(fixed) ? 1 : 0);
                fixedLateRemaining[i] = fixedLateRemaining[i + 1]
                        + (fixed != null && i >= split && avoidLate.contains(fixed) ? 1 : 0);
            }
            this.slots = slots;
            this.budget = budget;
            this.prunePreferencePrefixes = prunePreferencePrefixes;
        }

        private List<Option> ordered(List<Option> options, Set<String> phaseAvoid) {
            if (lessStable.isEmpty() && phaseAvoid.isEmpty() && preferred.isEmpty()) return options;
            return options.stream().sorted(Comparator
                    .comparing((Option o) -> lessStable.contains(o.key()))
                    .thenComparing(o -> phaseAvoid.contains(o.key()))
                    .thenComparing(o -> !preferred.contains(o.key()))).toList();
        }

        // Only explain the retained layouts, not the thousands of rejected candidates.
        private Candidate explainPreferences(Candidate candidate) {
            if (candidate.preferenceFit() == null) return candidate;
            var unstable = new ArrayList<PreferenceMatch>();
            var late = new ArrayList<PreferenceMatch>();
            var positive = new ArrayList<PreferenceMatch>();
            var counted = new HashSet<String>();
            for (int i = 0; i < candidate.elements().size(); i++) {
                var action = ScoringService.elementKey(candidate.elements().get(i));
                if (lessStable.contains(action)) unstable.add(new PreferenceMatch(i + 1, action));
                if (i >= split && avoidLate.contains(action)) late.add(new PreferenceMatch(i + 1, action));
                if (preferred.contains(action) && counted.add(action)) positive.add(new PreferenceMatch(i + 1, action));
            }
            return new Candidate(candidate.elements(), candidate.evaluation(), candidate.preferenceFit(),
                    new PreferenceDetails(List.copyOf(unstable), List.copyOf(late), preferred.isEmpty() ? null : List.copyOf(positive)));
        }

        private boolean cannotImprovePreferenceRank(int depth, int unstable, int late, int matched) {
            if (!prunePreferencePrefixes || best.size() < MAX_RESULT) return false;
            var worst = best.get(MAX_RESULT - 1).preferenceFit();
            // Every completion must pay the remaining fixed-position penalties.
            // Equal bounds still compete on BV and the deterministic tie-break.
            int minUnstable = unstable + fixedUnstableRemaining[depth];
            int minLate = late + fixedLateRemaining[depth];
            if (worst == null) return false;
            if (minUnstable != worst.lessStableCount()) return minUnstable > worst.lessStableCount();
            if (minLate != worst.avoidedActionInSecondHalfCount()) return minLate > worst.avoidedActionInSecondHalfCount();
            // An added row can cover at most one new exact action. This is an optimistic
            // upper bound even if a lock or exclusion prevents reaching it.
            return Math.min(preferred.size(), matched + slots - depth) < coverage(worst);
        }

        void visit(List<Element> rows, Set<String> missing, boolean repertoireHasAxel,
                   int groupCount, int unstable, int late, Set<String> matchedPreferred) {
            if (cannotImprovePreferenceRank(rows.size(), unstable, late, matchedPreferred.size())) return;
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
                var fit = lessStable.isEmpty() && avoidLate.isEmpty() && preferred.isEmpty() ? null
                        : new PreferenceFit(unstable, late, preferred.isEmpty() ? null : matchedPreferred.size(),
                            preferred.isEmpty() ? null : preferred.size());
                var candidate = new Candidate(List.copyOf(rows), eval, fit);
                if (best.size() == MAX_RESULT && rank.compare(candidate, best.get(MAX_RESULT - 1)) >= 0) return;
                best.add(candidate);
                best.sort(rank);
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
            for (int pass = 0; pass < 2; pass++) for (var option : size >= split ? lateOptions : earlyOptions) {
                if (taken.contains(option.key()) != (pass == 1)) continue;
                if (lock != null && !lock.equals(option.key())) continue;
                if (needsAxelAtLast && option.jumps().stream().noneMatch(ScoringService::isAxel)) continue;
                int nextGroupCount = groupCount + (option.type() == ElementType.SINGLE ? 0 : 1);
                if (zayak != null && zayak.enabled() && (nextGroupCount > zayak.maxGroups()
                        || (!zayak.quadAllowed() && option.jumps().stream().anyMatch(j -> ScoringService.revolutionsOf(j) >= 4)))) continue;
                rows.add(new Element("e" + next, option.type(), option.jumps()));
                boolean met = missing.remove(option.key());
                boolean newCoverage = preferred.contains(option.key()) && matchedPreferred.add(option.key());
                visit(rows, missing, repertoireHasAxel, nextGroupCount,
                      unstable + (lessStable.contains(option.key()) ? 1 : 0),
                      late + (size >= split && avoidLate.contains(option.key()) ? 1 : 0), matchedPreferred);
                if (newCoverage) matchedPreferred.remove(option.key());
                if (met) missing.add(option.key());
                rows.remove(size);
                if (exhausted) return;
            }
        }
    }

    private static int coverage(PreferenceFit fit) {
        return fit == null || fit.preferredActionCount() == null ? 0 : fit.preferredActionCount();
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
