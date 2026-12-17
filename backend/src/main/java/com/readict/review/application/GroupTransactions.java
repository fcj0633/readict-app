package com.readict.review.application;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.readict.review.domain.group.GroupSchedule;
import com.readict.review.domain.group.GroupSchedule.Counts;
import com.readict.review.domain.group.GroupSchedule.Disposition;
import com.readict.review.domain.learning.LearningTask.Eligibility;
import com.readict.review.domain.learning.LearningTask.Phase;
import com.readict.review.domain.learning.LearningTask.Result;
import com.readict.review.domain.learning.LearningTransition;
import com.readict.review.infrastructure.persistence.ReviewRepository;
import com.readict.review.infrastructure.persistence.ReviewRows;
import com.readict.shared.web.ApiProblem;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

@Component
public class GroupTransactions {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final ReviewRepository reviews;
    private final GroupEligibility eligibility;

    public GroupTransactions(ReviewRepository reviews, GroupEligibility eligibility) {
        this.reviews = reviews;
        this.eligibility = eligibility;
    }

    public record Slot(UUID groupId, UUID taskId, UUID exerciseId, Phase phase,
                       long groupRevision, long taskRevision, long slotRevision) {}

    record Entry(ReviewRows.Member row, ReviewRows.Task task, Eligibility eligibility) {
        GroupSchedule.Member fact() {
            return new GroupSchedule.Member(row.taskId(), row.waitOrder(), row.lastPracticeSeq(),
                    Disposition.valueOf(row.disposition()), eligibility);
        }

        Entry withMember(GroupSchedule.Member member, boolean hold) {
            return new Entry(new ReviewRows.Member(row.groupId(), row.taskId(), row.userId(), row.favoriteId(),
                    row.initialPosition(), member.waitOrder(), member.lastPracticeSeq(), member.disposition().name(),
                    hold), task, member.eligibility());
        }
    }

    record State(ReviewRows.Group group, List<Entry> members) {
        List<GroupSchedule.Member> facts() { return members.stream().map(Entry::fact).toList(); }

        Entry entry(UUID taskId) {
            return members.stream().filter(entry -> entry.row().taskId().equals(taskId))
                    .findFirst().orElseThrow(GroupTransactions::reconcile);
        }
    }

    State load(ReviewRows.Group group, long activeVersion) {
        var entries = reviews.findMembers(group.userId(), group.id()).stream().map(row -> {
            var task = reviews.findTask(group.userId(), row.taskId());
            if (task == null || !task.favoriteId().equals(row.favoriteId()) || !group.kind().equals(task.kind())) {
                throw reconcile();
            }
            boolean waiting = row.disposition().equals("WAITING");
            if (!"TERMINAL".equals(group.status()) && (waiting != row.holdsTask()
                    || waiting && !"OPEN".equals(task.status())
                    || row.disposition().equals("DONE") && !"COMPLETED".equals(task.status()))) {
                throw reconcile();
            }
            return new Entry(row, task, waiting && !"TERMINAL".equals(group.status())
                    ? eligibility.currentStatus(task, activeVersion) : Eligibility.UNCHECKED);
        }).toList();
        if (entries.size() != group.originalSize()
                || entries.stream().mapToLong(e -> e.row().waitOrder()).max().orElse(0) != group.waitHighWater()) {
            throw reconcile();
        }
        return new State(group, entries);
    }

    Slot slot(State state) {
        var group = state.group();
        if (group.slotExerciseId() == null && reviews.hasLiveExerciseInGroup(group.userId(), group.id())) {
            throw reconcile();
        }
        if (group.slotTaskId() == null) return null;
        var current = state.entry(group.slotTaskId());
        if (!"WAITING".equals(current.row().disposition()) || !current.row().holdsTask()) throw reconcile();
        if (group.slotExerciseId() != null) {
            var exercise = reviews.findExercise(group.userId(), group.slotExerciseId());
            if (!matches(group, current, exercise) || !live(exercise)) throw reconcile();
        }
        return new Slot(group.id(), current.task().id(), group.slotExerciseId(),
                Phase.valueOf(current.task().phase()), group.revision(), current.task().revision(), group.slotRevision());
    }

    private static boolean matches(ReviewRows.Group group, Entry current, ReviewRows.Exercise exercise) {
        return exercise != null && exercise.groupId().equals(group.id()) && exercise.taskId().equals(current.task().id())
                && exercise.favoriteId().equals(current.task().favoriteId())
                && exercise.phase().equals(current.task().phase()) && exercise.slotRevision() == group.slotRevision();
    }

    private static boolean live(ReviewRows.Exercise exercise) {
        return "UNANSWERED".equals(exercise.status()) || "REVEALED".equals(exercise.status());
    }

    void removeFavorite(UUID userId, UUID favoriteId, long activeVersion, Instant now) {
        for (var group : reviews.findAffectedGroups(userId, favoriteId)) {
            var state = load(group, activeVersion);
            var members = new ArrayList<>(state.members());
            var member = members.stream().filter(e -> e.row().favoriteId().equals(favoriteId)).findFirst()
                    .orElseThrow(GroupTransactions::reconcile);
            var old = member.fact();
            replace(members, member.withMember(new GroupSchedule.Member(old.taskId(), old.waitOrder(),
                    old.lastPracticeSeq(), Disposition.REMOVED, old.eligibility()), false));
            boolean current = old.taskId().equals(group.slotTaskId());
            if (current) clearUnconfirmedExercise(state, now);
            save(state, members, group.status(), current ? null : group.slotTaskId(),
                    current ? null : group.slotExerciseId(), group.waitHighWater(), group.practiceSeq(),
                    group.errorCount(), now);
        }
    }

    void attachExercise(State state, UUID exerciseId, Instant at) {
        var group = state.group();
        if (group.slotTaskId() == null || group.slotExerciseId() != null || !"ACTIVE".equals(group.status())) throw stale();
        reviews.updateGroup(new ReviewRows.Group(group.id(), group.userId(), group.kind(), group.status(),
                group.originalSize(), group.practiceSeq(), group.errorCount(), group.waitHighWater(), group.slotTaskId(),
                exerciseId, group.slotRevision(), Math.incrementExact(group.revision()), null, null, null,
                group.createdAt(), at), group.revision());
    }

    void clearUnconfirmedExercise(State state, Instant at) {
        var current = slot(state);
        if (current != null && current.exerciseId() != null) {
            if (reviews.findEventByExercise(state.group().userId(), current.exerciseId()) != null) throw reconcile();
            reviews.invalidateExercise(state.group().userId(), current.exerciseId(), at);
        }
    }

    /**
     * RV-DEV-06 calls this with its account/user and dictionary locks already held.
     * Persist the event and close the exercise first, then apply this group change before changing task/profile/plan
     * in that same transaction. The caller owns the task, long-term plan, receipt and single user-version advance.
     */
    public long applyConfirmedPractice(ReviewCommandExecutor.Scope scope, UUID groupId, long expectedSlotRevision,
                                       long activeVersion, UUID exerciseId, UUID eventId, Result result,
                                       LearningTransition.Outcome transition, Instant at) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new IllegalStateException("Confirmed practice requires the owning write transaction");
        }
        var group = reviews.findGroup(scope.userId(), groupId);
        if (group == null || !"ACTIVE".equals(group.status()) || group.slotRevision() != expectedSlotRevision
                || !Objects.equals(group.slotExerciseId(), exerciseId) || group.slotTaskId() == null) {
            throw stale();
        }
        var state = load(group, activeVersion);
        var member = state.entry(group.slotTaskId());
        var exercise = reviews.findExercise(scope.userId(), exerciseId);
        var event = reviews.findEventByExercise(scope.userId(), exerciseId);
        long sequence = nextPracticeSequence(group);
        if (!matches(group, member, exercise) || !"CONFIRMED".equals(exercise.status())
                || event == null || !event.id().equals(eventId) || event.groupSeq() != sequence
                || !event.result().equals(result.name()) || !event.occurredAt().equals(at)
                || !transition.next().obligation().userId().equals(scope.userId())) throw reconcile();
        var practice = GroupSchedule.afterPractice(member.fact(), group.practiceSeq(), group.errorCount(),
                group.waitHighWater(), transition, result);
        var next = member.withMember(practice.member(), practice.member().disposition() == Disposition.WAITING);
        var members = new ArrayList<>(state.members());
        replace(members, next);
        save(state, members, group.status(), null, null, practice.waitHighWater(),
                practice.practiceSeq(), practice.errorCount(), at);
        return sequence;
    }

    public static long nextPracticeSequence(ReviewRows.Group group) {
        return Math.incrementExact(group.practiceSeq());
    }

    void save(State before, List<Entry> entries, String status, UUID slotTask, UUID slotExercise,
              long tail, long p, long e, Instant at) {
        save(before, entries, status, slotTask, slotExercise, tail, p, e, at, false);
    }

    void closeForSourceSwitch(ReviewRows.Group group, long activeVersion, Instant at) {
        var state = load(group, activeVersion);
        clearUnconfirmedExercise(state, at);
        var remaining = state.members().stream().map(entry -> {
            var member = entry.fact();
            return member.disposition() == Disposition.WAITING
                    ? entry.withMember(new GroupSchedule.Member(member.taskId(), member.waitOrder(),
                            member.lastPracticeSeq(), Disposition.REMOVED, member.eligibility()), false)
                    : entry;
        }).toList();
        save(state, remaining, group.status(), null, null, group.waitHighWater(), group.practiceSeq(),
                group.errorCount(), at, true);
    }

    private void save(State before, List<Entry> entries, String status, UUID slotTask, UUID slotExercise,
                      long tail, long p, long e, Instant at, boolean switchedSources) {
        var group = before.group();
        if ("TERMINAL".equals(group.status())) throw stale();
        var counts = GroupSchedule.counts(entries.stream().map(Entry::fact).toList(), p, e);
        var outcome = counts.outcome();
        String settlement = null;
        if (outcome != null) {
            if (slotExercise != null) throw reconcile();
            status = "TERMINAL";
            slotTask = null;
            settlement = settlement(entries, counts, switchedSources);
        }
        for (int i = 0; i < entries.size(); i++) {
            var entry = entries.get(i);
            var next = outcome == null ? entry.row() : entry.withMember(entry.fact(), false).row();
            if (!before.members().get(i).row().equals(next)) reviews.updateMember(next);
        }
        long slotRevision = Objects.equals(slotTask, group.slotTaskId())
                && Objects.equals(slotExercise, group.slotExerciseId()) ? group.slotRevision()
                : Math.incrementExact(group.slotRevision());
        reviews.updateGroup(new ReviewRows.Group(group.id(), group.userId(), group.kind(), status,
                group.originalSize(), p, e, tail, slotTask, slotExercise, slotRevision,
                Math.incrementExact(group.revision()), outcome == null ? null : outcome.name(), settlement,
                outcome == null ? null : at, group.createdAt(), at), group.revision());
    }

    private static String settlement(List<Entry> entries, Counts counts, boolean switchedSources) {
        var json = JSON.createObjectNode().put("schemaVersion", 1).put("N", counts.n()).put("R", counts.r())
                .put("C", counts.c()).put("P", counts.p()).put("E", counts.e()).put("B", counts.b());
        if (switchedSources) json.put("switchedSources", true);
        var members = json.putArray("members");
        for (var entry : entries) {
            var member = entry.row();
            members.addObject().put("taskId", member.taskId().toString()).put("position", member.initialPosition())
                    .put("result", "WAITING".equals(member.disposition()) ? "BLOCKED" : member.disposition());
        }
        return JSON.writeValueAsString(json);
    }

    static void replace(List<Entry> entries, Entry next) {
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).row().taskId().equals(next.row().taskId())) {
                entries.set(i, next);
                return;
            }
        }
        throw reconcile();
    }

    static ApiProblem reconcile() {
        return new ApiProblem(409, "REVIEW_RECONCILE_REQUIRED", "复习状态待核对，请刷新后重试");
    }

    static ApiProblem stale() {
        return new ApiProblem(409, "REVIEW_STATE_STALE", "复习状态已变化，请刷新后重试");
    }
}
