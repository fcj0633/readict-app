package com.readict.review.domain.learning;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import com.readict.review.domain.learning.LearningTask.Eligibility;
import com.readict.review.domain.learning.LearningTask.Kind;
import com.readict.review.domain.learning.LearningTask.Observation;
import com.readict.review.domain.learning.LearningTask.Phase;
import com.readict.review.domain.learning.LearningTask.Rating;
import com.readict.review.domain.learning.LearningTask.Result;
import com.readict.review.domain.learning.LearningTask.Status;

public final class LearningTransition {
    private LearningTransition() {}

    /** The caller has checked ownership, freshness and the server-side answer. */
    public record ConfirmedPractice(UUID taskId, UUID exerciseId, UUID eventId, Phase expectedPhase,
                                    Result result, Instant effectiveAt) {
        public ConfirmedPractice {
            Objects.requireNonNull(taskId);
            Objects.requireNonNull(exerciseId);
            Objects.requireNonNull(eventId);
            Objects.requireNonNull(expectedPhase);
            Objects.requireNonNull(result);
            Objects.requireNonNull(effectiveAt);
            if (!effectiveAt.equals(effectiveAt.truncatedTo(ChronoUnit.MILLIS))) {
                throw new IllegalArgumentException("Practice time must have millisecond precision");
            }
        }
    }

    /** An input to the long-term calculation. It becomes effective with the final practice transaction. */
    public record LongTermCompletionIntent(UUID userId, UUID favoriteId, UUID taskId, UUID finalEventId,
                                           Kind kind, Long expectedGeneration, Instant originalDueAt,
                                           Rating rating, Instant observedAt, Instant completedAt) {}

    public record Outcome(LearningTask next, Optional<LongTermCompletionIntent> completion) {}

    public static Outcome decide(LearningTask current, ConfirmedPractice practice, Instant lastConfirmedAt) {
        current.requireOpen();
        if (!current.id().equals(practice.taskId()) || current.phase() != practice.expectedPhase()
                || current.qualification().eligibility() != Eligibility.READY) {
            throw new IllegalStateException("Practice is not eligible for this task state");
        }
        Instant at = practice.effectiveAt();
        Instant due = current.obligation().originalDueAt();
        Observation first = current.firstObservation();
        if (lastConfirmedAt != null && at.isBefore(lastConfirmedAt)
                || due != null && at.isBefore(due) || first != null && at.isBefore(first.observedAt())) {
            throw new IllegalStateException("Practice time precedes a confirmed fact");
        }

        boolean pass = practice.result() == Result.PASS;
        return switch (current.phase()) {
            case N1 -> advance(current, pass ? Phase.N2 : Phase.N1, null);
            case N2 -> advance(current, pass ? Phase.N3 : Phase.N1, null);
            case N3 -> pass ? finish(current, practice, null) : advance(current, Phase.N1, null);
            case O1 -> pass ? finish(current, practice, new Observation(Rating.GOOD, at, practice.eventId()))
                    : advance(current, Phase.O2, new Observation(Rating.AGAIN, at, practice.eventId()));
            case O2 -> advance(current, pass ? Phase.O3 : Phase.O2, first);
            case O3 -> pass ? finish(current, practice, first) : advance(current, Phase.O2, first);
        };
    }

    private static Outcome advance(LearningTask task, Phase phase, Observation first) {
        return new Outcome(new LearningTask(task.id(), task.obligation(), phase, Status.OPEN,
                task.qualification(), first, null, null, null), Optional.empty());
    }

    private static Outcome finish(LearningTask task, ConfirmedPractice practice, Observation first) {
        Instant completed = practice.effectiveAt();
        var obligation = task.obligation();
        var intent = new LongTermCompletionIntent(obligation.userId(), obligation.favoriteId(), task.id(),
                practice.eventId(), obligation.kind(), obligation.kind() == Kind.INITIAL ? null : obligation.generation(),
                obligation.originalDueAt(), first == null ? Rating.GOOD : first.rating(),
                first == null ? completed : first.observedAt(), completed);
        var next = new LearningTask(task.id(), obligation, task.phase(), Status.COMPLETED,
                task.qualification(), first, practice.eventId(), completed, null);
        return new Outcome(next, Optional.of(intent));
    }
}
