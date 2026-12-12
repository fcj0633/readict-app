package com.readict.review.infrastructure.persistence;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import com.readict.review.domain.memory.MemoryPlan;
import com.readict.review.domain.memory.MemoryPlan.Snapshot;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The documented plan_snapshot v1. This format is independent of third-party Card JSON. */
public final class CompletionPlanSnapshot {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final DateTimeFormatter UTC_MILLIS = new DateTimeFormatterBuilder().appendInstant(3).toFormatter();
    private static final Set<String> FIELDS = Set.of("schemaVersion", "generation", "consumedGeneration", "modelVersion",
            "duePolicyVersion", "configDigest", "stability", "difficulty", "modelState", "modelStep", "modelCardId",
            "lastReviewAt", "rawDue", "actualDue", "previousCompletionEventId");

    private CompletionPlanSnapshot() {}

    public static String encode(Snapshot snapshot) {
        var state = snapshot.state();
        var json = JSON.createObjectNode().put("schemaVersion", 1).put("generation", snapshot.generation());
        if (snapshot.consumedGeneration() == null) json.putNull("consumedGeneration");
        else json.put("consumedGeneration", snapshot.consumedGeneration().longValue());
        json.put("modelVersion", snapshot.modelVersion()).put("duePolicyVersion", snapshot.duePolicyVersion())
                .put("configDigest", snapshot.configDigest()).put("stability", state.stability())
                .put("difficulty", state.difficulty()).put("modelState", state.cardState()).putNull("modelStep")
                .put("modelCardId", state.cardId()).put("lastReviewAt", UTC_MILLIS.format(state.lastReviewAt()))
                .put("rawDue", UTC_MILLIS.format(state.rawDue())).put("actualDue", UTC_MILLIS.format(snapshot.actualDue()))
                .put("previousCompletionEventId", snapshot.previousCompletionEventId() == null ? null
                        : snapshot.previousCompletionEventId().toString());
        return JSON.writeValueAsString(json);
    }

    public static Snapshot decode(String value) {
        try {
            var json = JSON.readTree(value);
            var fields = new HashSet<String>();
            if (json == null || !json.isObject()) throw invalid();
            json.propertyNames().forEach(fields::add);
            if (!FIELDS.equals(fields) || integer(json.path("schemaVersion")) != 1
                    || !json.path("modelStep").isNull()) throw invalid();
            var raw = new MemoryPlan.State(number(json.path("stability")), number(json.path("difficulty")),
                    string(json.path("modelState")), null, Math.toIntExact(integer(json.path("modelCardId"))),
                    time(json.path("lastReviewAt")), time(json.path("rawDue")));
            var consumed = json.path("consumedGeneration");
            var previous = json.path("previousCompletionEventId");
            return new Snapshot(integer(json.path("generation")), consumed.isNull() ? null : integer(consumed),
                    string(json.path("modelVersion")), string(json.path("duePolicyVersion")), string(json.path("configDigest")),
                    raw, time(json.path("actualDue")), previous.isNull() ? null : UUID.fromString(string(previous)));
        } catch (JacksonException | IllegalArgumentException | java.time.DateTimeException | ArithmeticException bad) {
            throw invalid();
        }
    }

    public static ReviewRows.Plan row(UUID userId, UUID favoriteId, UUID eventId, Snapshot snapshot, long revision, Instant at) {
        MemoryPlan.requireMillis(at);
        var state = snapshot.state();
        return new ReviewRows.Plan(favoriteId, userId, snapshot.generation(), snapshot.modelVersion(),
                snapshot.duePolicyVersion(), state.stability(), state.difficulty(), state.cardState(), state.step(), state.cardId(),
                state.lastReviewAt(), state.rawDue(), snapshot.actualDue(), eventId, revision, at);
    }

    public static boolean matches(ReviewRows.Plan plan, ReviewRows.Event event, Snapshot snapshot) {
        return plan != null && plan.revision() > 0 && Objects.equals(plan.userId(), event.userId())
                && Objects.equals(plan.favoriteId(), event.favoriteId())
                && plan.equals(row(event.userId(), event.favoriteId(), event.id(), snapshot, plan.revision(), plan.updatedAt()));
    }

    private static Instant time(JsonNode node) {
        String value = string(node);
        Instant time = Instant.parse(value);
        if (!value.equals(UTC_MILLIS.format(time))) throw invalid();
        return time;
    }

    private static long integer(JsonNode node) {
        if (!node.isIntegralNumber() || !node.canConvertToLong()) throw invalid();
        return node.asLong();
    }

    private static double number(JsonNode node) {
        if (!node.isNumber()) throw invalid();
        return node.asDouble();
    }

    private static String string(JsonNode node) {
        if (!node.isString()) throw invalid();
        return node.asText();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid plan_snapshot v1");
    }
}
