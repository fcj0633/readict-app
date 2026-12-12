package com.readict.review.application;

import java.time.DateTimeException;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import com.readict.review.domain.learning.LearningTask;
import com.readict.review.domain.learning.LearningTask.Eligibility;
import com.readict.review.domain.learning.LearningTask.Kind;
import com.readict.review.domain.learning.LearningTask.Phase;
import com.readict.review.domain.learning.LearningTask.Rating;
import com.readict.review.domain.learning.LearningTask.Status;
import com.readict.review.domain.learning.LearningTransition.LongTermCompletionIntent;
import com.readict.review.domain.memory.MemoryModel;
import com.readict.review.domain.memory.MemoryPlan;
import com.readict.review.domain.memory.MemoryPlan.Snapshot;
import com.readict.review.domain.memory.ReviewDuePolicy;
import com.readict.review.infrastructure.persistence.ReviewRows;
import org.springframework.stereotype.Component;

/** Pure calculation and guards. The confirmed event and its plan are saved by the caller's transaction. */
@Component
public class LongTermCompletion {
    private final MemoryModel model;

    public LongTermCompletion(MemoryModel model) {
        this.model = model;
    }

    public enum Reason { INVALID_COMPLETION, STALE_PLAN, UNSUPPORTED_MODEL, MODEL_FAILURE }

    public static final class Failure extends RuntimeException {
        private final Reason reason;

        Failure(Reason reason) {
            this(reason, null);
        }

        Failure(Reason reason, Throwable cause) {
            super(reason.name(), cause);
            this.reason = reason;
        }

        public Reason reason() { return reason; }
    }

    public record Proposal(UUID userId, UUID favoriteId, UUID taskId, UUID eventId, Snapshot snapshot) {}

    boolean supports(Snapshot snapshot) {
        return model.version().equals(snapshot.modelVersion()) && model.configDigest().equals(snapshot.configDigest())
                && ReviewDuePolicy.VERSION.equals(snapshot.duePolicyVersion());
    }

    int maximumInterval() { return model.maximumInterval(); }

    public Proposal calculate(LongTermCompletionIntent intent, LearningTask task, ReviewRows.Profile profile,
                              MemoryPlan previous, Long expectedPlanRevision) {
        validateIntent(intent, task, profile);
        boolean initial = intent.kind() == Kind.INITIAL;
        long generation;
        if (initial) {
            require(previous == null && expectedPlanRevision == null && intent.expectedGeneration() == null
                    && intent.originalDueAt() == null, Reason.STALE_PLAN);
            generation = 1;
        } else {
            require(previous != null && Objects.equals(previous.revision(), expectedPlanRevision)
                    && previous.userId().equals(intent.userId()) && previous.favoriteId().equals(intent.favoriteId())
                    && Objects.equals(previous.snapshot().generation(), intent.expectedGeneration())
                    && previous.snapshot().generation() == task.obligation().generation()
                    && previous.snapshot().actualDue().equals(intent.originalDueAt()), Reason.STALE_PLAN);
            require(supports(previous.snapshot()), Reason.UNSUPPORTED_MODEL);
            require(previous.snapshot().state().hasNativeInterval(model.maximumInterval())
                    && previous.isDueAt(intent.observedAt())
                    && !intent.observedAt().isBefore(previous.snapshot().state().lastReviewAt())
                    && !previous.eventId().equals(intent.finalEventId()), Reason.INVALID_COMPLETION);
            try {
                generation = Math.incrementExact(previous.snapshot().generation());
            } catch (ArithmeticException overflow) {
                throw new Failure(Reason.INVALID_COMPLETION, overflow);
            }
        }
        MemoryPlan.State next;
        try {
            next = model.review(initial ? null : previous.snapshot().state(), intent.rating(), intent.observedAt());
        } catch (RuntimeException failure) {
            throw new Failure(Reason.MODEL_FAILURE, failure);
        }
        require(next != null && next.lastReviewAt().equals(intent.observedAt())
                && next.hasNativeInterval(model.maximumInterval()), Reason.MODEL_FAILURE);
        try {
            Instant due = ReviewDuePolicy.actualDue(intent.kind(), intent.rating(), next.rawDue(), intent.completedAt());
            var snapshot = new Snapshot(generation, intent.expectedGeneration(), model.version(), ReviewDuePolicy.VERSION,
                    model.configDigest(), next, due, initial ? null : previous.eventId());
            return new Proposal(intent.userId(), intent.favoriteId(), intent.taskId(), intent.finalEventId(), snapshot);
        } catch (DateTimeException | IllegalArgumentException failure) {
            throw new Failure(Reason.INVALID_COMPLETION, failure);
        }
    }

    private static void validateIntent(LongTermCompletionIntent intent, LearningTask task, ReviewRows.Profile profile) {
        require(intent != null && task != null && profile != null, Reason.INVALID_COMPLETION);
        var obligation = task.obligation();
        boolean initial = intent.kind() == Kind.INITIAL;
        require(task.status() == Status.OPEN && task.qualification().eligibility() == Eligibility.READY
                && task.id().equals(intent.taskId()) && obligation.kind() == intent.kind()
                && obligation.userId().equals(intent.userId()) && obligation.favoriteId().equals(intent.favoriteId())
                && obligation.userId().equals(profile.userId()) && obligation.favoriteId().equals(profile.favoriteId())
                && profile.revokedAt() == null && intent.finalEventId() != null
                && (initial ? "NEW".equals(profile.lifecycle()) && profile.firstCompletionEventId() == null
                    && profile.firstCompletedAt() == null
                    : "LEARNED".equals(profile.lifecycle()) && profile.firstCompletionEventId() != null
                    && profile.firstCompletedAt() != null), Reason.INVALID_COMPLETION);
        try {
            MemoryPlan.requireMillis(intent.observedAt());
            MemoryPlan.requireMillis(intent.completedAt());
        } catch (IllegalArgumentException invalidTime) {
            throw new Failure(Reason.INVALID_COMPLETION, invalidTime);
        }
        require(!intent.completedAt().isBefore(intent.observedAt())
                && !intent.observedAt().isBefore(profile.favoriteCreatedAt())
                && (initial || !intent.observedAt().isBefore(profile.firstCompletedAt()))
                && Objects.equals(obligation.originalDueAt(), intent.originalDueAt()), Reason.INVALID_COMPLETION);
        if (intent.rating() == Rating.GOOD) {
            require(task.phase() == (initial ? Phase.N3 : Phase.O1)
                    && intent.observedAt().equals(intent.completedAt()), Reason.INVALID_COMPLETION);
        } else {
            var first = task.firstObservation();
            require(intent.rating() == Rating.AGAIN && task.phase() == Phase.O3 && first != null
                    && first.rating() == Rating.AGAIN && first.observedAt().equals(intent.observedAt())
                    && !first.eventId().equals(intent.finalEventId()), Reason.INVALID_COMPLETION);
        }
    }

    private static void require(boolean valid, Reason reason) {
        if (!valid) throw new Failure(reason);
    }
}
