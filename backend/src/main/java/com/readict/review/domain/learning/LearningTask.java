package com.readict.review.domain.learning;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** The stable obligation and its last confirmed learning state. Group membership is separate. */
public record LearningTask(UUID id, Obligation obligation, Phase phase, Status status,
                           Qualification qualification, Observation firstObservation,
                           UUID completionEventId, Instant completedAt, Instant canceledAt) {
    public enum Kind { INITIAL, DUE }
    public enum Phase {
        N1(Kind.INITIAL), N2(Kind.INITIAL), N3(Kind.INITIAL),
        O1(Kind.DUE), O2(Kind.DUE), O3(Kind.DUE);

        private final Kind kind;

        Phase(Kind kind) {
            this.kind = kind;
        }

        public Kind kind() {
            return kind;
        }
    }
    public enum Status { OPEN, COMPLETED, CANCELED }
    public enum Eligibility { UNCHECKED, READY, BLOCKED }
    public enum Rating { GOOD, AGAIN }
    public enum Result { PASS, FAIL }

    public record Obligation(UUID userId, UUID favoriteId, Kind kind, long generation, Instant originalDueAt) {
        public Obligation {
            Objects.requireNonNull(userId);
            Objects.requireNonNull(favoriteId);
            Objects.requireNonNull(kind);
            if (kind == Kind.INITIAL ? generation != 0 || originalDueAt != null
                    : generation <= 0 || originalDueAt == null) {
                throw new IllegalArgumentException("Invalid learning obligation");
            }
        }
    }

    /** The reasons describe confirmed word-level blockers. The caller verifies that their evidence is current. */
    public record Qualification(Eligibility eligibility, Set<String> reasons) {
        public static final Qualification UNCHECKED = new Qualification(Eligibility.UNCHECKED, Set.of());
        public static final Qualification READY = new Qualification(Eligibility.READY, Set.of());

        public Qualification {
            Objects.requireNonNull(eligibility);
            reasons = Set.copyOf(reasons);
            if ((eligibility == Eligibility.BLOCKED) != !reasons.isEmpty()
                    || reasons.stream().anyMatch(String::isBlank)) {
                throw new IllegalArgumentException("Invalid qualification reasons");
            }
        }
    }

    public record Observation(Rating rating, Instant observedAt, UUID eventId) {
        public Observation {
            Objects.requireNonNull(rating);
            Objects.requireNonNull(observedAt);
            Objects.requireNonNull(eventId);
        }
    }

    public LearningTask {
        Objects.requireNonNull(id);
        Objects.requireNonNull(obligation);
        Objects.requireNonNull(phase);
        Objects.requireNonNull(status);
        Objects.requireNonNull(qualification);
        if (phase.kind() != obligation.kind()) {
            throw new IllegalArgumentException("Phase does not belong to the task kind");
        }

        Rating expectedRating = switch (phase) {
            case N1, N2, N3 -> null;
            case O1 -> status == Status.COMPLETED ? Rating.GOOD : null;
            case O2, O3 -> Rating.AGAIN;
        };
        if ((firstObservation == null ? null : firstObservation.rating()) != expectedRating
                || firstObservation != null && firstObservation.observedAt().isBefore(obligation.originalDueAt())) {
            throw new IllegalArgumentException("Invalid first review observation");
        }

        boolean validTerminal = switch (status) {
            case OPEN -> completionEventId == null && completedAt == null && canceledAt == null;
            case COMPLETED -> completionEventId != null && completedAt != null && canceledAt == null
                    && (phase == Phase.N3 || phase == Phase.O1 || phase == Phase.O3);
            case CANCELED -> completionEventId == null && completedAt == null && canceledAt != null;
        };
        if (!validTerminal || firstObservation != null && (
                completedAt != null && completedAt.isBefore(firstObservation.observedAt())
                || canceledAt != null && canceledAt.isBefore(firstObservation.observedAt()))
                || status == Status.COMPLETED && phase == Phase.O1
                && (!completedAt.equals(firstObservation.observedAt()) || !completionEventId.equals(firstObservation.eventId()))) {
            throw new IllegalArgumentException("Invalid terminal learning state");
        }
    }

    public static LearningTask open(UUID id, Obligation obligation, Qualification qualification) {
        return new LearningTask(id, obligation, obligation.kind() == Kind.INITIAL ? Phase.N1 : Phase.O1,
                Status.OPEN, qualification, null, null, null, null);
    }

    public LearningTask withQualification(Qualification currentQualification) {
        requireOpen();
        return new LearningTask(id, obligation, phase, status, currentQualification, firstObservation,
                null, null, null);
    }

    public LearningTask cancel(Instant at) {
        if (status != Status.OPEN) {
            return this;
        }
        return new LearningTask(id, obligation, phase, Status.CANCELED, qualification, firstObservation,
                null, null, Objects.requireNonNull(at));
    }

    void requireOpen() {
        if (status != Status.OPEN) {
            throw new IllegalStateException("Learning task is terminal");
        }
    }
}
