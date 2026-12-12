package com.readict.review.application;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.readict.favorites.application.FavoriteReviewMaterials;
import com.readict.identity.domain.ReadictPrincipal;
import com.readict.lexical.application.ReviewLexicon;
import com.readict.lexical.infrastructure.persistence.mapper.DictionaryMapper;
import com.readict.review.application.ReviewCommandExecutor.ExecutionResult;
import com.readict.review.application.ReviewCommandExecutor.Terminal;
import com.readict.review.application.ReviewConfirmation.Facts;
import com.readict.review.application.ReviewConfirmation.Outcome;
import com.readict.review.domain.learning.LearningEligibility;
import com.readict.review.domain.learning.LearningTask.Eligibility;
import com.readict.review.domain.learning.LearningTask.Kind;
import com.readict.review.infrastructure.persistence.ReviewRepository;
import com.readict.review.infrastructure.persistence.ReviewRows;
import com.readict.shared.web.ApiProblem;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import static com.readict.review.application.GroupTransactions.reconcile;
import static com.readict.review.application.GroupTransactions.stale;

@Service
public class ReviewViews {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int PAGE_SIZE = 100;
    private final ReviewRepository reviews;
    private final GroupEligibility eligibility;
    private final LongTermPlans plans;
    private final DictionaryMapper dictionary;
    private final ReviewWriteCoordinator coordinator;
    private final ReviewCommandExecutor commands;
    private final GroupCommandService groupCommands;
    private final GroupTransactions groups;
    private final ReviewExerciseService exercises;
    private final ReviewAnswers answers;
    private final ReviewMaterialResolver materials;
    private final FavoriteReviewMaterials favorites;
    private final ReviewLexicon lexicon;
    private final TransactionTemplate snapshot;

    public ReviewViews(ReviewRepository reviews, GroupEligibility eligibility, LongTermPlans plans,
                       DictionaryMapper dictionary, ReviewWriteCoordinator coordinator, ReviewCommandExecutor commands,
                       GroupCommandService groupCommands, GroupTransactions groups, ReviewExerciseService exercises,
                       ReviewAnswers answers, ReviewMaterialResolver materials, FavoriteReviewMaterials favorites,
                       ReviewLexicon lexicon, TransactionTemplate transaction) {
        this.reviews = reviews;
        this.eligibility = eligibility;
        this.plans = plans;
        this.dictionary = dictionary;
        this.coordinator = coordinator;
        this.commands = commands;
        this.groupCommands = groupCommands;
        this.groups = groups;
        this.exercises = exercises;
        this.answers = answers;
        this.materials = materials;
        this.favorites = favorites;
        this.lexicon = lexicon;
        snapshot = new TransactionTemplate(transaction.getTransactionManager());
        snapshot.setReadOnly(true);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    public record Preferences(boolean autoAudio, String zoneId) {}
    public record Settings(String userVersion, String serverNow, String learningDate, boolean autoAudio, String zoneId) {}
    public record ActiveGroup(UUID groupId, String status, String groupRevision) {}
    public record HomeKind(Long pending, Long blocked, Long unchecked, Long completedToday, ActiveGroup activeGroup) {}
    public record Anomalies(long unknownDue, long identity) {}
    public record Home(String userVersion, String serverNow, String learningDate, String zoneId, String countsStatus,
                       HomeKind initial, HomeKind due, Anomalies anomalies, Preferences preferences) {}
    public record Progress(int N, int R, int C, Integer B, String P, String E, int unknown) {}
    public record Slot(String state, String slotRevision, UUID taskId, UUID exerciseId) {}
    public record Group(String userVersion, String serverNow, String learningDate, UUID groupId, String kind,
                        String status, String groupRevision, Progress progress, Slot slot, Object exercise,
                        Settlement settlement, String nextAction) {}
    public record Settlement(String outcome, String endedAt, Progress progress, List<SettlementMember> members) {}
    public record SettlementMember(UUID taskId, int position, String result, String headword, Sense sense) {}
    public record Sense(String pos, String text) {}
    public record Feedback(String kind, String selectedText, String correctText) {}
    public record Example(UUID exampleId, String sentence, String surface, int wordStart, int wordEnd,
                          String bookTitle, FavoriteReviewMaterials.Translation translation) {}
    public record Revealed(String state, UUID exerciseId, UUID taskId, UUID groupId, UUID favoriteId,
                           String phase, String questionType, String slotRevision, String attemptRevision,
                           String answerRevision, String headword, String ipa, String provisionalResult,
                           Feedback feedback, List<Sense> senses, List<Example> examples, boolean canCorrect) {}

    public Settings preferences(ReadictPrincipal principal) {
        requireIndependentRead();
        return snapshot.execute(status -> settings(principal.userId(), coordinator.now()));
    }

    public ExecutionResult updatePreferences(ReadictPrincipal principal, ReviewCommand command) {
        return commands.execute(principal, command, scope -> {
            var old = reviews.findUserState(scope.userId());
            if (scope.userVersion() != (long) command.body().get("expectedUserVersion")) throw stale();
            var zone = (String) command.body().get("zoneId");
            boolean audio = (boolean) command.body().get("autoAudio");
            if (zone == null ? old.zoneId() != null : ReviewTime.zone(zone) == null) {
                throw new ApiProblem(400, "INVALID_REQUEST", "请选择有效的 IANA 学习时区");
            }
            boolean changed = !Objects.equals(zone, old.zoneId()) || audio != old.autoAudio();
            if (changed) reviews.savePreferences(old, zone, audio, coordinator.now());
            return new Terminal(new Facts(Outcome.APPLIED, null, null, null, null), changed);
        });
    }

    private Settings settings(UUID user, Instant now) {
        var state = reviews.findUserState(user);
        var zone = state == null ? null : ReviewTime.zone(state.zoneId());
        return new Settings(state == null ? "0" : decimal(state.version()), timestamp(now),
                zone == null ? null : ReviewTime.learningDate(now, zone).toString(),
                state == null || state.autoAudio(), zone == null ? null : zone.getId());
    }

    public Home home(ReadictPrincipal principal) {
        requireIndependentRead();
        return snapshot.execute(status -> readHome(principal.userId()));
    }

    private Home readHome(UUID user) {
        Instant now = coordinator.now();
        var settings = settings(user, now);
        long activeVersion = dictionary.activeVersion();
        var initial = new Count();
        var due = new Count();
        long unknownDue = 0;
        long identity = 0;
        UUID after = null;
        while (true) {
            var page = reviews.listFavorites(user, after, PAGE_SIZE);
            for (var favorite : page) {
                if (favorite.createdAt().isAfter(now)) continue;
                var profile = reviews.findProfile(user, favorite.favoriteId());
                var task = reviews.findOpenTask(user, favorite.favoriteId());
                var plan = reviews.findPlan(user, favorite.favoriteId());
                if (!GroupEligibility.validProfile(profile, favorite.createdAt())) {
                    identity++;
                    continue;
                }
                boolean isInitial = "NEW".equals(profile.lifecycle());
                var kind = isInitial ? Kind.INITIAL : Kind.DUE;
                if (task != null && !kind.name().equals(task.kind())
                        || isInitial && (plan != null || task == null
                            && reviews.findTaskByObligation(user, favorite.favoriteId(), 0) != null)) {
                    identity++;
                    continue;
                }
                LearningEligibility.DueEvidence evidence = null;
                if (!isInitial) {
                    var assessed = plans.assess(user, favorite.favoriteId());
                    if (assessed.status() == LongTermPlans.Status.AVAILABLE) {
                        var current = assessed.plan().snapshot();
                        evidence = new LearningEligibility.DueEvidence(current.generation(), current.actualDue());
                        if (task == null && reviews.findTaskByObligation(user, favorite.favoriteId(), current.generation()) != null) {
                            unknownDue++;
                            continue;
                        }
                    } else if (task == null) {
                        unknownDue++;
                        continue;
                    }
                }
                var assessment = LearningEligibility.assess(new LearningEligibility.Profile(user, favorite.favoriteId(),
                        LearningEligibility.Lifecycle.valueOf(profile.lifecycle()), profile.firstCompletedAt(),
                        profile.firstCompletionEventId(), profile.revokedAt()), task == null ? null : GroupEligibility.toLearningTask(task),
                        evidence, now);
                if (assessment.availability() == LearningEligibility.Availability.UNKNOWN) {
                    identity++;
                } else if (assessment.availability() == LearningEligibility.Availability.PENDING
                        && (isInitial || !now.isBefore(assessment.obligation().originalDueAt()))) {
                    var current = task == null ? Eligibility.UNCHECKED : eligibility.currentStatus(task, activeVersion);
                    if (current == Eligibility.READY && assessment.qualification().eligibility() == Eligibility.UNCHECKED) {
                        current = Eligibility.UNCHECKED;
                    }
                    (isInitial ? initial : due).add(current);
                }
            }
            if (page.size() < PAGE_SIZE) break;
            after = page.getLast().favoriteId();
        }
        var newWords = homeKind(user, settings, Kind.INITIAL, initial, identity != 0);
        var oldWords = homeKind(user, settings, Kind.DUE, due, identity != 0);
        var status = identity != 0 || unknownDue != 0 || settings.learningDate() == null ? "PARTIAL_UNKNOWN" : "CONFIRMED";
        return new Home(settings.userVersion(), settings.serverNow(), settings.learningDate(), settings.zoneId(), status,
                newWords, oldWords, new Anomalies(unknownDue, identity), new Preferences(settings.autoAudio(), settings.zoneId()));
    }

    private HomeKind homeKind(UUID user, Settings settings, Kind kind, Count count, boolean identityUnknown) {
        Long today = settings.learningDate() == null ? null
                : reviews.completionsOn(user, java.time.LocalDate.parse(settings.learningDate()), kind);
        var group = reviews.findActiveGroup(user, kind);
        var active = group == null ? null : new ActiveGroup(group.id(), group.status(), decimal(group.revision()));
        return new HomeKind(identityUnknown ? null : count.pending, identityUnknown ? null : count.blocked,
                identityUnknown ? null : count.unchecked, today, active);
    }

    private static final class Count {
        long pending;
        long blocked;
        long unchecked;
        void add(Eligibility eligibility) {
            pending++;
            if (eligibility == Eligibility.BLOCKED) blocked++;
            if (eligibility == Eligibility.UNCHECKED) unchecked++;
        }
    }

    public Group group(ReadictPrincipal principal, UUID id) {
        requireIndependentRead();
        return snapshot.execute(status -> readGroup(principal.userId(), id));
    }

    private Group readGroup(UUID user, UUID id) {
        var settings = settings(user, coordinator.now());
        var view = groupCommands.snapshotInTransaction(user, id);
        var group = view.group();
        if ("TERMINAL".equals(group.status())) {
            var finished = settlement(group, view.activeVersion());
            return new Group(settings.userVersion(), settings.serverNow(), settings.learningDate(), id, group.kind(),
                    group.status(), decimal(group.revision()), finished.progress(), null, null, finished, "SETTLEMENT");
        }
        var counts = view.progress();
        var progress = new Progress(counts.n(), counts.r(), counts.c(), view.unknown() == 0 ? counts.b() : null,
                decimal(counts.p()), decimal(counts.e()), view.unknown());
        var slot = view.slot();
        var slotView = new Slot(slot == null ? "EMPTY" : slot.exerciseId() == null ? "PREPARING" : "PUBLISHED",
                decimal(group.slotRevision()), group.slotTaskId(), group.slotExerciseId());
        Object exercise = null;
        String next = "PAUSED".equals(group.status()) ? "RESUME" : slot == null ? "SELECT" : "PUBLISH";
        if (view.mustCheckSlot()) next = "NEED_RECONCILE";
        else if (slot != null && slot.exerciseId() != null) {
            try {
                var active = lexicon.active();
                var state = groups.load(group, active.activeVersion());
                var row = reviews.findExercise(user, slot.exerciseId());
                var frozen = exercises.authorizedFrozen(state, active, row);
                exercise = "REVEALED".equals(row.status()) ? revealed(row, frozen) : exercises.prompt(row, frozen);
                if (!"PAUSED".equals(group.status())) next = "REVEALED".equals(row.status()) ? "SUBMIT" : "REVEAL";
            } catch (ReviewLexicon.Unavailable unavailable) {
                next = "NEED_RECONCILE";
            } catch (ApiProblem problem) {
                if (!"REVIEW_RECONCILE_REQUIRED".equals(problem.code()) && !"REVIEW_MATERIAL_CHANGED".equals(problem.code())) throw problem;
                next = "NEED_RECONCILE";
            }
        }
        return new Group(settings.userVersion(), settings.serverNow(), settings.learningDate(), id, group.kind(),
                group.status(), decimal(group.revision()), progress, slotView, exercise, null, next);
    }

    private Revealed revealed(ReviewRows.Exercise row, ReviewQuestionFactory.Frozen frozen) {
        var ready = answers.feedbackMaterial(row, frozen);
        boolean choice = "CHOICE".equals(row.questionType());
        var feedback = new Feedback(choice ? "CHOICE" : "RECALL", option(frozen, row.selectedOptionId()),
                option(frozen, row.correctOptionId()));
        var senses = ready.usable().stream().map(s -> new Sense(s.pos(), s.zh())).toList();
        var examples = materials.feedbackExamples(row.userId(), row.favoriteId(), ready).stream()
                .map(ex -> new Example(ex.id(), ex.sentence(), ex.surface(), ex.start(), ex.end(), ex.bookTitle(), ex.translation()))
                .toList();
        return new Revealed("REVEALED", row.id(), row.taskId(), row.groupId(), row.favoriteId(), row.phase(),
                row.questionType(), decimal(row.slotRevision()), decimal(row.attemptRevision()), decimal(row.answerRevision()),
                frozen.headword(), frozen.ipa(), row.provisionalResult(), feedback, senses, examples,
                !choice && "PASS".equals(row.provisionalResult()));
    }

    private static String option(ReviewQuestionFactory.Frozen frozen, UUID id) {
        if (id == null) return null;
        return frozen.options().stream().filter(option -> option.id().equals(id)).map(ReviewQuestionFactory.FrozenOption::text)
                .findFirst().orElseThrow(GroupTransactions::reconcile);
    }

    private Settlement settlement(ReviewRows.Group group, long activeVersion) {
        var json = JSON.readTree(group.settlementJson());
        if (json.path("schemaVersion").asInt(-1) != 1 || !json.path("members").isArray()) throw reconcile();
        var progress = new Progress(json.path("N").asInt(), json.path("R").asInt(), json.path("C").asInt(),
                json.path("B").asInt(), decimal(json.path("P").asLong()), decimal(json.path("E").asLong()), 0);
        var items = new ArrayList<SettlementMember>();
        for (var item : json.path("members")) {
            var task = UUID.fromString(item.path("taskId").asText());
            var member = reviews.findMember(group.userId(), group.id(), task);
            if (member == null || item.path("position").asInt(-1) != member.initialPosition()) throw reconcile();
            var evidence = favorites.evidence(group.userId(), member.favoriteId());
            Sense sense = null;
            if (evidence != null) {
                var material = materials.resolve(group.userId(), member.favoriteId(), activeVersion, false);
                if (material instanceof ReviewMaterialResolver.Ready ready) {
                    var first = ready.usable().getFirst();
                    sense = new Sense(first.pos(), first.zh());
                }
            }
            items.add(new SettlementMember(task, member.initialPosition(), item.path("result").asText(),
                    evidence == null ? null : evidence.lemma(), sense));
        }
        return new Settlement(group.outcome(), timestamp(group.endedAt()), progress, List.copyOf(items));
    }

    private static final java.time.format.DateTimeFormatter UTC_MILLIS =
            new java.time.format.DateTimeFormatterBuilder().appendInstant(3).toFormatter();

    public static String timestamp(Instant instant) {
        return UTC_MILLIS.format(instant);
    }

    private static String decimal(long value) {
        return Long.toString(value);
    }

    private static void requireIndependentRead() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Review snapshots require an independent read transaction");
        }
    }
}
