package com.skatingcoach.knowledge;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.skatingcoach.access.CurrentActor;
import com.skatingcoach.api.ApiException;
import com.skatingcoach.scoring.ScoringService;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;

@Service
public class CoachingLibraryService {
    public record AgentKnowledgeItem(
            String id, UUID evidenceId, String title, String category, String sourceKind, List<String> skillLevels,
            List<String> jumpTags, String summary, String snippet, double score) {}

    /** totalAvailableEntries counts the public index plus the distinct private hits visible on this call. */
    public record AgentKnowledgeSearchResult(
            int totalAvailableEntries, String mode, boolean filterRelaxed, List<AgentKnowledgeItem> items,
            List<String> availableCategories, List<String> suggestedFollowUpQueries) {}

    public record LibraryEntry(
            String id, String title, String category, String authorOrSource, List<String> skillLevels,
            List<String> jumpTags, List<String> topicTags, List<String> competitionKeys, String summary,
            String content, String agentHints, Evidence evidence) {}

    /** Reading and citation conventions shared by the two public reference collections. */
    public static final class CorpusData {
        private CorpusData() {}

        public static JsonNode load(ObjectMapper mapper, String path) {
            try (var input = new ClassPathResource(path).getInputStream()) {
                return mapper.reader().without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).readTree(input);
            } catch (FileNotFoundException absent) {
                return MissingNode.getInstance();
            } catch (IOException unreadable) {
                LoggerFactory.getLogger(CorpusData.class).warn("Cannot read corpus bundle {}", path, unreadable);
                return MissingNode.getInstance();
            }
        }

        public static List<JsonNode> rows(JsonNode value) {
            if (value.isObject()) return List.of(value);
            if (!value.isArray()) return List.of();
            return StreamSupport.stream(value.spliterator(), false).filter(JsonNode::isObject).toList();
        }

        public static List<String> strings(JsonNode value) {
            var nodes = value.isArray() ? StreamSupport.stream(value.spliterator(), false) : Stream.of(value);
            return nodes.map(node -> node.asText("").strip()).filter(s -> !s.isEmpty()).toList();
        }

        public static String normalize(String value) {
            return Normalizer.normalize(Objects.toString(value, ""), Normalizer.Form.NFKC)
                    .strip().toLowerCase(Locale.ROOT);
        }

        public static List<String> bigrams(String value) {
            int[] points = value.codePoints().toArray();
            var pairs = new ArrayList<String>(points.length);
            for (int i = 1; i < points.length; i++) pairs.add(new String(points, i - 1, 2));
            return pairs;
        }

        public static String level(String value) {
            return switch (normalize(value).replaceAll("[\\s_-]+", "")) {
                case "成年", "成年组", "senior", "seniors", "sr" -> "senior";
                case "青年", "青年组", "青少年", "junior", "juniors", "jr" -> "junior";
                case "少年", "少年组", "novice", "novices" -> "novice";
                case "成人", "成人组", "adult", "adults" -> "adult";
                default -> normalize(value);
            };
        }

        public static UUID id(String value) {
            return UUID.nameUUIDFromBytes(value.getBytes(UTF_8));
        }

        public static Map<String, BigDecimal> verifiedJumpBaseValues(ExpertCorpus expert) {
            var values = new LinkedHashMap<String, BigDecimal>();
            for (var fact : expert.pack.facts()) {
                if (!fact.key().startsWith("bv.")) continue;
                String code = ScoringService.normalizeJumpCode(fact.key().substring(3));
                if (CLEAN_JUMP.matcher(code).matches()) values.put(code, new BigDecimal(fact.value().asText()));
            }
            return Collections.unmodifiableMap(values);
        }

        // KnowledgeController already resolves public citations through this registry.
        // Both collections publish their immutable evidence during bean construction.
        public static void registerPublicEvidence(ExpertCorpus expert, Evidence evidence) {
            synchronized (expert.byId) {
                expert.byId.putIfAbsent(evidence.id(), evidence);
            }
        }
    }

    private static final Pattern CLEAN_JUMP = Pattern.compile("[1-4](?:A|T|S|Lo|F|Lz)|1Eu");
    private static final String JUMP = "(?:[1-5](?:lz|lo|[atsf])|1?eu)";
    private static final Pattern JUMP_GROUP = Pattern.compile("(?<![a-z0-9])" + JUMP
            + "(?:\\s*\\+\\s*" + JUMP + ")*(?![a-z0-9])");
    private static final Pattern WORD = Pattern.compile("[a-z0-9]+|\\p{IsHan}+");
    private static final Pattern ENGLISH_WORD = Pattern.compile("[a-z]{4,}");
    private static final int BGE_DIMENSIONS = 512;
    private static final int RRF_K = 60;

    private final ExpertCorpus expert;
    private final LocalBge encoder;
    private final KnowledgeService knowledge;
    private final Map<String, LibraryEntry> entriesByKey = new LinkedHashMap<>();
    private final Map<UUID, LibraryEntry> publicEntries = new LinkedHashMap<>();
    private final Map<String, Map<UUID, Double>> postings = new HashMap<>();
    private final Map<String, Set<String>> wordsByBigram = new HashMap<>();
    private final Map<UUID, double[]> publicVectors = new ConcurrentHashMap<>();

    public CoachingLibraryService(ObjectMapper mapper, ExpertCorpus expert, @Nullable LocalBge encoder,
                                 @Nullable KnowledgeService knowledge) {
        this.expert = expert;
        this.encoder = encoder;
        this.knowledge = knowledge;
        loadEntries(mapper, "library/coaching-knowledge-base.json");
        loadEntries(mapper, "library/coaching-blogs-and-cases.json");
        loadEntries(mapper, "library/coaching-field-notes-and-qa.json");
        Stream.concat(expert.rules.stream(), expert.coaching.stream()).map(this::expertEntry).forEach(this::add);
        publicEntries.forEach((id, entry) -> frequencies(entry).forEach((term, tf) ->
                postings.computeIfAbsent(term, k -> new HashMap<>()).put(id, 1 + Math.log(tf))));
        postings.keySet().stream().filter(ENGLISH_WORD.asMatchPredicate()).forEach(word ->
                CorpusData.bigrams(word).forEach(pair -> wordsByBigram.computeIfAbsent(pair, k -> new HashSet<>()).add(word)));
    }

    private void loadEntries(ObjectMapper mapper, String path) {
        JsonNode bundle = CorpusData.load(mapper, path);
        for (JsonNode row : CorpusData.rows(bundle.isArray() ? bundle : bundle.path("entries"))) {
            String id = field(row, "id");
            String title = field(row, "title");
            if (id.isEmpty() && title.isEmpty()) continue;
            if (id.isEmpty()) id = "entry-" + CorpusData.id(path + "/" + title);
            if (title.isEmpty()) title = id;
            String summary = field(row, "summary");
            String content = field(row, "content");
            if (content.isEmpty()) content = summary;
            if (summary.isEmpty()) summary = excerpt(content, List.of(), 150);
            String category = category(field(row, "category"));
            if (category.isEmpty()) category = "coaching_library";
            String author = field(row, "authorOrSource");
            String kind = field(row, "sourceKind");
            var evidence = new Evidence(CorpusData.id("library:" + id), CorpusData.id("library-source:" + id), title, content,
                    id, field(row, "sourceUrl"), 1, kind.isEmpty() ? "coaching_library" : kind);
            var declaredTags = CorpusData.strings(row.path("jumpTags"));
            var tags = declaredTags.isEmpty() ? jumpGroups(title + " " + summary) : declaredTags;
            var levels = CorpusData.strings(row.path("skillLevels")).stream().map(CorpusData::level).distinct().toList();
            var scopes = Stream.concat(CorpusData.strings(row.path("competitionKey")).stream(),
                    CorpusData.strings(row.path("competitionKeys")).stream()).distinct().toList();
            var entry = new LibraryEntry(id, title, category, author, levels, expandJumps(tags),
                    CorpusData.strings(row.path("topicTags")), scopes, summary, content, field(row, "agentHints"), evidence);
            if (add(entry)) CorpusData.registerPublicEvidence(expert, evidence);
        }
    }

    private boolean add(LibraryEntry entry) {
        if (entriesByKey.putIfAbsent(CorpusData.normalize(entry.id()), entry) != null) return false;
        publicEntries.put(entry.evidence().id(), entry);
        return true;
    }

    private LibraryEntry expertEntry(ExpertCorpus.Passage passage) {
        Evidence e = passage.evidence();
        boolean rule = e.sourceKind().equals("official_rule");
        String category = rule ? "rules_explained" : "jump_mechanics";
        if (passage.key().equals("fatigue-program")) category = "stamina_pacing";
        String title = rule ? e.locator() : e.title();
        return new LibraryEntry(passage.key(), title, category, e.title(), rule ? List.of("senior") : List.of(),
                expandJumps(jumpGroups(title + " " + passage.summary())), passage.lookups(),
                rule ? List.of(ExpertCorpus.SCOPE) : List.of(), passage.summary(), e.text(),
                rule ? ExpertCorpus.LABEL + " · " + passage.conditions() : passage.conditions(), e);
    }

    private static LibraryEntry evidenceEntry(Evidence evidence) {
        String content = Objects.toString(evidence.text(), "");
        String title = Objects.toString(evidence.title(), "");
        return new LibraryEntry(evidence.id().toString(), title, category(evidence.sourceKind()), title,
                List.of(), expandJumps(jumpGroups(title + " " + content)), List.of(), List.of(),
                excerpt(content, List.of(), 150), content, "", evidence);
    }

    public AgentKnowledgeSearchResult search(CurrentActor actor, String query, String category, String skillLevel,
                                              String jumpTag, String competitionKey, int limit) {
        String q = CorpusData.normalize(query);
        String wantedCategory = category(category);
        String level = CorpusData.level(skillLevel);
        String tag = jumpTag(jumpTag);
        String scope = CorpusData.normalize(competitionKey);
        int size = limit <= 0 ? 8 : Math.min(limit, 25);
        var wantedJumps = new LinkedHashSet<>(jumpGroups(q));
        if (!tag.isEmpty()) wantedJumps.add(tag);
        String retrievalText = String.join(" ", q, tag).strip();
        var terms = TextProcessing.tokens(retrievalText.replace('_', ' '));
        var weights = queryWeights(terms);
        var entries = new LinkedHashMap<>(publicEntries);
        var lexical = new HashMap<UUID, Double>();
        weights.forEach((term, weight) -> {
            var posting = postings.get(term);
            if (posting != null) posting.forEach((id, tf) -> lexical.merge(id, tf * weight, Double::sum));
        });
        var scores = new LinkedHashMap<UUID, Double>();
        String privateQuery = retrievalText.isEmpty() ? String.join(" ", wantedCategory, level).strip() : retrievalText;
        var privateHits = privateHits(actor, privateQuery, competitionKey, size);
        for (Evidence hit : privateHits) {
            var entry = evidenceEntry(hit);
            entries.putIfAbsent(hit.id(), entry);
            var tf = frequencies(entry);
            double score = weights.entrySet().stream().filter(w -> tf.containsKey(w.getKey()))
                    .mapToDouble(w -> (1 + Math.log(tf.get(w.getKey()))) * w.getValue()).sum();
            if (score > 0) lexical.put(hit.id(), score);
        }
        fuse(scores, privateHits.stream().map(Evidence::id).distinct().toList(), 1);
        fuse(scores, ranked(lexical), 1);
        var semantic = semanticScores(retrievalText);
        fuse(scores, ranked(semantic), 1);

        var tagScores = new HashMap<UUID, Double>();
        entries.forEach((id, entry) -> {
            double weight = wantedJumps.stream().filter(entry.jumpTags()::contains)
                    .mapToDouble(jump -> jump.contains("+") ? 4 : 1).sum();
            if (!tag.isEmpty() && entry.jumpTags().contains(tag)) weight += 3;
            if (!scope.isEmpty() && (q.isEmpty() || weight > 0 || scores.containsKey(id))
                    && entry.competitionKeys().stream().map(CorpusData::normalize).anyMatch(scope::equals)) weight += 1;
            if (weight > 0) tagScores.put(id, weight);
        });
        fuse(scores, ranked(tagScores), 1.5);
        // A tool call with only facets is a browse request. Keep corpus order for equal scores.
        if (q.isEmpty()) entries.keySet().forEach(id -> scores.putIfAbsent(id, 0.0));
        var candidates = scores.keySet().stream().map(entries::get).toList();
        int requestedFacets = (wantedCategory.isEmpty() ? 0 : 1) + (level.isEmpty() ? 0 : 1);
        int bestFit = candidates.stream().mapToInt(e -> facetFit(e, wantedCategory, level)).max().orElse(0);
        var selected = candidates.stream().filter(e -> facetFit(e, wantedCategory, level) == bestFit).toList();
        boolean relaxed = bestFit < requestedFacets || !tag.isEmpty() && selected.stream().noneMatch(e -> e.jumpTags().contains(tag));
        var items = selected.stream().sorted(Comparator.<LibraryEntry>comparingDouble(e -> scores.get(e.evidence().id())).reversed())
                .limit(size).map(e -> new AgentKnowledgeItem(e.id(), e.evidence().id(), e.title(), e.category(),
                        e.evidence().sourceKind(), e.skillLevels(), e.jumpTags(), excerpt(e.summary(), List.of(), 150),
                        excerpt(e.content(), terms, 180), scores.get(e.evidence().id()))).toList();
        var categories = entries.values().stream().map(LibraryEntry::category).distinct().sorted().toList();
        var suggestions = Stream.concat(items.stream().map(AgentKnowledgeItem::title), publicEntries.values().stream()
                .map(LibraryEntry::title)).filter(s -> !CorpusData.normalize(s).equals(q)).distinct().limit(4).toList();
        return new AgentKnowledgeSearchResult(entries.size(), semantic.isEmpty() ? "lexical_tag" : "hybrid",
                relaxed, items, categories, suggestions);
    }

    private List<Evidence> privateHits(CurrentActor actor, String query, String competitionKey, int limit) {
        if (actor == null || knowledge == null || query.isEmpty()) return List.of();
        String scope = competitionKey == null ? null : Normalizer.normalize(competitionKey, Normalizer.Form.NFKC).strip();
        return knowledge.search(actor, query, scope, Math.min(30, limit * 3)).items();
    }

    public Optional<LibraryEntry> readEntry(CurrentActor actor, String idOrEvidenceId) {
        String key = CorpusData.normalize(idOrEvidenceId);
        LibraryEntry entry = entriesByKey.get(key);
        if (entry != null) return Optional.of(entry);
        var passage = expert.byKey.get(key);
        if (passage != null) return Optional.of(expertEntry(passage));
        UUID id;
        try {
            id = UUID.fromString(key);
        } catch (IllegalArgumentException invalidId) {
            return Optional.empty();
        }
        if (publicEntries.containsKey(id)) return Optional.of(publicEntries.get(id));
        Evidence evidence = expert.byId.get(id);
        if (evidence != null) {
            return expert.byKey.values().stream().filter(p -> p.evidence().id().equals(id)).findFirst()
                    .map(this::expertEntry).or(() -> Optional.of(evidenceEntry(evidence)));
        }
        if (actor == null || knowledge == null) return Optional.empty();
        try {
            return Optional.ofNullable(knowledge.evidence(actor, id)).map(CoachingLibraryService::evidenceEntry);
        } catch (ApiException ex) {
            if (ex.status() == HttpStatus.NOT_FOUND) return Optional.empty();
            throw ex;
        }
    }

    public Optional<Evidence> findEvidence(UUID id) {
        return Optional.ofNullable(expert.byId.get(id));
    }

    private Map<String, Double> queryWeights(List<String> terms) {
        var weights = new LinkedHashMap<String, Double>();
        for (String term : terms) {
            weights.put(term, 1.0);
            if (postings.containsKey(term) || !ENGLISH_WORD.matcher(term).matches()) continue;
            var pairs = Set.copyOf(CorpusData.bigrams(term));
            var counts = new HashMap<String, Integer>();
            for (String pair : pairs) {
                for (String word : wordsByBigram.getOrDefault(pair, Set.of())) counts.merge(word, 1, Integer::sum);
            }
            counts.forEach((word, count) -> {
                double dice = 2.0 * count / (pairs.size() + word.length() - 1);
                if (dice >= 0.55) weights.merge(word, 0.5 * dice, Math::max);
            });
        }
        weights.replaceAll((term, weight) -> weight * Math.log1p((publicEntries.size() + 1.0)
                / (postings.getOrDefault(term, Map.of()).size() + 1)));
        return weights;
    }

    private Map<UUID, Double> semanticScores(String query) {
        if (query.isEmpty() || publicEntries.isEmpty() || encoder == null || !encoder.configured()) return Map.of();
        try {
            double[] queryVector = encoder.encode(query, true);
            if (queryVector.length != BGE_DIMENSIONS) return Map.of();
            var scores = new HashMap<UUID, Double>();
            for (var entry : publicEntries.values()) {
                UUID id = entry.evidence().id();
                double[] vector = publicVectors.computeIfAbsent(id, k -> encoder.encode(
                        entry.title() + "\n" + entry.summary() + "\n" + entry.content(), false));
                if (vector.length != BGE_DIMENSIONS) continue;
                // LocalBge returns L2-normalized vectors, so the dot product is cosine similarity.
                double cosine = 0;
                for (int i = 0; i < BGE_DIMENSIONS; i++) cosine += queryVector[i] * vector[i];
                if (cosine > 0) scores.put(id, cosine);
            }
            return scores;
        } catch (RuntimeException | LinkageError unavailable) {
            return Map.of();
        }
    }

    private static Map<String, Integer> frequencies(LibraryEntry entry) {
        var tf = new HashMap<String, Integer>();
        count(tf, entry.title(), 5);
        count(tf, String.join(" ", entry.id(), entry.category(), String.join(" ", entry.topicTags()),
                String.join(" ", entry.jumpTags())), 4);
        count(tf, entry.summary(), 2);
        count(tf, entry.content(), 1);
        return tf;
    }

    private static void count(Map<String, Integer> tf, String text, int weight) {
        var matcher = WORD.matcher(CorpusData.normalize(text));
        while (matcher.find()) {
            String word = matcher.group();
            if (Character.UnicodeScript.of(word.codePointAt(0)) == Character.UnicodeScript.HAN
                    && word.codePointCount(0, word.length()) > 1) {
                CorpusData.bigrams(word).forEach(term -> tf.merge(term, weight, Integer::sum));
            } else {
                tf.merge(word, weight, Integer::sum);
            }
        }
    }

    private static List<UUID> ranked(Map<UUID, Double> scores) {
        return scores.keySet().stream().sorted(Comparator.<UUID>comparingDouble(scores::get).reversed()
                .thenComparing(Comparator.naturalOrder())).toList();
    }

    private static void fuse(Map<UUID, Double> fused, List<UUID> rank, double weight) {
        for (int i = 0; i < rank.size(); i++) fused.merge(rank.get(i), weight / (RRF_K + i + 1), Double::sum);
    }

    private static int facetFit(LibraryEntry entry, String category, String level) {
        return (!category.isEmpty() && category.equals(entry.category()) ? 1 : 0)
                + (!level.isEmpty() && entry.skillLevels().contains(level) ? 1 : 0);
    }

    private static String category(String value) {
        String normalized = CorpusData.normalize(value).replaceAll("[\\s-]+", "_");
        return switch (normalized) {
            case "跳跃", "跳跃技术", "跳跃力学" -> "jump_mechanics";
            case "连跳", "连跳搭配", "连跳编排" -> "combo_construction";
            case "体能", "体能分配", "体能节奏" -> "stamina_pacing";
            case "预案", "失误预案", "补救" -> "recovery_playbook";
            case "博客", "教练博客" -> "coaching_blogs";
            case "规则", "规则解读" -> "rules_explained";
            case "冠军案例", "冠军分析" -> "champion_case_studies";
            case "心理", "心理战术" -> "mental_tactics";
            case "装备", "冰面", "装备冰面" -> "equipment_ice_factors";
            default -> normalized;
        };
    }

    private static List<String> jumpGroups(String text) {
        return JUMP_GROUP.matcher(CorpusData.normalize(text)).results().map(m -> jumpTag(m.group())).distinct().toList();
    }

    private static String jumpTag(String value) {
        return String.join("+", Arrays.stream(CorpusData.normalize(value).split("\\s*\\+\\s*"))
                .map(ScoringService::normalizeJumpCode).toList());
    }

    private static List<String> expandJumps(List<String> tags) {
        var out = new LinkedHashSet<String>();
        for (String value : tags) {
            String tag = jumpTag(value);
            out.add(tag);
            Collections.addAll(out, tag.split("\\+"));
        }
        out.remove("");
        return List.copyOf(out);
    }

    private static String field(JsonNode row, String key) {
        return row.path(key).asText("").strip();
    }

    private static String excerpt(String text, List<String> terms, int length) {
        if (text.length() <= length) return text;
        String normalized = CorpusData.normalize(text);
        int hit = terms.stream().mapToInt(normalized::indexOf).filter(i -> i >= 0).min().orElse(0);
        int start = Math.min(text.length() - length, Math.max(0, hit - length / 4));
        return (start > 0 ? "…" : "") + text.substring(start, start + length).strip()
                + (start + length < text.length() ? "…" : "");
    }
}
