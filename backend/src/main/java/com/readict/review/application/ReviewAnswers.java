package com.readict.review.application;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import com.readict.identity.domain.ReadictPrincipal;
import com.readict.lexical.application.ReviewLexicon;
import com.readict.review.application.ReviewCommand.Action;
import com.readict.review.application.ReviewCommand.Operation;
import com.readict.review.application.ReviewCommandExecutor.ExecutionResult;
import com.readict.review.application.ReviewCommandExecutor.Terminal;
import com.readict.review.application.ReviewConfirmation.Facts;
import com.readict.review.application.ReviewConfirmation.FormalPractice;
import com.readict.review.application.ReviewConfirmation.Outcome;
import com.readict.review.domain.learning.LearningTask.Kind;
import com.readict.review.domain.learning.LearningTask.Rating;
import com.readict.review.domain.learning.LearningTask.Result;
import com.readict.review.domain.learning.LearningTransition;
import com.readict.review.domain.learning.LearningTransition.ConfirmedPractice;
import com.readict.review.domain.memory.MemoryPlan;
import com.readict.review.infrastructure.persistence.CompletionPlanSnapshot;
import com.readict.review.infrastructure.persistence.ReviewRepository;
import com.readict.review.infrastructure.persistence.ReviewRows;
import com.readict.shared.web.ApiProblem;
import org.springframework.stereotype.Service;

import static com.readict.review.application.GroupTransactions.reconcile;
import static com.readict.review.application.GroupTransactions.stale;

@Service
public class ReviewAnswers {
    private final ReviewRepository reviews;
    private final ReviewCommandExecutor commands;
    private final ReviewWriteCoordinator coordinator;
    private final GroupTransactions groups;
    private final ReviewLexicon lexicon;
    private final ReviewExerciseService exercises;
    private final ReviewMaterialResolver materials;
    private final LongTermPlans plans;
    private final LongTermCompletion completion;

    public ReviewAnswers(ReviewRepository reviews, ReviewCommandExecutor commands, ReviewWriteCoordinator coordinator,
                         GroupTransactions groups, ReviewLexicon lexicon, ReviewExerciseService exercises,
                         ReviewMaterialResolver materials, LongTermPlans plans, LongTermCompletion completion) {
        this.reviews = reviews;
        this.commands = commands;
        this.coordinator = coordinator;
        this.groups = groups;
        this.lexicon = lexicon;
        this.exercises = exercises;
        this.materials = materials;
        this.plans = plans;
        this.completion = completion;
    }

    public ExecutionResult execute(ReadictPrincipal principal, ReviewCommand command) {
        return commands.execute(principal, command, scope -> {
            UUID user = scope.userId();
            var exercise = reviews.findExercise(user, command.targetId());
            if (exercise == null) throw new ApiProblem(404, "REVIEW_RESOURCE_NOT_FOUND", "复习题不存在或已不可访问");
            if (reviews.findEventByExercise(user, exercise.id()) != null) {
                throw new ApiProblem(409, "EXERCISE_ALREADY_CONFIRMED", "本题已正式确认，请核对学习组和原请求");
            }
            var stamp = lockMaterial(exercise);
            var group = reviews.findGroup(user, exercise.groupId());
            if (group == null || !"ACTIVE".equals(group.status()) || !exercise.id().equals(group.slotExerciseId())) {
                throw stale();
            }
            var state = groups.load(group, stamp.activeVersion());
            var slot = groups.slot(state);
            if (slot == null || exercise.slotRevision() != version(command, "slotRevision")
                    || exercise.attemptRevision() != version(command, "attemptRevision")) throw stale();

            boolean reveal = command.operation() == Operation.REVEAL;
            if (reveal ? !"UNANSWERED".equals(exercise.status()) || exercise.answerRevision() != 0
                    : !"REVEALED".equals(exercise.status()) || exercise.answerRevision() != version(command, "answerRevision")) {
                throw stale();
            }
            var frozen = exercises.authorizedFrozen(state, stamp, exercise);
            if (command.operation() == Operation.SUBMIT) {
                feedbackMaterial(exercise, frozen);
                return submit(scope, group, state.entry(slot.taskId()).task(), exercise, stamp);
            }
            // Revealing a tentative result requires reliable feedback at the point of the write.
            if (reveal) {
                feedbackMaterial(exercise, frozen);
                UUID option = (UUID) command.body().get("optionId");
                Result result = score(exercise, frozen, (Action) command.body().get("action"), option);
                reviews.saveExerciseAnswer(exercise, "REVEALED", exercise.attemptRevision(), 1,
                        option, result, coordinator.now());
            } else if (command.operation() == Operation.CORRECT) {
                feedbackMaterial(exercise, frozen);
                if ("CHOICE".equals(exercise.questionType()) || !"PASS".equals(exercise.provisionalResult())) throw stale();
                reviews.saveExerciseAnswer(exercise, "REVEALED", exercise.attemptRevision(),
                        Math.incrementExact(exercise.answerRevision()), null, Result.FAIL, coordinator.now());
            } else if (command.operation() == Operation.REOPEN) {
                reviews.saveExerciseAnswer(exercise, "UNANSWERED", Math.incrementExact(exercise.attemptRevision()),
                        0, null, null, coordinator.now());
            } else {
                throw new IllegalArgumentException("Unexpected answer command");
            }
            return new Terminal(new Facts(Outcome.APPLIED, group.id(), exercise.taskId(), exercise.id(), null), true);
        });
    }

    private Terminal submit(ReviewCommandExecutor.Scope scope, ReviewRows.Group group, ReviewRows.Task task,
                            ReviewRows.Exercise exercise, ReviewLexicon.Stamp stamp) {
        var current = GroupEligibility.toLearningTask(task);
        var profile = reviews.findProfile(scope.userId(), exercise.favoriteId());
        var user = reviews.findUserState(scope.userId());
        var zone = ReviewTime.zone(user.zoneId());
        MemoryPlan previous = null;
        if (current.obligation().kind() == Kind.DUE) {
            var checked = plans.assess(scope.userId(), exercise.favoriteId());
            if (checked.status() != LongTermPlans.Status.AVAILABLE) throw reconcile();
            previous = checked.plan();
        }
        UUID eventId = UUID.randomUUID();
        long sequence = GroupTransactions.nextPracticeSequence(group);
        Instant last = reviews.latestPracticeTime(scope.userId(), task.id(), group.id());
        Instant at = coordinator.now();
        Result result = Result.valueOf(exercise.provisionalResult());
        LearningTransition.Outcome outcome;
        try {
            outcome = LearningTransition.decide(current,
                    new ConfirmedPractice(task.id(), exercise.id(), eventId, current.phase(), result, at), last);
        } catch (IllegalStateException illegal) {
            throw reconcile();
        }
        var intent = outcome.completion().orElse(null);
        if (intent != null && zone == null) {
            throw new ApiProblem(409, "REVIEW_ZONE_REQUIRED", "请先确认学习时区");
        }
        LongTermCompletion.Proposal proposal = null;
        if (intent != null) {
            try {
                proposal = completion.calculate(intent, current, profile, previous, previous == null ? null : previous.revision());
            } catch (LongTermCompletion.Failure failure) {
                throw reconcile();
            }
        }
        var event = new ReviewRows.Event(eventId, scope.userId(), exercise.id(), group.id(), task.id(),
                task.favoriteId(), sequence, task.phase(), result.name(), exercise.attemptRevision(),
                exercise.answerRevision(), at, intent == null ? null : intent.kind().name(),
                intent == null ? null : ReviewTime.learningDate(at, zone), intent == null ? null : zone.getId(),
                intent == null ? null : intent.rating() == Rating.AGAIN ? 1 : 3,
                intent == null ? null : intent.observedAt(), proposal == null ? null : proposal.snapshot().generation(),
                proposal == null ? null : CompletionPlanSnapshot.encode(proposal.snapshot()));
        reviews.insertEvent(event);
        reviews.saveExerciseAnswer(exercise, "CONFIRMED", exercise.attemptRevision(),
                exercise.answerRevision(), null, null, at);
        groups.applyConfirmedPractice(scope, group.id(), exercise.slotRevision(), stamp.activeVersion(),
                exercise.id(), event.id(), result, outcome, at);
        reviews.saveTaskTransition(task, outcome.next(), at);
        if (proposal != null) {
            var plan = CompletionPlanSnapshot.row(scope.userId(), task.favoriteId(), event.id(), proposal.snapshot(),
                    previous == null ? 1 : Math.incrementExact(previous.revision()), at);
            if (previous == null) {
                reviews.completeProfile(profile, event.id(), at);
                reviews.insertPlan(plan);
            } else {
                reviews.updatePlan(plan, previous.snapshot().generation(), previous.revision());
            }
        }
        var formal = new FormalPractice(event.id(), sequence, result, proposal != null);
        return new Terminal(new Facts(Outcome.APPLIED, group.id(), task.id(), exercise.id(), formal), true);
    }

    ReviewMaterialResolver.Ready feedbackMaterial(ReviewRows.Exercise exercise, ReviewQuestionFactory.Frozen frozen) {
        var material = materials.resolve(exercise.userId(), exercise.favoriteId(), exercise.activeVersion(), false);
        if (material instanceof ReviewMaterialResolver.Ready ready && ready.digest().equals(frozen.materialDigest())
                && ready.usable().stream().map(sense -> sense.id()).toList().containsAll(frozen.answerSenseIds())) {
            return ready;
        }
        if (material instanceof ReviewMaterialResolver.Blocked) throw materialChanged();
        throw reconcile();
    }

    private ReviewLexicon.Stamp lockMaterial(ReviewRows.Exercise exercise) {
        try {
            var active = lexicon.lockActive();
            if (exercise.activeVersion() != active.activeVersion() || !exercise.datasetId().equals(active.dataset().id())) {
                throw materialChanged();
            }
            return active;
        } catch (ReviewLexicon.Unavailable unavailable) {
            throw new ApiProblem(503, "REVIEW_PREPARATION_UNAVAILABLE", "复习资料暂不可用");
        }
    }

    private static Result score(ReviewRows.Exercise row, ReviewQuestionFactory.Frozen frozen, Action action, UUID option) {
        if ("CHOICE".equals(row.questionType())) {
            if (action == Action.SHOW_ANSWER) return Result.FAIL;
            if (action == Action.SELECT_OPTION && frozen.options().stream().anyMatch(item -> item.id().equals(option))) {
                return Objects.equals(row.correctOptionId(), option) ? Result.PASS : Result.FAIL;
            }
        } else {
            if (action == Action.KNOW) return Result.PASS;
            if (action == Action.DONT_KNOW) return Result.FAIL;
        }
        throw new ApiProblem(400, "INVALID_REQUEST", "本题不支持该作答操作");
    }

    private static long version(ReviewCommand command, String key) {
        return (long) command.body().get(key);
    }

    static ApiProblem materialChanged() {
        return new ApiProblem(409, "REVIEW_MATERIAL_CHANGED", "题面资料已变化，请重新核对");
    }
}
