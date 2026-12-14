package com.skatingcoach.planning;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.skatingcoach.access.CurrentActor;
import com.skatingcoach.api.ApiException;
import com.skatingcoach.persistence.TenantJdbc;
import com.skatingcoach.scoring.RuleProfileRegistry;
import com.skatingcoach.scoring.ScoringModels;
import com.skatingcoach.scoring.ScoringService;
import com.skatingcoach.video.VideoJobs;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import static com.skatingcoach.planning.PlanModels.*;

@Service
public class PlanService {
    private final JdbcTemplate jdbc;
    private final TenantJdbc tenant;
    private final ObjectMapper mapper;
    private final PlanBodyProjector projector;
    private final ScoringService scoring = new ScoringService();
    private final RuleProfileRegistry ruleProfiles;

    private final VideoJobs videos;

    @Autowired
    public PlanService(JdbcTemplate jdbc, TenantJdbc tenant, ObjectMapper mapper, PlanBodyProjector projector,
                       VideoJobs videos, RuleProfileRegistry ruleProfiles) {
        this.jdbc = jdbc;
        this.tenant = tenant;
        this.mapper = mapper;
        this.projector = projector;
        this.videos = videos;
        this.ruleProfiles = ruleProfiles;
    }

    public PlanService(JdbcTemplate jdbc, TenantJdbc tenant, ObjectMapper mapper, PlanBodyProjector projector, VideoJobs videos) {
        this(jdbc, tenant, mapper, projector, videos, new RuleProfileRegistry());
    }

    public List<PlanView> list(CurrentActor actor) {
        return tenant.read(actor, () -> jdbc.query("SELECT * FROM saved_plan WHERE athlete_id=? ORDER BY updated_at DESC",
                this::map, actor.athleteId()));
    }

    public PlanView get(CurrentActor actor, UUID id) { return tenant.read(actor, () -> require(actor, id)); }

    public PlanEditPreview.Result previewEdit(CurrentActor actor, UUID id, PlanEditPreview.Input input) {
        if (input == null || input.expectedRevision() == null)
            throw new ApiException(HttpStatus.BAD_REQUEST, "VERSION_REQUIRED", "修改预览需要当前方案版本。");
        return tenant.read(actor, () -> {
            PlanView saved = require(actor, id);
            if (saved.revision() != input.expectedRevision()) throw stale();
            requireCurrentContext(saved);
            JsonNode body = projector.project(saved.body());
            if (!body.path("elements").isArray() || (saved.kind() == Kind.RECOVERY && !body.path("completedPrefix").isArray()))
                throw new ApiException(HttpStatus.BAD_REQUEST, "PLAN_LAYOUT_INVALID", "原方案缺少可验证的动作。");
            if (saved.kind() == Kind.RECOVERY) {
                if (!body.path("sourcePlanId").isTextual())
                    throw new ApiException(HttpStatus.BAD_REQUEST, "RECOVERY_CONTEXT_REQUIRED", "原预案缺少主方案引用。");
                PlanView source = requireMainSource(actor, UUID.fromString(body.path("sourcePlanId").asText()));
                requireCurrentContext(source);
                if (body.path("sourcePlanRevision").isIntegralNumber() &&
                        body.path("sourcePlanRevision").asLong() != source.revision()) throw stale();
            }
            List<ScoringModels.Element> rows = mapper.convertValue(body.path("elements"), new TypeReference<>() {});
            List<ScoringModels.Element> prefix = saved.kind() != Kind.RECOVERY ? List.of()
                    : mapper.convertValue(body.path("completedPrefix"), new TypeReference<>() {});
            var snapshot = body.path("ruleSet").isObject() ? mapper.convertValue(body.path("ruleSet"), ScoringModels.RuleSet.class) : null;
            var selection = body.path("selection").isObject() ? mapper.convertValue(body.path("selection"), ScoringModels.SelectionPolicy.class) : null;
            var resolved = ruleProfiles.resolveForScoring(body.path("ruleProfileId").asText(null), snapshot);
            Integer split = body.path("secondHalfStartIndex").isIntegralNumber() ? body.path("secondHalfStartIndex").asInt() : null;
            return PlanEditPreview.preview(id, saved.revision(), rows, prefix, resolved, selection, split, input);
        });
    }

    public PlanView create(CurrentActor actor, PlanInput input) {
        return tenant.write(actor, () -> {
            PlanView existing = createdByRequest(actor, input.requestId(), input.kind());
            return existing != null ? existing : insert(actor, input);
        });
    }

    // All create paths hold TenantJdbc's athlete write lock through lookup and insert.
    private PlanView createdByRequest(CurrentActor actor, UUID requestId, Kind kind) {
        if (requestId == null) return null;
        var rows = jdbc.query("SELECT * FROM saved_plan WHERE athlete_id=? AND request_id=?",
                this::map, actor.athleteId(), requestId);
        if (rows.isEmpty()) return null;
        var plan = rows.get(0);
        if (plan.kind() != kind) throw requestConflict();
        return plan;
    }

    private ApiException requestConflict() {
        return new ApiException(HttpStatus.CONFLICT, "PLAN_REQUEST_CONFLICT", "该请求编号已用于其他方案。");
    }

    private PlanView insert(CurrentActor actor, PlanInput input) {
        JsonNode body = validateBody(actor, input.kind(), input.body());
        UUID id = UUID.randomUUID();
        return jdbc.queryForObject("""
                INSERT INTO saved_plan(id,athlete_id,title,kind,revision,body,request_id,created_at,updated_at)
                VALUES (?,?,?,?,1,?::jsonb,?,now(),now()) RETURNING *
                """, this::map, id, actor.athleteId(), input.title(), input.kind().name(), json(body), input.requestId());
    }

    public PlanView update(CurrentActor actor, UUID id, PlanInput input) {
        if (input.expectedRevision() == null) throw new ApiException(HttpStatus.BAD_REQUEST, "VERSION_REQUIRED", "编辑需要携带当前方案版本。");
        return tenant.write(actor, () -> {
            PlanView existing = require(actor, id);
            if (existing.revision() != input.expectedRevision()) throw stale();
            if (existing.kind() != input.kind()) throw new ApiException(HttpStatus.CONFLICT, "PLAN_KIND_FIXED", "请为不同类型另建方案。");
            ObjectNode body = validateBody(actor, input.kind(), input.body());
            if (existing.kind() == Kind.RECOVERY) {
                ObjectNode savedBody = projector.project(existing.body());
                if (!savedBody.path("completedPrefix").equals(body.path("completedPrefix"))
                        || !savedBody.path("sourcePlanId").equals(body.path("sourcePlanId"))) {
                    throw new ApiException(HttpStatus.CONFLICT, "ACTUAL_PREFIX_LOCKED", "该预案已发生的动作已冻结；修正失误情境请创建新预案。");
                }
                // The baseline belongs to the original failure scenario; ordinary layout edits cannot rewrite it.
                JsonNode baseline = savedBody.get("recoveryBaseline");
                if (baseline == null) body.remove("recoveryBaseline");
                else body.set("recoveryBaseline", baseline);
                JsonNode mergeBase = savedBody.get("recoveryMergeBase");
                if (mergeBase == null) body.remove("recoveryMergeBase");
                else body.set("recoveryMergeBase", mergeBase);
                JsonNode version = existing.body().get("sourcePlanRevision");
                if (version == null) body.remove("sourcePlanRevision");
                else {
                    // TenantJdbc.write serializes writes for this athlete. Compare the immutable
                    // stored source, not a revision supplied by a device that may have been offline.
                    UUID sourceId = UUID.fromString(savedBody.path("sourcePlanId").asText());
                    if (requireMainSource(actor, sourceId).revision() != version.asLong()) throw stale();
                    body.set("sourcePlanRevision", version);
                }
            }
            List<PlanView> updated = jdbc.query("""
                    UPDATE saved_plan SET title=?, body=?::jsonb, revision=revision+1, context_invalidated=false, updated_at=now()
                    WHERE id=? AND athlete_id=? AND revision=? RETURNING *
                    """, this::map, input.title(), json(body), id, actor.athleteId(), input.expectedRevision());
            if (updated.isEmpty()) throw stale();
            return updated.get(0);
        });
    }

    public RecoveryView recovery(CurrentActor actor, UUID id, RecoveryInput input) {
        return tenant.write(actor, () -> {
            PlanView original = requireMainSource(actor, id);
            PlanView existing = createdByRequest(actor, input.requestId(), Kind.RECOVERY);
            if (existing != null) {
                if (!id.toString().equals(existing.body().path("sourcePlanId").asText())) throw requestConflict();
                requireCurrentContext(existing);
                ObjectNode saved = existing.body().deepCopy();
                saved.set("proposedElements", saved.get("elements"));
                var request = mapper.convertValue(saved, ScoringModels.RecoveryRequest.class);
                var mode = ruleProfiles.resolveForScoring(request.ruleProfileId(), request.ruleSet()).scoreMode();
                return new RecoveryView(existing, scoring.evaluateRecovery(request).evaluation().withScoreMode(mode));
            }
            if (original.revision() != input.expectedRevision()) throw stale();
            requireCurrentContext(original);
            String profileId = input.ruleProfileId();
            if ((profileId == null || profileId.isBlank()) && original.body().path("ruleProfileId").isTextual()) {
                profileId = original.body().path("ruleProfileId").asText();
            }
            Integer splitIdx = input.secondHalfStartIndex();
            if (splitIdx == null && original.body().path("secondHalfStartIndex").isIntegralNumber()) {
                splitIdx = original.body().path("secondHalfStartIndex").asInt();
            }
            var supplied = input.ruleSet();
            if (supplied == null && original.body().path("ruleSet").isObject()) {
                supplied = mapper.convertValue(original.body().get("ruleSet"), ScoringModels.RuleSet.class);
            }
            var resolved = ruleProfiles.resolveForScoring(profileId, supplied);
            if (ruleProfiles.isCustomSnapshot(supplied)) profileId = resolved.profile().id();
            var effectiveRuleSet = supplied != null ? resolved.ruleSet()
                    : (profileId != null && !profileId.isBlank() ? resolved.ruleSet() : null);
            var recovery = scoring.evaluateRecovery(new ScoringModels.RecoveryRequest(input.completedPrefix(),
                    input.proposedElements(), effectiveRuleSet, input.selection(), profileId, splitIdx));
            if (!recovery.prefixPreserved()) throw prefixChanged();
            ObjectNode body = mapper.createObjectNode();
            body.set("elements", mapper.valueToTree(input.proposedElements()));
            body.set("completedPrefix", mapper.valueToTree(input.completedPrefix()));
            body.set("ruleSet", mapper.valueToTree(effectiveRuleSet));
            body.set("selection", mapper.valueToTree(input.selection()));
            if (profileId != null && !profileId.isBlank()) body.put("ruleProfileId", profileId);
            if (splitIdx != null) body.put("secondHalfStartIndex", splitIdx);
            body.put("sourcePlanId", id.toString());
            if(input.videoReview()!=null) body.set("videoReview",mapper.valueToTree(input.videoReview()));
            body.put("sourcePlanRevision", original.revision());
            body.put("failureDescription", input.failureDescription() == null ? "" : input.failureDescription());
            if (input.notes() != null) body.put("notes", input.notes());
            if (input.recoveryBaseline() != null) body.set("recoveryBaseline", input.recoveryBaseline());
            if (input.recoveryMergeBase() != null) body.set("recoveryMergeBase", input.recoveryMergeBase());
            String title = input.title() == null || input.title().isBlank() ? original.title() + " · 失误预案" : input.title();
            PlanView saved = insert(actor, new PlanInput(title, Kind.RECOVERY, body, null, input.requestId()));
            return new RecoveryView(saved, recovery.evaluation().withScoreMode(resolved.scoreMode()));
        });
    }

    private ObjectNode validateBody(CurrentActor actor, Kind kind, JsonNode proposed) {
        ObjectNode body = projector.project(proposed);
        restoreCustomProfileId(body);
        if(body.has("videoReview")) videos.reviewedEvidence(actor,mapper.convertValue(body.get("videoReview"),VideoJobs.ReviewRef.class));
        if (kind == Kind.MAIN) {
            body.remove("recoveryBaseline");
            body.remove("recoveryMergeBase");
        }
        if (kind == Kind.RECOVERY) {
            if (!body.has("completedPrefix") && body.has("actualPrefix")) body.set("completedPrefix", body.get("actualPrefix"));
            if (!body.path("completedPrefix").isArray() || !body.path("elements").isArray() || !body.path("sourcePlanId").isTextual()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "RECOVERY_CONTEXT_REQUIRED", "预案需要保存主方案引用和已经发生的动作。");
            }
            requireCurrentContext(requireMainSource(actor, UUID.fromString(body.path("sourcePlanId").asText())));
            JsonNode prefix = body.path("completedPrefix");
            JsonNode elements = body.path("elements");
            if (prefix.size() > elements.size()) throw prefixChanged();
            for (int i = 0; i < prefix.size(); i++) {
                if (!prefix.get(i).equals(elements.get(i))) throw prefixChanged();
            }
        }
        return body;
    }

    private void restoreCustomProfileId(JsonNode body) {
        if (!(body instanceof ObjectNode object) || !object.path("ruleSet").isObject()) return;
        var stored = mapper.convertValue(object.get("ruleSet"), ScoringModels.RuleSet.class);
        if (ruleProfiles.isCustomSnapshot(stored)) object.put("ruleProfileId", stored.id());
    }

    private PlanView requireMainSource(CurrentActor actor, UUID id) {
        PlanView source = require(actor, id);
        if (source.kind() != Kind.MAIN) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MAIN_PLAN_REQUIRED", "失误预案必须关联主编排，不能关联另一份预案。");
        }
        return source;
    }

    private PlanView require(CurrentActor actor, UUID id) {
        List<PlanView> found = jdbc.query("SELECT * FROM saved_plan WHERE id=? AND athlete_id=?", this::map, id, actor.athleteId());
        if (found.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND, "PLAN_NOT_FOUND", "找不到该方案。");
        return found.get(0);
    }

    private PlanView map(ResultSet rs, int row) throws SQLException {
        try {
            JsonNode body = mapper.readTree(rs.getString("body"));
            restoreCustomProfileId(body);
            return new PlanView(rs.getObject("id", UUID.class), rs.getString("title"), Kind.valueOf(rs.getString("kind")),
                    rs.getLong("revision"), body, rs.getTimestamp("created_at").toInstant(),
                    rs.getTimestamp("updated_at").toInstant(), rs.getBoolean("context_invalidated"));
        } catch (JsonProcessingException error) { throw new IllegalStateException("Stored plan JSON is invalid", error); }
    }

    private String json(JsonNode body) { return body.toString(); }
    public static void requireCurrentContext(PlanView plan) {
        if (plan.contextInvalidated()) throw new ApiException(HttpStatus.CONFLICT, "SOURCE_REVOKED",
                "这份方案的部分来源已撤回，请读取最新内容并明确重新保存当前编排，再继续分析。");
    }
    private ApiException stale() { return new ApiException(HttpStatus.CONFLICT, "STALE_VERSION", "方案已在其他操作中更新，请读取最新版本后合并。"); }
    private ApiException prefixChanged() { return new ApiException(HttpStatus.CONFLICT, "ACTUAL_PREFIX_CHANGED", "预案不能改写已实际发生的动作。"); }
}
