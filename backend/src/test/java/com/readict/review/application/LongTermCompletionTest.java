package com.readict.review.application;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import com.readict.review.domain.learning.LearningTask;
import com.readict.review.domain.learning.LearningTask.Kind;
import com.readict.review.domain.learning.LearningTask.Qualification;
import com.readict.review.domain.learning.LearningTask.Result;
import com.readict.review.domain.learning.LearningTransition;
import com.readict.review.domain.learning.LearningTransition.ConfirmedPractice;
import com.readict.review.domain.memory.MemoryPlan;
import com.readict.review.infrastructure.memory.JavaFsrsAdapter;
import com.readict.review.infrastructure.persistence.CompletionPlanSnapshot;
import com.readict.review.infrastructure.persistence.ReviewRows;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

class LongTermCompletionTest {
    static final Instant T0 = Instant.parse("2026-01-01T12:00:00.123Z");
    private final UUID user = UUID.randomUUID();
    private final UUID favorite = UUID.randomUUID();
    private final LongTermCompletion calculator = new LongTermCompletion(new JavaFsrsAdapter());

    @Test void initialAndGoodUseTheArchivedModelAndExactMillisecondDueBoundary() {
        var plan = firstPlan();
        var snapshot = plan.snapshot();
        assertThat(snapshot.state().stability()).isCloseTo(3.2602, within(1e-8));
        assertThat(snapshot.state().difficulty()).isCloseTo(4.884631634813845, within(1e-8));
        assertThat(snapshot.state().rawDue()).isEqualTo(T0.plus(Duration.ofDays(3)));
        assertThat(snapshot.actualDue()).isEqualTo(T0.plus(Duration.ofDays(1)));
        assertThat(plan.isDueAt(snapshot.actualDue().minusMillis(1))).isFalse();
        assertThat(plan.isDueAt(snapshot.actualDue())).isTrue();

        var task = dueTask(plan);
        assertThatThrownBy(() -> practice(task, Result.PASS, snapshot.actualDue().minusMillis(1)))
                .isInstanceOf(IllegalStateException.class);
        var good = practice(task, Result.PASS, snapshot.actualDue()).completion().orElseThrow();
        var next = calculator.calculate(good, task, learned(plan), plan, 1L).snapshot();
        assertThat(next.generation()).isEqualTo(2);
        assertThat(next.consumedGeneration()).isEqualTo(1);
        assertThat(next.previousCompletionEventId()).isEqualTo(plan.eventId());
        assertThat(next.state().stability()).isCloseTo(6.41482615, within(1e-8));
        assertThat(next.actualDue()).isEqualTo(snapshot.actualDue().plus(Duration.ofDays(6)));
        assertThat(next.actualDue()).isEqualTo(next.state().rawDue());
        var late = snapshot.actualDue().plus(Duration.ofDays(30));
        var lateIntent = practice(task, Result.PASS, late).completion().orElseThrow();
        assertThat(calculator.calculate(lateIntent, task, learned(plan), plan, 1L).snapshot()
                .state().lastReviewAt()).isEqualTo(late);
    }

    @Test void delayedReinforcementUsesOneOriginalAgainEvenAfterThirtyOrFourHundredDays() {
        var first = firstPlan();
        Instant forgottenAt = T0.plus(Duration.ofDays(14));
        var fail = practice(dueTask(first), Result.FAIL, forgottenAt);
        assertThat(fail.completion()).isEmpty();
        var choice = practice(fail.next(), Result.PASS, forgottenAt.plusSeconds(1));
        assertThat(choice.completion()).isEmpty();
        var practiceAgain = practice(choice.next(), Result.FAIL, forgottenAt.plusSeconds(2));
        assertThat(practiceAgain.completion()).isEmpty();
        var ready = practice(practiceAgain.next(), Result.PASS, forgottenAt.plusSeconds(3));
        assertThat(ready.completion()).isEmpty();
        MemoryPlan.State observation = null;
        for (long hours : new long[]{1, 48, 720, 9600}) {
            Instant finishedAt = forgottenAt.plus(Duration.ofHours(hours));
            var intent = practice(ready.next(), Result.PASS, finishedAt).completion().orElseThrow();
            var plan = calculator.calculate(intent, ready.next(), learned(first), first, 1L).snapshot();
            assertThat(intent.observedAt()).isEqualTo(forgottenAt);
            assertThat(plan.state().lastReviewAt()).isEqualTo(forgottenAt);
            assertThat(plan.state().rawDue()).isEqualTo(forgottenAt.plus(Duration.ofDays(2)));
            assertThat(plan.actualDue()).isEqualTo(hours <= 24 ? plan.state().rawDue() : finishedAt.plus(Duration.ofDays(1)));
            assertThat(plan.state().stability()).isCloseTo(1.54046062, within(1e-8));
            assertThat(plan.state().difficulty()).isCloseTo(7.23491864, within(1e-8));
            if (observation != null) assertThat(plan.state()).isEqualTo(observation);
            observation = plan.state();
        }
    }

    @Test void repeatedGoodCapsOnlyTheNativeIntervalAndSnapshotRoundTrips() {
        var plan = firstPlan();
        var firstProfile = learned(plan);
        for (long interval : new long[]{11, 37, 112, 312, 365, 365}) {
            var task = dueTask(plan);
            Instant at = plan.snapshot().state().rawDue();
            var intent = practice(task, Result.PASS, at).completion().orElseThrow();
            var proposal = calculator.calculate(intent, task, firstProfile, plan, plan.revision());
            var snapshot = proposal.snapshot();
            assertThat(Duration.between(at, snapshot.state().rawDue()).toDays()).isEqualTo(interval);
            String json = CompletionPlanSnapshot.encode(snapshot);
            assertThat(json).contains(".123Z").doesNotContain("reviewLog");
            assertThat(CompletionPlanSnapshot.decode(json)).isEqualTo(snapshot);
            plan = new MemoryPlan(user, favorite, proposal.eventId(), plan.revision() + 1, snapshot);
        }
    }

    @Test void rejectsStaleRevisionUnapprovedModelAndMismatchedObservationWithoutSynthesizingAPlan() {
        var plan = firstPlan();
        var task = dueTask(plan);
        var intent = practice(task, Result.PASS, plan.snapshot().actualDue()).completion().orElseThrow();
        assertThatThrownBy(() -> calculator.calculate(intent, task, learned(plan), plan, 2L))
                .isInstanceOfSatisfying(LongTermCompletion.Failure.class,
                        error -> assertThat(error.reason()).isEqualTo(LongTermCompletion.Reason.STALE_PLAN));
        var s = plan.snapshot();
        var unsupported = new MemoryPlan(user, favorite, plan.eventId(), 1,
                new MemoryPlan.Snapshot(1, null, "unapproved", s.duePolicyVersion(), s.configDigest(), s.state(),
                        s.actualDue(), null));
        assertThatThrownBy(() -> calculator.calculate(intent, task, learned(plan), unsupported, 1L))
                .isInstanceOfSatisfying(LongTermCompletion.Failure.class,
                        error -> assertThat(error.reason()).isEqualTo(LongTermCompletion.Reason.UNSUPPORTED_MODEL));
        var altered = new LearningTransition.LongTermCompletionIntent(user, favorite, task.id(), intent.finalEventId(),
                Kind.DUE, 1L, s.actualDue(), intent.rating(), s.actualDue(), s.actualDue().plusMillis(1));
        assertThatThrownBy(() -> calculator.calculate(altered, task, learned(plan), plan, 1L))
                .isInstanceOfSatisfying(LongTermCompletion.Failure.class,
                        error -> assertThat(error.reason()).isEqualTo(LongTermCompletion.Reason.INVALID_COMPLETION));
    }

    private MemoryPlan firstPlan() {
        var initial = LearningTask.open(UUID.randomUUID(), new LearningTask.Obligation(user, favorite, Kind.INITIAL, 0, null),
                Qualification.READY);
        var n1 = practice(initial, Result.PASS, T0.minusSeconds(2));
        var n2 = practice(n1.next(), Result.PASS, T0.minusSeconds(1));
        assertThat(n1.completion()).isEmpty();
        assertThat(n2.completion()).isEmpty();
        var n3 = practice(n2.next(), Result.PASS, T0);
        var proposal = calculator.calculate(n3.completion().orElseThrow(), n2.next(),
                new ReviewRows.Profile(favorite, user, "NEW", T0.minusSeconds(5), null, null, null, 1), null, null);
        assertThat(proposal.snapshot().generation()).isEqualTo(1);
        return new MemoryPlan(user, favorite, proposal.eventId(), 1, proposal.snapshot());
    }

    static LearningTask dueTask(MemoryPlan plan) {
        return LearningTask.open(UUID.randomUUID(), new LearningTask.Obligation(plan.userId(), plan.favoriteId(), Kind.DUE,
                plan.snapshot().generation(), plan.snapshot().actualDue()), Qualification.READY);
    }

    static LearningTransition.Outcome practice(LearningTask task, Result result, Instant at) {
        return LearningTransition.decide(task, new ConfirmedPractice(task.id(), UUID.randomUUID(), UUID.randomUUID(),
                task.phase(), result, at), null);
    }

    private ReviewRows.Profile learned(MemoryPlan initial) {
        return new ReviewRows.Profile(favorite, user, "LEARNED", T0.minusSeconds(5), T0, initial.eventId(), null, 2);
    }
}
