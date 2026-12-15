package com.skatingcoach.competition;

import static com.skatingcoach.competition.CompetitionModels.*;
import static com.skatingcoach.scoring.ScoringModels.*;
import static java.nio.charset.StandardCharsets.UTF_8;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.skatingcoach.knowledge.CoachingLibraryService.CorpusData;
import com.skatingcoach.knowledge.Evidence;
import com.skatingcoach.knowledge.ExpertCorpus;
import com.skatingcoach.knowledge.TextProcessing;
import com.skatingcoach.scoring.RuleProfileRegistry;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriUtils;

@Service
public class CompetitionEncyclopediaService {
    private static final String RESOURCE = "competitions/competition-encyclopedia.json";
    private static final BigDecimal DEFAULT_BONUS = new BigDecimal("1.1");
    private static final Set<ElementType> JUMP_ELEMENTS = Set.of(ElementType.SINGLE, ElementType.COMBINATION, ElementType.SEQUENCE);
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final Map<String, List<String>> facets;
    private final RuleProfileRegistry ruleProfiles;

    private record Label(String compact, Set<String> words, Set<String> bigrams) {
        static Label of(String text) {
            String normalized = CorpusData.normalize(text);
            String compact = compactText(normalized);
            return new Label(compact, wordsOf(normalized), Set.copyOf(CorpusData.bigrams(compact)));
        }
    }

    private record Entry(JsonNode row, CompetitionSummary card, List<Label> names, Set<String> keywords, RuleSet rules) {}
    private record Match(Entry entry, double score, int facetMatches) {}

    public CompetitionEncyclopediaService(ObjectMapper mapper, ExpertCorpus expert) {
        this(mapper, expert, new RuleProfileRegistry(expert));
    }

    @Autowired
    public CompetitionEncyclopediaService(ObjectMapper mapper, ExpertCorpus expert, RuleProfileRegistry ruleProfiles) {
        this.ruleProfiles = ruleProfiles;
        JsonNode bundle = CorpusData.load(mapper, RESOURCE);
        var values = CorpusData.verifiedJumpBaseValues(expert);
        String edition = join(" / ", field(bundle, "schemaVersion"), field(bundle, "updatedAt"), expert.revision());
        for (var row : CorpusData.rows(bundle.isArray() ? bundle : bundle.path("competitions"))) {
            String key = field(row, "key");
            String name = field(row, "name");
            if (name.isEmpty()) name = field(row, "englishName");
            if (key.isEmpty()) key = compactText(name);
            if (compactText(key).isEmpty()) continue;
            if (name.isEmpty()) name = key;
            var spec = row.path("ruleSpec");
            var duration = integer(row, "durationSeconds");
            var boundary = decimal(spec, "secondHalfStartSeconds", decimal(row, "secondHalfStartSeconds", null));
            if (boundary == null && duration != null) boundary = BigDecimal.valueOf(duration).divide(BigDecimal.valueOf(2));
            var rules = buildRules(key, spec, boundary, values, edition);
            var history = CorpusData.rows(row.path("historicalEditions"));
            String champion = history.stream().filter(e -> !field(e, "champion").isEmpty())
                    .max(Comparator.comparing(e -> field(e, "year")))
                    .map(e -> join(" · ", field(e, "year"), field(e, "champion"))).orElse("");
            var card = new CompetitionSummary(key, name, field(row, "series"), discipline(field(row, "discipline")),
                    CorpusData.level(field(row, "level")), programType(field(row, "programType")), duration, boundary,
                    ruleSummary(row, spec, rules), champion, CorpusData.rows(row.path("referenceLayouts")).size());
            var names = Stream.concat(Stream.of(key, name, field(row, "englishName")), CorpusData.strings(row.path("aliases")).stream())
                    .filter(s -> !s.isBlank()).map(Label::of).distinct().toList();
            var keywords = wordsOf(join(" ", card.series(), card.discipline(), card.level(), card.programType(),
                    field(row, "organizer"), field(row, "overview"), field(row, "pacingProfile"), card.ruleSummary(), champion));
            var entry = new Entry(row, card, names, keywords, rules);
            if (entries.putIfAbsent(CorpusData.normalize(key), entry) == null) {
                CorpusData.registerPublicEvidence(expert, toEvidence(details(entry)));
            }
        }
        facets = Map.of("discipline", facet(CompetitionSummary::discipline), "level", facet(CompetitionSummary::level),
                "programType", facet(CompetitionSummary::programType), "series", facet(CompetitionSummary::series));
    }

    public CompetitionSearchResponse search(String query, String discipline, String level, String programType, int limit) {
        Label q = Label.of(query);
        var matches = rank(q, discipline(discipline), CorpusData.level(level), programType(programType));
        int bestFit = matches.stream().mapToInt(Match::facetMatches).max().orElse(0);
        var cards = matches.stream().filter(m -> m.facetMatches() == bestFit).map(m -> m.entry().card()).toList();
        if (q.compact().isEmpty()) cards = representatives(cards);
        var items = cards.stream().limit(limit <= 0 ? 8 : Math.min(limit, 25)).toList();
        var suggestions = Stream.concat(cards.stream(), entries.values().stream().map(Entry::card))
                .map(CompetitionSummary::name).filter(name -> !compactText(name).equals(q.compact())).distinct().limit(4).toList();
        return new CompetitionSearchResponse(cards.size(), items, suggestions, facets);
    }

    public Optional<CompetitionDetail> detail(String keyOrQuery) {
        return resolve(keyOrQuery).map(this::details);
    }

    public Optional<RuleSet> executableRuleSet(String keyOrQuery) {
        Optional<RuleSet> fromRegistry = ruleProfiles.find(keyOrQuery).map(RuleProfileRegistry.RuleProfile::ruleSet);
        if (fromRegistry.isPresent()) return fromRegistry;
        return resolve(keyOrQuery).map(Entry::rules);
    }

    private Optional<Entry> resolve(String keyOrQuery) {
        Label q = Label.of(keyOrQuery);
        if (q.compact().isEmpty()) return Optional.empty();
        Entry keyMatch = entries.get(CorpusData.normalize(keyOrQuery));
        if (keyMatch != null) return Optional.of(keyMatch);
        // Check unified RuleProfileRegistry aliases (e.g. "2026/27 ISU 成年女子单人自由滑" -> isu-2026-27-senior-women-fs)
        Optional<Entry> viaRegistry = ruleProfiles.find(keyOrQuery)
                .map(p -> entries.get(CorpusData.normalize(p.id())));
        if (viaRegistry.isPresent()) return viaRegistry;
        var exact = entries.values().stream().filter(e -> e.names().stream()
                .anyMatch(name -> name.compact().equals(q.compact()))).limit(2).toList();
        if (!exact.isEmpty()) return exact.size() == 1 ? Optional.of(exact.get(0)) : Optional.empty();
        var matches = rank(q, "", "", "");
        if (matches.isEmpty()) return Optional.empty();
        var best = matches.get(0);
        if (best.score() < 0.73 || matches.size() > 1 && best.score() - matches.get(1).score() < 0.06) {
            return Optional.empty();
        }
        return Optional.of(best.entry());
    }

    private List<Match> rank(Label q, String discipline, String level, String program) {
        var ranked = new ArrayList<Match>();
        for (var entry : entries.values()) {
            double score = 0;
            if (!q.compact().isEmpty()) {
                score = entry.names().stream().mapToDouble(name -> similarity(q, name)).max().orElse(0);
                int common = overlap(q.words(), entry.keywords());
                if (score < 0.35 && common == 0) continue;
                score = Math.max(score, 0.45 * common / Math.max(1, q.words().size()));
            }
            var card = entry.card();
            int fit = (matches(discipline, card.discipline()) ? 1 : 0) + (matches(level, card.level()) ? 1 : 0)
                    + (matches(program, card.programType()) ? 1 : 0);
            ranked.add(new Match(entry, score, fit));
        }
        ranked.sort(Comparator.comparingInt(Match::facetMatches).reversed()
                .thenComparing(Comparator.comparingDouble(Match::score).reversed()));
        return ranked;
    }

    private static double similarity(Label q, Label label) {
        if (q.compact().equals(label.compact())) return 1;
        double lexical = dice(q.words(), label.words());
        double characters = dice(q.bigrams(), label.bigrams());
        int shorter = Math.min(q.compact().length(), label.compact().length());
        int longer = Math.max(q.compact().length(), label.compact().length());
        double span = shorter >= 2 && (label.compact().contains(q.compact()) || q.compact().contains(label.compact()))
                ? 0.52 + 0.46 * shorter / longer : 0;
        return Math.max(span, Math.max(lexical, characters));
    }

    private static double dice(Set<String> a, Set<String> b) {
        return 2.0 * overlap(a, b) / Math.max(1, a.size() + b.size());
    }

    private static int overlap(Set<String> a, Set<String> b) {
        return (int) a.stream().filter(b::contains).count();
    }

    private List<String> facet(Function<CompetitionSummary, String> get) {
        return entries.values().stream().map(Entry::card).map(get).filter(s -> !s.isBlank()).distinct().sorted().toList();
    }

    /** Interleave series in editorial order so a blank browse shows more than one event family. */
    private static List<CompetitionSummary> representatives(List<CompetitionSummary> cards) {
        var series = new LinkedHashMap<String, ArrayDeque<CompetitionSummary>>();
        cards.forEach(card -> series.computeIfAbsent(card.series(), k -> new ArrayDeque<>()).add(card));
        var queues = new ArrayDeque<>(series.values());
        var result = new ArrayList<CompetitionSummary>(cards.size());
        while (!queues.isEmpty()) {
            var queue = queues.remove();
            result.add(queue.remove());
            if (!queue.isEmpty()) queues.add(queue);
        }
        return result;
    }

    private CompetitionDetail details(Entry entry) {
        var row = entry.row();
        var c = entry.card();
        var spec = row.path("ruleSpec");
        var history = CorpusData.rows(row.path("historicalEditions")).stream().map(JsonNode::<JsonNode>deepCopy).toList();
        var layouts = CorpusData.rows(row.path("referenceLayouts")).stream().map(JsonNode::<JsonNode>deepCopy).toList();
        return new CompetitionDetail(c.key(), c.name(), field(row, "englishName"), CorpusData.strings(row.path("aliases")),
                c.series(), field(row, "organizer"), field(row, "sourceUrl"), c.discipline(), c.level(), c.programType(),
                c.durationSeconds(), c.secondHalfStartSeconds(), field(row, "overview"), field(row, "pacingProfile"),
                c.ruleSummary(), spec.isObject() ? spec.deepCopy() : JsonNodeFactory.instance.objectNode(),
                field(spec, "zayakSummary"), CorpusData.strings(spec.path("specialRequirements")), history, layouts, entry.rules());
    }

    public Evidence toEvidence(CompetitionDetail detail) {
        String locator = "/api/v1/competitions/" + UriUtils.encodePathSegment(detail.key(), UTF_8);
        var lines = new ArrayList<>(List.of(detail.name(), detail.overview(), detail.pacingProfile(), detail.ruleSummary(),
                detail.zayakSummary()));
        if (detail.durationSeconds() != null) lines.add("节目时长 " + detail.durationSeconds() + " 秒");
        lines.addAll(detail.specialRequirements());
        detail.historicalEditions().forEach(e -> lines.add(join(" · ", field(e, "year"), field(e, "hostCity"), field(e, "champion"),
                field(e, "podiumSummary"), field(e, "winningScore"), field(e, "winningLayoutSummary"), field(e, "tacticalTakeaway"))));
        for (var layout : detail.referenceLayouts()) {
            var elements = CorpusData.rows(layout.path("elements")).stream().map(e -> {
                String jumps = String.join("+", CorpusData.strings(e.path("jumps")));
                String start = field(e, "plannedStartSeconds");
                return join(" ", start.isEmpty() ? "" : start + "s", jumps, field(e, "type"));
            }).toList();
            lines.add(join(" · ", field(layout, "label"), String.join(" → ", elements), field(layout, "tacticalNotes"),
                    field(layout, "planBRecovery")));
        }
        return new Evidence(CorpusData.id("competition:" + detail.key()), CorpusData.id("competition-source:" + detail.key()), detail.name(),
                String.join("\n", lines.stream().filter(s -> !s.isBlank()).distinct().toList()), locator,
                detail.sourceUrl().isEmpty() ? locator : detail.sourceUrl(), 1, "competition_reference");
    }

    private static RuleSet buildRules(String key, JsonNode spec, BigDecimal boundary, Map<String, BigDecimal> values, String version) {
        var limits = new Limits(limit(spec, "maxJumpElements"), limit(spec, "maxCombinations"), limit(spec, "maxSequences"),
                limit(spec, "maxJumpsPerCombo"), Map.of(), true, Set.of());
        BonusRule bonus = BonusRule.none();
        if (Set.of("true", "1", "yes", "是").contains(CorpusData.normalize(field(spec, "secondHalfBonusEnabled")))) {
            String order = field(spec, "secondHalfAwardOrder");
            if (order.isEmpty()) order = field(spec, "awardOrder");
            bonus = new BonusRule(true, boundary, true,
                    decimal(spec, "secondHalfBonusMultiplier", DEFAULT_BONUS), JUMP_ELEMENTS, Set.of(),
                    integer(spec, "secondHalfWindowLastElements"), integer(spec, "secondHalfMaxBonusElements"),
                    "first".equals(CorpusData.normalize(order)) ? AwardOrder.FIRST : AwardOrder.LAST);
        }
        ZayakPolicy zayak = buildZayakPolicy(key, spec, limits);
        return new RuleSet(key, version, RESOURCE + "#" + key + "/ruleSpec · " + ExpertCorpus.SCOPE + " SOV (bv.*)", values, bonus,
                decimal(spec, "sequenceMultiplier", BigDecimal.ONE), limits, 2, RoundingMode.HALF_UP, true, List.of(), zayak);
    }

    private static ZayakPolicy buildZayakPolicy(String key, JsonNode spec, Limits limits) {
        Integer maxEl = limits.elements() != null ? limits.elements().maximum() : null;
        Integer maxCombos = limits.combinations() != null ? limits.combinations().maximum() : null;
        Integer maxThree = integer(spec, "maxThreeJumpCombos");
        boolean axelReq = Set.of("true", "1", "yes", "是").contains(CorpusData.normalize(field(spec, "axelRequired")));
        boolean quadOk = Set.of("true", "1", "yes", "是").contains(CorpusData.normalize(field(spec, "quadAllowed")));
        if (Integer.valueOf(3).equals(maxEl) || (key != null && key.endsWith("-sp"))) {
            return ZayakPolicy.isuSp(quadOk);
        }
        boolean is2627 = key != null && key.contains("2026-27");
        if (is2627) {
            return ZayakPolicy.isu202627Fs();
        }
        int groups = maxCombos != null ? maxCombos : 2;
        int threeMax = maxThree != null ? maxThree : 1;
        return new ZayakPolicy(true, false, axelReq, quadOk, groups, threeMax, 2, 1, 2, null, 1, true, false,
                ZayakPolicy.DEFAULT_SOLO_REP_FACTOR, false, false, null);
    }

    private static String ruleSummary(JsonNode row, JsonNode spec, RuleSet rules) {
        String supplied = field(row, "ruleSummary");
        if (!supplied.isEmpty()) return supplied;
        var parts = new ArrayList<String>();
        if (rules.limits().elements() != null) parts.add("跳跃元素最多 " + rules.limits().elements().maximum() + " 组");
        if (rules.limits().combinations() != null) parts.add("连跳最多 " + rules.limits().combinations().maximum() + " 组");
        if (rules.bonus().enabled()) {
            String from = rules.bonus().startsAtSeconds() == null ? "后半程" : rules.bonus().startsAtSeconds() + " 秒起";
            String cap = rules.bonus().maximumAwards() == null ? "" : "，最多 " + rules.bonus().maximumAwards() + " 组";
            parts.add(from + " ×" + rules.bonus().multiplier().toPlainString() + cap);
        } else if (spec.hasNonNull("secondHalfBonusEnabled")) parts.add("无后半程加成");
        return parts.isEmpty() ? field(row, "overview") : String.join("。", parts);
    }

    private static CountLimit limit(JsonNode node, String field) {
        Integer n = integer(node, field);
        return n == null ? null : CountLimit.atMost(n);
    }

    private static Integer integer(JsonNode node, String field) {
        BigDecimal n = decimal(node, field, null);
        try {
            return n == null ? null : n.intValueExact();
        } catch (ArithmeticException nonInteger) {
            return null;
        }
    }

    private static BigDecimal decimal(JsonNode node, String field, BigDecimal fallback) {
        String raw = CorpusData.normalize(field(node, field));
        if (raw.isEmpty()) return fallback;
        try {
            BigDecimal value = new BigDecimal(raw);
            return value.signum() >= 0 ? value : fallback;
        } catch (NumberFormatException nonNumeric) {
            return fallback;
        }
    }

    private static String discipline(String value) {
        return switch (compactText(value)) {
            case "women", "woman", "womens", "ladies", "womensingle", "womensingles", "womenssingles", "ladiessingles",
                    "女单", "女子单人", "女子单人滑" -> "women_singles";
            case "men", "man", "mens", "mensingle", "mensingles", "menssingles", "男单", "男子单人", "男子单人滑" -> "men_singles";
            case "pair", "pairs", "pairskating", "双人", "双人滑" -> "pairs";
            case "dance", "icedance", "icedancing", "冰舞", "冰上舞蹈" -> "ice_dance";
            default -> CorpusData.normalize(value);
        };
    }

    private static String programType(String value) {
        return switch (compactText(value)) {
            case "fs", "free", "freeskate", "freeskating", "freeprogram", "longprogram", "自由滑", "长节目" -> "FS";
            case "sp", "short", "shortprogram", "短节目" -> "SP";
            case "rd", "rhythmdance", "韵律舞" -> "RD";
            case "fd", "freedance", "自由舞" -> "FD";
            default -> CorpusData.normalize(value);
        };
    }

    private static String compactText(String value) {
        return CorpusData.normalize(value).replaceAll("[^\\p{L}\\p{N}]+", "");
    }

    private static Set<String> wordsOf(String value) {
        return Set.copyOf(TextProcessing.tokens(CorpusData.normalize(value).replace('_', ' ')));
    }

    private static String field(JsonNode row, String key) {
        return row.path(key).asText("").strip();
    }

    private static boolean matches(String requested, String actual) {
        return !requested.isEmpty() && requested.equals(actual);
    }

    private static String join(String separator, String... values) {
        return String.join(separator, Arrays.stream(values).filter(s -> !s.isBlank()).toList());
    }
}
