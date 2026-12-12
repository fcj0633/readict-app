package com.readict.review.application;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import com.readict.identity.domain.ReadictPrincipal;
import com.readict.review.domain.learning.LearningEligibility;
import com.readict.review.domain.learning.LearningTask.Eligibility;
import com.readict.review.domain.learning.LearningTask.Kind;
import com.readict.review.domain.learning.LearningTask.Qualification;
import com.readict.review.domain.learning.LearningTask.Rating;
import com.readict.review.domain.memory.MemoryPlan;
import com.readict.review.domain.memory.MemoryPlan.Snapshot;
import com.readict.review.domain.memory.ReviewDuePolicy;
import com.readict.review.infrastructure.persistence.CompletionPlanSnapshot;
import com.readict.review.infrastructure.persistence.ReviewRepository;
import com.readict.review.infrastructure.persistence.ReviewRows;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class LongTermPlans {
    private final ReviewRepository reviews;
    private final ReviewWriteCoordinator coordinator;
    private final LongTermCompletion completion;
    private final TransactionTemplate transaction;
    private final TransactionTemplate snapshotRead;

    public LongTermPlans(ReviewRepository reviews, ReviewWriteCoordinator coordinator, LongTermCompletion completion,
                         TransactionTemplate transaction) {
        this.reviews = reviews;
        this.coordinator = coordinator;
        this.completion = completion;
        this.transaction = transaction;
        snapshotRead = new TransactionTemplate(transaction.getTransactionManager());
        snapshotRead.setReadOnly(true);
        snapshotRead.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    public enum Status { AVAILABLE, REPAIRABLE, BLOCKED, UNKNOWN, NO_ACTIVE_PLAN }
    public enum Reason {
        PLAN_REPAIR_REQUIRED, PLAN_PROVENANCE_MISSING, PLAN_PROVENANCE_INVALID, PLAN_MODEL_UNSUPPORTED,
        PLAN_OBLIGATION_CONFLICT, PLAN_READ_UNCERTAIN, PLAN_NOT_DUE
    }
    public record Assessment(Status status, Reason reason, MemoryPlan plan) {}
    public record Due(Status status, Reason reason, LearningEligibility.DueEvidence evidence) {}
    private record Checked(Assessment assessment, ReviewRows.Plan current, Source recoverable) {}
    private record Source(ReviewRows.Event event, Snapshot snapshot, ReviewRows.Task task) {}

    /** Joins the caller's consistent read or its coordinated transaction when present. */
    public Assessment assess(UUID userId, UUID favoriteId) {
        try {
            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                return inspect(userId, favoriteId).assessment();
            }
            return snapshotRead.execute(status -> inspect(userId, favoriteId).assessment());
        } catch (DataAccessException | TransactionException failure) {
            return new Assessment(Status.UNKNOWN, Reason.PLAN_READ_UNCERTAIN, null);
        }
    }

    public Due due(GroupEligibility.Input input, Instant cutoff) {
        var obligation = input.obligation();
        if (obligation.kind() != Kind.DUE) return new Due(Status.NO_ACTIVE_PLAN, null, null);
        var state = assess(obligation.userId(), obligation.favoriteId());
        if (state.status() != Status.AVAILABLE) return new Due(state.status(), state.reason(), null);
        var plan = state.plan();
        var candidate = input.plan();
        if (candidate == null || candidate.revision() != plan.revision()
                || !candidate.equals(CompletionPlanSnapshot.row(plan.userId(), plan.favoriteId(), plan.eventId(),
                        plan.snapshot(), plan.revision(), candidate.updatedAt()))) {
            return new Due(Status.UNKNOWN, Reason.PLAN_READ_UNCERTAIN, null);
        }
        if (plan.snapshot().generation() != obligation.generation()
                || !plan.snapshot().actualDue().equals(obligation.originalDueAt())) {
            return new Due(Status.BLOCKED, Reason.PLAN_OBLIGATION_CONFLICT, null);
        }
        if (!plan.isDueAt(cutoff)) return new Due(Status.NO_ACTIVE_PLAN, Reason.PLAN_NOT_DUE, null);
        return new Due(Status.AVAILABLE, null,
                new LearningEligibility.DueEvidence(plan.snapshot().generation(), plan.snapshot().actualDue()));
    }

    public boolean verifiesDue(GroupEligibility.Input input) {
        return due(input, coordinator.now()).status() == Status.AVAILABLE;
    }

    /** Compose with the lexical probe after checking the plan. Only an established obligation can be blocked. */
    public GroupEligibility.Probe qualify(GroupEligibility.Probe material) {
        return input -> {
            if (input.obligation().kind() == Kind.INITIAL) return material.verify(input);
            var state = due(input, coordinator.now());
            if (state.status() == Status.AVAILABLE) return material.verify(input);
            if (input.task() != null && (state.status() == Status.BLOCKED || state.status() == Status.REPAIRABLE)) {
                return new GroupEligibility.Proof(input.obligation(),
                        new Qualification(Eligibility.BLOCKED, Set.of(state.reason().name())),
                        input.activeVersion(), ReviewDuePolicy.VERSION, null);
            }
            return new GroupEligibility.Proof(null, Qualification.UNCHECKED,
                    input.activeVersion(), ReviewDuePolicy.VERSION, null);
        };
    }

    /** Restores a current row from the latest proven snapshot under the existing account/user lock order. */
    public Assessment repair(ReadictPrincipal principal, UUID favoriteId) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Plan repair requires an independent coordinated transaction");
        }
        try {
            return transaction.execute(status -> coordinator.withUserLock(principal, locked -> {
                var checked = inspect(locked.userId(), favoriteId);
                if (checked.assessment().status() != Status.REPAIRABLE) {
                    status.setRollbackOnly();
                    return checked.assessment();
                }
                var source = checked.recoverable();
                var current = checked.current();
                // Each plan write advanced the user version. Use that high-water mark even when the plan row is gone.
                if (locked.startingVersion() < source.snapshot().generation()
                        || current != null && locked.startingVersion() < current.revision()) {
                    status.setRollbackOnly();
                    return new Assessment(Status.BLOCKED, Reason.PLAN_OBLIGATION_CONFLICT, null);
                }
                long revision = Math.incrementExact(locked.startingVersion());
                var row = CompletionPlanSnapshot.row(locked.userId(), favoriteId, source.event().id(),
                        source.snapshot(), revision, coordinator.now());
                if (current == null) reviews.insertPlan(row);
                else reviews.updatePlan(row, current.generation(), current.revision());
                locked.advanceVersion();
                return available(row, source).assessment();
            }));
        } catch (DataAccessException | TransactionException failure) {
            return new Assessment(Status.UNKNOWN, Reason.PLAN_READ_UNCERTAIN, null);
        }
    }

    private Checked inspect(UUID user, UUID favorite) {
        var live = reviews.findFavoriteCandidate(user, favorite);
        var profile = reviews.findProfile(user, favorite);
        if (live == null || profile != null && profile.revokedAt() != null) {
            return response(Status.NO_ACTIVE_PLAN, null);
        }
        if (!GroupEligibility.validProfile(profile, live.createdAt())) {
            return response(Status.BLOCKED, Reason.PLAN_PROVENANCE_INVALID);
        }
        var current = reviews.findPlan(user, favorite);
        if ("NEW".equals(profile.lifecycle())) {
            return current == null ? response(Status.NO_ACTIVE_PLAN, null)
                    : response(Status.BLOCKED, Reason.PLAN_OBLIGATION_CONFLICT);
        }

        var latest = reviews.findLatestPlanEvent(user, favorite);
        if (latest == null) return response(Status.BLOCKED, Reason.PLAN_PROVENANCE_MISSING);
        Source verified;
        try {
            verified = source(user, favorite, latest);
            long generation = verified.snapshot().generation();
            Source initial = generation == 1 ? verified : byGeneration(user, favorite, 1);
            require(initial.event().id().equals(profile.firstCompletionEventId())
                    && initial.event().occurredAt().equals(profile.firstCompletedAt())
                    && !initial.event().occurredAt().isBefore(live.createdAt()), Reason.PLAN_PROVENANCE_INVALID);
            if (generation > 1) {
                Source preceding = generation == 2 ? initial : byGeneration(user, favorite, generation - 1);
                require(preceding.event().id().equals(verified.snapshot().previousCompletionEventId())
                        && preceding.snapshot().actualDue().equals(verified.task().originalDueAt())
                        && !latest.observedAt().isBefore(preceding.snapshot().actualDue())
                        && !latest.observedAt().isBefore(preceding.event().occurredAt())
                        && !preceding.event().occurredAt().isBefore(initial.event().occurredAt()),
                        Reason.PLAN_PROVENANCE_INVALID);
            }
            var open = reviews.findOpenTask(user, favorite);
            if (open != null) {
                require("DUE".equals(open.kind()) && open.planGeneration() == generation
                        && verified.snapshot().actualDue().equals(open.originalDueAt()), Reason.PLAN_OBLIGATION_CONFLICT);
                if (open.firstEventId() != null) verifyAgain(open, open.firstObservedAt());
            }
            if (current != null) {
                require(current.generation() == generation && latest.id().equals(current.lastCompletionEventId()),
                        Reason.PLAN_OBLIGATION_CONFLICT);
                require(verified.snapshot().modelVersion().equals(current.modelVersion())
                        && verified.snapshot().duePolicyVersion().equals(current.duePolicyVersion()),
                        Reason.PLAN_MODEL_UNSUPPORTED);
            }
        } catch (InvalidSource invalid) {
            return response(Status.BLOCKED, invalid.reason);
        }
        if (CompletionPlanSnapshot.matches(current, latest, verified.snapshot())) return available(current, verified);
        return new Checked(new Assessment(Status.REPAIRABLE, Reason.PLAN_REPAIR_REQUIRED, null), current, verified);
    }

    private Source byGeneration(UUID user, UUID favorite, long generation) {
        var event = reviews.findGeneratedPlanEvent(user, favorite, generation);
        require(event != null, Reason.PLAN_PROVENANCE_MISSING);
        return source(user, favorite, event);
    }

    private Source source(UUID user, UUID favorite, ReviewRows.Event event) {
        Snapshot decoded;
        try {
            decoded = CompletionPlanSnapshot.decode(event.planSnapshot());
        } catch (IllegalArgumentException damaged) {
            throw new InvalidSource(Reason.PLAN_PROVENANCE_INVALID);
        }
        require(completion.supports(decoded), Reason.PLAN_MODEL_UNSUPPORTED);
        require(decoded.state().hasNativeInterval(completion.maximumInterval())
                && Objects.equals(event.producedGeneration(), decoded.generation())
                && user.equals(event.userId()) && favorite.equals(event.favoriteId())
                && "PASS".equals(event.result()) && event.learningDate() != null && event.learningZone() != null
                && decoded.state().lastReviewAt().equals(event.observedAt())
                && event.occurredAt() != null && !event.occurredAt().isBefore(event.observedAt()), Reason.PLAN_PROVENANCE_INVALID);
        var task = reviews.findTask(user, event.taskId());
        require(task != null && favorite.equals(task.favoriteId()) && "COMPLETED".equals(task.status())
                && event.id().equals(task.completedEventId()) && event.occurredAt().equals(task.completedAt())
                && event.phase().equals(task.phase()) && Objects.equals(event.completionKind(), task.kind()),
                Reason.PLAN_PROVENANCE_INVALID);

        Kind kind = decoded.generation() == 1 ? Kind.INITIAL : Kind.DUE;
        Integer wireRating = event.longTermRating();
        require(Objects.equals(wireRating, 3) || Objects.equals(wireRating, 1), Reason.PLAN_PROVENANCE_INVALID);
        Rating rating = wireRating == 3 ? Rating.GOOD : Rating.AGAIN;
        require(kind.name().equals(event.completionKind())
                && decoded.actualDue().equals(ReviewDuePolicy.actualDue(kind, rating, decoded.state().rawDue(), event.occurredAt())),
                Reason.PLAN_PROVENANCE_INVALID);
        if (kind == Kind.INITIAL) {
            require(rating == Rating.GOOD && task.planGeneration() == 0 && "N3".equals(task.phase())
                    && event.occurredAt().equals(event.observedAt()), Reason.PLAN_PROVENANCE_INVALID);
        } else {
            require(Objects.equals(decoded.consumedGeneration(), task.planGeneration()) && task.originalDueAt() != null
                    && !event.observedAt().isBefore(task.originalDueAt())
                    && Objects.equals(task.firstRating(), wireRating)
                    && event.observedAt().equals(task.firstObservedAt()), Reason.PLAN_PROVENANCE_INVALID);
            if (rating == Rating.GOOD) {
                require("O1".equals(task.phase()) && event.id().equals(task.firstEventId())
                        && event.occurredAt().equals(event.observedAt()), Reason.PLAN_PROVENANCE_INVALID);
            } else {
                require("O3".equals(task.phase()), Reason.PLAN_PROVENANCE_INVALID);
                verifyAgain(task, event.observedAt());
            }
        }
        return new Source(event, decoded, task);
    }

    private void verifyAgain(ReviewRows.Task task, Instant observedAt) {
        var first = task.firstEventId() == null ? null : reviews.findEvent(task.userId(), task.firstEventId());
        require(first != null && Objects.equals(task.firstRating(), 1) && task.id().equals(first.taskId())
                && task.favoriteId().equals(first.favoriteId()) && "O1".equals(first.phase()) && "FAIL".equals(first.result())
                && first.completionKind() == null && first.occurredAt().equals(observedAt)
                && observedAt != null && !observedAt.isBefore(task.originalDueAt()), Reason.PLAN_PROVENANCE_INVALID);
    }

    private static Checked available(ReviewRows.Plan row, Source source) {
        var plan = new MemoryPlan(row.userId(), row.favoriteId(), row.lastCompletionEventId(),
                row.revision(), source.snapshot());
        return new Checked(new Assessment(Status.AVAILABLE, null, plan), row, null);
    }

    private static Checked response(Status status, Reason reason) {
        return new Checked(new Assessment(status, reason, null), null, null);
    }

    private static void require(boolean condition, Reason reason) {
        if (!condition) throw new InvalidSource(reason);
    }

    private static final class InvalidSource extends RuntimeException {
        private final Reason reason;

        InvalidSource(Reason reason) {
            super(reason.name());
            this.reason = reason;
        }
    }

}
