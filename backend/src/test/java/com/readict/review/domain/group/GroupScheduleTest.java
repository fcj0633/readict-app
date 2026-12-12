package com.readict.review.domain.group;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.readict.review.domain.group.GroupSchedule.Counts;
import com.readict.review.domain.group.GroupSchedule.Decision;
import com.readict.review.domain.group.GroupSchedule.Disposition;
import com.readict.review.domain.group.GroupSchedule.Member;
import com.readict.review.domain.group.GroupSchedule.Outcome;
import com.readict.review.domain.group.GroupSchedule.Selection;
import com.readict.review.domain.learning.LearningTask;
import com.readict.review.domain.learning.LearningTask.Eligibility;
import com.readict.review.domain.learning.LearningTask.Kind;
import com.readict.review.domain.learning.LearningTask.Rating;
import com.readict.review.domain.learning.LearningTask.Result;
import com.readict.review.domain.learning.LearningTransition;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GroupScheduleTest {
    private static final Instant START = Instant.parse("2026-12-12T03:00:00Z");

    @Test
    void replaysTheThirtySixNewWordPractices() {
        replay(Kind.INITIAL, 10, "ABCDEFGHIJABCDEFGHIJABCDEFGHIJBDGBGB",
                "111111111122212222223332331333132233",
                Set.of(4, 17, 22), Set.of(35, 36), Set.of(21, 23, 25, 26, 28, 29, 30, 32, 35, 36));
    }

    @Test
    void replaysTheEightDuePracticesAndRetainsTheFirstRating() {
        var tasks = replay(Kind.DUE, 3, "ABCBBBBB", "11122323",
                Set.of(2, 4, 6), Set.of(4, 5, 6, 7, 8), Set.of(1, 3, 8));
        var first = tasks.get(1).firstObservation();
        assertThat(first.rating()).isEqualTo(Rating.AGAIN);
        assertThat(first.observedAt()).isEqualTo(START.plusSeconds(2));
        assertThat(tasks.get(1).completedAt()).isEqualTo(START.plusSeconds(8));
    }

    @Test
    void unknownOnlyInterruptsIfItCanChangeTheChoiceAndCannotCauseSettlement() {
        var a = member(1, 3L, Disposition.WAITING, Eligibility.UNCHECKED);
        var b = member(2, null, Disposition.WAITING, Eligibility.READY);
        var c = member(3, null, Disposition.WAITING, Eligibility.BLOCKED);
        assertThat(GroupSchedule.select(List.of(a, b, c), 4)).isEqualTo(new Selection(Decision.NORMAL, b.taskId()));
        assertThat(GroupSchedule.select(List.of(a, b, c), 5)).isEqualTo(new Selection(Decision.CHECK, a.taskId()));
        assertThat(GroupSchedule.select(List.of(a, c), 4)).isEqualTo(new Selection(Decision.CHECK, a.taskId()));
        assertThat(GroupSchedule.counts(List.of(a, c), 4, 1).outcome()).isNull();
        assertThat(a.atTail(4).lastPracticeSeq()).isEqualTo(3);
    }

    @Test
    void fixesAllFourOutcomesWithCumulativePracticeAndErrorCounts() {
        var done = member(1, 4L, Disposition.DONE, Eligibility.READY);
        var blocked = member(2, null, Disposition.WAITING, Eligibility.BLOCKED);
        var removed = member(3, 2L, Disposition.REMOVED, Eligibility.UNCHECKED);
        assertThat(GroupSchedule.counts(List.of(done, blocked, removed), 4, 2)).isEqualTo(new Counts(3, 1, 1, 4, 2, 1));
        assertThat(GroupSchedule.counts(List.of(done, blocked, removed), 4, 2).outcome()).isEqualTo(Outcome.PARTIAL);
        assertThat(GroupSchedule.counts(List.of(blocked, removed), 4, 2).outcome()).isEqualTo(Outcome.SYSTEM_BLOCKED);
        assertThat(GroupSchedule.counts(List.of(done, removed), 4, 2).outcome()).isEqualTo(Outcome.COMPLETE);
        assertThat(GroupSchedule.counts(List.of(removed), 4, 2).outcome()).isEqualTo(Outcome.INVALID);
    }

    private List<LearningTask> replay(Kind kind, int size, String wordOrder, String phases, Set<Integer> failures,
                                      Set<Integer> shortened, Set<Integer> completions) {
        var members = new ArrayList<Member>();
        var tasks = new ArrayList<LearningTask>();
        UUID user = UUID.randomUUID();
        for (int i = 0; i < size; i++) {
            var member = member(i + 1, null, Disposition.WAITING, Eligibility.READY);
            members.add(member);
            tasks.add(LearningTask.open(member.taskId(),
                    new LearningTask.Obligation(user, UUID.randomUUID(), kind,
                            kind == Kind.INITIAL ? 0 : 1, kind == Kind.INITIAL ? null : START),
                    LearningTask.Qualification.READY));
        }
        long p = 0;
        long errors = 0;
        long tail = size;
        assertThat(phases).hasSameSizeAs(wordOrder);
        for (int step = 1; step <= wordOrder.length(); step++) {
            int word = wordOrder.charAt(step - 1) - 'A';
            var selection = GroupSchedule.select(members, p);
            assertThat(selection).as("selection %s", step).isEqualTo(new Selection(
                    shortened.contains(step) ? Decision.SHORTENED : Decision.NORMAL, members.get(word).taskId()));
            var task = tasks.get(word);
            assertThat(task.phase().name().charAt(1)).as("phase %s", step).isEqualTo(phases.charAt(step - 1));
            var result = failures.contains(step) ? Result.FAIL : Result.PASS;
            var event = new LearningTransition.ConfirmedPractice(task.id(), UUID.randomUUID(), UUID.randomUUID(),
                    task.phase(), result, START.plusSeconds(step));
            var outcome = LearningTransition.decide(task, event, null);
            assertThat(outcome.completion().isPresent()).as("completion %s", step).isEqualTo(completions.contains(step));
            var update = GroupSchedule.afterPractice(members.get(word), p, errors, tail, outcome, result);
            members.set(word, update.member());
            tasks.set(word, outcome.next());
            p = update.practiceSeq();
            errors = update.errorCount();
            tail = update.waitHighWater();
        }
        assertThat(GroupSchedule.counts(members, p, errors)).isEqualTo(new Counts(size, 0, size,
                wordOrder.length(), failures.size(), 0));
        assertThat(GroupSchedule.counts(members, p, errors).outcome()).isEqualTo(Outcome.COMPLETE);
        return tasks;
    }

    private Member member(int position, Long last, Disposition disposition, Eligibility eligibility) {
        return new Member(new UUID(0, position), position, last, disposition, eligibility);
    }
}
