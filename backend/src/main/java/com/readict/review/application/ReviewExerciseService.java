package com.readict.review.application;

import java.security.MessageDigest;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import com.readict.identity.domain.ReadictPrincipal;
import com.readict.lexical.application.ReviewLexicon;
import com.readict.lexical.application.ReviewLexicon.Stamp;
import com.readict.review.application.GroupEligibility.Input;
import com.readict.review.application.GroupTransactions.Slot;
import com.readict.review.application.ReviewCommandExecutor.Deferred;
import com.readict.review.application.ReviewCommandExecutor.ExecutionResult;
import com.readict.review.application.ReviewCommandExecutor.Terminal;
import com.readict.review.application.ReviewConfirmation.Outcome;
import com.readict.review.application.ReviewMaterialResolver.Blocked;
import com.readict.review.application.ReviewMaterialResolver.Ready;
import com.readict.review.application.ReviewMaterialResolver.Retry;
import com.readict.review.application.ReviewQuestionFactory.Draft;
import com.readict.review.application.ReviewQuestionFactory.Frozen;
import com.readict.review.application.ReviewQuestionFactory.QuestionType;
import com.readict.review.domain.learning.LearningTask.Eligibility;
import com.readict.review.domain.learning.LearningTask.Kind;
import com.readict.review.domain.learning.LearningTask.Qualification;
import com.readict.review.domain.question.A1Rules;
import com.readict.review.infrastructure.persistence.ReviewRepository;
import com.readict.review.infrastructure.persistence.ReviewRows;
import com.readict.shared.web.ApiProblem;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import static com.readict.review.application.GroupTransactions.reconcile;
import static com.readict.review.application.GroupTransactions.stale;

@Service
public class ReviewExerciseService {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final ReviewRepository reviews;
    private final ReviewWriteCoordinator coordinator;
    private final ReviewCommandExecutor commands;
    private final GroupTransactions groups;
    private final GroupCommandService groupCommands;
    private final GroupEligibility eligibility;
    private final ReviewMaterialResolver materials;
    private final ReviewQuestionFactory factory;
    private final LongTermPlans plans;
    private final ReviewLexicon lexicon;
    private final TransactionTemplate snapshot;

    public ReviewExerciseService(ReviewRepository reviews, ReviewWriteCoordinator coordinator, ReviewCommandExecutor commands,
                                 GroupTransactions groups, GroupCommandService groupCommands, GroupEligibility eligibility,
                                 ReviewMaterialResolver materials, ReviewQuestionFactory factory, ReviewLexicon lexicon,
                                 LongTermPlans plans, TransactionTemplate transactions) {
        this.reviews = reviews;
        this.coordinator = coordinator;
        this.commands = commands;
        this.groups = groups;
        this.groupCommands = groupCommands;
        this.eligibility = eligibility;
        this.materials = materials;
        this.factory = factory;
        this.plans = plans;
        this.lexicon = lexicon;
        snapshot = new TransactionTemplate(transactions.getTransactionManager());
        snapshot.setReadOnly(true);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    private record Ticket(Stamp stamp, Slot slot, Input input) {}
    public enum CurrentState { EMPTY, PREPARING, UNANSWERED, REVEALED, NEED_RECONCILE }
    public record Current(CurrentState state, Prompt prompt) {}
    public record Option(UUID id, String text) {}
    public record Context(UUID exampleId, String sentence, String surface, int start, int end) {}
    public record Prompt(UUID exerciseId, UUID taskId, UUID groupId, UUID favoriteId, String phase, QuestionType questionType, String state,
                         String slotRevision, String attemptRevision, String answerRevision, String headword, String ipa,
                         List<Option> options, Context context) {}

    public ExecutionResult publish(ReadictPrincipal principal, ReviewCommand command) {
        return publish(principal, command, plans::verifiesDue);
    }

    /** Due qualification, when it must be refreshed, uses an independently verified RV-DEV-05 input. */
    public ExecutionResult publish(ReadictPrincipal principal, ReviewCommand command, Predicate<Input> dueVerified) {
        if (command.operation() != ReviewCommand.Operation.PUBLISH) throw new IllegalArgumentException("Expected PUBLISH");
        try {
            return publishWithinBoundaries(principal, command, dueVerified);
        } catch (ReviewLexicon.Unavailable unavailable) {
            if ("DICTIONARY_STALE".equals(unavailable.getMessage())) throw stale();
            throw retry();
        }
    }

    private ExecutionResult publishWithinBoundaries(ReadictPrincipal principal, ReviewCommand command,
                                                    Predicate<Input> dueVerified) {
        var prepare = new AtomicReference<Ticket>();
        var preflight = commands.execute(principal, command, scope -> {
            var group = ownedGroup(scope.userId(), command.targetId());
            requireActive(group);
            var active = lexicon.lockActive();
            var state = groups.load(group, active.activeVersion());
            var slot = currentSlot(command, state);
            if (slot.exerciseId() != null) return reuse(group, state, active, slot);
            var member = state.entry(slot.taskId());
            prepare.set(new Ticket(active, slot, groupCommands.inspect(scope.userId(), member.row(), active.activeVersion())));
            return new Deferred();
        });
        if (!(preflight instanceof Deferred)) return preflight;

        Ticket ticket = prepare.get();
        UUID user = ticket.input().obligation().userId();
        UUID favorite = ticket.input().obligation().favoriteId();
        boolean withContext = ticket.slot().phase().name().equals("N2");
        var material = materials.resolve(user, favorite, ticket.stamp().activeVersion(), withContext,
                withContext ? reviews.groupSources(user, command.targetId()) : "");
        if (material instanceof Retry uncertain) {
            if ("DICTIONARY_STALE".equals(uncertain.reason())) throw stale();
            if ("FAVORITE_STATE_CHANGED".equals(uncertain.reason())) throw reconcile();
            throw retry();
        }
        Draft draft = null;
        Ready prepared = null;
        if (material instanceof Ready ready) {
            if (ticket.input().obligation().kind() == Kind.DUE && !dueVerified.test(ticket.input())) {
                throw reconcile();
            }
            prepared = ready;
            try {
                draft = factory.prepare(ticket.slot().phase(), ready);
            } catch (DataAccessException readFailure) {
                throw retry();
            } catch (IllegalStateException failure) {
                if ("FINAL_CHECK_FAILED".equals(failure.getMessage())) throw retry();
                throw failure;
            }
        }

        Draft completedDraft = draft;
        Ready ready = prepared;
        return commands.execute(principal, command, scope -> {
            var group = ownedGroup(scope.userId(), command.targetId());
            requireActive(group);
            var active = lexicon.lockActive();
            if (!active.equals(ticket.stamp())) throw stale();
            var state = groups.load(group, active.activeVersion());
            var slot = currentSlot(command, state);
            if (slot.exerciseId() != null) return reuse(group, state, active, slot);
            var entry = state.entry(slot.taskId());
            if (!ticket.slot().taskId().equals(slot.taskId()) || ticket.slot().phase() != slot.phase()
                    || ticket.slot().taskRevision() != slot.taskRevision()
                    || !ticket.input().equals(groupCommands.inspect(scope.userId(), entry.row(), active.activeVersion()))) throw stale();
            if (material instanceof Blocked blocked) {
                if (!active.equals(blocked.stamp()) || !materials.evidenceMatches(user, favorite, blocked.evidence())) throw stale();
                return groupCommands.applyQualifications(user, group, active.activeVersion(),
                        List.of(new GroupCommandService.Verified(ticket.input(), materials.blockedProof(ticket.input(), blocked))), null);
            }
            if (!active.equals(ready.stamp()) || !materials.evidenceMatches(user, favorite, ready.evidence())) throw stale();
            if (ticket.input().obligation().kind() == Kind.DUE && !plans.verifiesDue(ticket.input())) throw reconcile();
            var example = completedDraft.example();
            var digest = example == null ? null : ReviewMaterialResolver.exampleDigest(example);
            if (example != null && !matchesExample(user, favorite, example.id(), digest)) throw stale();

            var at = coordinator.now();
            if (entry.eligibility() != Eligibility.READY) {
                if ("BLOCKED".equals(entry.task().eligibility())) throw reconcile();
                eligibility.store(ticket.input(), new GroupEligibility.Proof(ticket.input().obligation(), Qualification.READY,
                        active.activeVersion(), A1Rules.VERSION, ready.digest()), at);
            }
            var id = UUID.randomUUID();
            reviews.insertExercise(new ReviewRows.Exercise(id, user, group.id(), slot.taskId(), favorite, slot.phase().name(),
                    "UNANSWERED", completedDraft.type().name(), completedDraft.fallback(), active.dataset().id(),
                    active.activeVersion(), A1Rules.VERSION, slot.slotRevision(), 1, 0,
                    JSON.writeValueAsString(completedDraft.frozen()), completedDraft.correctOptionId(),
                    example == null ? null : example.id(), digest, null, null, at, at, null));
            groups.attachExercise(state, id, at);
            return confirm(Outcome.APPLIED, group, slot.taskId(), id, true);
        });
    }

    public Current current(ReadictPrincipal principal, UUID groupId) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Current exercise requires an independent consistent read");
        }
        try {
            return snapshot.execute(status -> {
                var group = ownedGroup(principal.userId(), groupId);
                if (group.slotTaskId() == null) return new Current(CurrentState.EMPTY, null);
                var active = lexicon.active();
                var state = groups.load(group, active.activeVersion());
                var slot = groups.slot(state);
                if (slot.exerciseId() == null) return new Current(CurrentState.PREPARING, null);
                var exercise = reviews.findExercise(principal.userId(), slot.exerciseId());
                var frozen = authorizedFrozen(state, active, exercise);
                if ("REVEALED".equals(exercise.status())) return new Current(CurrentState.REVEALED, null);
                return new Current(CurrentState.UNANSWERED, prompt(exercise, frozen));
            });
        } catch (ReviewLexicon.Unavailable | DataAccessException unavailable) {
            return new Current(CurrentState.NEED_RECONCILE, null);
        } catch (ApiProblem problem) {
            if ("REVIEW_RECONCILE_REQUIRED".equals(problem.code())) return new Current(CurrentState.NEED_RECONCILE, null);
            throw problem;
        }
    }

    Prompt prompt(ReviewRows.Exercise exercise, Frozen frozen) {
        var type = QuestionType.valueOf(exercise.questionType());
        var options = frozen.options().stream().map(option -> new Option(option.id(), option.text())).toList();
        Context context = null;
        if (type == QuestionType.CONTEXT_RECALL) {
            var example = materials.example(exercise.userId(), exercise.favoriteId(), exercise.exampleId());
            if (example == null) throw reconcile();
            context = new Context(example.id(), example.sentence(), example.surface(), example.start(), example.end());
        }
        return new Prompt(exercise.id(), exercise.taskId(), exercise.groupId(), exercise.favoriteId(),
                exercise.phase(), type, exercise.status(), Long.toString(exercise.slotRevision()),
                Long.toString(exercise.attemptRevision()), Long.toString(exercise.answerRevision()),
                context == null ? frozen.headword() : null, context == null ? frozen.ipa() : null, options, context);
    }

    /** RV-DEV-06 reads this only after its own ownership, current slot, version and eligibility checks. */
    public static Frozen readFrozen(ReviewRows.Exercise exercise) {
        try {
            var payload = JSON.readValue(exercise.frozenPayload(), Frozen.class);
            boolean choice = "CHOICE".equals(exercise.questionType());
            boolean context = "CONTEXT_RECALL".equals(exercise.questionType());
            if (payload == null || choice && (payload.options().size() != 4
                    || payload.options().stream().map(ReviewQuestionFactory.FrozenOption::id).distinct().count() != 4
                    || payload.options().stream().noneMatch(option -> option.id().equals(exercise.correctOptionId())))
                    || !choice && (!payload.options().isEmpty() || exercise.correctOptionId() != null)
                    || context != (exercise.exampleId() != null && exercise.exampleDigest() != null)
                    || payload.answerSenseIds().isEmpty()) throw reconcile();
            return payload;
        } catch (JacksonException | IllegalArgumentException unreadable) {
            throw reconcile();
        }
    }

    private Terminal reuse(ReviewRows.Group group, GroupTransactions.State state, Stamp active, Slot slot) {
        authorizedFrozen(state, active, reviews.findExercise(group.userId(), slot.exerciseId()));
        return confirm(Outcome.REUSED_EXERCISE, group, slot.taskId(), slot.exerciseId(), false);
    }

    Frozen authorizedFrozen(GroupTransactions.State state, Stamp active, ReviewRows.Exercise exercise) {
        if (exercise == null || state.entry(exercise.taskId()).eligibility() != Eligibility.READY
                || exercise.activeVersion() != active.activeVersion() || !exercise.datasetId().equals(active.dataset().id())
                || !A1Rules.VERSION.equals(exercise.ruleVersion())
                || exercise.exampleId() != null && !matchesExample(exercise.userId(), exercise.favoriteId(),
                        exercise.exampleId(), exercise.exampleDigest())) throw reconcile();
        var entry = state.entry(exercise.taskId());
        if ("DUE".equals(entry.task().kind())
                && !plans.verifiesDue(groupCommands.inspect(exercise.userId(), entry.row(), active.activeVersion()))) {
            throw reconcile();
        }
        var frozen = readFrozen(exercise);
        if (!active.dataset().contentHash().equals(frozen.contentHash())) throw reconcile();
        return frozen;
    }

    boolean publicationInvalid(ReviewRows.Exercise exercise, long activeVersion) {
        return exercise.activeVersion() != activeVersion || exercise.exampleId() != null
                && !matchesExample(exercise.userId(), exercise.favoriteId(), exercise.exampleId(), exercise.exampleDigest());
    }

    private boolean matchesExample(UUID user, UUID favorite, UUID exampleId, byte[] digest) {
        var example = materials.example(user, favorite, exampleId);
        return example != null && digest != null
                && MessageDigest.isEqual(ReviewMaterialResolver.exampleDigest(example), digest);
    }

    private Slot currentSlot(ReviewCommand command, GroupTransactions.State state) {
        var slot = groups.slot(state);
        if (slot == null || slot.slotRevision() != (long) command.body().get("slotRevision")) throw stale();
        return slot;
    }

    private ReviewRows.Group ownedGroup(UUID userId, UUID groupId) {
        var group = reviews.findGroup(userId, groupId);
        if (group == null) throw new ApiProblem(404, "REVIEW_RESOURCE_NOT_FOUND", "复习组不存在");
        return group;
    }

    private static void requireActive(ReviewRows.Group group) {
        if (!"ACTIVE".equals(group.status())) throw stale();
    }

    private static Terminal confirm(Outcome outcome, ReviewRows.Group group, UUID task, UUID exercise, boolean changed) {
        return new Terminal(new ReviewConfirmation.Facts(outcome, group.id(), task, exercise, null), changed);
    }

    private static ApiProblem retry() {
        return new ApiProblem(503, "REVIEW_MATERIAL_RETRY_REQUIRED", "复习材料暂不可用，请重试原题");
    }
}
