package com.readict.review.application;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import com.readict.identity.domain.ReadictPrincipal;
import com.readict.lexical.infrastructure.persistence.mapper.DictionaryMapper;
import com.readict.review.application.GroupCommandService.RejectedPublication;
import com.readict.review.application.GroupCommandService.Verified;
import com.readict.review.application.ReviewCommandExecutor.Deferred;
import com.readict.review.application.ReviewCommandExecutor.ExecutionResult;
import com.readict.review.application.ReviewCommandExecutor.Terminal;
import com.readict.review.application.ReviewConfirmation.Facts;
import com.readict.review.application.ReviewConfirmation.Outcome;
import com.readict.review.domain.group.GroupSchedule;
import com.readict.review.domain.learning.LearningTask.Eligibility;
import com.readict.review.infrastructure.persistence.ReviewRepository;
import org.springframework.stereotype.Service;

import static com.readict.review.application.GroupTransactions.reconcile;
import static com.readict.review.application.GroupTransactions.stale;

@Service
public class ReviewGroups {
    private final ReviewCommandExecutor commands;
    private final GroupCommandService groupCommands;
    private final GroupTransactions groups;
    private final ReviewMaterialResolver materials;
    private final ReviewExerciseService exercises;
    private final ReviewRepository reviews;
    private final DictionaryMapper dictionary;

    public ReviewGroups(ReviewCommandExecutor commands, GroupCommandService groupCommands, GroupTransactions groups,
                        ReviewMaterialResolver materials, ReviewExerciseService exercises, ReviewRepository reviews,
                        DictionaryMapper dictionary) {
        this.commands = commands;
        this.groupCommands = groupCommands;
        this.groups = groups;
        this.materials = materials;
        this.exercises = exercises;
        this.reviews = reviews;
        this.dictionary = dictionary;
    }

    public ExecutionResult select(ReadictPrincipal principal, ReviewCommand command) {
        var verified = new ArrayList<Verified>();
        while (true) {
            try {
                return groupCommands.select(principal, command, verified);
            } catch (GroupCommandService.QualificationRequired check) {
                if (verified.size() == GroupSchedule.MAX_MEMBERS || verified.stream()
                        .anyMatch(item -> item.input().task().id().equals(check.taskId()))) throw reconcile();
                var input = groupCommands.qualificationInput(principal, command.targetId(), check.taskId());
                var proof = materials.probe().verify(input);
                if (!proof.actionable(input)) throw reconcile();
                verified.add(new Verified(input, proof));
            }
        }
    }

    private record Published(GroupEligibility.Input input, RejectedPublication versions, boolean invalid) {}

    public ExecutionResult retry(ReadictPrincipal principal, ReviewCommand command) {
        var pending = new ArrayList<GroupEligibility.Input>();
        var published = new AtomicReference<Published>();
        var preflight = commands.execute(principal, command, scope -> {
            var group = groupCommands.ownedGroup(scope.userId(), command.targetId());
            if ("TERMINAL".equals(group.status())) {
                return new Terminal(new Facts(Outcome.ALREADY_TERMINAL, group.id(), null, null, null), false);
            }
            if (group.revision() != (long) command.body().get("expectedGroupRevision")) throw stale();
            long activeVersion = dictionary.lockActiveVersionForShare();
            var state = groups.load(group, activeVersion);
            var slot = groups.slot(state);
            if (slot != null && slot.exerciseId() != null) {
                var row = reviews.findExercise(scope.userId(), slot.exerciseId());
                var input = groupCommands.inspect(scope.userId(), state.entry(slot.taskId()).row(), activeVersion);
                var versions = new RejectedPublication(row.id(), row.slotRevision(), row.attemptRevision(), row.answerRevision());
                published.set(new Published(input, versions, exercises.publicationInvalid(row, activeVersion)));
                pending.add(input);
            }
            for (var member : state.members()) {
                if (member.row().holdsTask() && member.eligibility() != Eligibility.READY
                        && (published.get() == null || !member.task().id().equals(slot.taskId()))) {
                    pending.add(groupCommands.inspect(scope.userId(), member.row(), activeVersion));
                }
            }
            return new Deferred();
        });
        if (!(preflight instanceof Deferred)) return preflight;
        var verified = new ArrayList<Verified>();
        var current = published.get();
        var probe = materials.probe();
        RejectedPublication rejected = null;
        for (var input : pending) {
            var proof = probe.verify(input);
            boolean isPublished = current != null && current.input().equals(input);
            if (!proof.actionable(input)) {
                if (isPublished && current.invalid()) throw reconcile();
                continue;
            }
            if (isPublished && (current.invalid() || proof.qualification().eligibility() == Eligibility.BLOCKED)) {
                rejected = current.versions();
            }
            verified.add(new Verified(input, proof));
        }
        if (verified.isEmpty() && !pending.isEmpty()) throw reconcile();
        return groupCommands.retry(principal, command, List.copyOf(verified), rejected);
    }
}
