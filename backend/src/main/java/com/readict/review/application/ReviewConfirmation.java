package com.readict.review.application;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import com.readict.review.application.ReviewCommand.Operation;
import com.readict.review.domain.learning.LearningTask.Result;
import com.readict.review.infrastructure.persistence.ReviewRows;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The original safe confirmation. Current resources are read independently by the caller. */
public record ReviewConfirmation(UUID requestId, Operation operation, Instant confirmedAt,
                                 long userVersion, Facts facts) {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public enum Outcome {
        APPLIED, REUSED_GROUP, REUSED_SLOT, REUSED_EXERCISE, ALREADY_TERMINAL, NO_DUE_WORK, BLOCKED_ONLY
    }

    public record FormalPractice(UUID eventId, long groupSeq, Result result, boolean taskCompleted) {
        public FormalPractice {
            Objects.requireNonNull(eventId);
            Objects.requireNonNull(result);
            if (groupSeq <= 0 || taskCompleted && result != Result.PASS) {
                throw new IllegalArgumentException("Invalid formal practice confirmation");
            }
        }
    }

    public record Facts(Outcome outcome, UUID groupId, UUID taskId, UUID exerciseId, FormalPractice formal) {
        public Facts {
            Objects.requireNonNull(outcome);
            if (formal != null && (groupId == null || taskId == null || exerciseId == null)) {
                throw new IllegalArgumentException("Missing formal practice references");
            }
        }
    }

    public ReviewConfirmation {
        Objects.requireNonNull(requestId);
        Objects.requireNonNull(operation);
        Objects.requireNonNull(confirmedAt);
        Objects.requireNonNull(facts);
        if (userVersion < 0 || (operation == Operation.SUBMIT) != (facts.formal() != null)) {
            throw new IllegalArgumentException("Invalid confirmation for operation");
        }
    }

    ReviewRows.Receipt receipt(UUID userId, byte[] fingerprint) {
        var json = JSON.createObjectNode().put("schemaVersion", 1).put("result", facts.outcome().name())
                .put("userVersion", Long.toString(userVersion));
        FormalPractice formal = facts.formal();
        if (formal != null) {
            json.put("groupSeq", Long.toString(formal.groupSeq())).put("formalResult", formal.result().name())
                    .put("taskCompleted", formal.taskCompleted());
        }
        return new ReviewRows.Receipt(userId, requestId, operation.name(), fingerprint, facts.groupId(),
                facts.taskId(), facts.exerciseId(), formal == null ? null : formal.eventId(),
                JSON.writeValueAsString(json), confirmedAt);
    }

    static ReviewConfirmation fromReceipt(ReviewRows.Receipt row) {
        try {
            var json = JSON.readTree(row.confirmationJson());
            boolean formal = row.formalEventId() != null;
            if (json == null || !json.isObject() || !json.path("schemaVersion").isIntegralNumber()
                    || !"1".equals(json.path("schemaVersion").asText()) || json.size() != (formal ? 6 : 3)
                    || formal && !json.path("taskCompleted").isBoolean()) {
                throw new IllegalArgumentException("Invalid review receipt JSON shape");
            }
            var practice = formal ? new FormalPractice(row.formalEventId(), decimal(json, "groupSeq"),
                    Result.valueOf(string(json, "formalResult")), json.path("taskCompleted").asBoolean()) : null;
            var facts = new Facts(Outcome.valueOf(string(json, "result")), row.groupId(), row.taskId(),
                    row.exerciseId(), practice);
            return new ReviewConfirmation(row.requestId(), Operation.valueOf(row.operation()), row.confirmedAt(),
                    decimal(json, "userVersion"), facts);
        } catch (JacksonException | IllegalArgumentException ex) {
            throw new InvalidReceiptException(ex);
        }
    }

    private static String string(JsonNode json, String field) {
        var node = json.path(field);
        if (!node.isString()) {
            throw new IllegalArgumentException("Invalid review receipt field");
        }
        return node.asText();
    }

    private static long decimal(JsonNode json, String field) {
        String text = string(json, field);
        long number = Long.parseLong(text);
        if (number < 0 || !Long.toString(number).equals(text)) {
            throw new IllegalArgumentException("Invalid review receipt decimal");
        }
        return number;
    }

    static final class InvalidReceiptException extends RuntimeException {
        InvalidReceiptException(Throwable cause) {
            super("Stored review confirmation cannot be read", cause);
        }
    }
}
