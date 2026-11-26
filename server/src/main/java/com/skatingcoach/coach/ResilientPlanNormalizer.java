package com.skatingcoach.coach;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.skatingcoach.knowledge.Evidence;
import com.skatingcoach.scoring.ScoringModels;
import com.skatingcoach.scoring.ScoringModels.Element;
import com.skatingcoach.scoring.ScoringModels.ElementType;
import com.skatingcoach.scoring.ScoringModels.Evaluation;
import com.skatingcoach.scoring.ScoringModels.RuleSet;
import com.skatingcoach.scoring.ScoringModels.SelectionPolicy;
import com.skatingcoach.scoring.ScoringService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Pragmatic, fault-tolerant normalizer for agentic coaching outputs.
 * Never publishes fabricated citations or unverified scores, while healing minor
 * formatting/schema/prefix/ID quirks instead of discarding valid coaching work.
 */
@Component
public class ResilientPlanNormalizer {
    private static final Pattern THINK_BLOCK = Pattern.compile("(?is)<think>.*?</think>");
    private static final Pattern NUMBER_PREFIX = Pattern.compile("(-?\\d+(?:\\.\\d+)?)");

    private final ObjectMapper mapper;
    private final ScoringService scoring = new ScoringService();

    public record TestedCandidate(String title, List<Element> elements, String rationale, Evaluation evaluation) {}

    public record NormalizationOutcome(ObjectNode result, List<String> healedIssues, boolean needsAgentRefinement, String refinementHint) {}

    public ResilientPlanNormalizer(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public NormalizationOutcome normalize(
            String rawOutput,
            Map<String, Evidence> aliasToEvidence,
            List<Evidence> defaultGroundedEvidence,
            RuleSet trustedRules,
            List<Element> completedPrefix,
            UUID sourcePlanId,
            SelectionPolicy selection,
            String requiredVideoEvidenceId,
            List<TestedCandidate> testedFallbacks) {

        List<String> healed = new ArrayList<>();
        JsonNode parsed = extractJsonObject(rawOutput, healed);

        if (parsed == null) {
            if (testedFallbacks != null && !testedFallbacks.isEmpty() && rawOutput != null && !rawOutput.isBlank()) {
                healed.add("RESCUED_FROM_TOOL_EVALUATIONS");
                return buildFromTestedFallbacks(cleanProse(rawOutput), testedFallbacks, aliasToEvidence,
                        defaultGroundedEvidence, trustedRules, completedPrefix, sourcePlanId, selection,
                        requiredVideoEvidenceId, healed);
            }
            return new NormalizationOutcome(null, healed, true,
                    "请输出最终编排 JSON 对象，包含 explanation（字符串）和 candidates（候选方案数组）。");
        }

        String explanation = firstText(parsed, "explanation", "summary", "analysis", "coachAdvice", "message");
        if (explanation.isBlank()) {
            explanation = "已结合你的个人能力、体能特点与赛事规则整理量身定制的跳跃编排方案。";
            healed.add("DEFAULT_EXPLANATION");
        }

        JsonNode rawCandidates = firstArray(parsed, "candidates", "plans", "options", "recommendations");
        if (rawCandidates == null) {
            if (parsed.path("elements").isArray() || parsed.path("body").path("elements").isArray()) {
                ArrayNode single = mapper.createArrayNode();
                single.add(parsed);
                rawCandidates = single;
                healed.add("WRAPPED_SINGLE_CANDIDATE");
            }
        }

        ObjectNode root = mapper.createObjectNode();
        root.put("explanation", explanation);
        ArrayNode validCandidates = root.putArray("candidates");
        List<String> candidateProblems = new ArrayList<>();

        if (rawCandidates != null && rawCandidates.isArray()) {
            int idx = 0;
            for (JsonNode cand : rawCandidates) {
                idx++;
                var built = normalizeSingleCandidate(cand, idx, aliasToEvidence, defaultGroundedEvidence,
                        trustedRules, completedPrefix, sourcePlanId, selection, requiredVideoEvidenceId, healed);
                if (built.candidateNode != null) {
                    validCandidates.add(built.candidateNode);
                } else if (built.problem != null) {
                    candidateProblems.add("候选" + idx + ": " + built.problem);
                }
            }
        }

        if (validCandidates.isEmpty() && testedFallbacks != null && !testedFallbacks.isEmpty()) {
            healed.add("RESCUED_CANDIDATES_FROM_SANDBOX");
            return buildFromTestedFallbacks(explanation, testedFallbacks, aliasToEvidence, defaultGroundedEvidence,
                    trustedRules, completedPrefix, sourcePlanId, selection, requiredVideoEvidenceId, healed);
        }

        boolean explicitlyEmptyAllowed = rawCandidates != null && rawCandidates.isArray() && rawCandidates.isEmpty() && candidateProblems.isEmpty();
        if (validCandidates.isEmpty() && !explicitlyEmptyAllowed) {
            String hint = candidateProblems.isEmpty()
                    ? "candidates 不能为空，请按选手可选动作白名单给出至少 1-2 套可执行候选方案。"
                    : "候选方案存在待修正项（" + String.join("；", candidateProblems) + "）。请先调用 evaluate_candidate_plan 核验后再输出最终 JSON。";
            return new NormalizationOutcome(null, healed, true, hint);
        }

        ArrayNode unknowns = root.putArray("unknowns");
        JsonNode rawUnknowns = parsed.path("unknowns");
        if (rawUnknowns.isArray()) {
            for (JsonNode u : rawUnknowns) {
                if (u.isTextual() && !u.asText().isBlank()) unknowns.add(u.asText().strip());
            }
        }
        if (trustedRules == null) {
            unknowns.add("尚未绑定完整可执行赛事规则快照，当前未给出正式确定总 BV。");
        }
        return new NormalizationOutcome(root, healed, false, null);
    }

    private record CandidateBuildResult(ObjectNode candidateNode, String problem) {}

    private CandidateBuildResult normalizeSingleCandidate(
            JsonNode cand,
            int index,
            Map<String, Evidence> aliasToEvidence,
            List<Evidence> defaultGroundedEvidence,
            RuleSet trustedRules,
            List<Element> completedPrefix,
            UUID sourcePlanId,
            SelectionPolicy selection,
            String requiredVideoEvidenceId,
            List<String> healed) {

        if (cand == null || !cand.isObject()) {
            return new CandidateBuildResult(null, "候选结构不是对象");
        }
        String title = firstText(cand, "title", "name", "label");
        if (title.isBlank()) {
            title = index == 1 ? "定制方案 A · 稳健兑现" : "定制方案 B · 进取冲分";
            healed.add("DEFAULT_CANDIDATE_TITLE");
        }
        String rationale = firstText(cand, "rationale", "reason", "why", "tradeoff", "description");
        JsonNode bodyNode = cand.path("body").isObject() ? cand.path("body") : cand;
        String notes = firstText(bodyNode, "notes", "note", "tips");
        JsonNode rawElements = bodyNode.path("elements").isArray() ? bodyNode.path("elements") : cand.path("elements");
        if (rawElements == null || !rawElements.isArray()) {
            return new CandidateBuildResult(null, "缺少 elements 跳跃数组");
        }

        List<Element> parsedElements = parseElementsForgivingly(rawElements, selection, healed);
        List<Element> fullElements = enforceRecoveryPrefix(completedPrefix, parsedElements, healed);
        if (completedPrefix != null && sourcePlanId == null) {
            return new CandidateBuildResult(null, "失误预案缺少关联原主方案");
        }

        Evaluation evaluation = evaluateCandidate(completedPrefix, fullElements, trustedRules, selection);
        if (evaluation.hasViolations()) {
            List<Element> healedSelection = tryHealSelectionViolations(completedPrefix, fullElements, selection, healed);
            if (healedSelection != null) {
                Evaluation retryEval = evaluateCandidate(completedPrefix, healedSelection, trustedRules, selection);
                if (!retryEval.hasViolations()) {
                    fullElements = healedSelection;
                    evaluation = retryEval;
                    if (!notes.contains("已自动对齐")) {
                        notes = (notes.isBlank() ? "" : notes + " ") + "（部分超出勾选范围的跳跃已自动对齐至当前可用动作清单）";
                    }
                }
            }
        }

        if (evaluation.hasViolations()) {
            String codes = evaluation.checks().stream()
                    .filter(c -> c.status() == ScoringModels.CheckStatus.VIOLATED)
                    .map(c -> c.code() + "(" + c.message() + ")")
                    .distinct()
                    .reduce((a, b) -> a + ", " + b)
                    .orElse("SCORING_VIOLATION");
            return new CandidateBuildResult(null, codes);
        }

        List<String> cleanEvidenceIds = resolveEvidenceIds(cand, aliasToEvidence, defaultGroundedEvidence, requiredVideoEvidenceId, healed);

        ObjectNode clean = mapper.createObjectNode();
        clean.put("title", title);
        clean.put("kind", completedPrefix == null ? "MAIN" : "RECOVERY");
        clean.put("rationale", rationale);
        ArrayNode evArray = clean.putArray("evidenceIds");
        cleanEvidenceIds.forEach(evArray::add);

        ObjectNode cleanBody = clean.putObject("body");
        cleanBody.set("elements", mapper.valueToTree(fullElements));
        cleanBody.put("notes", notes);
        cleanBody.set("ruleSet", mapper.valueToTree(trustedRules));
        cleanBody.set("selection", mapper.valueToTree(selection));
        if (completedPrefix != null) {
            cleanBody.set("completedPrefix", mapper.valueToTree(completedPrefix));
            if (sourcePlanId != null) cleanBody.put("sourcePlanId", sourcePlanId.toString());
        }
        clean.set("evaluation", mapper.valueToTree(evaluation));
        return new CandidateBuildResult(clean, null);
    }

    public List<Element> parseElementsForgivingly(JsonNode rawElements, SelectionPolicy selection, List<String> healed) {
        List<Element> result = new ArrayList<>();
        Set<String> usedIds = new LinkedHashSet<>();
        BigDecimal lastTime = null;
        int row = 0;
        for (JsonNode node : rawElements) {
            if (node == null || node.isNull()) continue;
            row++;
            List<String> jumps = extractJumps(node);
            if (jumps.isEmpty()) continue;

            String id = firstText(node, "id", "elementId");
            if (id.isBlank() || usedIds.contains(id)) {
                id = "e" + row;
                while (usedIds.contains(id)) id = "e" + row + "_" + usedIds.size();
                if (healed != null) healed.add("AUTO_ELEMENT_ID");
            }
            usedIds.add(id);

            ElementType type = resolveType(firstText(node, "type", "elementType", "kind"), jumps, selection, healed);
            BigDecimal time = parseSeconds(node);
            if (time != null && time.signum() < 0) {
                time = BigDecimal.ZERO;
                if (healed != null) healed.add("CLAMPED_NEGATIVE_TIME");
            }
            if (time != null && lastTime != null && time.compareTo(lastTime) < 0) {
                time = lastTime.add(new BigDecimal("5"));
                if (healed != null) healed.add("MONOTONIC_TIME_ADJUSTED");
            }
            if (time != null) lastTime = time;
            result.add(new Element(id, type, List.copyOf(jumps), time));
        }
        return result;
    }

    public List<Element> enforceRecoveryPrefix(List<Element> completedPrefix, List<Element> proposed, List<String> healed) {
        if (completedPrefix == null || completedPrefix.isEmpty()) {
            return proposed;
        }
        Set<String> prefixIds = new LinkedHashSet<>();
        BigDecimal maxPrefixTime = null;
        for (Element p : completedPrefix) {
            if (p.id() != null) prefixIds.add(p.id());
            if (p.plannedStartSeconds() != null && (maxPrefixTime == null || p.plannedStartSeconds().compareTo(maxPrefixTime) > 0)) {
                maxPrefixTime = p.plannedStartSeconds();
            }
        }

        int stripCount = 0;
        if (proposed.size() >= completedPrefix.size()) {
            boolean looksLikePrefixIncluded = true;
            for (int i = 0; i < completedPrefix.size(); i++) {
                Element p = completedPrefix.get(i);
                Element c = proposed.get(i);
                boolean sameId = p.id() != null && p.id().equals(c.id());
                boolean sameJumps = ScoringService.elementKey(p).equalsIgnoreCase(ScoringService.elementKey(c));
                if (!sameId && !sameJumps) {
                    looksLikePrefixIncluded = false;
                    break;
                }
            }
            if (looksLikePrefixIncluded) {
                stripCount = completedPrefix.size();
            }
        }
        if (stripCount == 0 && !proposed.isEmpty() && prefixIds.contains(proposed.get(0).id())) {
            while (stripCount < proposed.size() && prefixIds.contains(proposed.get(stripCount).id())) {
                stripCount++;
            }
        }

        List<Element> combined = new ArrayList<>(completedPrefix);
        Set<String> usedIds = new LinkedHashSet<>(prefixIds);
        BigDecimal prevTime = maxPrefixTime;
        for (int i = stripCount; i < proposed.size(); i++) {
            Element suffix = proposed.get(i);
            String id = suffix.id();
            if (id == null || id.isBlank() || usedIds.contains(id)) {
                id = "rec_" + (combined.size() + 1);
                while (usedIds.contains(id)) id = id + "_x";
                if (healed != null) healed.add("RECOVERY_SUFFIX_ID_DEDUP");
            }
            usedIds.add(id);
            BigDecimal t = suffix.plannedStartSeconds();
            if (t != null && prevTime != null && t.compareTo(prevTime) < 0) {
                t = prevTime.add(new BigDecimal("10"));
                if (healed != null) healed.add("RECOVERY_SUFFIX_TIME_SHIFT");
            }
            if (t != null) prevTime = t;
            combined.add(new Element(id, suffix.type(), suffix.jumps(), t));
        }
        return List.copyOf(combined);
    }

    private Evaluation evaluateCandidate(List<Element> completedPrefix, List<Element> elements,
                                         RuleSet rules, SelectionPolicy selection) {
        if (completedPrefix != null) {
            return scoring.evaluateRecovery(new ScoringModels.RecoveryRequest(completedPrefix, elements, rules, selection)).evaluation();
        }
        return scoring.evaluate(new ScoringModels.EvaluationRequest(elements, rules, selection));
    }

    private List<Element> tryHealSelectionViolations(List<Element> completedPrefix, List<Element> elements,
                                                     SelectionPolicy selection, List<String> healed) {
        if (selection == null) return null;
        int start = completedPrefix == null ? 0 : completedPrefix.size();
        Set<String> allowedSingles = normalizeSet(selection.selectedSingles());
        Set<String> allowedCombos = normalizeSet(selection.selectedCombinations());
        Set<String> allowedSeqs = normalizeSet(selection.selectedSequences());
        Set<String> excluded = normalizeSet(selection.globallyExcludedJumps());

        List<Element> adjusted = new ArrayList<>(elements.subList(0, start));
        boolean changed = false;

        for (int i = start; i < elements.size(); i++) {
            Element el = elements.get(i);
            String key = ScoringService.elementKey(el);
            boolean hasExcluded = el.jumps().stream().map(ScoringService::normalizeJumpCode).anyMatch(excluded::contains);

            if (!hasExcluded) {
                if (el.type() == ElementType.SINGLE && (selection.selectedSingles() == null || allowedSingles.contains(key))) {
                    adjusted.add(el);
                    continue;
                }
                if (el.type() == ElementType.COMBINATION && (selection.selectedCombinations() == null || allowedCombos.contains(key))) {
                    adjusted.add(el);
                    continue;
                }
                if (el.type() == ElementType.SEQUENCE && (selection.selectedSequences() == null || allowedSeqs.contains(key))) {
                    adjusted.add(el);
                    continue;
                }
                if (el.jumps().size() >= 2 && allowedSeqs.contains(key)) {
                    adjusted.add(new Element(el.id(), ElementType.SEQUENCE, el.jumps(), el.plannedStartSeconds()));
                    changed = true;
                    continue;
                }
                if (el.jumps().size() >= 2 && allowedCombos.contains(key)) {
                    adjusted.add(new Element(el.id(), ElementType.COMBINATION, el.jumps(), el.plannedStartSeconds()));
                    changed = true;
                    continue;
                }
            }

            // Try matching an allowed combination starting with the same first jump
            String firstJump = ScoringService.normalizeJumpCode(el.jumps().get(0));
            if (el.jumps().size() >= 2 && !excluded.contains(firstJump)) {
                Optional<String> replacementCombo = allowedCombos.stream()
                        .filter(c -> c.startsWith(firstJump + "+") && splitCombo(c).stream().noneMatch(excluded::contains))
                        .findFirst();
                if (replacementCombo.isPresent()) {
                    adjusted.add(new Element(el.id(), ElementType.COMBINATION, splitCombo(replacementCombo.get()), el.plannedStartSeconds()));
                    changed = true;
                    continue;
                }
                if (allowedSingles.contains(firstJump)) {
                    adjusted.add(new Element(el.id(), ElementType.SINGLE, List.of(firstJump), el.plannedStartSeconds()));
                    changed = true;
                    continue;
                }
            }
            return null;
        }
        if (changed && healed != null) healed.add("ALIGNED_TO_SELECTED_WHITELIST");
        return changed ? adjusted : null;
    }

    private List<String> resolveEvidenceIds(JsonNode cand, Map<String, Evidence> aliasToEvidence,
                                            List<Evidence> defaultGroundedEvidence, String requiredVideoEvidenceId,
                                            List<String> healed) {
        LinkedHashSet<String> resolved = new LinkedHashSet<>();
        JsonNode rawIds = firstArray(cand, "evidenceIds", "citations", "sources", "references");
        if (rawIds != null) {
            for (JsonNode node : rawIds) {
                String token = node.isTextual() ? node.asText().strip() : node.path("id").asText("").strip();
                if (token.isEmpty()) continue;
                Evidence match = aliasToEvidence.get(token);
                if (match == null) match = aliasToEvidence.get(token.toLowerCase(Locale.ROOT));
                if (match != null) {
                    resolved.add(match.id().toString());
                } else if (healed != null) {
                    healed.add("STRIPPED_UNVERIFIED_CITATION");
                }
            }
        }
        if (requiredVideoEvidenceId != null && aliasToEvidence.containsKey(requiredVideoEvidenceId)) {
            resolved.add(aliasToEvidence.get(requiredVideoEvidenceId).id().toString());
        }
        // Attach consulted session/personal/library evidence if LLM omitted explicit UUID strings
        if (defaultGroundedEvidence != null) {
            for (Evidence ev : defaultGroundedEvidence) {
                if (resolved.size() >= 6) break;
                if (ev.sourceKind() != null && (ev.sourceKind().startsWith("personal_")
                        || "private_rule".equals(ev.sourceKind())
                        || "user_document".equals(ev.sourceKind())
                        || resolved.isEmpty())) {
                    resolved.add(ev.id().toString());
                }
            }
        }
        return List.copyOf(resolved);
    }

    private NormalizationOutcome buildFromTestedFallbacks(
            String explanation,
            List<TestedCandidate> testedFallbacks,
            Map<String, Evidence> aliasToEvidence,
            List<Evidence> defaultGroundedEvidence,
            RuleSet trustedRules,
            List<Element> completedPrefix,
            UUID sourcePlanId,
            SelectionPolicy selection,
            String requiredVideoEvidenceId,
            List<String> healed) {

        ObjectNode root = mapper.createObjectNode();
        root.put("explanation", explanation == null || explanation.isBlank()
                ? "已通过编排试算与体能评估生成量身定制方案。" : explanation);
        ArrayNode candidates = root.putArray("candidates");
        int count = 0;
        for (int i = testedFallbacks.size() - 1; i >= 0 && count < 2; i--) {
            TestedCandidate tc = testedFallbacks.get(i);
            ObjectNode mock = mapper.createObjectNode();
            mock.put("title", tc.title() == null || tc.title().isBlank() ? "试算优选方案 " + (count + 1) : tc.title());
            mock.put("rationale", tc.rationale() == null ? "经服务端规则与分值沙箱核验通过。" : tc.rationale());
            ObjectNode body = mock.putObject("body");
            body.set("elements", mapper.valueToTree(tc.elements()));
            var built = normalizeSingleCandidate(mock, count + 1, aliasToEvidence, defaultGroundedEvidence,
                    trustedRules, completedPrefix, sourcePlanId, selection, requiredVideoEvidenceId, healed);
            if (built.candidateNode != null) {
                candidates.add(built.candidateNode);
                count++;
            }
        }
        if (candidates.isEmpty()) {
            return new NormalizationOutcome(null, healed, true, "尚无通过规则校验的候选方案，请修正动作范围后输出 JSON。");
        }
        ArrayNode unknowns = root.putArray("unknowns");
        if (trustedRules == null) {
            unknowns.add("尚未绑定完整可执行赛事规则快照，当前未给出正式确定总 BV。");
        }
        return new NormalizationOutcome(root, healed, false, null);
    }

    public JsonNode extractJsonObject(String raw, List<String> healed) {
        if (raw == null || raw.isBlank()) return null;
        String cleaned = THINK_BLOCK.matcher(raw).replaceAll("").strip();
        try {
            JsonNode direct = mapper.readTree(cleaned);
            if (direct != null && direct.isObject()) return direct;
        } catch (Exception ignored) {}

        int fence = cleaned.indexOf("```");
        if (fence >= 0) {
            int newline = cleaned.indexOf('\n', fence);
            int endFence = cleaned.lastIndexOf("```");
            if (newline > fence && endFence > newline) {
                String fenced = cleaned.substring(newline + 1, endFence).strip();
                try {
                    JsonNode node = mapper.readTree(fenced);
                    if (node != null && node.isObject()) {
                        if (healed != null) healed.add("EXTRACTED_FENCED_JSON");
                        return node;
                    }
                } catch (Exception ignored) {}
            }
        }

        int firstBrace = cleaned.indexOf('{');
        int lastBrace = cleaned.lastIndexOf('}');
        if (firstBrace >= 0 && lastBrace > firstBrace) {
            String slice = cleaned.substring(firstBrace, lastBrace + 1);
            try {
                JsonNode node = mapper.readTree(slice);
                if (node != null && node.isObject()) {
                    if (healed != null) healed.add("EXTRACTED_EMBEDDED_JSON");
                    return node;
                }
            } catch (Exception ignored) {}
        }
        return null;
    }

    private ElementType resolveType(String rawType, List<String> jumps, SelectionPolicy selection, List<String> healed) {
        if (jumps.size() == 1) {
            return ElementType.SINGLE;
        }
        String upper = rawType == null ? "" : rawType.strip().toUpperCase(Locale.ROOT);
        if ("SEQUENCE".equals(upper) || "SEQ".equals(upper)) return ElementType.SEQUENCE;
        if ("COMBINATION".equals(upper) || "COMBO".equals(upper)) return ElementType.COMBINATION;
        String key = String.join("+", jumps);
        if (selection != null && selection.selectedSequences() != null
                && normalizeSet(selection.selectedSequences()).contains(key)) {
            if (healed != null) healed.add("INFERRED_SEQUENCE_TYPE");
            return ElementType.SEQUENCE;
        }
        if (healed != null && !"COMBINATION".equals(upper)) healed.add("INFERRED_COMBINATION_TYPE");
        return ElementType.COMBINATION;
    }

    private List<String> extractJumps(JsonNode elementNode) {
        List<String> out = new ArrayList<>();
        JsonNode arr = elementNode.path("jumps");
        if (arr.isArray()) {
            for (JsonNode item : arr) {
                if (item.isTextual()) splitAndNormalizeJumpToken(item.asText(), out);
            }
        } else if (arr.isTextual()) {
            splitAndNormalizeJumpToken(arr.asText(), out);
        } else {
            String fallback = firstText(elementNode, "code", "jump", "elementKey", "action");
            if (!fallback.isBlank()) splitAndNormalizeJumpToken(fallback, out);
        }
        return out;
    }

    private void splitAndNormalizeJumpToken(String raw, List<String> out) {
        if (raw == null || raw.isBlank()) return;
        String cleaned = raw.replace('＋', '+').replace("SEQ", "").strip();
        for (String part : cleaned.split("\\+")) {
            String code = ScoringService.normalizeJumpCode(part.strip());
            if (!code.isBlank()) out.add(code);
        }
    }

    private BigDecimal parseSeconds(JsonNode node) {
        for (String key : List.of("plannedStartSeconds", "startSeconds", "timeSeconds", "time", "seconds")) {
            JsonNode v = node.path(key);
            if (v.isNumber()) return v.decimalValue();
            if (v.isTextual() && !v.asText().isBlank()) {
                String s = v.asText().strip();
                if (s.contains(":")) {
                    String[] parts = s.split(":");
                    if (parts.length == 2) {
                        try {
                            return new BigDecimal(parts[0].strip()).multiply(new BigDecimal("60"))
                                    .add(new BigDecimal(parts[1].replaceAll("[^0-9.]", "")));
                        } catch (NumberFormatException ignored) {}
                    }
                }
                Matcher m = NUMBER_PREFIX.matcher(s);
                if (m.find()) {
                    try { return new BigDecimal(m.group(1)); } catch (NumberFormatException ignored) {}
                }
            }
        }
        return null;
    }

    private static Set<String> normalizeSet(Set<String> items) {
        if (items == null) return Set.of();
        Set<String> out = new LinkedHashSet<>();
        for (String item : items) {
            if (item == null || item.isBlank()) continue;
            out.add(String.join("+", splitCombo(item)));
        }
        return out;
    }

    private static List<String> splitCombo(String raw) {
        List<String> out = new ArrayList<>();
        for (String p : raw.split("\\+")) {
            String c = ScoringService.normalizeJumpCode(p.strip());
            if (!c.isBlank()) out.add(c);
        }
        return out;
    }

    private static String firstText(JsonNode node, String... fields) {
        if (node == null) return "";
        for (String f : fields) {
            JsonNode v = node.path(f);
            if (v.isTextual() && !v.asText().isBlank()) return v.asText().strip();
        }
        return "";
    }

    private static JsonNode firstArray(JsonNode node, String... fields) {
        if (node == null) return null;
        for (String f : fields) {
            JsonNode v = node.path(f);
            if (v.isArray()) return v;
        }
        return null;
    }

    private static String cleanProse(String raw) {
        return THINK_BLOCK.matcher(Objects.toString(raw, "")).replaceAll("").replace("```json", "").replace("```", "").strip();
    }
}
