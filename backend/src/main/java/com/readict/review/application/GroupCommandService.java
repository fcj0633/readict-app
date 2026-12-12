package com.readict.review.application;

import static com.readict.review.application.GroupTransactions.reconcile;
import static com.readict.review.application.GroupTransactions.stale;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.readict.identity.domain.ReadictPrincipal;
import com.readict.lexical.infrastructure.persistence.mapper.DictionaryMapper;
import com.readict.review.application.GroupEligibility.Input;
import com.readict.review.application.GroupEligibility.Proof;
import com.readict.review.application.GroupTransactions.Entry;
import com.readict.review.application.GroupTransactions.Slot;
import com.readict.review.application.ReviewCommandExecutor.ExecutionResult;
import com.readict.review.application.ReviewCommandExecutor.Terminal;
import com.readict.review.application.ReviewConfirmation.Outcome;
import com.readict.review.domain.group.GroupSchedule;
import com.readict.review.domain.learning.LearningTask.Eligibility;
import com.readict.review.infrastructure.persistence.ReviewRepository;
import com.readict.review.infrastructure.persistence.ReviewRows;
import com.readict.shared.web.ApiProblem;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class GroupCommandService {
    private final ReviewRepository reviews;
    private final ReviewCommandExecutor commands;
    private final ReviewWriteCoordinator coordinator;
    private final GroupTransactions groups;
    private final GroupEligibility eligibility;
    private final DictionaryMapper dictionary;
    private final TransactionTemplate snapshotTx;

    public GroupCommandService(ReviewRepository reviews, ReviewCommandExecutor commands,
                               ReviewWriteCoordinator coordinator, GroupTransactions groups,
                               GroupEligibility eligibility, DictionaryMapper dictionary, TransactionTemplate transaction) {
        this.reviews = reviews;
        this.commands = commands;
        this.coordinator = coordinator;
        this.groups = groups;
        this.eligibility = eligibility;
        this.dictionary = dictionary;
        snapshotTx = new TransactionTemplate(transaction.getTransactionManager());
        snapshotTx.setReadOnly(true);
        snapshotTx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    public record Snapshot(ReviewRows.Group group, long userVersion, GroupSchedule.Counts progress,
                           int unknown, Slot slot, long activeVersion, boolean mustCheckSlot) {}
    public record Verified(Input input, Proof proof) {}

    /** Supplied by the owning use case after the original submission is known not to have committed. */
    public record RejectedPublication(UUID exerciseId, long slotRevision, long attemptRevision, long answerRevision) {}

    public Snapshot snapshot(ReadictPrincipal principal, UUID groupId) {
        requireIndependentRead();
        return snapshotTx.execute(status -> snapshotInTransaction(principal.userId(), groupId));
    }

    Snapshot snapshotInTransaction(UUID user, UUID groupId) {
        var group = ownedGroup(user, groupId);
        var version = reviews.findUserState(user);
        long activeVersion = dictionary.activeVersion();
        if (terminal(group)) {
            return new Snapshot(group, version == null ? 0 : version.version(), null, 0, null, activeVersion, false);
        }
        var state = groups.load(group, activeVersion);
        var slot = groups.slot(state);
        int unknown = (int) state.facts().stream().filter(member ->
                member.disposition() == GroupSchedule.Disposition.WAITING
                        && member.eligibility() == Eligibility.UNCHECKED).count();
        boolean check = slot != null && (state.entry(slot.taskId()).eligibility() != Eligibility.READY
                || slot.exerciseId() != null
                && reviews.findExercise(user, slot.exerciseId()).activeVersion() != activeVersion);
        return new Snapshot(group, version == null ? 0 : version.version(),
                GroupSchedule.counts(state.facts(), group.practiceSeq(), group.errorCount()),
                unknown, slot, activeVersion, check);
    }

    /** Group lookup/authorization and a consistent evidence input. The caller evaluates its probe after this read. */
    public Input qualificationInput(ReadictPrincipal principal, UUID groupId, UUID taskId) {
        requireIndependentRead();
        return snapshotTx.execute(status -> {
            var group = ownedGroup(principal.userId(), groupId);
            if (terminal(group)) throw stale();
            var member = reviews.findMember(group.userId(), groupId, taskId);
            if (member == null || !member.holdsTask()) throw stale();
            return inspect(group.userId(), member, dictionary.activeVersion());
        });
    }

    public ExecutionResult changePause(ReadictPrincipal principal, ReviewCommand command) {
        boolean pause = switch (command.operation()) {
            case PAUSE -> true;
            case RESUME -> false;
            default -> throw new IllegalArgumentException("Expected PAUSE or RESUME");
        };
        return commands.execute(principal, command, scope -> {
            var group = ownedGroup(scope.userId(), command.targetId());
            if (terminal(group)) return confirm(Outcome.ALREADY_TERMINAL, group, null, null, false);
            requireRevision(command, group);
            long activeVersion = dictionary.lockActiveVersionForShare();
            var state = groups.load(group, activeVersion);
            var slot = groups.slot(state);
            if (!pause && slot != null) {
                if (state.entry(slot.taskId()).eligibility() != Eligibility.READY || slot.exerciseId() != null
                        && reviews.findExercise(scope.userId(), slot.exerciseId()).activeVersion() != activeVersion) {
                    throw reconcile();
                }
            }
            String next = pause ? "PAUSED" : "ACTIVE";
            boolean changed = !group.status().equals(next);
            if (changed) groups.save(state, state.members(), next, group.slotTaskId(), group.slotExerciseId(),
                    group.waitHighWater(), group.practiceSeq(), group.errorCount(), coordinator.now());
            return confirm(Outcome.APPLIED, group, null, null, changed);
        });
    }

    public ExecutionResult select(ReadictPrincipal principal, ReviewCommand command) {
        return select(principal, command, List.of());
    }

    ExecutionResult select(ReadictPrincipal principal, ReviewCommand command, List<Verified> verified) {
        requireOperation(command, ReviewCommand.Operation.SELECT);
        var batch = List.copyOf(verified);
        return commands.execute(principal, command, scope -> {
            var group = ownedGroup(scope.userId(), command.targetId());
            if (terminal(group)) return confirm(Outcome.ALREADY_TERMINAL, group, null, null, false);
            requireRevision(command, group);
            if (!"ACTIVE".equals(group.status())) throw new ApiProblem(409, "REVIEW_GROUP_PAUSED", "请先恢复复习组");
            long activeVersion = dictionary.lockActiveVersionForShare();
            var state = groups.load(group, activeVersion);
            var current = groups.slot(state);
            if (current != null) {
                if (state.entry(current.taskId()).eligibility() != Eligibility.READY || current.exerciseId() != null
                        && reviews.findExercise(scope.userId(), current.exerciseId()).activeVersion() != activeVersion) {
                    throw reconcile();
                }
                return confirm(Outcome.REUSED_SLOT, group, current.taskId(), current.exerciseId(), false);
            }
            boolean qualified = false;
            if (!batch.isEmpty()) {
                qualified = applyQualifications(scope.userId(), group, activeVersion, batch, null).stateChanged();
                group = ownedGroup(scope.userId(), command.targetId());
                if (terminal(group)) return confirm(Outcome.APPLIED, group, null, null, qualified);
                state = groups.load(group, activeVersion);
            }
            var selected = GroupSchedule.select(state.facts(), group.practiceSeq());
            if (selected.decision() == GroupSchedule.Decision.CHECK) throw new QualificationRequired(selected.taskId());
            groups.save(state, state.members(), group.status(), selected.taskId(), null, group.waitHighWater(),
                    group.practiceSeq(), group.errorCount(), coordinator.now());
            return confirm(Outcome.APPLIED, group, selected.taskId(), null, true);
        });
    }

    /** Carries the earliest candidate whose eligibility must be checked outside the lock. */
    public static final class QualificationRequired extends RuntimeException {
        private final UUID taskId;

        QualificationRequired(UUID taskId) {
            super("Group selection requires current qualification");
            this.taskId = taskId;
        }

        public UUID taskId() { return taskId; }
    }

    /**
     * Applies bounded, independently verified member evidence in its own command transaction.
     * A verified bad published question requires the exact old slot/answer plus the caller's reconciliation.
     * A transient preparation failure leaves the slot untouched and needs no write here.
     */
    public ExecutionResult retry(ReadictPrincipal principal, ReviewCommand command, List<Verified> verified,
                                 RejectedPublication rejected) {
        requireOperation(command, ReviewCommand.Operation.RETRY);
        var batch = List.copyOf(verified);
        if (batch.size() > GroupSchedule.MAX_MEMBERS) throw new IllegalArgumentException("Invalid evidence batch");
        return commands.execute(principal, command, scope -> {
            var group = ownedGroup(scope.userId(), command.targetId());
            if (terminal(group)) return confirm(Outcome.ALREADY_TERMINAL, group, null, null, false);
            requireRevision(command, group);
            long activeVersion = dictionary.lockActiveVersionForShare();
            return applyQualifications(scope.userId(), group, activeVersion, batch, rejected);
        });
    }

    Terminal applyQualifications(UUID userId, ReviewRows.Group group, long activeVersion,
                                 List<Verified> batch, RejectedPublication rejected) {
        var state = groups.load(group, activeVersion);
        var slot = groups.slot(state);
        if (rejected != null) requireRejection(userId, slot, rejected);
        var evidence = new HashMap<UUID, Verified>();
        for (var item : batch) {
            if (item.input().task() == null || !item.proof().actionable(item.input())
                    || evidence.putIfAbsent(item.input().task().id(), item) != null) throw reconcile();
            var member = state.entry(item.input().task().id());
            if (!member.row().holdsTask() || !item.input().equals(inspect(userId, member.row(), activeVersion))) {
                throw stale();
            }
        }
        if (rejected != null && !evidence.containsKey(slot.taskId())) throw reconcile();
        var next = new ArrayList<>(state.members());
        var at = coordinator.now();
        long tail = group.waitHighWater();
        boolean clearSlot = false;
        boolean changed = false;
        for (var fact : GroupSchedule.waitingInOrder(state.facts())) {
            var item = evidence.get(fact.taskId());
            if (item == null) continue;
            var old = state.entry(fact.taskId());
            var task = eligibility.store(item.input(), item.proof(), at);
            var qualified = item.proof().qualification().eligibility();
            boolean current = slot != null && fact.taskId().equals(slot.taskId());
            boolean invalid = current && rejected != null;
            if (current && qualified == Eligibility.BLOCKED && slot.exerciseId() != null && !invalid) {
                throw reconcile();
            }
            var entry = new Entry(old.row(), task, qualified);
            if (qualified == Eligibility.READY && ("BLOCKED".equals(old.task().eligibility()) || invalid)) {
                tail = Math.incrementExact(tail);
                entry = entry.withMember(entry.fact().atTail(tail), true);
            }
            GroupTransactions.replace(next, entry);
            clearSlot |= current && (invalid || qualified == Eligibility.BLOCKED);
            changed |= task != item.input().task() || !entry.row().equals(old.row());
        }
        if (clearSlot) groups.clearUnconfirmedExercise(state, at);
        if (changed || clearSlot) {
            groups.save(state, next, group.status(), clearSlot ? null : group.slotTaskId(),
                    clearSlot ? null : group.slotExerciseId(), tail, group.practiceSeq(), group.errorCount(), at);
        }
        return confirm(Outcome.APPLIED, group, null, null, changed || clearSlot);
    }

    private void requireRejection(UUID userId, Slot slot, RejectedPublication rejected) {
        if (slot == null || !Objects.equals(slot.exerciseId(), rejected.exerciseId())
                || slot.slotRevision() != rejected.slotRevision()) throw stale();
        var exercise = reviews.findExercise(userId, rejected.exerciseId());
        if (exercise == null || exercise.attemptRevision() != rejected.attemptRevision()
                || exercise.answerRevision() != rejected.answerRevision()
                || reviews.findEventByExercise(userId, rejected.exerciseId()) != null) throw reconcile();
    }

    Input inspect(UUID userId, ReviewRows.Member member, long activeVersion) {
        var favorite = reviews.findFavoriteCandidate(userId, member.favoriteId());
        var input = favorite == null ? null : eligibility.inspect(userId, favorite, coordinator.now(), activeVersion);
        if (input == null || input.task() == null || !input.task().id().equals(member.taskId())) throw reconcile();
        return input;
    }

    ReviewRows.Group ownedGroup(UUID user, UUID groupId) {
        var group = reviews.findGroup(user, groupId);
        if (group == null) throw new ApiProblem(404, "REVIEW_RESOURCE_NOT_FOUND", "复习组不存在");
        return group;
    }

    private static boolean terminal(ReviewRows.Group group) { return "TERMINAL".equals(group.status()); }

    private static Terminal confirm(Outcome outcome, ReviewRows.Group group, UUID task, UUID exercise, boolean changed) {
        return new Terminal(new ReviewConfirmation.Facts(outcome, group.id(), task, exercise, null), changed);
    }

    private static void requireOperation(ReviewCommand command, ReviewCommand.Operation operation) {
        if (command.operation() != operation) throw new IllegalArgumentException("Unexpected group command");
    }

    private static void requireRevision(ReviewCommand command, ReviewRows.Group group) {
        if ((long) command.body().get("expectedGroupRevision") != group.revision()) throw stale();
    }

    private static void requireIndependentRead() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Group snapshot needs its own read boundary");
        }
    }
}
