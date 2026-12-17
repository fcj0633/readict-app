package com.readict.review.infrastructure.persistence;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** Persistence snapshots. Status codes and JSON documents are interpreted by the owning use cases. */
public final class ReviewRows {
    private ReviewRows() {}

    public record UserState(
            UUID userId, String zoneId, boolean autoAudio, long version, Instant createdAt,
            Instant updatedAt
    ) {}

    public record Source(UUID favoriteId, String sourceKey, String title) {}
    public record Candidate(UUID favoriteId, Instant createdAt, Instant sortAt) {}

    public record Profile(
            UUID favoriteId, UUID userId, String lifecycle, Instant favoriteCreatedAt,
            Instant firstCompletedAt, UUID firstCompletionEventId, Instant revokedAt, long revision
    ) {}

    public record Task(
            UUID id, UUID userId, UUID favoriteId, String kind, long planGeneration,
            Instant originalDueAt, String phase, String status, Integer firstRating,
            Instant firstObservedAt, UUID firstEventId, String eligibility, String blockReasons,
            String eligibilityBasis, Instant checkedAt, UUID completedEventId, Instant completedAt,
            Instant canceledAt, long revision, Instant createdAt, Instant updatedAt
    ) {}

    public record Plan(
            UUID favoriteId, UUID userId, long generation, String modelVersion,
            String duePolicyVersion, double stability, double difficulty, String modelState,
            Integer modelStep, int modelCardId, Instant lastReviewAt, Instant rawDueAt,
            Instant actualDueAt, UUID lastCompletionEventId, long revision, Instant updatedAt
    ) {}

    public record Group(
            UUID id, UUID userId, String kind, String status, int originalSize, long practiceSeq,
            long errorCount, long waitHighWater, UUID slotTaskId, UUID slotExerciseId,
            long slotRevision, long revision, String outcome, String settlementJson,
            Instant endedAt, Instant createdAt, Instant updatedAt
    ) {}

    public record Member(
            UUID groupId, UUID taskId, UUID userId, UUID favoriteId, int initialPosition,
            long waitOrder, Long lastPracticeSeq, String disposition, boolean holdsTask
    ) {}

    public record Exercise(
            UUID id, UUID userId, UUID groupId, UUID taskId, UUID favoriteId, String phase,
            String status, String questionType, String fallbackReason, UUID datasetId,
            long activeVersion, String ruleVersion, long slotRevision, long attemptRevision,
            long answerRevision, String frozenPayload, UUID correctOptionId, UUID exampleId,
            byte[] exampleDigest, UUID selectedOptionId, String provisionalResult,
            Instant createdAt, Instant updatedAt, Instant closedAt
    ) {}

    public record Event(
            UUID id, UUID userId, UUID exerciseId, UUID groupId, UUID taskId, UUID favoriteId,
            long groupSeq, String phase, String result, long attemptRevision, long answerRevision,
            Instant occurredAt, String completionKind, LocalDate learningDate, String learningZone,
            Integer longTermRating, Instant observedAt, Long producedGeneration, String planSnapshot
    ) {}

    public record Receipt(
            UUID userId, UUID requestId, String operation, byte[] requestHash, UUID groupId,
            UUID taskId, UUID exerciseId, UUID formalEventId, String confirmationJson,
            Instant confirmedAt
    ) {}
}
