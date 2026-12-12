package com.readict.review.domain.learning;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import com.readict.review.domain.learning.LearningEligibility.Availability;
import com.readict.review.domain.learning.LearningEligibility.DueEvidence;
import com.readict.review.domain.learning.LearningEligibility.Lifecycle;
import com.readict.review.domain.learning.LearningEligibility.Profile;
import com.readict.review.domain.learning.LearningTask.Eligibility;
import com.readict.review.domain.learning.LearningTask.Kind;
import com.readict.review.domain.learning.LearningTask.Obligation;
import com.readict.review.domain.learning.LearningTask.Observation;
import com.readict.review.domain.learning.LearningTask.Phase;
import com.readict.review.domain.learning.LearningTask.Qualification;
import com.readict.review.domain.learning.LearningTask.Rating;
import com.readict.review.domain.learning.LearningTask.Result;
import com.readict.review.domain.learning.LearningTask.Status;
import com.readict.review.domain.learning.LearningTransition.ConfirmedPractice;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class LearningTransitionTest {
    private static final UUID USER = UUID.randomUUID();
    private static final UUID FAVORITE = UUID.randomUUID();
    private static final UUID TASK = UUID.randomUUID();
    private static final UUID FIRST_EVENT = UUID.randomUUID();
    private static final Instant DUE = Instant.parse("2026-01-02T12:00:00.123Z");
    private static final Instant LATER = DUE.plusSeconds(86_400);
    private static final Observation AGAIN = new Observation(Rating.AGAIN, DUE, FIRST_EVENT);

    @ParameterizedTest
    @CsvSource("""
            N1, PASS, N2, false
            N1, FAIL, N1, false
            N2, PASS, N3, false
            N2, FAIL, N1, false
            N3, PASS, N3, true
            N3, FAIL, N1, false
            O1, PASS, O1, true
            O1, FAIL, O2, false
            O2, PASS, O3, false
            O2, FAIL, O2, false
            O3, PASS, O3, true
            O3, FAIL, O2, false
            """)
    void followsTheConfirmedTransitionTable(Phase before, Result result, Phase after, boolean complete) {
        var task = state(before);
        var practice = practice(before, result, LATER);
        var outcome = LearningTransition.decide(task, practice, DUE);

        assertThat(outcome.next().phase()).isEqualTo(after);
        assertThat(outcome.next().status()).isEqualTo(complete ? Status.COMPLETED : Status.OPEN);
        assertThat(outcome.next().id()).isEqualTo(task.id());
        assertThat(outcome.next().obligation()).isEqualTo(task.obligation());
        assertThat(outcome.completion().isPresent()).isEqualTo(complete);
        if (before == Phase.O1) {
            var rating = result == Result.PASS ? Rating.GOOD : Rating.AGAIN;
            assertThat(outcome.next().firstObservation()).isEqualTo(new Observation(rating, LATER, practice.eventId()));
        } else {
            assertThat(outcome.next().firstObservation()).isEqualTo(task.firstObservation());
        }
        if (complete) {
            var intent = outcome.completion().orElseThrow();
            assertThat(intent.finalEventId()).isEqualTo(practice.eventId());
            assertThat(intent.completedAt()).isEqualTo(LATER);
            assertThat(intent.observedAt()).isEqualTo(before == Phase.O3 ? DUE : LATER);
            assertThat(intent.rating()).isEqualTo(before == Phase.O3 ? Rating.AGAIN : Rating.GOOD);
            assertThat(intent.expectedGeneration()).isEqualTo(before == Phase.N3 ? null : 7L);
        }
    }

    @Test
    void againSurvivesFailedReinforcementAndBlockedRecoveryAcrossDays() {
        // The original Again and repeated reinforcement mirror E3-04 and E3-08.
        var original = state(Phase.O1);
        var first = new ConfirmedPractice(TASK, UUID.randomUUID(), FIRST_EVENT, Phase.O1, Result.FAIL, DUE);
        var choice = LearningTransition.decide(original, first, null);
        var recall = advance(choice.next(), Result.PASS, DUE.plusSeconds(60));
        var failed = advance(recall.next(), Result.FAIL, DUE.plusSeconds(120));
        var blocked = failed.next().withQualification(new Qualification(Eligibility.BLOCKED, Set.of("MATERIAL")));
        assertThatExceptionOfType(IllegalStateException.class)
                .isThrownBy(() -> advance(blocked, Result.PASS, LATER));
        var ready = blocked.withQualification(Qualification.READY);
        var subsequent = advance(ready, Result.PASS, LATER);
        var finished = advance(subsequent.next(), Result.PASS, LATER.plusSeconds(60));

        assertThat(choice.completion()).isEmpty();
        assertThat(recall.completion()).isEmpty();
        assertThat(failed.completion()).isEmpty();
        assertThat(subsequent.completion()).isEmpty();
        assertThat(finished.next().firstObservation()).isEqualTo(AGAIN);
        assertThat(finished.next().id()).isEqualTo(TASK);
        assertThat(finished.completion().orElseThrow().observedAt()).isEqualTo(DUE);
        assertThat(finished.next().cancel(LATER.plusSeconds(120))).isSameAs(finished.next());
    }

    @Test
    void rejectsStaleIneligibleTerminalAndTimeReversedPractice() {
        assertThatExceptionOfType(IllegalStateException.class)
                .isThrownBy(() -> LearningTransition.decide(state(Phase.O2), practice(Phase.O1, Result.PASS, LATER), DUE));
        assertThatExceptionOfType(IllegalStateException.class)
                .isThrownBy(() -> advance(state(Phase.O1), Result.PASS, DUE.minusMillis(1)));
        assertThatExceptionOfType(IllegalStateException.class)
                .isThrownBy(() -> LearningTransition.decide(state(Phase.O3), practice(Phase.O3, Result.PASS, DUE), LATER));
        var canceled = state(Phase.N2).cancel(DUE);
        assertThatExceptionOfType(IllegalStateException.class)
                .isThrownBy(() -> advance(canceled, Result.PASS, LATER));
        assertThatExceptionOfType(IllegalArgumentException.class)
                .isThrownBy(() -> new LearningTask(TASK, obligation(Kind.DUE), Phase.O3, Status.OPEN,
                        Qualification.READY, null, null, null, null));
    }

    @Test
    void distinguishesMissingLifecycleAndUnknownDueFromAnAlreadyMaterializedObligation() {
        var learned = new Profile(USER, FAVORITE, Lifecycle.LEARNED, DUE.minusSeconds(30), FIRST_EVENT, null);
        var fresh = new Profile(USER, FAVORITE, Lifecycle.NEW, null, null, null);
        assertThat(LearningEligibility.assess(null, null, null, DUE).availability()).isEqualTo(Availability.UNKNOWN);
        assertThat(LearningEligibility.assess(learned, null, null, DUE).availability()).isEqualTo(Availability.UNKNOWN);
        assertThat(LearningEligibility.assess(fresh, null, null, DUE).obligation().kind()).isEqualTo(Kind.INITIAL);
        var plan = new DueEvidence(7, DUE);
        assertThat(LearningEligibility.assess(learned, null, plan, DUE.minusMillis(1)).availability())
                .isEqualTo(Availability.NO_OBLIGATION);
        assertThat(LearningEligibility.assess(learned, null, plan, DUE).obligation()).isEqualTo(obligation(Kind.DUE));
        var preserved = LearningEligibility.assess(learned, state(Phase.O3), null, DUE.minusMillis(1));
        assertThat(preserved.availability()).isEqualTo(Availability.PENDING);
        assertThat(preserved.obligation()).isEqualTo(obligation(Kind.DUE));
        assertThat(preserved.qualification()).isEqualTo(Qualification.UNCHECKED);
    }

    private static LearningTransition.Outcome advance(LearningTask task, Result result, Instant time) {
        return LearningTransition.decide(task, practice(task.phase(), result, time), null);
    }

    private static ConfirmedPractice practice(Phase phase, Result result, Instant time) {
        return new ConfirmedPractice(TASK, UUID.randomUUID(), UUID.randomUUID(), phase, result, time);
    }

    private static LearningTask state(Phase phase) {
        Observation first = phase == Phase.O2 || phase == Phase.O3 ? AGAIN : null;
        return new LearningTask(TASK, obligation(phase.kind()), phase, Status.OPEN, Qualification.READY,
                first, null, null, null);
    }

    private static Obligation obligation(Kind kind) {
        return kind == Kind.INITIAL ? new Obligation(USER, FAVORITE, kind, 0, null)
                : new Obligation(USER, FAVORITE, kind, 7, DUE);
    }
}
