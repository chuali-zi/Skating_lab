package com.skatingcoach.scoring;

import static com.skatingcoach.scoring.ScoringModels.*;

import java.math.BigDecimal;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Deterministic scoring: known start times take precedence over a draft divider. */
public final class ScoringService {
    private static final Pattern STANDARD_CODE = Pattern.compile("(?i)^(\\d+)(T|S|LO|F|LZ|A|EU)$");
    private static final Pattern MARKED_CODE = Pattern.compile("(?i)^(\\d+)(T|S|LO|F|LZ|A|EU)(.*)$");

    public Evaluation evaluate(EvaluationRequest request) {
        Objects.requireNonNull(request, "evaluation request");
        return evaluateInternal(safe(request.elements()), request.ruleSet(), indexSelection(request.selection()),
                0, request.secondHalfStartIndex());
    }

    /** One normalized roster per search. Keep it local to that search and use the same checks as a direct evaluation. */
    public Function<List<Element>, Evaluation> layoutEvaluator(RuleSet rules, SelectionPolicy selection, int split) {
        var indexed = indexSelection(selection);
        return rows -> evaluateInternal(safe(rows), rules, indexed, 0, split);
    }

    public RecoveryEvaluation evaluateRecovery(RecoveryRequest request) {
        Objects.requireNonNull(request, "recovery request");
        List<Element> prefix = safe(request.completedPrefix());
        List<Element> proposed = safe(request.proposedElements());
        boolean prefixProvided = request.completedPrefix() != null;
        boolean preserved = prefixProvided && proposed.size() >= prefix.size();
        for (int i = 0; preserved && i < prefix.size(); i++) {
            preserved = sameElement(prefix.get(i), proposed.get(i));
        }
        Evaluation evaluation = evaluateInternal(proposed, request.ruleSet(), indexSelection(request.selection()),
                prefix.size(), request.secondHalfStartIndex());
        List<CheckResult> checks = new ArrayList<>(evaluation.checks());
        if (!preserved) {
            checks.add(new CheckResult("RECOVERY_PREFIX", CheckStatus.VIOLATED,
                    null, "预案必须保留服务端记录的实际完成前缀，不能改写已发生动作。", "actual-completed-prefix"));
        } else if (request.ruleSet() == null || request.ruleSet().zayak() == null) {
            checks.add(new CheckResult("RECOVERY_PREFIX", CheckStatus.SATISFIED,
                    null, "已发生动作的顺序、类型、动作和时间保持不变。", "actual-completed-prefix"));
        }
        evaluation = new Evaluation(evaluation.ruleSetId(), evaluation.ruleVersion(), evaluation.baseTotal(),
                evaluation.knownSubtotal(), preserved ? evaluation.evaluatedTotal() : null,
                preserved && evaluation.scoreComplete(), preserved && evaluation.checksComplete(),
                !preserved || evaluation.hasViolations(), evaluation.elements(), List.copyOf(checks),
                evaluation.scoreMode(), evaluation.effectiveSecondHalfStartIndex(), evaluation.zayakLedger());
        return new RecoveryEvaluation(preserved, prefix.size(), evaluation);
    }

    public Comparison compare(ComparisonRequest request) {
        Objects.requireNonNull(request, "comparison request");
        List<Element> before = safe(request.before());
        List<Element> after = safe(request.after());
        Evaluation oldScore = evaluate(new EvaluationRequest(before, request.ruleSet(), request.selection(),
                request.ruleProfileId(), request.secondHalfStartIndex()));
        Evaluation newScore = evaluate(new EvaluationRequest(after, request.ruleSet(), request.selection(),
                request.ruleProfileId(), request.secondHalfStartIndex()));
        Map<String, Integer> oldPositions = positions(before);
        Map<String, Integer> newPositions = positions(after);
        Set<String> ids = new LinkedHashSet<>(oldPositions.keySet());
        ids.addAll(newPositions.keySet());
        List<ElementChange> changes = new ArrayList<>();
        for (String id : ids) {
            Integer oldPosition = oldPositions.get(id);
            Integer newPosition = newPositions.get(id);
            Element oldElement = oldPosition == null ? null : before.get(oldPosition);
            Element newElement = newPosition == null ? null : after.get(newPosition);
            List<String> kinds = new ArrayList<>();
            if (oldPosition == null) kinds.add("ADDED");
            else if (newPosition == null) kinds.add("REMOVED");
            else {
                if (!oldPosition.equals(newPosition)) kinds.add("MOVED");
                if (!Objects.equals(elementKey(oldElement), elementKey(newElement))) kinds.add("JUMPS_CHANGED");
                if (!Objects.equals(typeOf(oldElement), typeOf(newElement))) kinds.add("TYPE_CHANGED");
                if (!sameNumber(timeOf(oldElement), timeOf(newElement))) kinds.add("TIME_CHANGED");
            }
            if (!kinds.isEmpty()) changes.add(new ElementChange(id, oneBased(oldPosition), oneBased(newPosition),
                    oldElement == null ? null : elementKey(oldElement), newElement == null ? null : elementKey(newElement),
                    timeOf(oldElement), timeOf(newElement), List.copyOf(kinds)));
        }
        BigDecimal delta = oldScore.evaluatedTotal() == null || newScore.evaluatedTotal() == null ? null :
                newScore.evaluatedTotal().subtract(oldScore.evaluatedTotal());
        return new Comparison(oldScore, newScore, delta, List.copyOf(changes));
    }

    /** Highest exactly scored combination or sequence; ties select the earliest one. */
    public Optional<FailureScenario> defaultFailureScenario(EvaluationRequest request) {
        Evaluation evaluation = evaluate(request);
        List<Element> elements = safe(request.elements());
        if (request.ruleSet() == null || !request.ruleSet().allApplicableRulesRepresented()
                || !safe(request.ruleSet().unresolvedClauses()).isEmpty()) return Optional.empty();
        // Legacy synthetic fixtures reject if hasViolations; ISU zayak rules still allow selecting failure if scored
        if (request.ruleSet().zayak() == null && evaluation.hasViolations()) return Optional.empty();
        if (elements.stream().anyMatch(e -> e == null || blank(e.id()))) return Optional.empty();
        int selected = -1;
        BigDecimal best = null;
        for (int i = 0; i < elements.size(); i++) {
            Element element = elements.get(i);
            ElementType t = typeOf(element);
            if ((t != ElementType.COMBINATION && t != ElementType.SEQUENCE) || safeJumps(element).size() < 2) continue;
            BigDecimal value = evaluation.elements().get(i).evaluatedValue();
            if (value == null) return Optional.empty();
            if (best == null || value.compareTo(best) > 0) { selected = i; best = value; }
        }
        if (selected < 0) return Optional.empty();
        Element failed = elements.get(selected);
        List<Element> prefix = new ArrayList<>(elements.subList(0, selected));
        prefix.add(new Element(failed.id(), ElementType.SINGLE,
                List.of(normalizeJumpCode(failed.jumps().get(0))), failed.plannedStartSeconds()));
        return Optional.of(new FailureScenario(failed.id(), selected + 1, elementKey(failed), List.copyOf(prefix),
                List.copyOf(elements.subList(selected + 1, elements.size())),
                "假设第 " + (selected + 1) + " 跳 " + elementKey(failed) + " 第一跳完成、后续连跳未接上。"));
    }

    public static String normalizeJumpCode(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.equalsIgnoreCase("Eu") || trimmed.equalsIgnoreCase("1Eu")) return "1Eu";
        Matcher matcher = STANDARD_CODE.matcher(trimmed);
        if (matcher.matches()) {
            return matcher.group(1) + canonicalFamily(matcher.group(2));
        }
        Matcher marked = MARKED_CODE.matcher(trimmed);
        if (marked.matches()) {
            return marked.group(1) + canonicalFamily(marked.group(2)) + marked.group(3);
        }
        return trimmed;
    }

    private static String canonicalFamily(String rawFamily) {
        return switch (rawFamily.toUpperCase(Locale.ROOT)) {
            case "LO" -> "Lo";
            case "LZ" -> "Lz";
            case "EU" -> "Eu";
            default -> rawFamily.toUpperCase(Locale.ROOT);
        };
    }

    public static int revolutionsOf(String rawCode) {
        String norm = normalizeJumpCode(rawCode);
        Matcher m = MARKED_CODE.matcher(norm);
        if (!m.matches()) return 0;
        try { return Integer.parseInt(m.group(1)); } catch (NumberFormatException e) { return 0; }
    }

    public static String familyOf(String rawCode) {
        String norm = normalizeJumpCode(rawCode);
        if ("A".equals(norm)) return "A"; // Axel attempt called without a revolution number
        Matcher m = MARKED_CODE.matcher(norm);
        return m.matches() ? canonicalFamily(m.group(2)) : "";
    }

    public static boolean isEuler(String rawCode) {
        String code = normalizeJumpCode(rawCode);
        return "1Eu".equals(code) || "1Eu<<".equals(code);
    }

    public static boolean isPlannedJump(String code) {
        return code != null && STANDARD_CODE.matcher(code).matches() && !isEuler(code);
    }

    public static boolean isAxel(String rawCode) {
        return "A".equals(familyOf(rawCode));
    }

    public static boolean isSequenceJumps(List<String> jumps) {
        return hasSequenceAxel(jumps, true);
    }

    private static boolean hasSequenceAxel(List<String> jumps, boolean distinguishEulerTurn) {
        if (jumps == null || jumps.size() < 2) return false;
        for (int i = 1; i < jumps.size(); i++) {
            // Both TP handbooks call jump + Euler + same-foot three turn + Axel
            // a combination. A separate step into an Axel is a sequence.
            if (isAxel(jumps.get(i)) && (!distinguishEulerTurn || !isEuler(jumps.get(i - 1)))) return true;
        }
        return false;
    }

    public static String elementKey(Element element) {
        return String.join("+", safeJumps(element).stream().map(ScoringService::normalizeJumpCode).toList());
    }

    private record BonusComputation(List<Boolean> decisions, Integer effectiveStartIndex) { }

    private Evaluation evaluateInternal(List<Element> elements, RuleSet rules, SelectionIndex selection,
                                        int frozenPrefixLength, Integer requestedSecondHalfStartIndex) {
        List<CheckResult> checks = new ArrayList<>();
        String ref = rules == null ? null : rules.sourceReference();
        boolean isuZayakActive = rules != null && rules.zayak() != null && rules.zayak().enabled();

        if (rules == null) {
            add(checks, "RULESET_MISSING", CheckStatus.UNKNOWN, null,
                    "尚未提供适用的规则包，不能确定正式 BV 或完整规则检查。", ref);
        } else {
            if (blank(rules.id()) || blank(rules.version()) || blank(rules.sourceReference())) {
                add(checks, "RULE_PROVENANCE_MISSING", CheckStatus.UNKNOWN, null, "规则包缺少标识、版本或来源。", ref);
            }
            if (!rules.allApplicableRulesRepresented()) {
                add(checks, "RULE_COVERAGE_INCOMPLETE", CheckStatus.UNKNOWN,
                        null, "当前工具只检查已表达条款，尚不能宣称覆盖全部适用规则。", ref);
            }
            for (String unresolved : safe(rules.unresolvedClauses())) {
                add(checks, "UNRESOLVED_CLAUSE", CheckStatus.UNKNOWN, null,
                        unresolved == null ? "存在未解决条款。" : unresolved, ref);
            }
        }

        Map<String, BigDecimal> values = canonicalValues(rules, checks);
        boolean roundingKnown = rules != null && rules.scoreScale() != null && rules.scoreScale() >= 0
                && rules.roundingMode() != null;
        if (!roundingKnown) {
            add(checks, "ROUNDING_RULE_UNKNOWN", CheckStatus.UNKNOWN, null, "分值保留位数或舍入方式尚未明确。", ref);
        }

        ZayakPolicy zp = isuZayakActive ? rules.zayak() : null;
        BonusComputation bonusComp = computeBonuses(elements, rules == null ? null : rules.bonus(),
                requestedSecondHalfStartIndex, zp, checks, ref);
        List<Boolean> bonuses = bonusComp.decisions();

        // Replay the previous algorithm as well as its factor. New profiles count in
        // execution order, so a later third occurrence cannot remove an earlier +REP.
        boolean ordered = isuZayakActive && rules.zayak().repetitionByExecution();
        Set<String> highJumpAppearsInGroup = isuZayakActive && !ordered && !rules.zayak().shortProgram()
                ? previousGroupJumps(elements, rules) : new HashSet<>();

        List<ElementScore> rows = new ArrayList<>();
        BigDecimal rawTotal = BigDecimal.ZERO;
        BigDecimal knownSubtotal = BigDecimal.ZERO;
        boolean allBaseKnown = true;
        boolean allScoresKnown = rules != null && roundingKnown && rules.allApplicableRulesRepresented()
                && safe(rules.unresolvedClauses()).isEmpty();
        Set<String> ids = new HashSet<>();
        BigDecimal previousKnownTime = null;

        // ISU Zayak tracking state
        int maxEl = maxElementsOf(rules);
        int groupCount = 0;
        int seqCount = 0;
        int threeJumpGroupCount = 0;
        boolean eulerUsed = false;
        boolean seqUsed = false;
        boolean eulerSeqConflict = false;
        boolean axelSatisfied = false;
        String detectedAxelCode = null;
        Map<String, Integer> codeOccurrences = new LinkedHashMap<>();
        Map<String, Integer> familyOccurrences = new HashMap<>();
        List<String> repeatedHighJumps = new ArrayList<>();
        Set<String> repeatedHighSet = new LinkedHashSet<>();
        int quadRepeatCount = 0;
        List<String> repPenaltyElementIds = new ArrayList<>();
        // SP solo vs combo duplicate tracking
        Set<String> spSoloCodes = new HashSet<>();
        Set<String> spComboCodes = new HashSet<>();
        ShortProgramRequirements sp = zp == null ? null : zp.shortProgramRequirements();

        for (int i = 0; i < elements.size(); i++) {
            Element element = elements.get(i);
            String id = idOf(element, i);
            List<String> jumps = safeJumps(element);
            ElementType rawType = typeOf(element);
            ElementType evalType = isuZayakActive ? effectiveType(element, zp) : rawType;

            if (element == null || blank(element.id())) {
                add(checks, "ELEMENT_ID_MISSING", CheckStatus.UNKNOWN, id, "动作行缺少稳定标识。", ref);
            }
            if (!ids.add(id)) {
                add(checks, "ELEMENT_ID_DUPLICATE", CheckStatus.VIOLATED, id,
                        "动作行标识重复，无法可靠关联编辑及预案。", ref);
            }
            if (rawType == null) {
                add(checks, "ELEMENT_TYPE_UNKNOWN", CheckStatus.UNKNOWN, id, "动作行类型尚未确定。", ref);
            }
            if (jumps.isEmpty()) {
                add(checks, "EMPTY_ELEMENT", CheckStatus.UNKNOWN, id, "动作行尚无可计分动作。", ref);
            }
            if (rawType == ElementType.SINGLE && jumps.size() != 1) {
                add(checks, "SINGLE_ARITY", CheckStatus.VIOLATED, id, "独立单跳行必须只包含一个动作。", ref);
            }
            if ((rawType == ElementType.COMBINATION || rawType == ElementType.SEQUENCE) && jumps.size() < 2) {
                add(checks, "GROUP_ARITY", CheckStatus.VIOLATED, id, "连跳或连续跳行需要至少两个有序动作。", ref);
            }
            BigDecimal time = timeOf(element);
            if (time != null && time.signum() < 0) {
                add(checks, "NEGATIVE_TIME", CheckStatus.VIOLATED, id, "计划时间早于节目开始，需修正时间安排。", ref);
            }
            if (time != null && previousKnownTime != null && time.compareTo(previousKnownTime) < 0) {
                add(checks, "TIME_ORDER", CheckStatus.VIOLATED, id, "动作时间与方案顺序矛盾。", ref);
            }
            if (time != null) previousKnownTime = time;
            if (i >= frozenPrefixLength) checkSelection(element, evalType, id, selection, isuZayakActive, checks);

            // Compute raw jump scores and ISU Zayak adjusted jump scores
            BigDecimal base = jumps.isEmpty() ? null : BigDecimal.ZERO;
            BigDecimal effectiveBase = jumps.isEmpty() ? null : BigDecimal.ZERO;
            List<JumpScore> jumpScores = new ArrayList<>();

            boolean overElementLimit = isuZayakActive && i >= maxEl;
            if (overElementLimit) {
                add(checks, "ELEMENT_COUNT", CheckStatus.VIOLATED, id,
                        "超出本规则最多 " + maxEl + " 组跳跃上限，第 " + (i + 1) + " 组不计分。", ref);
            }

            boolean isGroup = evalType == ElementType.COMBINATION || evalType == ElementType.SEQUENCE;
            boolean overGroupLimit = false;
            boolean elementHasEuler = jumps.stream().anyMatch(ScoringService::isEuler);
            int firstInvalidIndex = jumps.size();
            int invalidPairIndex = -1;
            if (isuZayakActive && (zp.groupCallsByExecution() || sp != null)) {
                if (evalType == ElementType.SEQUENCE && !isSequenceJumps(jumps)) {
                    add(checks, "SEQUENCE_AXEL_REQUIRED", CheckStatus.VIOLATED, id, "连续跳须在首跳后包含 Axel。", ref);
                    allScoresKnown = false;
                }
                if (elementHasEuler && (isEuler(jumps.get(0)) || isEuler(jumps.get(jumps.size() - 1)))) {
                    add(checks, "EULER_POSITION", CheckStatus.VIOLATED, id, "Euler 只能置于两个计数跳跃之间。", ref);
                    allScoresKnown = false;
                }
            }
            int maxSeq = rules != null && rules.limits() != null && rules.limits().sequences() != null
                    && rules.limits().sequences().maximum() != null ? rules.limits().sequences().maximum() : 1;

            if (isuZayakActive && !overElementLimit && isGroup) {
                boolean previousSequence = seqUsed;
                groupCount++;
                if (groupCount > zp.maxGroups()) {
                    overGroupLimit = true;
                    add(checks, "GROUP_QUOTA", CheckStatus.VIOLATED, id,
                            "连跳与连续跳合计超出上限（最多 " + zp.maxGroups() + " 组），仅首跳按 " + zp.repPercentage() + " 计值。", ref);
                }
                if (evalType == ElementType.SEQUENCE) {
                    seqCount++;
                    if (seqCount > maxSeq) {
                        add(checks, "SEQUENCE_COUNT", CheckStatus.VIOLATED, id,
                                zp.shortProgram() ? "短节目不允许使用连续跳（+SEQ）。" : "全套最多仅允许 " + maxSeq + " 组连续跳。", ref);
                        if (zp.groupCallsByExecution()) overGroupLimit = true;
                    }
                    if (zp.eulerSequenceExclusive() && eulerUsed) {
                        eulerSeqConflict = true;
                        if (zp.groupCallsByExecution()) overGroupLimit = true;
                        add(checks, "EULER_SEQUENCE_CONFLICT", CheckStatus.VIOLATED, id,
                                "2026/27 规则下 1Eu 连跳与 Axel 连续跳不可同时使用。", ref);
                    }
                    seqUsed = true;
                }
                if (elementHasEuler) {
                    if (zp.eulerMax() == 0) {
                        add(checks, "EULER_NOT_ALLOWED", CheckStatus.VIOLATED, id, "当前赛制不允许使用 Euler（1Eu）连跳。", ref);
                    } else if (eulerUsed) {
                        if (zp.groupCallsByExecution()) overGroupLimit = true;
                        add(checks, "EULER_LIMIT", CheckStatus.VIOLATED, id, "全套最多仅允许使用 1 次 Euler（1Eu）连接跳。", ref);
                    }
                    // A sequence may itself contain an Euler. It cannot coexist with a separate Euler combination.
                    if (zp.eulerSequenceExclusive() && (zp.groupCallsByExecution() ? previousSequence : seqUsed)) {
                        eulerSeqConflict = true;
                        if (zp.groupCallsByExecution()) overGroupLimit = true;
                        add(checks, "EULER_SEQUENCE_CONFLICT", CheckStatus.VIOLATED, id,
                                "2026/27 规则下 1Eu 连跳与 Axel 连续跳不可同时使用。", ref);
                    }
                    if (zp.groupCallsByExecution()) {
                        boolean seen = false;
                        for (int j = 0; j < jumps.size(); j++) {
                            if (!isEuler(jumps.get(j))) continue;
                            if (seen) {
                                firstInvalidIndex = j;
                                add(checks, "EULER_LIMIT", CheckStatus.VIOLATED, id, "同组第二次 Euler 后的跳跃不计值。", ref);
                                break;
                            }
                            seen = true;
                        }
                    }
                    eulerUsed = true;
                }
                if (sp != null && jumps.size() == 2 && evalType == ElementType.COMBINATION) {
                    int a = revolutionsOf(jumps.get(0)), b = revolutionsOf(jumps.get(1));
                    if (!sp.permitsPair(a, b, zp.quadAllowed())) {
                        add(checks, "SP_COMBINATION_ROTATIONS", CheckStatus.VIOLATED, id, "连跳周数组合不满足本组短节目要求。", ref);
                        if (a == 2 && b == 2) {
                            var left = values.get(normalizeJumpCode(jumps.get(0)));
                            var right = values.get(normalizeJumpCode(jumps.get(1)));
                            if (left != null && right != null) invalidPairIndex = left.compareTo(right) < 0 ? 0 : 1;
                        } else if (a == 1 || b == 1) {
                            invalidPairIndex = a == 1 ? 0 : 1;
                        } else if (zp.quadAllowed()) allScoresKnown = false;
                    }
                }
                int listedInGroup = (int) jumps.stream()
                        .filter(j -> zp.eulerCountsAsListedJump() || !isEuler(j)).count();
                if (zp.shortProgram() && jumps.size() > 2) {
                    add(checks, "JUMPS_PER_ELEMENT", CheckStatus.VIOLATED, id, "短节目连跳最多包含 2 个跳跃。", ref);
                } else if (!zp.shortProgram() && listedInGroup >= 3) {
                    threeJumpGroupCount++;
                    if (threeJumpGroupCount > zp.maxThreeJumpGroups()) {
                        add(checks, "THREE_JUMP_GROUP_LIMIT", CheckStatus.VIOLATED, id,
                                "自由滑最多仅允许 " + zp.maxThreeJumpGroups() + " 组三跳组合，超出组末跳计 0 分。", ref);
                    }
                }
                if (!zp.shortProgram() && listedInGroup > 3) {
                    add(checks, "JUMPS_PER_ELEMENT", CheckStatus.VIOLATED, id, "单组连跳最多包含 3 个计数跳跃。", ref);
                }
            }

            boolean overThreeJumpCap = isuZayakActive && !zp.shortProgram() && isGroup
                    && threeJumpGroupCount > zp.maxThreeJumpGroups();
            int listedIndexInGroup = 0;

            for (int jIdx = 0; jIdx < jumps.size(); jIdx++) {
                String code = normalizeJumpCode(jumps.get(jIdx));
                BigDecimal value = values.get(code);
                jumpScores.add(new JumpScore(code, value));
                if (value == null) {
                    base = null;
                    effectiveBase = null;
                    add(checks, "BASE_VALUE_UNKNOWN", CheckStatus.UNKNOWN, id,
                            "缺少动作 " + code + " 在当前规则版本下的基础分。", ref);
                    continue;
                }
                if (base != null) base = base.add(value);

                if (!isuZayakActive) {
                    if (effectiveBase != null) effectiveBase = effectiveBase.add(value);
                    continue;
                }

                // ISU Zayak deterministic effective BV per jump
                if (overElementLimit) {
                    continue; // whole element 0
                }
                if (jIdx >= firstInvalidIndex || jIdx == invalidPairIndex) continue;
                if (zp.groupCallsByExecution() && overGroupLimit && jIdx > 0) continue;
                boolean euler = isEuler(code);
                if (!euler || zp.eulerCountsAsListedJump()) listedIndexInGroup++;
                if (zp.groupCallsByExecution() && listedIndexInGroup > 3) continue;
                if (overThreeJumpCap && listedIndexInGroup >= 3) continue;
                if (zp.shortProgram() && isGroup && jIdx >= 2) continue;
                if (euler) {
                    if (zp.eulerMax() > 0 && effectiveBase != null) {
                        effectiveBase = effectiveBase.add(value);
                    }
                    continue;
                }

                int rev = revolutionsOf(code);
                String fam = familyOf(code);
                // A technical call changes the BASE entry but not the attempted jump's identity.
                String repeatKey = (ordered || sp != null) && !fam.isEmpty() ? rev + fam : code;

                if ("A".equals(fam)) {
                    axelSatisfied = true;
                    if (detectedAxelCode == null || rev > revolutionsOf(detectedAxelCode)) {
                        detectedAxelCode = code;
                    }
                }

                if (!zp.quadAllowed() && rev >= 4) {
                    add(checks, "QUAD_NOT_ALLOWED", CheckStatus.VIOLATED, id,
                            "当前组别/赛段不允许四周跳（" + code + "），计 0 分。", ref);
                    continue;
                }

                if (overGroupLimit && !zp.groupCallsByExecution()) {
                    if (jIdx == 0 && effectiveBase != null) {
                        BigDecimal factor = zp.repFactor();
                        effectiveBase = effectiveBase.add(value.multiply(factor));
                        repPenaltyElementIds.add(id);
                    }
                    continue;
                }

                if (zp.shortProgram()) {
                    boolean dup;
                    if (evalType == ElementType.SINGLE) {
                        dup = spSoloCodes.contains(repeatKey) || spComboCodes.contains(repeatKey);
                        spSoloCodes.add(repeatKey);
                        if (sp != null && !sp.axels().contains(repeatKey) && !sp.otherSolos().contains(repeatKey)) {
                            add(checks, "SP_SOLO_NOT_ALLOWED", CheckStatus.VIOLATED, id, "该单跳不符合本组短节目要求，计 0 分。", ref);
                            continue;
                        }
                    } else {
                        dup = spSoloCodes.contains(repeatKey);
                        spComboCodes.add(repeatKey);
                    }
                    if (dup) {
                        add(checks, "SP_REPETITION", CheckStatus.VIOLATED, id,
                                "短节目独立单跳不可与连跳或其他单跳重复（" + code + "），超额计 0 分。", ref);
                        continue;
                    }
                    if (effectiveBase != null) effectiveBase = effectiveBase.add(value);
                    continue;
                }

                // Free Skating Zayak repetition accounting
                // Only the first jump survives an extra group. Count it against repetition limits as well.
                if (overGroupLimit) {
                    value = value.multiply(zp.repFactor());
                    repPenaltyElementIds.add(id);
                }
                int occ = codeOccurrences.merge(repeatKey, 1, Integer::sum);
                int famOcc = familyOccurrences.merge(fam, 1, Integer::sum);

                if (zp.sameFamilyMax() != null && famOcc > zp.sameFamilyMax()) {
                    add(checks, "JUMP_FAMILY_LIMIT", CheckStatus.VIOLATED, id,
                            "同跳种（" + fam + "）全套最多 " + zp.sameFamilyMax() + " 次，" + code + " 超额计 0 分。", ref);
                    continue;
                }

                if (rev == 2) {
                    if (occ > zp.sameJumpMax()) {
                        add(checks, "JUMP_REPETITION", CheckStatus.VIOLATED, id,
                                code + " 最多重复 " + zp.sameJumpMax() + " 次，超额计 0 分。", ref);
                        continue;
                    }
                    if (effectiveBase != null) effectiveBase = effectiveBase.add(value);
                } else if (rev >= 3) {
                    if (ordered && isGroup && !overGroupLimit) highJumpAppearsInGroup.add(repeatKey);
                    if (occ > zp.sameJumpMax()) {
                        add(checks, "JUMP_REPETITION", CheckStatus.VIOLATED, id,
                                code + " 最多出现 " + zp.sameJumpMax() + " 次，超额计 0 分。", ref);
                        continue;
                    }
                    if (occ == 2) {
                        // Even when both occurrences are inside combinations (e.g. 3F+3T & 3Lo+3T),
                        // this consumes one of the highRepeatMax (2) repeat slots!
                        boolean exceedsHighQuota = !repeatedHighSet.contains(repeatKey)
                                && repeatedHighSet.size() >= zp.highRepeatMax();
                        boolean exceedsQuadQuota = rev >= 4 && !repeatedHighSet.contains(repeatKey)
                                && quadRepeatCount >= zp.quadRepeatMax();
                        if (exceedsHighQuota || exceedsQuadQuota) {
                            add(checks, "ZAYAK_HIGH_REPEAT_QUOTA", CheckStatus.VIOLATED, id,
                                    "三/四周跳最多仅允许 " + zp.highRepeatMax() + " 种重复（含连跳内），" + code + " 超出名额计 0 分。", ref);
                            continue;
                        }
                        if (repeatedHighSet.add(repeatKey)) {
                            repeatedHighJumps.add(repeatKey);
                            if (rev >= 4) quadRepeatCount++;
                        }
                        // Check +REP: repeated triple/quad where NEITHER occurrence is in a combo/sequence
                        if (evalType == ElementType.SINGLE && !highJumpAppearsInGroup.contains(repeatKey)) {
                            BigDecimal factor = zp.repFactor();
                            if (effectiveBase != null) effectiveBase = effectiveBase.add(value.multiply(factor));
                            repPenaltyElementIds.add(id);
                            add(checks, "SOLO_REPEAT_REP", CheckStatus.VIOLATED, id,
                                    code + " 两次均为独立单跳，第二次按 +REP（" + zp.repPercentage() + "）折算。", ref);
                            continue;
                        }
                    }
                    if (effectiveBase != null) effectiveBase = effectiveBase.add(value);
                } else {
                    // Single revolution jump (1T..1A)
                    if (effectiveBase != null) effectiveBase = effectiveBase.add(value);
                }
            }

            // In FS an empty final box stays empty. Only a filled last box loses
            // credit when an Axel was never attempted (TP Handbooks 2025/26 and 2026/27).
            if (zp != null && zp.groupCallsByExecution() && !zp.shortProgram() && zp.axelRequired()
                    && i + 1 == maxEl && !axelSatisfied && effectiveBase != null && allBaseKnown) {
                effectiveBase = BigDecimal.ZERO;
                add(checks, "FS_FINAL_BOX_NO_AXEL", CheckStatus.VIOLATED, id,
                        "自由滑已用完跳跃名额且未尝试 Axel，最后一组计 0 分。", ref);
            }
            if (base == null) allBaseKnown = false;
            else rawTotal = rawTotal.add(base);

            BigDecimal elementMultiplier = switch (evalType == null ? "UNKNOWN" : evalType.name()) {
                case "SINGLE", "COMBINATION" -> BigDecimal.ONE;
                case "SEQUENCE" -> rules == null ? null : rules.sequenceMultiplier();
                default -> null;
            };
            if (elementMultiplier == null || elementMultiplier.signum() < 0) {
                elementMultiplier = null;
                add(checks, "ELEMENT_MULTIPLIER_UNKNOWN", CheckStatus.UNKNOWN, id,
                        "当前动作类型的计值系数尚未明确。", ref);
            }
            Boolean awarded = bonuses.get(i);
            BigDecimal bonusMultiplier = awarded == null ? null : !awarded ? BigDecimal.ONE : rules.bonus().multiplier();
            BigDecimal evaluated = null;
            if (effectiveBase != null && elementMultiplier != null && bonusMultiplier != null && roundingKnown) {
                try {
                    evaluated = effectiveBase.multiply(elementMultiplier).multiply(bonusMultiplier)
                            .setScale(rules.scoreScale(), rules.roundingMode());
                } catch (ArithmeticException exception) {
                    add(checks, "ROUNDING_UNRESOLVED", CheckStatus.UNKNOWN, id,
                            "所选舍入策略无法精确表示当前计值，需明确规则解释。", ref);
                }
            }
            if (evaluated == null) allScoresKnown = false;
            else knownSubtotal = knownSubtotal.add(evaluated);

            List<BigDecimal> jumpBvList = jumpScores.stream()
                    .map(JumpScore::baseValue).filter(Objects::nonNull).toList();
            String bonusStatus;
            if (awarded == null) {
                bonusStatus = "TIMING_UNRESOLVED";
            } else if (Boolean.TRUE.equals(awarded)) {
                bonusStatus = "SECOND_HALF_BONUS";
            } else if (bonusComp.effectiveStartIndex() != null && i >= bonusComp.effectiveStartIndex()
                    && rules != null && rules.bonus() != null && rules.bonus().enabled()) {
                bonusStatus = "SECOND_HALF_OVER_CAP";
            } else {
                bonusStatus = "FIRST_HALF";
            }
            boolean repApplied = repPenaltyElementIds.contains(id);

            rows.add(new ElementScore(id, i + 1, elementKey(element), evalType, time,
                    List.copyOf(jumpScores), base, elementMultiplier, awarded, bonusMultiplier, evaluated,
                    jumpBvList, bonusStatus, repApplied));
        }

        if (isuZayakActive) {
            if (zp.axelRequired() && !axelSatisfied && !elements.isEmpty()) {
                add(checks, "AXEL_REQUIRED", CheckStatus.VIOLATED, null,
                        (zp.shortProgram() ? "短节目" : "自由滑") + "必须包含至少 1 个 Axel 类跳跃（如 2A）。", ref);
            }
            if (zp.shortProgram() && !elements.isEmpty()) {
                if (sp != null) {
                    boolean hasSoloAxel = spSoloCodes.stream().anyMatch(sp.axels()::contains);
                    boolean matchesBoth = spSoloCodes.stream().filter(sp.axels()::contains)
                            .anyMatch(axel -> spSoloCodes.stream().anyMatch(j -> !j.equals(axel) && sp.otherSolos().contains(j)));
                    if (!hasSoloAxel) {
                        add(checks, "SP_AXEL_SOLO_REQUIRED", CheckStatus.VIOLATED, null,
                                "本组短节目须有独立 " + (sp.axels().size() == 1 ? "2A" : "2A 或 3A") + "。", ref);
                    }
                    if (elements.size() >= 3 && !matchesBoth) {
                        add(checks, "SP_SECOND_SOLO_REQUIRED", CheckStatus.VIOLATED, null,
                                "短节目还须安排一个不同的指定单跳，可选 " + String.join("、", new java.util.TreeSet<>(sp.otherSolos())) + "。", ref);
                    }
                }
                if (groupCount == 0 && elements.size() >= 3) {
                    add(checks, "SP_COMBO_REQUIRED", CheckStatus.VIOLATED, null,
                            "短节目必须包含 1 组二连跳。", ref);
                }
            }
        } else {
            checkLimits(elements, rules == null ? null : rules.limits(), checks, ref);
            Set<String> scoringViolations = Set.of("SINGLE_ARITY", "GROUP_ARITY", "NEGATIVE_TIME", "TIME_ORDER",
                    "ELEMENT_COUNT", "COMBINATION_COUNT", "SEQUENCE_COUNT", "JUMPS_PER_ELEMENT", "JUMP_REPETITION", "REQUIRED_JUMP");
            if (checks.stream().anyMatch(c -> c.status() == CheckStatus.VIOLATED && scoringViolations.contains(c.code()))) {
                allScoresKnown = false;
                add(checks, "SCORING_CONSEQUENCE_UNKNOWN", CheckStatus.UNKNOWN, null,
                        "存在违反已知规则的动作；相关无效计值或扣分处理尚未建模，逐行试算不能作为确定总 BV。", ref);
            }
        }

        ZayakLedger ledger = null;
        if (isuZayakActive) {
            String summaryLine = buildSummaryLine(elements.size(), maxEl, groupCount, zp.maxGroups(),
                    axelSatisfied, detectedAxelCode, repeatedHighJumps, zp.highRepeatMax(), zp.shortProgram());
            ledger = new ZayakLedger(
                    elements.size(), maxEl,
                    groupCount, zp.maxGroups(),
                    threeJumpGroupCount, zp.maxThreeJumpGroups(),
                    axelSatisfied,
                    List.copyOf(repeatedHighJumps),
                    repeatedHighJumps.size(), zp.highRepeatMax(),
                    List.copyOf(repPenaltyElementIds),
                    eulerSeqConflict,
                    summaryLine
            );
        }

        boolean hasViolations = checks.stream().anyMatch(c -> c.status() == CheckStatus.VIOLATED);
        boolean checksComplete = checks.stream().noneMatch(c -> c.status() == CheckStatus.UNKNOWN);
        return new Evaluation(rules == null ? null : rules.id(), rules == null ? null : rules.version(),
                allBaseKnown ? rawTotal : null, knownSubtotal, allScoresKnown ? knownSubtotal : null,
                allScoresKnown, checksComplete, hasViolations, List.copyOf(rows), List.copyOf(checks),
                "OFFICIAL_RULES", bonusComp.effectiveStartIndex(), ledger);
    }

    private static String buildSummaryLine(int elementCount, int maxElements, int groupCount, int maxGroups,
                                           boolean axelSatisfied, String axelCode,
                                           List<String> repeatedHigh, int highRepeatMax, boolean shortProgram) {
        StringBuilder sb = new StringBuilder();
        sb.append(elementCount).append('/').append(maxElements).append("跳 · ");
        sb.append(groupCount).append('/').append(maxGroups).append("连跳 · ");
        sb.append(axelSatisfied ? ("含" + (axelCode == null ? "Axel" : axelCode)) : "缺Axel");
        if (!shortProgram && highRepeatMax > 0) {
            sb.append(" · 重复 ");
            if (repeatedHigh.isEmpty()) {
                sb.append("0/").append(highRepeatMax);
            } else {
                sb.append(String.join("/", repeatedHigh)).append(" (")
                        .append(repeatedHigh.size()).append('/').append(highRepeatMax).append(')');
            }
        }
        return sb.toString();
    }

    private static Set<String> previousGroupJumps(List<Element> elements, RuleSet rules) {
        Set<String> grouped = new HashSet<>();
        int remaining = rules.zayak().maxGroups();
        int count = Math.min(elements.size(), maxElementsOf(rules));
        for (int i = 0; i < count && remaining > 0; i++) {
            Element element = elements.get(i);
            ElementType type = effectiveType(element, rules.zayak());
            if (type != ElementType.COMBINATION && type != ElementType.SEQUENCE) continue;
            remaining--;
            for (String raw : safeJumps(element)) {
                String code = normalizeJumpCode(raw);
                if (revolutionsOf(code) >= 3) grouped.add(code);
            }
        }
        return grouped;
    }

    private static int maxElementsOf(RuleSet rules) {
        if (rules == null || rules.limits() == null || rules.limits().elements() == null
                || rules.limits().elements().maximum() == null) return 6;
        return rules.limits().elements().maximum();
    }

    private static ElementType effectiveType(Element element, ZayakPolicy policy) {
        if (element == null) return null;
        List<String> jumps = safeJumps(element);
        if (jumps.size() <= 1) return element.type() == null ? ElementType.SINGLE : element.type();
        if (hasSequenceAxel(jumps, policy.groupCallsByExecution() || policy.shortProgramRequirements() != null)) {
            return ElementType.SEQUENCE;
        }
        return element.type() == null ? ElementType.COMBINATION : element.type();
    }

    private BonusComputation computeBonuses(List<Element> elements, BonusRule rule,
                                            Integer requestedSecondHalfStartIndex,
                                            ZayakPolicy policy,
                                            List<CheckResult> checks, String ref) {
        boolean isuZayakActive = policy != null;
        List<Boolean> result = new ArrayList<>(Collections.nCopies(elements.size(), null));
        if (rule == null) {
            add(checks, "BONUS_RULE_UNKNOWN", CheckStatus.UNKNOWN, null, "后半程计值规则尚未明确。", ref);
            return new BonusComputation(result, null);
        }
        if (!rule.enabled()) {
            Collections.fill(result, false);
            if (!isuZayakActive) {
                add(checks, "BONUS_DISABLED", CheckStatus.SATISFIED, null, "当前规则明确不启用后半程加成。", ref);
            }
            return new BonusComputation(result, elements.size());
        }
        if (rule.multiplier() == null || rule.multiplier().signum() < 0
                || rule.eligibleTypes() == null || rule.awardOrder() == null
                || (rule.lastElementsWindow() != null && rule.lastElementsWindow() < 0)
                || (rule.maximumAwards() != null && rule.maximumAwards() < 0)) {
            add(checks, "BONUS_RULE_INCOMPLETE", CheckStatus.UNKNOWN, null,
                    "后半程阈值、倍率、适用类型或奖励顺序不完整。", ref);
            return new BonusComputation(result, null);
        }

        // Divider is a planning estimate only. Never let it overwrite a supplied time.
        boolean anyExplicitTime = elements.stream().anyMatch(e -> timeOf(e) != null);
        if (!anyExplicitTime) {
            if (!elements.isEmpty()) add(checks, "DRAFT_LAYOUT_BONUS", CheckStatus.SATISFIED, null,
                    "未填写动作开始时间；后半加成为位置试算。", ref);
            int cap = rule.maximumAwards() != null ? rule.maximumAwards()
                    : (rule.lastElementsWindow() != null ? rule.lastElementsWindow() : 3);
            int effectiveStart = requestedSecondHalfStartIndex != null
                    ? Math.max(0, Math.min(requestedSecondHalfStartIndex, elements.size()))
                    : Math.max(0, elements.size() - cap);
            Set<String> keys = normalizeKeys(rule.eligibleElementKeys());
            int windowStart = rule.lastElementsWindow() == null
                    ? effectiveStart
                    : Math.max(effectiveStart, elements.size() - rule.lastElementsWindow());

            for (int i = 0; i < elements.size(); i++) {
                Element el = elements.get(i);
                ElementType t = isuZayakActive ? effectiveType(el, policy) : typeOf(el);
                if (i < effectiveStart) {
                    result.set(i, false);
                } else if (i < windowStart) {
                    result.set(i, false);
                    add(checks, "SECOND_HALF_CAP_NOTE", CheckStatus.SATISFIED, idOf(el, i),
                            "后半程仅最后 " + cap + " 个跳跃享 ×1.1 加成，该跳按 1.0× 计值。", ref);
                } else if ((t != null && !rule.eligibleTypes().contains(t))
                        || (!keys.isEmpty() && !keys.contains(elementKey(el)))
                        || cap == 0) {
                    result.set(i, false);
                } else {
                    result.set(i, true);
                }
            }
            // Enforce maximumAwards cap from LAST or FIRST
            if (rule.maximumAwards() != null) {
                int used = 0;
                for (int order = 0; order < elements.size(); order++) {
                    int i = rule.awardOrder() == AwardOrder.FIRST ? order : elements.size() - 1 - order;
                    if (Boolean.TRUE.equals(result.get(i))) {
                        if (used >= rule.maximumAwards()) {
                            result.set(i, false);
                        } else {
                            used++;
                        }
                    }
                }
            }
            return new BonusComputation(result, effectiveStart);
        }

        add(checks, "TIMED_BONUS_V1", CheckStatus.SATISFIED, null,
                "后半加成按动作开始时间和比赛阈值计算。", ref);
        if (rule.startsAtSeconds() == null || rule.startsAtSeconds().signum() < 0) {
            add(checks, "BONUS_RULE_INCOMPLETE", CheckStatus.UNKNOWN, null,
                    "后半程阈值、倍率、适用类型或奖励顺序不完整。", ref);
            return new BonusComputation(result, null);
        }
        Set<String> keys = normalizeKeys(rule.eligibleElementKeys());
        int windowStart = rule.lastElementsWindow() == null ? 0 : Math.max(0, elements.size() - rule.lastElementsWindow());
        Integer firstSecondHalfIdx = null;
        for (int i = 0; i < elements.size(); i++) {
            Element element = elements.get(i);
            ElementType t = isuZayakActive ? effectiveType(element, policy) : typeOf(element);
            BigDecimal time = timeOf(element);
            if (time != null && time.signum() >= 0) {
                int cmp = time.compareTo(rule.startsAtSeconds());
                if ((cmp > 0 || (cmp == 0 && rule.includeBoundary())) && firstSecondHalfIdx == null) {
                    firstSecondHalfIdx = i;
                }
            }
            if (i < windowStart || (t != null && !rule.eligibleTypes().contains(t))
                    || (!keys.isEmpty() && !keys.contains(elementKey(element))) || Integer.valueOf(0).equals(rule.maximumAwards())) {
                result.set(i, false);
                continue;
            }
            if (t == null || time == null || time.signum() < 0) continue;
            int comparison = time.compareTo(rule.startsAtSeconds());
            result.set(i, comparison > 0 || (comparison == 0 && rule.includeBoundary()));
        }
        if (rule.maximumAwards() != null) {
            int minimumUsed = 0;
            int maximumUsed = 0;
            int cap = rule.maximumAwards();
            for (int order = 0; order < elements.size(); order++) {
                int i = rule.awardOrder() == AwardOrder.FIRST ? order : elements.size() - 1 - order;
                Boolean qualifies = result.get(i);
                if (Boolean.FALSE.equals(qualifies)) continue;
                if (minimumUsed >= cap) result.set(i, false);
                else if (Boolean.TRUE.equals(qualifies) && maximumUsed < cap) result.set(i, true);
                else result.set(i, null);
                if (Boolean.TRUE.equals(qualifies)) minimumUsed = Math.min(cap, minimumUsed + 1);
                maximumUsed = Math.min(cap, maximumUsed + 1);
            }
        }
        for (int i = 0; i < result.size(); i++) {
            Boolean awarded = result.get(i);
            if (awarded == null || !isuZayakActive) {
                add(checks, "BACK_HALF_BONUS", awarded == null ? CheckStatus.UNKNOWN : CheckStatus.SATISFIED,
                        idOf(elements.get(i), i), awarded == null ? "时间、资格或奖励名额尚不能确定，未认定加成。" :
                                awarded ? "按当前时间、资格和名额适用后半程系数。" : "按当前规则不适用后半程系数。", ref);
            }
        }
        return new BonusComputation(result, firstSecondHalfIdx != null ? firstSecondHalfIdx : elements.size());
    }

    private record SelectionIndex(Set<String> selectedSingles, Set<String> selectedCombinations,
                                  Set<String> selectedSequences, Set<String> globallyExcludedJumps) {}

    private static SelectionIndex indexSelection(SelectionPolicy selection) {
        if (selection == null) return null;
        // An absent category means unspecified. An explicitly empty category means no candidates.
        return new SelectionIndex(
                selection.selectedSingles() == null ? null : normalizeKeys(selection.selectedSingles()),
                selection.selectedCombinations() == null ? null : normalizeKeys(selection.selectedCombinations()),
                selection.selectedSequences() == null ? null : normalizeKeys(selection.selectedSequences()),
                normalizeCodes(selection.globallyExcludedJumps()));
    }

    private void checkSelection(Element element, ElementType evalType, String id, SelectionIndex selection,
                                boolean isuZayakActive, List<CheckResult> checks) {
        if (selection == null) {
            if (!isuZayakActive) {
                add(checks, "SELECTION_UNKNOWN", CheckStatus.UNKNOWN, id, "尚未提供本次可选动作范围。", "athlete-selection");
            }
            return;
        }
        Set<String> excluded = selection.globallyExcludedJumps();
        for (String jump : safeJumps(element)) {
            if (!excluded.isEmpty() && excluded.contains(normalizeJumpCode(jump))) {
                add(checks, "GLOBAL_JUMP_EXCLUSION", CheckStatus.VIOLATED, id,
                        "该行包含本次明确全局排除的动作 " + normalizeJumpCode(jump) + "。", "athlete-selection");
            }
        }
        String key = elementKey(element);
        if (evalType == ElementType.SEQUENCE) {
            Set<String> seqs = selection.selectedSequences();
            Set<String> combos = selection.selectedCombinations();
            Set<String> singles = selection.selectedSingles();
            boolean inSeqs = containsSequenceKey(seqs, key);
            boolean inCombos = containsSequenceKey(combos, key);
            // Fix: when client sends selectedSequences=[], do NOT reject valid Axel sequences whose jumps are in selectedSingles or selectedCombinations!
            boolean allowedByFallback = (seqs == null || seqs.isEmpty()) && (inCombos
                    || (singles != null && !singles.isEmpty()
                        && safeJumps(element).stream()
                                .filter(j -> !isEuler(j))
                                .allMatch(j -> singles.contains(normalizeJumpCode(j)))));
            boolean allowed = inSeqs || allowedByFallback;
            if (!allowed || !isuZayakActive) {
                add(checks, "SELECTED_CANDIDATE", allowed ? CheckStatus.SATISFIED : CheckStatus.VIOLATED, id,
                        allowed ? "该完整动作候选在本次选择范围内。" : "该连续跳未在本次选择范围内。", "athlete-selection");
            }
            return;
        }
        Set<String> selected = switch (evalType == null ? "UNKNOWN" : evalType.name()) {
            case "SINGLE" -> selection.selectedSingles();
            case "COMBINATION" -> selection.selectedCombinations();
            default -> null;
        };
        if (selected == null) {
            if (!isuZayakActive) {
                add(checks, "SELECTION_UNKNOWN", CheckStatus.UNKNOWN, id,
                        "该类型的本次可选范围尚未提供。", "athlete-selection");
            }
        } else {
            boolean allowed = selected.contains(key);
            if (!allowed || !isuZayakActive) {
                add(checks, "SELECTED_CANDIDATE", allowed ? CheckStatus.SATISFIED : CheckStatus.VIOLATED, id,
                        allowed ? "该完整动作候选在本次选择范围内。" : "该完整动作候选未在本次选择范围内。", "athlete-selection");
            }
        }
    }

    private void checkLimits(List<Element> elements, Limits limits, List<CheckResult> checks, String ref) {
        if (limits == null) {
            add(checks, "LIMITS_UNKNOWN", CheckStatus.UNKNOWN, null, "元素数量、连跳及重复条件尚未全部表达。", ref);
            return;
        }
        checkCount("ELEMENT_COUNT", elements.size(), limits.elements(), null, checks, ref);
        checkCount("COMBINATION_COUNT", (int) elements.stream().filter(e -> typeOf(e) == ElementType.COMBINATION).count(),
                limits.combinations(), null, checks, ref);
        checkCount("SEQUENCE_COUNT", (int) elements.stream().filter(e -> typeOf(e) == ElementType.SEQUENCE).count(),
                limits.sequences(), null, checks, ref);
        Map<String, Integer> occurrences = new LinkedHashMap<>();
        for (int i = 0; i < elements.size(); i++) {
            Element element = elements.get(i);
            checkCount("JUMPS_PER_ELEMENT", safeJumps(element).size(), limits.jumpsPerElement(), idOf(element, i), checks, ref);
            for (String code : safeJumps(element)) occurrences.merge(normalizeJumpCode(code), 1, Integer::sum);
        }
        Map<String, Integer> maxima = new HashMap<>();
        Set<String> conflictingMaxima = new HashSet<>();
        if (limits.jumpOccurrences() != null) limits.jumpOccurrences().forEach((key, value) -> {
            String normalized = normalizeJumpCode(key);
            if (maxima.containsKey(normalized) && !Objects.equals(maxima.get(normalized), value)) {
                conflictingMaxima.add(normalized);
                add(checks, "REPETITION_RULE_CONFLICT", CheckStatus.UNKNOWN, null,
                        "动作 " + normalized + " 的别名对应相互冲突的重复上限。", ref);
            } else maxima.put(normalized, value);
        });
        conflictingMaxima.forEach(maxima::remove);
        for (Map.Entry<String, Integer> maximum : maxima.entrySet()) {
            if (maximum.getValue() == null || maximum.getValue() < 0) {
                add(checks, "REPETITION_RULE_UNKNOWN", CheckStatus.UNKNOWN,
                        null, "动作 " + maximum.getKey() + " 的重复条件无有效解释。", ref);
            } else {
                int actual = occurrences.getOrDefault(maximum.getKey(), 0);
                add(checks, "JUMP_REPETITION", actual <= maximum.getValue() ? CheckStatus.SATISFIED : CheckStatus.VIOLATED,
                        null, maximum.getKey() + " 出现 " + actual + " 次，已提供的上限为 " + maximum.getValue() + "。", ref);
            }
        }
        if (!limits.jumpOccurrencesComplete()) {
            add(checks, "REPETITION_COVERAGE_UNKNOWN", CheckStatus.UNKNOWN, null,
                    "只核对了已提供的动作重复条件，其他重复及组合关系仍待解释。", ref);
        }
        if (limits.requiredJumps() == null) {
            add(checks, "REQUIRED_JUMPS_UNKNOWN", CheckStatus.UNKNOWN, null, "必需动作条件尚未明确。", ref);
        } else {
            for (String required : limits.requiredJumps()) {
                String code = normalizeJumpCode(required);
                boolean present = occurrences.containsKey(code);
                add(checks, "REQUIRED_JUMP", present ? CheckStatus.SATISFIED : CheckStatus.VIOLATED, null,
                        present ? "包含明确要求的动作 " + code + "。" : "缺少明确要求的动作 " + code + "。", ref);
            }
        }
    }

    private void checkCount(String code, int count, CountLimit limit, String id, List<CheckResult> checks, String ref) {
        if (limit == null || (!limit.unrestricted() && (limit.maximum() == null || limit.maximum() < 0))
                || (limit.unrestricted() && limit.maximum() != null)) {
            add(checks, code, CheckStatus.UNKNOWN, id, "该数量条件尚未明确或存在矛盾。", ref);
        } else if (limit.unrestricted()) add(checks, code, CheckStatus.SATISFIED, id, "当前规则明确不限制此数量。", ref);
        else add(checks, code, count <= limit.maximum() ? CheckStatus.SATISFIED : CheckStatus.VIOLATED, id,
                "当前数量 " + count + "，已提供上限 " + limit.maximum() + "。", ref);
    }

    // Only the registry can hand us these immutable, canonicalized scales. JSON snapshots
    // always deserialize to ordinary maps, so custom rules still get full conflict checks.
    static final class VerifiedScale extends AbstractMap<String, BigDecimal> {
        private final Map<String, BigDecimal> values;

        VerifiedScale(Map<String, BigDecimal> values) {
            values.forEach((code, value) -> {
                if (blank(code) || !code.equals(normalizeJumpCode(code)) || value == null || value.signum() < 0) {
                    throw new IllegalArgumentException("Invalid official scale entry: " + code);
                }
            });
            this.values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
        }

        @Override public Set<Entry<String, BigDecimal>> entrySet() { return values.entrySet(); }
        @Override public BigDecimal get(Object key) { return values.get(key); }
        @Override public boolean containsKey(Object key) { return values.containsKey(key); }
    }

    private Map<String, BigDecimal> canonicalValues(RuleSet rules, List<CheckResult> checks) {
        if (rules != null && rules.baseValues() instanceof VerifiedScale) return rules.baseValues();
        Map<String, BigDecimal> result = new HashMap<>();
        if (rules == null || rules.baseValues() == null) return result;
        Set<String> conflicts = new HashSet<>();
        rules.baseValues().forEach((rawCode, value) -> {
            String code = normalizeJumpCode(rawCode);
            if (code.isBlank() || value == null || value.signum() < 0) {
                conflicts.add(code);
                add(checks, "BASE_VALUE_INVALID", CheckStatus.UNKNOWN, null, "规则中存在未明确的动作基础分。", rules.sourceReference());
            } else if (result.containsKey(code) && result.get(code).compareTo(value) != 0) {
                conflicts.add(code);
                add(checks, "BASE_VALUE_CONFLICT", CheckStatus.UNKNOWN, null,
                        "动作 " + code + " 的别名对应不同基础分，需修正规则。", rules.sourceReference());
            } else result.put(code, value);
        });
        conflicts.forEach(result::remove);
        return result;
    }

    private static Set<String> normalizeCodes(Set<String> codes) {
        Set<String> result = new HashSet<>();
        if (codes != null) codes.forEach(code -> result.add(normalizeJumpCode(code)));
        return result;
    }

    private static Set<String> normalizeKeys(Set<String> keys) {
        Set<String> result = new HashSet<>();
        if (keys != null) for (String key : keys) {
            if (key == null) continue;
            result.add(String.join("+", List.of(key.split("\\+", -1)).stream().map(ScoringService::normalizeJumpCode).toList()));
        }
        return result;
    }

    private static boolean containsSequenceKey(Set<String> selected, String key) {
        if (selected == null || selected.isEmpty()) return false;
        String marked = key + "+SEQ";
        return selected.contains(key) || selected.stream().anyMatch(candidate -> candidate.equalsIgnoreCase(marked));
    }

    private static Map<String, Integer> positions(List<Element> elements) {
        Map<String, Integer> result = new LinkedHashMap<>();
        for (int i = 0; i < elements.size(); i++) result.putIfAbsent(idOf(elements.get(i), i), i);
        return result;
    }

    private static boolean sameElement(Element left, Element right) {
        return left != null && right != null && Objects.equals(left.id(), right.id())
                && left.type() == right.type() && elementKey(left).equals(elementKey(right))
                && sameNumber(left.plannedStartSeconds(), right.plannedStartSeconds());
    }

    private static boolean sameNumber(BigDecimal left, BigDecimal right) {
        return left == null ? right == null : right != null && left.compareTo(right) == 0;
    }

    private static Integer oneBased(Integer value) { return value == null ? null : value + 1; }
    private static ElementType typeOf(Element element) { return element == null ? null : element.type(); }
    private static BigDecimal timeOf(Element element) { return element == null ? null : element.plannedStartSeconds(); }
    private static String idOf(Element element, int index) { return element == null || blank(element.id()) ? "position-" + (index + 1) : element.id(); }
    private static List<String> safeJumps(Element element) { return element == null ? List.of() : safe(element.jumps()); }
    private static <T> List<T> safe(List<T> values) { return values == null ? List.of() : values; }
    private static boolean blank(String value) { return value == null || value.isBlank(); }
    private static void add(List<CheckResult> checks, String code, CheckStatus status, String id, String message, String ref) {
        checks.add(new CheckResult(code, status, id, message, ref));
    }
}
