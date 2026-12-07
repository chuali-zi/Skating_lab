package com.skatingcoach.api;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.skatingcoach.scoring.RuleProfileRegistry;
import com.skatingcoach.scoring.RuleProfileRegistry.RuleProfile;
import com.skatingcoach.scoring.ScoringModels.ElementType;
import com.skatingcoach.scoring.ScoringModels.ZayakPolicy;
import com.skatingcoach.scoring.ScoringService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

@RestController
public class JumpCatalogController {
    private static final String[][] JUMP_TYPES = {
            {"T", "后外点冰"}, {"S", "后内结环"}, {"Lo", "后外结环"},
            {"F", "后内点冰"}, {"Lz", "勾手"}, {"A", "阿克塞尔"}
    };
    private static final int MAX_SUGGESTIONS = 40;

    private final RuleProfileRegistry ruleProfiles;

    @Autowired
    public JumpCatalogController(RuleProfileRegistry ruleProfiles) {
        this.ruleProfiles = ruleProfiles;
    }

    /** Standalone constructor for pure unit tests. */
    public JumpCatalogController() {
        this(new RuleProfileRegistry());
    }

    /** Returns the 24 standard solo jumps (1–4 revolutions, excluding connector-only 1Eu) with 2026/27 ISU SOV. */
    @GetMapping("/api/v1/catalog/jumps")
    public List<JumpOption> jumps() {
        Map<String, BigDecimal> sov = ruleProfiles.sov202627();
        List<JumpOption> result = new ArrayList<>(24);
        for (int rotations = 1; rotations <= 4; rotations++) {
            for (String[] type : JUMP_TYPES) {
                String code = rotations + type[0];
                BigDecimal bv = sov.getOrDefault(code, BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
                result.add(new JumpOption(code, type[1], rotations, bv));
            }
        }
        return List.copyOf(result);
    }

    @PostMapping("/api/v1/catalog/combinations/suggest")
    public CombinationSuggestResponse suggestCombinations(@RequestBody(required = false) CombinationSuggestRequest request) {
        RuleProfile profile = resolveProfile(request == null ? null : request.ruleProfileId());
        Map<String, BigDecimal> sov = profile.ruleSet().baseValues();
        ZayakPolicy zp = profile.ruleSet().zayak() != null ? profile.ruleSet().zayak() : ZayakPolicy.isu202627Fs();

        Set<String> singles = new LinkedHashSet<>();
        List<String> selected = request == null ? null : request.selectedSingles();
        if (selected == null || selected.isEmpty()) {
            // Browsing the catalog without a roster uses the default repertoire.
            singles.addAll(List.of("3Lz", "3F", "3Lo", "3S", "3T", "2A", "2Lz", "2F", "2Lo", "2S", "2T"));
        } else {
            for (String raw : selected) {
                String norm = ScoringService.normalizeJumpCode(raw);
                if (!norm.isBlank() && !ScoringService.isEuler(norm) && sov.containsKey(norm)) {
                    if (zp.quadAllowed() || ScoringService.revolutionsOf(norm) < 4) {
                        singles.add(norm);
                    }
                }
            }
        }

        String query = request == null || request.query() == null ? "" :
                request.query().strip().replace('＋', '+').toLowerCase(Locale.ROOT);

        Map<String, CombinationSuggestion> generated = new LinkedHashMap<>();

        List<String> sortedSingles = singles.stream()
                .sorted(Comparator.comparing((String c) -> sov.getOrDefault(c, BigDecimal.ZERO)).reversed()
                        .thenComparing(Comparator.naturalOrder()))
                .toList();

        List<String> secondJumpTLo = sortedSingles.stream()
                .filter(c -> {
                    String f = ScoringService.familyOf(c);
                    return ("T".equals(f) || "Lo".equals(f)) && ScoringService.revolutionsOf(c) <= 3;
                })
                .toList();

        List<String> thirdAfterEuler = sortedSingles.stream()
                .filter(c -> {
                    String f = ScoringService.familyOf(c);
                    int rev = ScoringService.revolutionsOf(c);
                    return ("S".equals(f) || "F".equals(f)) && rev >= 2 && rev <= 3;
                })
                .toList();

        List<String> axels = sortedSingles.stream()
                .filter(c -> ScoringService.isAxel(c) && ScoringService.revolutionsOf(c) >= 2 && ScoringService.revolutionsOf(c) <= 3)
                .toList();

        // 1. Standard 2-jump combinations (First + T/Lo)
        for (String first : sortedSingles) {
            int firstRev = ScoringService.revolutionsOf(first);
            if (zp.shortProgram() && firstRev < 2) continue;
            if (!zp.shortProgram() && firstRev < 2 && sortedSingles.stream().anyMatch(s -> ScoringService.revolutionsOf(s) >= 2)) {
                continue;
            }
            for (String second : secondJumpTLo) {
                int secondRev = ScoringService.revolutionsOf(second);
                // Keep biomechanically realistic combos: secondRev <= firstRev, or 2A+3T / 2A+3Lo, or SP 2+3
                int maxSecondRev = "2A".equals(first) ? 3 : firstRev;
                if (secondRev > maxSecondRev && !(zp.shortProgram() && firstRev == 2 && secondRev == 3)) continue;
                if (zp.shortProgram() && firstRev == 2 && secondRev == 2) continue; // SP requires at least a 2+3 or 3+2
                List<String> jumps = List.of(first, second);
                addSuggestion(generated, jumps, ElementType.COMBINATION, "二连跳", sov);
            }
        }

        // 2. Free Skating 3-jump combinations & Axel sequences
        if (!zp.shortProgram()) {
            // 2a. Euler 3-jump combinations: First + 1Eu + (S/F)
            if (zp.eulerMax() > 0) {
                for (String first : sortedSingles) {
                    int firstRev = ScoringService.revolutionsOf(first);
                    if (firstRev < 2) continue;
                    for (String third : thirdAfterEuler) {
                        int thirdRev = ScoringService.revolutionsOf(third);
                        int maxThirdRev = "2A".equals(first) ? 3 : firstRev;
                        if (thirdRev > maxThirdRev) continue;
                        List<String> jumps = List.of(first, "1Eu", third);
                        addSuggestion(generated, jumps, ElementType.COMBINATION, "三连跳", sov);
                    }
                }
            }

            // 2b. Double-tail 3-jump combinations: First + 2T/2Lo + 2Lo/2T
            List<String> doubleTails = secondJumpTLo.stream()
                    .filter(c -> ScoringService.revolutionsOf(c) == 2).toList();
            for (String first : sortedSingles) {
                if (ScoringService.revolutionsOf(first) < 2) continue;
                for (String second : doubleTails) {
                    for (String third : doubleTails) {
                        if ("2Lo".equals(second) && "2T".equals(third)) continue; // keep canonical 2T+2Lo / 2T+2T / 2Lo+2Lo
                        List<String> jumps = List.of(first, second, third);
                        addSuggestion(generated, jumps, ElementType.COMBINATION, "三连跳", sov);
                    }
                }
            }

            // 2c. Axel sequences: First + 2A (+ 2A / + 2T)
            if (!axels.isEmpty()) {
                for (String first : sortedSingles) {
                    int firstRev = ScoringService.revolutionsOf(first);
                    if (firstRev < 2) continue;
                    for (String axel : axels) {
                        if (ScoringService.revolutionsOf(axel) > Math.max(2, firstRev)) continue;
                        addSuggestion(generated, List.of(first, axel), ElementType.SEQUENCE, "连续跳", sov);
                        if ("2A".equals(axel) && firstRev >= 3) {
                            addSuggestion(generated, List.of(first, "2A", "2A"), ElementType.SEQUENCE, "连续跳", sov);
                            if (singles.contains("2T")) {
                                addSuggestion(generated, List.of(first, "2A", "2T"), ElementType.SEQUENCE, "连续跳", sov);
                            }
                        }
                    }
                }
            }
        }

        List<CombinationSuggestion> filtered = generated.values().stream()
                .filter(item -> query.isEmpty()
                        || item.key().toLowerCase(Locale.ROOT).contains(query)
                        || item.tag().toLowerCase(Locale.ROOT).contains(query)
                        || item.type().name().toLowerCase(Locale.ROOT).contains(query))
                .sorted(Comparator.comparing(CombinationSuggestion::baseValue).reversed()
                        .thenComparingInt(item -> "二连跳".equals(item.tag()) ? 0 : ("连续跳".equals(item.tag()) ? 1 : 2))
                        .thenComparing(CombinationSuggestion::key))
                .limit(MAX_SUGGESTIONS)
                .toList();

        return new CombinationSuggestResponse(filtered);
    }

    @PostMapping("/api/v1/catalog/combinations/validate")
    public CombinationValidateResponse validateCombination(@RequestBody CombinationValidateRequest request) {
        RuleProfile profile = resolveProfile(request == null ? null : request.ruleProfileId());
        Map<String, BigDecimal> sov = profile.ruleSet().baseValues();
        ZayakPolicy zp = profile.ruleSet().zayak() != null ? profile.ruleSet().zayak() : ZayakPolicy.isu202627Fs();

        String raw = request == null || request.input() == null ? "" : request.input().strip();
        if (raw.isBlank()) {
            return invalid("请输入连跳动作，例如 3Lz+3T 或 3F+1Eu+3S。");
        }

        String cleaned = raw.replace('＋', '+').replaceAll("\\s+", "");
        boolean explicitSeq = cleaned.toUpperCase(Locale.ROOT).endsWith("+SEQ")
                || cleaned.toUpperCase(Locale.ROOT).endsWith("SEQ");
        if (explicitSeq) {
            cleaned = cleaned.replaceAll("(?i)\\+?SEQ$", "");
        }

        List<String> jumps = new ArrayList<>();
        for (String part : cleaned.split("\\+")) {
            if (part.isBlank()) continue;
            jumps.add(ScoringService.normalizeJumpCode(part));
        }

        if (jumps.size() < 2) {
            return invalid("连跳至少需要包含 2 个动作，例如 3Lz+3T。");
        }

        for (String code : jumps) {
            if (!sov.containsKey(code)) {
                return invalid("无法识别的跳跃代码「" + code + "」，请检查拼写（如 3Lz、3Lo、2A、1Eu）。");
            }
            if (!zp.quadAllowed() && ScoringService.revolutionsOf(code) >= 4) {
                return invalid("当前规则（" + profile.shortLabel() + "）不允许四周跳 " + code + "。");
            }
        }

        boolean hasNonFirstAxel = ScoringService.isSequenceJumps(jumps);
        if (explicitSeq && !hasNonFirstAxel) {
            return invalid("连续跳（+SEQ）的第二跳或第三跳必须为 Axel 类跳跃（如 2A）。");
        }

        ElementType type = hasNonFirstAxel ? ElementType.SEQUENCE : ElementType.COMBINATION;
        if (type == ElementType.SEQUENCE && zp.shortProgram()) {
            return invalid("短节目不允许使用 Axel 连续跳（+SEQ），请使用标准二连跳。");
        }

        long eulerCount = jumps.stream().filter(ScoringService::isEuler).count();
        if (eulerCount > 0) {
            if (zp.shortProgram() || zp.eulerMax() == 0) {
                return invalid("短节目不允许使用 1Eu 连接跳（最多 2 跳连跳）。");
            }
            if (type == ElementType.SEQUENCE && zp.eulerSequenceExclusive()) {
                return invalid("2026/27 规则下 1Eu 不能与 Axel 连续跳组合在同一组中。");
            }
            if (eulerCount > 1) {
                return invalid("一组连跳中最多只能包含 1 个 1Eu 连接跳。");
            }
            if (ScoringService.isEuler(jumps.get(0)) || ScoringService.isEuler(jumps.get(jumps.size() - 1))) {
                return invalid("1Eu 只能作为中间连接跳，放在两个动作之间（例如 3F+1Eu+3S）。");
            }
        }

        int listedCount = (int) jumps.stream()
                .filter(j -> zp.eulerCountsAsListedJump() || !ScoringService.isEuler(j)).count();
        if (zp.shortProgram() && jumps.size() > 2) {
            return invalid("短节目连跳最多包含 2 个跳跃。");
        }
        if (!zp.shortProgram() && (listedCount > 3 || jumps.size() > 4)) {
            return invalid("自由滑单组连跳最多包含 3 个计数跳跃。");
        }

        // Biomechanical ISU edge-to-takeoff transition checks
        for (int i = 1; i < jumps.size(); i++) {
            String prev = jumps.get(i - 1);
            String curr = jumps.get(i);
            String currFam = ScoringService.familyOf(curr);

            if (ScoringService.isEuler(prev)) {
                if (!"S".equals(currFam) && !"F".equals(currFam)) {
                    return invalid("1Eu 落左后内刃，后接跳跃只能是 S 或 F（例如 " + jumps.get(0) + "+1Eu+3S）。");
                }
            } else if (type == ElementType.SEQUENCE && ScoringService.isAxel(curr)) {
                // Direct step from landing edge into forward outside Axel takeoff is legal in SEQUENCE
                continue;
            } else if (!"T".equals(currFam) && !"Lo".equals(currFam) && !ScoringService.isEuler(curr)) {
                return invalid(prev + " 落冰后不能直接接 " + curr
                        + "，直接连跳后接须为 T 或 Lo，或经 1Eu 连接（如 " + prev + "+1Eu+" + curr + "）。");
            }
        }

        BigDecimal bv = BigDecimal.ZERO;
        for (String code : jumps) {
            bv = bv.add(sov.getOrDefault(code, BigDecimal.ZERO));
        }
        bv = bv.setScale(2, RoundingMode.HALF_UP);
        String key = String.join("+", jumps);
        String label = type == ElementType.SEQUENCE ? "合法连续跳"
                : (jumps.size() == 2 ? "合法二连跳" : "合法三连跳");
        String message = label + " · BV " + bv.toPlainString();

        return new CombinationValidateResponse(true, key, type, List.copyOf(jumps), bv, message);
    }

    private void addSuggestion(Map<String, CombinationSuggestion> out, List<String> jumps,
                               ElementType type, String tag, Map<String, BigDecimal> sov) {
        String key = String.join("+", jumps);
        if (out.containsKey(key)) return;
        BigDecimal bv = BigDecimal.ZERO;
        for (String code : jumps) {
            BigDecimal v = sov.get(code);
            if (v == null) return;
            bv = bv.add(v);
        }
        bv = bv.setScale(2, RoundingMode.HALF_UP);
        out.put(key, new CombinationSuggestion(key, type, List.copyOf(jumps), bv, tag));
    }

    private RuleProfile resolveProfile(String ruleProfileId) {
        return ruleProfiles.find(ruleProfileId).orElseGet(ruleProfiles::defaultProfile);
    }

    private static CombinationValidateResponse invalid(String message) {
        return new CombinationValidateResponse(false, "", null, List.of(), null, message);
    }

    public record JumpOption(String code, String label, int revolutions, BigDecimal baseValue) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CombinationSuggestRequest(List<String> selectedSingles, String ruleProfileId, String query) { }

    public record CombinationSuggestion(String key, ElementType type, List<String> jumps, BigDecimal baseValue, String tag) { }

    public record CombinationSuggestResponse(List<CombinationSuggestion> items) { }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CombinationValidateRequest(String input, String ruleProfileId) { }

    public record CombinationValidateResponse(
            boolean valid,
            String normalizedKey,
            ElementType type,
            List<String> jumps,
            BigDecimal baseValue,
            String message
    ) { }
}
