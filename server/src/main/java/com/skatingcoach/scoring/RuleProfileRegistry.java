package com.skatingcoach.scoring;

import static com.skatingcoach.scoring.ScoringModels.*;

import com.skatingcoach.knowledge.CoachingLibraryService.CorpusData;
import com.skatingcoach.knowledge.ExpertCorpus;
import com.skatingcoach.api.ApiException;
import org.springframework.http.HttpStatus;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Unified, deterministic registry of authoritative ISU rule profiles.
 * Eliminates the split between ExpertCorpus.referenceRules() and CompetitionEncyclopediaService,
 * ensuring every profile carries complete SOV, second-half 1.1x bonus, sequence multiplier, and Zayak rules.
 */
@Service
public class RuleProfileRegistry {
    public static final String DEFAULT_PROFILE_ID = "isu-2026-27-senior-women-fs";
    private static final BigDecimal BONUS_MULTIPLIER = new BigDecimal("1.1");
    private static final Set<ElementType> ALL_JUMP_TYPES = Set.of(ElementType.SINGLE, ElementType.COMBINATION, ElementType.SEQUENCE);
    private static final Set<ElementType> SP_JUMP_TYPES = Set.of(ElementType.SINGLE, ElementType.COMBINATION);

    public record RuleProfile(
            String id,
            String season,
            String level,
            String discipline,
            String segment,
            String segmentLabel,
            String displayName,
            String shortLabel,
            String summary,
            int maxElements,
            int maxGroups,
            int bonusLastElements,
            BigDecimal bonusMultiplier,
            RuleSet ruleSet
    ) { }

    public record RuleProfilesResponse(
            String defaultProfileId,
            List<RuleProfile> items
    ) { }

    public record ResolvedRule(
            RuleProfile profile,
            RuleSet ruleSet,
            String scoreMode
    ) { }

    private final Map<String, BigDecimal> sov202627;
    private final Map<String, BigDecimal> calls202627;
    private final Map<String, BigDecimal> sov202526;
    private final Map<String, BigDecimal> calls202526;
    private final List<RuleProfile> profiles;
    private final Map<String, RuleProfile> byId = new LinkedHashMap<>();
    private final Map<String, RuleProfile> byAlias = new HashMap<>();
    private final Map<String, Map<String, RuleProfile>> historical = new HashMap<>();

    @Autowired
    public RuleProfileRegistry(ExpertCorpus expert) {
        this(expert == null ? Standalone.CORPUS : expert, expert != null ? expert.revision() : "isu-2026-27");
    }

    /** Standalone constructor for pure unit tests without loading full Spring context. */
    public RuleProfileRegistry() {
        this(Standalone.CORPUS, "isu-2026-27");
    }

    private static final class Standalone {
        static final ExpertCorpus CORPUS = load();
        private static ExpertCorpus load() {
            try {
                return new ExpertCorpus(new com.fasterxml.jackson.databind.ObjectMapper());
            } catch (java.io.IOException e) {
                throw new IllegalStateException("Could not load the verified ISU scale", e);
            }
        }
    }

    private RuleProfileRegistry(ExpertCorpus expert, String version202627) {
        Map<String, BigDecimal> bv2627 = new LinkedHashMap<>(defaultCleanSov202627());
        bv2627.putAll(CorpusData.verifiedJumpBaseValues(expert));
        bv2627.put("1Eu", new BigDecimal("0.00"));
        this.sov202627 = Collections.unmodifiableMap(bv2627);
        // Keep execution calls out of the planning repertoire. The 160 singles entries
        // (1 to 4 rotations, excluding Euler) agree across SOV 2707 and 2786.
        // SeasonRepeatTest independently pins the 2707 table, including both Euler rows.
        Map<String, BigDecimal> calls = new LinkedHashMap<>(bv2627);
        expert.verifiedBaseValues().forEach((raw, value) -> {
            String code = ScoringService.normalizeJumpCode(raw);
            int rotations = ScoringService.revolutionsOf(code);
            if (rotations >= 1 && rotations <= 4 && !ScoringService.isEuler(code)) calls.put(code, value);
        });
        // "A" is the technical panel's Axel attempt with no value (e.g. 3A+A+SEQ).
        calls.put("A", BigDecimal.ZERO);
        this.calls202627 = new ScoringService.VerifiedScale(calls);

        Map<String, BigDecimal> bv2526 = new LinkedHashMap<>(this.sov202627);
        bv2526.put("1Eu", new BigDecimal("0.50"));
        this.sov202526 = Collections.unmodifiableMap(bv2526);
        calls.put("1Eu", bv2526.get("1Eu"));
        calls.put("1Eu<<", BigDecimal.ZERO);
        this.calls202526 = new ScoringService.VerifiedScale(calls);

        List<RuleProfile> built = new ArrayList<>();

        // --- 2026/27 ISU Season (8 profiles: Senior/Junior x Women/Men x FS/SP) ---
        built.add(fsProfile("isu-2026-27-senior-women-fs", "2026/27", "成年", "女单",
                6, 2, 3, 120, version202627, this.sov202627, ZayakPolicy.isu202627Fs(),
                List.of(
                        "2026/27 ISU 成年女子单人自由滑",
                        "2026/27 ISU 成人女子单人自由滑",
                        "国际滑联2026/27赛季 · 成年女单自由滑",
                        "2026/27成年女单自由滑",
                        "2026-27女单规则",
                        "新赛季女单六跳",
                        "六跳女单",
                        "26/27女单FS",
                        "ISU 2026-27 Senior Women FS",
                        "ISU 26/27 成年女单自由滑",
                        version202627
                )));
        built.add(fsProfile("isu-2026-27-senior-men-fs", "2026/27", "成年", "男单",
                6, 2, 3, 120, version202627, this.sov202627, ZayakPolicy.isu202627Fs(),
                List.of("2026/27 ISU 成年男子单人自由滑", "26/27男单FS", "ISU 2026-27 Senior Men FS")));
        built.add(fsProfile("isu-2026-27-junior-women-fs", "2026/27", "青年", "女单",
                6, 2, 3, 105, version202627, this.sov202627, ZayakPolicy.isu202627Fs(),
                List.of("2026/27 ISU 青年女子单人自由滑", "26/27青年女单FS")));
        built.add(fsProfile("isu-2026-27-junior-men-fs", "2026/27", "青年", "男单",
                6, 2, 3, 105, version202627, this.sov202627, ZayakPolicy.isu202627Fs(),
                List.of("2026/27 ISU 青年男子单人自由滑", "26/27青年男单FS")));

        built.add(spProfile("isu-2026-27-senior-women-sp", "2026/27", "成年", "女单",
                false, version202627, this.sov202627,
                List.of("2026/27 ISU 成年女子单人短节目", "26/27女单SP", "ISU 2026-27 Senior Women SP")));
        built.add(spProfile("isu-2026-27-senior-men-sp", "2026/27", "成年", "男单",
                true, version202627, this.sov202627,
                List.of("2026/27 ISU 成年男子单人短节目", "26/27男单SP", "ISU 2026-27 Senior Men SP")));
        built.add(spProfile("isu-2026-27-junior-women-sp", "2026/27", "青年", "女单",
                false, version202627, this.sov202627,
                List.of("2026/27 ISU 青年女子单人短节目", "26/27青年女单SP")));
        built.add(spProfile("isu-2026-27-junior-men-sp", "2026/27", "青年", "男单",
                false, version202627, this.sov202627,
                List.of("2026/27 ISU 青年男子单人短节目", "26/27青年男单SP")));

        // --- 2025/26 ISU Season (8 profiles: 7-jump FS + 3-jump SP) ---
        String version202526 = "isu-2025-26-comm-2708";
        built.add(fsProfile("isu-2025-26-senior-women-fs", "2025/26", "成年", "女单",
                7, 3, 3, 120, version202526, this.sov202526, ZayakPolicy.isu202526Fs(),
                List.of("2025/26 ISU 成年女子单人自由滑", "25/26女单FS", "七跳女单自由滑",
                        "冬季奥林匹克运动会 · 女单自由滑", "世界花样滑冰锦标赛 · 成年女单自由滑",
                        "世界花样滑冰大奖赛总决赛 · 成年女单自由滑", "中国杯世界花样滑冰大奖赛 · 成年女单自由滑")));
        built.add(fsProfile("isu-2025-26-senior-men-fs", "2025/26", "成年", "男单",
                7, 3, 3, 120, version202526, this.sov202526, ZayakPolicy.isu202526Fs(),
                List.of("2025/26 ISU 成年男子单人自由滑", "25/26男单FS",
                        "冬季奥林匹克运动会 · 男单自由滑", "世界花样滑冰锦标赛 · 成年男单自由滑")));
        built.add(fsProfile("isu-2025-26-junior-women-fs", "2025/26", "青年", "女单",
                7, 3, 3, 105, version202526, this.sov202526, ZayakPolicy.isu202526Fs(),
                List.of("2025/26 ISU 青年女子单人自由滑", "25/26青年女单FS",
                        "世界青年花样滑冰锦标赛 · 青年女单自由滑", "国际滑联青年花样滑冰大奖赛 · 青年女单自由滑")));
        built.add(fsProfile("isu-2025-26-junior-men-fs", "2025/26", "青年", "男单",
                7, 3, 3, 105, version202526, this.sov202526, ZayakPolicy.isu202526Fs(),
                List.of("2025/26 ISU 青年男子单人自由滑", "25/26青年男单FS",
                        "世界青年花样滑冰锦标赛 · 青年男单自由滑", "国际滑联青年花样滑冰大奖赛 · 青年男单自由滑")));

        built.add(spProfile("isu-2025-26-senior-women-sp", "2025/26", "成年", "女单",
                false, version202526, this.sov202526,
                List.of("2025/26 ISU 成年女子单人短节目", "25/26女单SP",
                        "冬季奥林匹克运动会 · 女单短节目", "世界花样滑冰锦标赛 · 成年女单短节目")));
        built.add(spProfile("isu-2025-26-senior-men-sp", "2025/26", "成年", "男单",
                true, version202526, this.sov202526,
                List.of("2025/26 ISU 成年男子单人短节目", "25/26男单SP",
                        "冬季奥林匹克运动会 · 男单短节目", "世界花样滑冰锦标赛 · 成年男单短节目")));
        built.add(spProfile("isu-2025-26-junior-women-sp", "2025/26", "青年", "女单",
                false, version202526, this.sov202526,
                List.of("2025/26 ISU 青年女子单人短节目", "25/26青年女单SP",
                        "世界青年花样滑冰锦标赛 · 青年女单短节目")));
        built.add(spProfile("isu-2025-26-junior-men-sp", "2025/26", "青年", "男单",
                false, version202526, this.sov202526,
                List.of("2025/26 ISU 青年男子单人短节目", "25/26青年男单SP",
                        "世界青年花样滑冰锦标赛 · 青年男单短节目")));

        this.profiles = List.copyOf(built);
    }

    private RuleProfile fsProfile(String id, String season, String level, String discipline,
                                  int maxElements, int maxGroups, int bonusLastElements, int halfSeconds,
                                  String version, Map<String, BigDecimal> sov, ZayakPolicy zayak,
                                  List<String> aliases) {
        String shortSeason = season.substring(2); // "26/27"
        String displayName = season + " ISU · " + level + discipline + " · 自由滑";
        String shortLabel = shortSeason + " " + level + discipline + " FS";
        String summary = maxElements + "跳 · 至多" + maxGroups + "连跳 · 后" + bonusLastElements + "跳×1.1";
        Limits limits = new Limits(
                CountLimit.atMost(maxElements),
                CountLimit.atMost(maxGroups),
                CountLimit.atMost(1),
                CountLimit.atMost(3),
                Map.of(),
                true,
                Set.of()
        );
        BonusRule bonus = new BonusRule(true, BigDecimal.valueOf(halfSeconds), true, BONUS_MULTIPLIER,
                ALL_JUMP_TYPES, Set.of(), bonusLastElements, bonusLastElements, AwardOrder.LAST);
        // The old catalog omitted technical calls. Keep it immutable for historical replays.
        RuleSet prior = new RuleSet(id, version, "ISU " + season + " Singles Rules & SOV",
                sov, bonus, BigDecimal.ONE, limits, 2, RoundingMode.HALF_UP, true, List.of(),
                zayak.previousFreeSkating());
        remember(new RuleProfile(id, season, level, discipline, "FS", "自由滑",
                displayName, shortLabel, summary + " · 历史 +REP 70%", maxElements, maxGroups, bonusLastElements, BONUS_MULTIPLIER, prior));

        boolean current = "2026/27".equals(season);
        String scoringVersion = current ? version + ZayakPolicy.REP_2026_27_VERSION : "isu-2025-26-comm-2707-rep70-v2";
        String reference = current ? "ISU 2026/27 Rule 612 p.71 & SOV 2786" : "ISU 2025/26 TP Handbook p.21 & SOV 2707";
        String priorVersion = current ? version + "-rep80-v1" : "isu-2025-26-comm-2707-rep70-v1";
        RuleSet v1 = new RuleSet(id, priorVersion, reference, withUnderRotations(sov),
                bonus, BigDecimal.ONE, limits, 2, RoundingMode.HALF_UP, true, List.of(), zayak.previousGroupCalls());
        remember(new RuleProfile(id, season, level, discipline, "FS", "自由滑", displayName, shortLabel,
                summary + " · 历史 +REP " + zayak.repPercentage(), maxElements, maxGroups, bonusLastElements, BONUS_MULTIPLIER, v1));
        RuleSet ruleSet = new RuleSet(id, scoringVersion, reference, current ? calls202627 : calls202526,
                bonus, BigDecimal.ONE, limits, 2, RoundingMode.HALF_UP, true, List.of(), zayak);
        RuleProfile profile = new RuleProfile(id, season, level, discipline, "FS", "自由滑",
                displayName, shortLabel, summary + " · +REP " + zayak.repPercentage(), maxElements, maxGroups,
                bonusLastElements, BONUS_MULTIPLIER, ruleSet);
        register(profile, aliases);
        return profile;
    }

    // Both official scales (2707 and 2786) list the same twelve triple/quad "<" BV rows.
    // Keep the technical calls separate from the clean catalog used to propose planned jumps.
    private static Map<String, BigDecimal> withUnderRotations(Map<String, BigDecimal> clean) {
        Map<String, BigDecimal> values = new LinkedHashMap<>(clean);
        clean.forEach((code, value) -> {
            if (code.matches("[34](T|S|Lo|F|Lz|A)")) {
                values.put(code + "<", value.multiply(new BigDecimal("0.80")).setScale(2, RoundingMode.UNNECESSARY));
            }
        });
        return new ScoringService.VerifiedScale(values);
    }

    private RuleProfile spProfile(String id, String season, String level, String discipline,
                                  boolean quadAllowed, String version, Map<String, BigDecimal> sov,
                                  List<String> aliases) {
        String shortSeason = season.substring(2);
        String displayName = season + " ISU · " + level + discipline + " · 短节目";
        String shortLabel = shortSeason + " " + level + discipline + " SP";
        String summary = "3跳 · 1连跳 · 末跳×1.1";
        Limits limits = new Limits(
                CountLimit.atMost(3),
                CountLimit.atMost(1),
                CountLimit.atMost(0),
                CountLimit.atMost(2),
                Map.of(),
                true,
                Set.of()
        );
        BonusRule bonus = new BonusRule(true, BigDecimal.valueOf(80), true, BONUS_MULTIPLIER,
                SP_JUMP_TYPES, Set.of(), 1, 1, AwardOrder.LAST);
        RuleSet previous = new RuleSet(id, version, "ISU " + season + " Singles SP Rules & SOV",
                sov, bonus, BigDecimal.ONE, limits, 2, RoundingMode.HALF_UP, true, List.of(),
                ZayakPolicy.isuSp(quadAllowed));
        remember(new RuleProfile(id, season, level, discipline, "SP", "短节目", displayName, shortLabel,
                summary, 3, 1, 1, BONUS_MULTIPLIER, previous));
        boolean current = "2026/27".equals(season);
        var requirements = ShortProgramRequirements.forDivision("青年".equals(level), "女单".equals(discipline),
                current ? "Lz" : "Lo");
        String source = current ? "ISU 2026/27 Rule 611 & SOV 2786" : "ISU 2025/26 Rule 611 & SOV 2707";
        String spVersion = current ? version + "-sp-v2" : "isu-2025-26-comm-2707-sp-v2";
        RuleSet ruleSet = new RuleSet(id, spVersion, source,
                current ? calls202627 : calls202526, bonus, BigDecimal.ONE, limits, 2, RoundingMode.HALF_UP, true, List.of(),
                ZayakPolicy.isuSp(quadAllowed, requirements));
        RuleProfile profile = new RuleProfile(id, season, level, discipline, "SP", "短节目",
                displayName, shortLabel, summary, 3, 1, 1, BONUS_MULTIPLIER, ruleSet);
        register(profile, aliases);
        return profile;
    }

    private void register(RuleProfile profile, List<String> aliases) {
        byId.put(profile.id(), profile);
        putAlias(profile.id(), profile);
        putAlias(profile.displayName(), profile);
        putAlias(profile.shortLabel(), profile);
        for (String alias : aliases) {
            putAlias(alias, profile);
        }
    }

    private void remember(RuleProfile profile) {
        historical.computeIfAbsent(profile.id(), ignored -> new HashMap<>())
                .put(profile.ruleSet().version(), profile);
    }

    private void putAlias(String raw, RuleProfile profile) {
        if (raw == null || raw.isBlank()) return;
        String key = compact(raw);
        if (!key.isEmpty()) byAlias.putIfAbsent(key, profile);
    }

    public RuleProfilesResponse response() {
        return new RuleProfilesResponse(DEFAULT_PROFILE_ID, profiles);
    }

    public List<RuleProfile> list() {
        return profiles;
    }

    public RuleProfile defaultProfile() {
        return byId.get(DEFAULT_PROFILE_ID);
    }

    public Map<String, BigDecimal> sov202627() {
        return sov202627;
    }

    public Optional<RuleProfile> find(String keyOrLabel) {
        if (keyOrLabel == null || keyOrLabel.isBlank()) return Optional.empty();
        String trimmed = keyOrLabel.strip();
        RuleProfile exact = byId.get(trimmed);
        if (exact != null) return Optional.of(exact);
        String key = compact(trimmed);
        RuleProfile alias = byAlias.get(key);
        if (alias != null) return Optional.of(alias);

        // Structured heuristic match for natural Chinese/English descriptions (e.g. "26/27 成年女单 短节目")
        boolean mentions2526 = key.contains("2526") || key.contains("202526") || key.contains("2025") || key.contains("七跳");
        boolean mentions2627 = key.contains("2627") || key.contains("202627") || key.contains("2026") || key.contains("六跳");
        boolean mentionsSp = key.contains("短节目") || key.endsWith("sp") || key.contains("short");
        boolean mentionsFs = key.contains("自由滑") || key.endsWith("fs") || key.contains("free") || key.contains("长节目");
        boolean mentionsJunior = key.contains("青年") || key.contains("junior");
        boolean mentionsSenior = key.contains("成年") || key.contains("成人女") || key.contains("成人男") || key.contains("senior");
        boolean mentionsMen = key.contains("男单") || key.contains("男子") || key.contains("men");
        boolean mentionsWomen = key.contains("女单") || key.contains("女子") || key.contains("women") || key.contains("ladies");

        if (mentions2526 || mentions2627 || mentionsSp || mentionsFs) {
            if (mentionsSenior || mentionsJunior || mentionsMen || mentionsWomen || mentions2526 || mentions2627) {
                String season = mentions2526 && !mentions2627 ? "2025-26" : "2026-27";
                String level = mentionsJunior && !mentionsSenior ? "junior" : "senior";
                String disc = mentionsMen && !mentionsWomen ? "men" : "women";
                String seg = mentionsSp && !mentionsFs ? "sp" : "fs";
                RuleProfile guessed = byId.get("isu-" + season + "-" + level + "-" + disc + "-" + seg);
                if (guessed != null) return Optional.of(guessed);
            }
        }
        return Optional.empty();
    }

    /**
     * Resolves an authoritative RuleSet for scoring endpoints, guaranteeing we NEVER fall back to
     * incomplete / bonus=null rules that cause "待核算".
     */
    public ResolvedRule resolveForScoring(String ruleProfileId, RuleSet suppliedRuleSet) {
        // Older saved custom plans sometimes carry the registry's default profile ID alongside
        // the actual rule snapshot. The snapshot's stable ID and contents travel together.
        if (hasCustomIdentity(suppliedRuleSet)) {
            if (!isCompleteExecutable(suppliedRuleSet)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "CUSTOM_RULES_INCOMPLETE",
                        "自定义规则尚未提供完整的分值、加成和舍入条件。");
            }
            RuleProfile custom = customProfile(suppliedRuleSet);
            return new ResolvedRule(custom, suppliedRuleSet, "CUSTOM_RULES");
        }
        if (ruleProfileId != null && !ruleProfileId.isBlank()) {
            Optional<RuleProfile> matched = find(ruleProfileId);
            if (matched.isPresent()) return official(matched.get(), suppliedRuleSet);
        }
        if (suppliedRuleSet != null && isCompleteExecutable(suppliedRuleSet)) {
            Optional<RuleProfile> matched = find(suppliedRuleSet.id());
            if (matched.isPresent()) return official(matched.get(), suppliedRuleSet);
            return new ResolvedRule(matched.orElse(defaultProfile()), enrichZayakIfKnown(suppliedRuleSet), "OFFICIAL_RULES");
        }
        if (suppliedRuleSet != null && suppliedRuleSet.id() != null) {
            Optional<RuleProfile> matched = find(suppliedRuleSet.id());
            if (matched.isPresent()) return official(matched.get(), suppliedRuleSet);
        }
        RuleProfile fallback = defaultProfile();
        return new ResolvedRule(fallback, fallback.ruleSet(), "ESTIMATED_DEFAULT");
    }

    private ResolvedRule official(RuleProfile live, RuleSet snapshot) {
        RuleProfile prior = snapshot == null || snapshot.version() == null ? null
                : historical.getOrDefault(live.id(), Map.of()).get(snapshot.version());
        if (prior != null && live.id().equals(snapshot.id()) && isCompleteExecutable(snapshot)) {
            // Only a known ID/version pair selects history. Never accept a client-provided
            // percentage, base table or limits as official scoring data.
            return new ResolvedRule(prior, prior.ruleSet(), "HISTORICAL_RULES");
        }
        return new ResolvedRule(live, live.ruleSet(), "OFFICIAL_RULES");
    }

    public boolean isCustomSnapshot(RuleSet rules) {
        return hasCustomIdentity(rules) && isCompleteExecutable(rules);
    }

    public boolean hasCustomIdentity(RuleSet rules) {
        return rules != null && rules.id() != null && !rules.id().isBlank() && !byAlias.containsKey(compact(rules.id()));
    }

    private RuleProfile customProfile(RuleSet rules) {
        // An unrestricted program has no prescribed length. Use the default planning length
        // for generating a candidate, while retaining the original unrestricted scoring rules.
        int slots = maximum(rules.limits() == null ? null : rules.limits().elements(), defaultProfile().maxElements());
        int combos = maximum(rules.limits() == null ? null : rules.limits().combinations(), slots);
        int sequences = maximum(rules.limits() == null ? null : rules.limits().sequences(), slots);
        int groups = rules.zayak() != null && rules.zayak().enabled()
                ? Math.min(slots, rules.zayak().maxGroups()) : (int)Math.min(slots, (long) combos + sequences);
        BonusRule bonus = rules.bonus();
        int window = bonus.lastElementsWindow() == null ? slots : bonus.lastElementsWindow();
        if (bonus.maximumAwards() != null) window = Math.min(window, bonus.maximumAwards());
        window = bonus.enabled() ? Math.max(0, Math.min(slots, window)) : 0;
        return new RuleProfile(rules.id(), "", "", "", "CUSTOM", "自定义规则", rules.id(), rules.id(),
                rules.sourceReference(), slots, groups, window, bonus.enabled() ? bonus.multiplier() : BigDecimal.ONE, rules);
    }

    private static int maximum(CountLimit limit, int fallback) {
        return limit == null || limit.unrestricted() || limit.maximum() == null ? fallback : Math.max(0, limit.maximum());
    }

    private RuleSet enrichZayakIfKnown(RuleSet supplied) {
        if (supplied.zayak() != null) return supplied;
        Integer maxEl = supplied.limits() != null && supplied.limits().elements() != null
                ? supplied.limits().elements().maximum() : null;
        if (Integer.valueOf(3).equals(maxEl)) {
            boolean men = supplied.id() != null && supplied.id().toLowerCase(Locale.ROOT).contains("men")
                    && !supplied.id().toLowerCase(Locale.ROOT).contains("women");
            return withZayak(supplied, ZayakPolicy.isuSp(men));
        }
        if (Integer.valueOf(6).equals(maxEl)) {
            return withZayak(supplied, ZayakPolicy.isu202627Fs());
        }
        if (Integer.valueOf(7).equals(maxEl)) {
            return withZayak(supplied, ZayakPolicy.isu202526Fs());
        }
        return supplied;
    }

    private static RuleSet withZayak(RuleSet r, ZayakPolicy z) {
        return new RuleSet(r.id(), r.version(), r.sourceReference(), r.baseValues(), r.bonus(),
                r.sequenceMultiplier() == null ? BigDecimal.ONE : r.sequenceMultiplier(),
                r.limits(), r.scoreScale(), r.roundingMode(), r.allApplicableRulesRepresented(),
                r.unresolvedClauses(), z);
    }

    public static boolean isCompleteExecutable(RuleSet ruleSet) {
        return ruleSet != null
                && ruleSet.baseValues() != null && !ruleSet.baseValues().isEmpty()
                && ruleSet.baseValues().values().stream().allMatch(value -> value != null && value.signum() >= 0)
                && ruleSet.bonus() != null
                && (!ruleSet.bonus().enabled() || (ruleSet.bonus().multiplier() != null
                    && ruleSet.bonus().multiplier().signum() >= 0 && ruleSet.bonus().eligibleTypes() != null
                    && ruleSet.bonus().awardOrder() != null))
                && ruleSet.sequenceMultiplier() != null && ruleSet.sequenceMultiplier().signum() >= 0
                && ruleSet.scoreScale() != null && ruleSet.scoreScale() >= 0 && ruleSet.scoreScale() <= 15
                && ruleSet.roundingMode() != null
                && ruleSet.allApplicableRulesRepresented()
                && (ruleSet.unresolvedClauses() == null || ruleSet.unresolvedClauses().isEmpty());
    }

    public static Map<String, BigDecimal> defaultCleanSov202627() {
        Map<String, BigDecimal> m = new LinkedHashMap<>();
        m.put("1T", new BigDecimal("0.40"));
        m.put("1S", new BigDecimal("0.40"));
        m.put("1Lo", new BigDecimal("0.50"));
        m.put("1F", new BigDecimal("0.50"));
        m.put("1Lz", new BigDecimal("0.60"));
        m.put("1A", new BigDecimal("1.10"));
        m.put("1Eu", new BigDecimal("0.00"));
        m.put("2T", new BigDecimal("1.30"));
        m.put("2S", new BigDecimal("1.30"));
        m.put("2Lo", new BigDecimal("1.70"));
        m.put("2F", new BigDecimal("1.80"));
        m.put("2Lz", new BigDecimal("2.10"));
        m.put("2A", new BigDecimal("3.30"));
        m.put("3T", new BigDecimal("4.20"));
        m.put("3S", new BigDecimal("4.30"));
        m.put("3Lo", new BigDecimal("4.90"));
        m.put("3F", new BigDecimal("5.30"));
        m.put("3Lz", new BigDecimal("5.90"));
        m.put("3A", new BigDecimal("8.00"));
        m.put("4T", new BigDecimal("9.50"));
        m.put("4S", new BigDecimal("9.70"));
        m.put("4Lo", new BigDecimal("10.50"));
        m.put("4F", new BigDecimal("11.00"));
        m.put("4Lz", new BigDecimal("11.50"));
        m.put("4A", new BigDecimal("12.50"));
        return m;
    }

    private static String compact(String value) {
        return Normalizer.normalize(Objects.toString(value, ""), Normalizer.Form.NFKC)
                .strip().toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", "");
    }
}
