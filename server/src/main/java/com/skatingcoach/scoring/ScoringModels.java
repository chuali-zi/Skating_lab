package com.skatingcoach.scoring;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Internal calculation contracts, not a required user input format. */
public final class ScoringModels {
    private ScoringModels() { }

    public enum ElementType { SINGLE, COMBINATION, SEQUENCE }
    public enum CheckStatus { SATISFIED, VIOLATED, UNKNOWN }
    public enum AwardOrder { FIRST, LAST }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Element(String id, ElementType type, List<String> jumps,
                          BigDecimal plannedStartSeconds) {
        public Element(String id, ElementType type, List<String> jumps) {
            this(id, type, jumps, null);
        }
    }

    /** A null limit is unknown; unrestricted=true explicitly means no limit. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CountLimit(Integer maximum, boolean unrestricted) {
        public static CountLimit atMost(int maximum) { return new CountLimit(maximum, false); }
        public static CountLimit unlimited() { return new CountLimit(null, true); }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Limits(CountLimit elements, CountLimit combinations, CountLimit sequences,
                         CountLimit jumpsPerElement, Map<String, Integer> jumpOccurrences,
                         boolean jumpOccurrencesComplete, Set<String> requiredJumps) { }

    /**
     * A disabled bonus is explicit. For enabled bonuses, threshold, multiplier,
     * eligibleTypes and awardOrder must be supplied. Null window/cap mean all/no cap.
     * Empty/null eligibleElementKeys means no additional exact-element restriction.
     * lastElementsWindow is applied to positions BEFORE time qualification.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BonusRule(boolean enabled, BigDecimal startsAtSeconds, boolean includeBoundary,
                            BigDecimal multiplier, Set<ElementType> eligibleTypes,
                            Set<String> eligibleElementKeys, Integer lastElementsWindow,
                            Integer maximumAwards, AwardOrder awardOrder) {
        public static BonusRule none() {
            return new BonusRule(false, null, false, BigDecimal.ONE, Set.of(), Set.of(),
                    null, null, AwardOrder.FIRST);
        }
    }

    /** Two distinct solo roles. In some divisions a triple Axel can fulfil either role. */
    public record ShortProgramRequirements(Set<String> axels, Set<String> otherSolos, boolean allowTwoDoubles) {
        static ShortProgramRequirements forDivision(boolean junior, boolean women, String requiredFamily) {
            return new ShortProgramRequirements(
                    junior && women ? Set.of("2A") : Set.of("2A", "3A"),
                    junior ? Set.of("2" + requiredFamily, "3" + requiredFamily)
                            : women ? Set.of("3T", "3S", "3Lo", "3F", "3Lz", "3A")
                            : Set.of("3T", "3S", "3Lo", "3F", "3Lz", "3A", "4T", "4S", "4Lo", "4F", "4Lz", "4A"),
                    junior && women);
        }

        public boolean permitsPair(int first, int second, boolean quadAllowed) {
            int low = Math.min(first, second), high = Math.max(first, second);
            return (low == 2 && high == 2 && allowTwoDoubles)
                    || (low >= 2 && low <= 3 && (high == 3 || (quadAllowed && high == 4)));
        }
    }

    /** Deterministic ISU repetition, combination/sequence quota, Axel, Euler and SP constraints. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ZayakPolicy(
            boolean enabled,
            boolean shortProgram,
            boolean axelRequired,
            boolean quadAllowed,
            int maxGroups,
            int maxThreeJumpGroups,
            int highRepeatMax,
            int quadRepeatMax,
            int sameJumpMax,
            Integer sameFamilyMax,
            int eulerMax,
            boolean eulerCountsAsListedJump,
            boolean eulerSequenceExclusive,
            BigDecimal soloRepFactor,
            // Omitted in old snapshots, which looked ahead to later combinations.
            @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean repetitionByExecution,
            @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean groupCallsByExecution,
            @JsonInclude(JsonInclude.Include.NON_NULL) ShortProgramRequirements shortProgramRequirements
    ) {
        public static final BigDecimal DEFAULT_SOLO_REP_FACTOR = new BigDecimal("0.70");

        public static final String REP_2026_27_VERSION = "-rep80-v2";

        public static ZayakPolicy isu202627Fs() {
            return new ZayakPolicy(true, false, true, true, 2, 1, 2, 1, 2, 3, 1, false, true, new BigDecimal("0.80"), true, true, null);
        }

        public ZayakPolicy previousGroupCalls() {
            return new ZayakPolicy(enabled, shortProgram, axelRequired, quadAllowed, maxGroups, maxThreeJumpGroups,
                    highRepeatMax, quadRepeatMax, sameJumpMax, sameFamilyMax, eulerMax, eulerCountsAsListedJump,
                    eulerSequenceExclusive, soloRepFactor, repetitionByExecution, false, null);
        }

        public ZayakPolicy previousFreeSkating() {
            return new ZayakPolicy(enabled, shortProgram, axelRequired, quadAllowed, maxGroups, maxThreeJumpGroups,
                    highRepeatMax, quadRepeatMax, sameJumpMax, sameFamilyMax, eulerMax, eulerCountsAsListedJump,
                    eulerSequenceExclusive, DEFAULT_SOLO_REP_FACTOR, false, false, null);
        }

        public BigDecimal repFactor() {
            return soloRepFactor == null ? DEFAULT_SOLO_REP_FACTOR : soloRepFactor;
        }

        public String repPercentage() {
            return repFactor().movePointRight(2).stripTrailingZeros().toPlainString() + "%";
        }

        public static ZayakPolicy isu202526Fs() {
            return new ZayakPolicy(true, false, true, true, 3, 1, 2, 1, 2, null, 1, true, false, DEFAULT_SOLO_REP_FACTOR, true, true, null);
        }

        public static ZayakPolicy isuSp(boolean quadAllowed) {
            return isuSp(quadAllowed, null);
        }

        public static ZayakPolicy isuSp(boolean quadAllowed, ShortProgramRequirements requirements) {
            return new ZayakPolicy(true, true, true, quadAllowed, 1, 0, 0, 0, 1, null, 0, true, true,
                    DEFAULT_SOLO_REP_FACTOR, false, false, requirements);
        }
    }

    /** No season, division, base-value table or bonus is implied by this object. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RuleSet(String id, String version, String sourceReference,
                          Map<String, BigDecimal> baseValues, BonusRule bonus,
                          BigDecimal sequenceMultiplier, Limits limits,
                          Integer scoreScale, RoundingMode roundingMode,
                          boolean allApplicableRulesRepresented, List<String> unresolvedClauses,
                          ZayakPolicy zayak) {
        public RuleSet(String id, String version, String sourceReference,
                       Map<String, BigDecimal> baseValues, BonusRule bonus,
                       BigDecimal sequenceMultiplier, Limits limits,
                       Integer scoreScale, RoundingMode roundingMode,
                       boolean allApplicableRulesRepresented, List<String> unresolvedClauses) {
            this(id, version, sourceReference, baseValues, bonus, sequenceMultiplier, limits,
                    scoreScale, roundingMode, allApplicableRulesRepresented, unresolvedClauses, null);
        }
    }

    /** Null candidate sets mean unspecified, empty sets mean explicitly none. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SelectionPolicy(Set<String> selectedSingles, Set<String> selectedCombinations,
                                  Set<String> selectedSequences, Set<String> globallyExcludedJumps) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EvaluationRequest(List<Element> elements, RuleSet ruleSet,
                                    SelectionPolicy selection, String ruleProfileId,
                                    Integer secondHalfStartIndex) {
        public EvaluationRequest(List<Element> elements, RuleSet ruleSet, SelectionPolicy selection) {
            this(elements, ruleSet, selection, null, null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record JumpScore(String code, BigDecimal baseValue) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ElementScore(String elementId, int position, String elementKey,
                               ElementType type, BigDecimal plannedStartSeconds,
                               List<JumpScore> jumps, BigDecimal baseValue,
                               BigDecimal elementMultiplier, Boolean bonusApplied,
                               BigDecimal bonusMultiplier, BigDecimal evaluatedValue,
                               List<BigDecimal> jumpBaseValues, String bonusStatus,
                               boolean repPenaltyApplied) {
        public ElementScore(String elementId, int position, String elementKey,
                            ElementType type, BigDecimal plannedStartSeconds,
                            List<JumpScore> jumps, BigDecimal baseValue,
                            BigDecimal elementMultiplier, Boolean bonusApplied,
                            BigDecimal bonusMultiplier, BigDecimal evaluatedValue) {
            this(elementId, position, elementKey, type, plannedStartSeconds, jumps, baseValue,
                    elementMultiplier, bonusApplied, bonusMultiplier, evaluatedValue,
                    jumps == null ? List.of() : jumps.stream().map(JumpScore::baseValue).filter(v -> v != null).toList(),
                    Boolean.TRUE.equals(bonusApplied) ? "SECOND_HALF_BONUS" : "FIRST_HALF",
                    false);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CheckResult(String code, CheckStatus status, String elementId,
                              String message, String ruleReference) { }

    /** Deterministic accounting of slots, groups, Axel and Zayak repetition usage. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ZayakLedger(
            int elementCount,
            int maxElements,
            int groupCount,
            int maxGroups,
            int threeJumpGroupCount,
            int maxThreeJumpGroups,
            boolean axelSatisfied,
            List<String> repeatedHighJumps,
            int highRepeatUsed,
            int highRepeatMax,
            List<String> repPenaltyElementIds,
            boolean eulerSequenceConflict,
            String summaryLine
    ) { }

    /**
     * evaluatedTotal is null when scoring or rule coverage is unresolved. Per-row
     * values and knownSubtotal remain a trial calculation under represented terms,
     * never an official score while scoreComplete is false.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Evaluation(String ruleSetId, String ruleVersion, BigDecimal baseTotal,
                             BigDecimal knownSubtotal, BigDecimal evaluatedTotal,
                             boolean scoreComplete, boolean checksComplete,
                             boolean hasViolations, List<ElementScore> elements,
                             List<CheckResult> checks, String scoreMode,
                             Integer effectiveSecondHalfStartIndex,
                             ZayakLedger zayakLedger) {
        public Evaluation(String ruleSetId, String ruleVersion, BigDecimal baseTotal,
                          BigDecimal knownSubtotal, BigDecimal evaluatedTotal,
                          boolean scoreComplete, boolean checksComplete,
                          boolean hasViolations, List<ElementScore> elements,
                          List<CheckResult> checks) {
            this(ruleSetId, ruleVersion, baseTotal, knownSubtotal, evaluatedTotal,
                    scoreComplete, checksComplete, hasViolations, elements, checks,
                    "OFFICIAL_RULES", null, null);
        }

        public Evaluation withScoreMode(String mode) {
            return new Evaluation(ruleSetId, ruleVersion, baseTotal, knownSubtotal, evaluatedTotal,
                    scoreComplete, checksComplete, hasViolations, elements, checks,
                    mode, effectiveSecondHalfStartIndex, zayakLedger);
        }
    }

    /**
     * completedPrefix describes what ACTUALLY happened; proposedElements is the full
     * resulting plan. Only its suffix may change. The caller supplies authoritative
     * completedPrefix, never a model-rewritten copy.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RecoveryRequest(List<Element> completedPrefix, List<Element> proposedElements,
                                  RuleSet ruleSet, SelectionPolicy selection,
                                  String ruleProfileId, Integer secondHalfStartIndex) {
        public RecoveryRequest(List<Element> completedPrefix, List<Element> proposedElements,
                               RuleSet ruleSet, SelectionPolicy selection) {
            this(completedPrefix, proposedElements, ruleSet, selection, null, null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RecoveryEvaluation(boolean prefixPreserved, int frozenElementCount,
                                     Evaluation evaluation) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ComparisonRequest(List<Element> before, List<Element> after,
                                    RuleSet ruleSet, SelectionPolicy selection,
                                    String ruleProfileId, Integer secondHalfStartIndex) {
        public ComparisonRequest(List<Element> before, List<Element> after,
                                 RuleSet ruleSet, SelectionPolicy selection) {
            this(before, after, ruleSet, selection, null, null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ElementChange(String elementId, Integer beforePosition, Integer afterPosition,
                                String beforeKey, String afterKey, BigDecimal beforeTime,
                                BigDecimal afterTime, List<String> changes) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Comparison(Evaluation before, Evaluation after, BigDecimal evaluatedBvDelta,
                             List<ElementChange> changes) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record FailureScenario(String elementId, int position, String plannedElementKey,
                                  List<Element> completedPrefix, List<Element> unchangedSuffix,
                                  String description) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SolveRecoveryRequest(
            List<Element> elements,
            RuleSet ruleSet,
            String ruleProfileId,
            Integer secondHalfStartIndex,
            SelectionPolicy selection,
            String failureElementId,
            String failureMode,
            List<Element> completedPrefix,
            String customActualJumps,
            String failureDescription,
            Map<Integer, String> fixedPositions,
            boolean avoidAddedLoad
    ) {
        public SolveRecoveryRequest(List<Element> elements, RuleSet ruleSet, String ruleProfileId,
                                    Integer secondHalfStartIndex, SelectionPolicy selection, String failureElementId,
                                    String failureMode, List<Element> completedPrefix, String customActualJumps,
                                    String failureDescription) {
            this(elements, ruleSet, ruleProfileId, secondHalfStartIndex, selection, failureElementId,
                    failureMode, completedPrefix, customActualJumps, failureDescription, null, false);
        }
        public SolveRecoveryRequest(List<Element> elements, RuleSet ruleSet, String ruleProfileId,
                                    Integer secondHalfStartIndex, SelectionPolicy selection, String failureElementId,
                                    String failureMode, List<Element> completedPrefix, String customActualJumps,
                                    String failureDescription, Map<Integer, String> fixedPositions) {
            this(elements, ruleSet, ruleProfileId, secondHalfStartIndex, selection, failureElementId,
                    failureMode, completedPrefix, customActualJumps, failureDescription, fixedPositions, false);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SolveRecoveryResponse(
            FailureScenario scenario,
            String instruction,
            BigDecimal originalBv,
            BigDecimal unchangedFailureBv,
            BigDecimal recoveredBv,
            BigDecimal recoveryDeltaBv,
            List<Element> completedPrefix,
            List<Element> proposedElements,
            Integer secondHalfStartIndex,
            List<String> changedElementIds,
            Evaluation evaluation,
            boolean avoidAddedLoad
    ) {
        public SolveRecoveryResponse(FailureScenario scenario, String instruction, BigDecimal originalBv,
                                     BigDecimal unchangedFailureBv, BigDecimal recoveredBv, BigDecimal recoveryDeltaBv,
                                     List<Element> completedPrefix, List<Element> proposedElements,
                                     Integer secondHalfStartIndex, List<String> changedElementIds, Evaluation evaluation) {
            this(scenario, instruction, originalBv, unchangedFailureBv, recoveredBv, recoveryDeltaBv,
                    completedPrefix, proposedElements, secondHalfStartIndex, changedElementIds, evaluation, false);
        }
    }
}
