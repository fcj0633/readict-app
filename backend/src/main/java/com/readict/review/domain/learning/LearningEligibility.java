package com.readict.review.domain.learning;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import com.readict.review.domain.learning.LearningTask.Kind;
import com.readict.review.domain.learning.LearningTask.Obligation;
import com.readict.review.domain.learning.LearningTask.Qualification;
import com.readict.review.domain.learning.LearningTask.Status;

/** Classifies an already-owned favorite from verified lifecycle evidence. */
public final class LearningEligibility {
    private LearningEligibility() {}

    public enum Lifecycle { NEW, LEARNED }
    public enum Availability { NO_OBLIGATION, UNKNOWN, PENDING }

    public record Profile(UUID userId, UUID favoriteId, Lifecycle lifecycle, Instant firstCompletedAt,
                          UUID firstCompletionEventId, Instant revokedAt) {
        public boolean reliable() {
            return userId != null && favoriteId != null && lifecycle != null && (lifecycle == Lifecycle.NEW
                    ? firstCompletedAt == null && firstCompletionEventId == null
                    : firstCompletedAt != null && firstCompletionEventId != null);
        }
    }

    /** Other plan invariants are checked by the provider before making this evidence available. */
    public record DueEvidence(long generation, Instant actualDueAt) {
        public DueEvidence {
            if (generation <= 0) {
                throw new IllegalArgumentException("Plan generation must be positive");
            }
            Objects.requireNonNull(actualDueAt);
        }
    }

    public record Assessment(Availability availability, Obligation obligation, Qualification qualification) {}

    public static Assessment assess(Profile profile, LearningTask openTask, DueEvidence plan, Instant now) {
        Objects.requireNonNull(now);
        if (profile == null || !profile.reliable()) {
            return empty(Availability.UNKNOWN);
        }
        if (profile.revokedAt() != null) {
            return empty(Availability.NO_OBLIGATION);
        }
        Kind kind = profile.lifecycle() == Lifecycle.NEW ? Kind.INITIAL : Kind.DUE;
        if (openTask != null) {
            var obligation = openTask.obligation();
            if (openTask.status() != Status.OPEN || kind != obligation.kind()
                    || !profile.userId().equals(obligation.userId())
                    || !profile.favoriteId().equals(obligation.favoriteId())
                    || kind == Kind.INITIAL && plan != null) {
                return empty(Availability.UNKNOWN);
            }
            var qualification = openTask.qualification();
            if (kind == Kind.DUE && (plan == null || plan.generation() != obligation.generation()
                    || !plan.actualDueAt().equals(obligation.originalDueAt()))
                    && qualification.eligibility() == LearningTask.Eligibility.READY) {
                qualification = Qualification.UNCHECKED;
            }
            return new Assessment(Availability.PENDING, obligation, qualification);
        }
        if (kind == Kind.INITIAL) {
            return plan == null ? pending(profile, kind, 0, null) : empty(Availability.UNKNOWN);
        }
        if (plan == null) {
            return empty(Availability.UNKNOWN);
        }
        return now.isBefore(plan.actualDueAt()) ? empty(Availability.NO_OBLIGATION)
                : pending(profile, kind, plan.generation(), plan.actualDueAt());
    }

    private static Assessment pending(Profile profile, Kind kind, long generation, Instant dueAt) {
        return new Assessment(Availability.PENDING,
                new Obligation(profile.userId(), profile.favoriteId(), kind, generation, dueAt), Qualification.UNCHECKED);
    }

    private static Assessment empty(Availability availability) {
        return new Assessment(availability, null, null);
    }
}
