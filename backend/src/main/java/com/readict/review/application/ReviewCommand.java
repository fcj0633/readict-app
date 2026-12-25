package com.readict.review.application;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import com.readict.review.domain.learning.LearningTask.Kind;
import tools.jackson.databind.json.JsonMapper;

/** Constructed by the typed command adapter after transport payload validation. */
public record ReviewCommand(UUID requestId, Operation operation, UUID targetId, Map<String, ?> body) {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Set<String> GROUP_VERSION = Set.of("expectedGroupRevision");
    private static final Set<String> ANSWER_VERSIONS = Set.of("slotRevision", "attemptRevision", "answerRevision");

    public enum Action { SELECT_OPTION, SHOW_ANSWER, KNOW, DONT_KNOW }

    public enum Operation {
        PUT_PREFERENCES(false, Set.of("expectedUserVersion", "autoAudio", "zoneId")),
        START(false, Set.of("kind", "expectedUserVersion", "sourceKeys", "replaceGroupId")),
        RESUME(true, GROUP_VERSION), PAUSE(true, GROUP_VERSION), RETRY(true, GROUP_VERSION),
        SELECT(true, GROUP_VERSION), PUBLISH(true, Set.of("slotRevision")),
        REVEAL(true, Set.of("slotRevision", "attemptRevision", "action", "optionId")),
        CORRECT(true, ANSWER_VERSIONS), REOPEN(true, ANSWER_VERSIONS), SUBMIT(true, ANSWER_VERSIONS);

        private final boolean hasTarget;
        private final Set<String> fields;

        Operation(boolean hasTarget, Set<String> fields) {
            this.hasTarget = hasTarget;
            this.fields = fields;
        }
    }

    public ReviewCommand {
        Objects.requireNonNull(requestId);
        Objects.requireNonNull(operation);
        Objects.requireNonNull(body);
        if (operation.hasTarget != (targetId != null) || !operation.fields.containsAll(body.keySet())) {
            throw new IllegalArgumentException("Unexpected review command target or field");
        }

        var typed = new TreeMap<String, Object>();
        for (String field : operation.fields) {
            Object value = body.get(field);
            // Retain the field in the fingerprint of legacy preference requests.
            if ("zoneId".equals(field) && !body.containsKey(field)) continue;
            if ("sourceKeys".equals(field)) {
                if (!body.containsKey(field)) continue; // Preserve V14 fingerprints.
                if (body.get("kind") != Kind.INITIAL || !(value instanceof String keys) || keys.isEmpty()) {
                    throw new IllegalArgumentException("Only initial groups accept a non-empty source filter");
                }
                value = InitialSources.canonical(keys);
            } else if ("replaceGroupId".equals(field)) {
                if (!body.containsKey(field)) continue;
                if (body.get("kind") != Kind.INITIAL || !(value instanceof UUID)) {
                    throw new IllegalArgumentException("Only initial groups can switch sources");
                }
            } else validate(field, value);
            typed.put(field, value);
        }
        if (operation == Operation.REVEAL
                && ((typed.get("action") == Action.SELECT_OPTION) != (typed.get("optionId") != null))) {
            throw new IllegalArgumentException("Invalid option for reveal action");
        }
        body = Collections.unmodifiableMap(typed);
    }

    private static void validate(String field, Object value) {
        boolean valid = switch (field) {
            case "autoAudio" -> value instanceof Boolean;
            case "zoneId" -> value == null || value instanceof String;
            case "kind" -> value instanceof Kind;
            case "action" -> value instanceof Action;
            case "optionId" -> value == null || value instanceof UUID;
            default -> value instanceof Long version && version >= 0;
        };
        if (!valid) {
            throw new IllegalArgumentException("Invalid review command field: " + field);
        }
    }

    public String sourceKeys() {
        return body.containsKey("sourceKeys") ? (String) body.get("sourceKeys") : "";
    }

    public UUID replaceGroupId() {
        return (UUID) body.get("replaceGroupId");
    }

    public byte[] fingerprint() {
        var canonical = JSON.createObjectNode().put("protocolVersion", 1).put("operation", operation.name());
        canonical.put("targetId", targetId == null ? null : targetId.toString());
        var fields = canonical.putObject("body");
        body.forEach((key, value) -> {
            if (value instanceof Boolean flag) {
                fields.put(key, flag);
            } else {
                fields.put(key, value == null ? null : value instanceof Enum<?> code ? code.name() : value.toString());
            }
        });
        try {
            return MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(canonical));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }
}
