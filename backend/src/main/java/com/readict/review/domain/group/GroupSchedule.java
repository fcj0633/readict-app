package com.readict.review.domain.group;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.readict.review.domain.learning.LearningTask.Eligibility;
import com.readict.review.domain.learning.LearningTask.Result;
import com.readict.review.domain.learning.LearningTask.Status;
import com.readict.review.domain.learning.LearningTransition;

public final class GroupSchedule {
    public static final int MAX_MEMBERS = 10;

    private GroupSchedule() {}

    public enum Disposition { WAITING, DONE, REMOVED }
    public enum Outcome { COMPLETE, PARTIAL, SYSTEM_BLOCKED, INVALID }
    public enum Decision { NORMAL, SHORTENED, CHECK, NONE }

    public record Member(UUID taskId, long waitOrder, Long lastPracticeSeq,
                         Disposition disposition, Eligibility eligibility) {
        public Member atTail(long order) {
            return new Member(taskId, order, lastPracticeSeq, disposition, eligibility);
        }
    }
    public record Selection(Decision decision, UUID taskId) {}
    public record Counts(int n, int r, int c, long p, long e, int b) {
        public int valid() { return n - r; }

        public Outcome outcome() {
            if (valid() == 0) return Outcome.INVALID;
            if (c == valid()) return Outcome.COMPLETE;
            if (c + b == valid()) return c == 0 ? Outcome.SYSTEM_BLOCKED : Outcome.PARTIAL;
            return null;
        }
    }
    public record Practice(Member member, long practiceSeq, long errorCount, long waitHighWater) {}

    public static Selection select(List<Member> members, long practiceSeq) {
        var ordered = waitingInOrder(members);
        Set<Long> orders = new HashSet<>();
        for (var member : members) {
            if (!orders.add(member.waitOrder()) || member.waitOrder() <= 0
                    || member.lastPracticeSeq() != null
                    && (member.lastPracticeSeq() < 1 || member.lastPracticeSeq() > practiceSeq)) {
                throw new IllegalStateException("Invalid group order or practice sequence");
            }
        }
        for (var member : ordered) {
            if (member.lastPracticeSeq() == null || practiceSeq - member.lastPracticeSeq() >= 2) {
                var selected = eligible(member, Decision.NORMAL);
                if (selected != null) return selected;
            }
        }
        for (var member : ordered) {
            var selected = eligible(member, Decision.SHORTENED);
            if (selected != null) return selected;
        }
        return new Selection(Decision.NONE, null);
    }

    public static List<Member> waitingInOrder(List<Member> members) {
        return members.stream().filter(m -> m.disposition() == Disposition.WAITING)
                .sorted(Comparator.comparingLong(Member::waitOrder)).toList();
    }

    private static Selection eligible(Member member, Decision decision) {
        return switch (member.eligibility()) {
            case READY -> new Selection(decision, member.taskId());
            case UNCHECKED -> new Selection(Decision.CHECK, member.taskId());
            case BLOCKED -> null;
        };
    }

    public static Counts counts(List<Member> members, long p, long e) {
        int removed = 0;
        int complete = 0;
        int blocked = 0;
        for (var member : members) {
            switch (member.disposition()) {
                case REMOVED -> removed++;
                case DONE -> complete++;
                case WAITING -> {
                    if (member.eligibility() == Eligibility.BLOCKED) blocked++;
                }
            }
        }
        return new Counts(members.size(), removed, complete, p, e, blocked);
    }

    public static Practice afterPractice(Member current, long p, long e, long tail,
                                         LearningTransition.Outcome transition, Result result) {
        var next = transition.next();
        if (!current.taskId().equals(next.id()) || current.disposition() != Disposition.WAITING
                || current.eligibility() != Eligibility.READY || next.status() == Status.CANCELED
                || (next.status() == Status.COMPLETED) != transition.completion().isPresent()
                || next.status() == Status.COMPLETED && result != Result.PASS) {
            throw new IllegalArgumentException("Practice does not apply to the waiting member");
        }
        long sequence = Math.incrementExact(p);
        long errors = result == Result.FAIL ? Math.incrementExact(e) : e;
        if (next.status() == Status.COMPLETED) {
            return new Practice(new Member(current.taskId(), current.waitOrder(), sequence,
                    Disposition.DONE, current.eligibility()), sequence, errors, tail);
        }
        long order = Math.incrementExact(tail);
        return new Practice(new Member(current.taskId(), order, sequence,
                Disposition.WAITING, current.eligibility()), sequence, errors, order);
    }
}
