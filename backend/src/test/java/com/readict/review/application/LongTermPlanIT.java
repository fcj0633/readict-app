package com.readict.review.application;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.readict.ReadictApplication;
import com.readict.identity.domain.ReadictPrincipal;
import com.readict.review.domain.learning.LearningTask;
import com.readict.review.domain.learning.LearningTask.Kind;
import com.readict.review.domain.learning.LearningTask.Result;
import com.readict.review.domain.memory.MemoryPlan;
import com.readict.review.infrastructure.persistence.CompletionPlanSnapshot;
import com.readict.review.infrastructure.persistence.ReviewRepository;
import com.readict.review.infrastructure.persistence.ReviewRows;
import com.readict.shared.persistence.typehandler.UuidBinaryTypeHandler;
import com.readict.shared.web.ApiProblem;
import com.readict.support.TestDatabaseInitializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.support.TransactionTemplate;

import static com.readict.review.application.LongTermCompletionTest.T0;
import static com.readict.review.application.LongTermCompletionTest.dueTask;
import static com.readict.review.application.LongTermCompletionTest.practice;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ContextConfiguration(initializers = TestDatabaseInitializer.class)
class LongTermPlanIT {
    private static final Instant CREATED = T0.minus(Duration.ofDays(1));
    private static final long STARTING_USER_VERSION = 12;
    @Autowired JdbcTemplate jdbc;
    @Autowired ReviewRepository reviews;
    @Autowired TransactionTemplate transaction;
    @Autowired LongTermCompletion calculator;
    @Autowired LongTermPlans plans;
    @Autowired ReviewWriteCoordinator coordinator;
    @Autowired GroupEligibility eligibility;
    @TempDir Path temp;
    private final List<UUID> owners = new ArrayList<>();

    @BeforeEach void verifyConnection() {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("readict_test");
        assertThat(jdbc.queryForObject("SELECT CURRENT_USER()", String.class)).isEqualTo("readict_test_app@127.0.0.1");
        assertThat(jdbc.queryForObject("SELECT @@session.transaction_isolation", String.class)).isEqualTo("READ-COMMITTED");
    }

    @AfterEach void cleanup() {
        verifyConnection();
        transaction.executeWithoutResult(status -> {
            for (UUID owner : owners) {
                byte[] id = bytes(owner);
                assertThat(jdbc.queryForObject("SELECT email_key FROM app_user WHERE id=?", String.class, id))
                        .isEqualTo(email(owner));
                for (String table : List.of("review_receipt", "review_event", "review_exercise", "review_group_member",
                        "review_group", "review_plan", "review_task", "review_profile", "review_user_state", "user_favorite_word")) {
                    jdbc.update("DELETE FROM " + table + " WHERE user_id=?", id);
                }
                jdbc.update("DELETE FROM app_user WHERE id=? AND email_key=?", id, email(owner));
            }
        });
    }

    @Test void comparesMysqlRoundTripAndNextCalculationInASeparateJvm() throws Exception {
        var fixture = fixture();
        var owner = fixture.owner().userId();
        var snapshot = fixture.current().snapshot();
        assertThat(snapshot.state().rawDue()).isNotEqualTo(snapshot.actualDue());
        var form = plans.assess(owner, fixture.favorite());
        assertThat(form.status()).isEqualTo(LongTermPlans.Status.AVAILABLE);
        assertThat(form.plan()).isEqualTo(fixture.current());
        assertThat(reviews.findLatestPlanEvent(owner, fixture.favorite()).planSnapshot())
                .contains("configDigest", "lastReviewAt");

        var result = temp.resolve("fresh-jvm.txt");
        var log = temp.resolve("fresh-jvm.log");
        var args = temp.resolve("args");
        var classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Files.writeString(args, String.join("\n", "-Duser.timezone=UTC", "-cp", arg(classpath),
                RecoveryReader.class.getName(), owner.toString(), fixture.favorite().toString(), arg(result.toString())));
        Path java = Path.of(System.getProperty("java.home")).resolve("bin").resolve(
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java");
        var process = new ProcessBuilder(java.toString(), "@" + args).redirectErrorStream(true)
                .redirectOutput(log.toFile()).start();
        try {
            assertThat(process.waitFor(120, TimeUnit.SECONDS)).as("fresh JVM recovery").isTrue();
            assertThat(process.exitValue()).as("fresh JVM output: %s", Files.readString(log)).isZero();
            var fresh = Files.readAllLines(result);
            assertThat(Long.parseLong(fresh.get(0))).isEqualTo(fixture.current().revision());
            assertThat(CompletionPlanSnapshot.decode(fresh.get(1))).isEqualTo(snapshot);
            var next = next(dueTask(fixture.current()), fixture.current(), fixture.profile(), calculator);
            assertThat(CompletionPlanSnapshot.decode(fresh.get(2))).isEqualTo(next);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    @Test void restoresMissingAndDamagedRowsWithoutChangingGenerationOrAnEstablishedO2Obligation() {
        var fixture = fixture();
        UUID user = fixture.owner().userId();
        UUID favorite = fixture.favorite();
        var snapshot = fixture.current().snapshot();
        var open = dueTask(fixture.current());
        var fail = practice(open, Result.FAIL, snapshot.actualDue());
        var member = historicalGroup(user, favorite, fail.next(), "DUE", 1);
        appendEvent(user, favorite, member, fail.next().firstObservation().eventId(), "O1", Result.FAIL,
                snapshot.actualDue(), 1, null, null);
        reviews.updateQualification(row(fail.next(), snapshot.actualDue(), "READY", checkBasis(fixture.current())), 1);
        var earlier = reviews.findOpenTask(user, favorite);
        assertThat(earlier.phase()).isEqualTo("O2");

        inUserTransaction(fixture.owner(), () -> reviews.deletePlan(user, favorite));
        var input = eligibility.inspect(user, reviews.findFavoriteCandidate(user, favorite),
                snapshot.actualDue(), 1);
        var resolved = plans.due(input, snapshot.actualDue());
        assertThat(resolved.status()).isEqualTo(LongTermPlans.Status.REPAIRABLE);
        var blocked = plans.qualify(s -> {
            throw new AssertionError("An unverified plan cannot reach the material probe");
        }).verify(input);
        assertThat(blocked.qualification().reasons()).containsExactly("PLAN_REPAIR_REQUIRED");
        assertThat(blocked.verifiedObligation()).isEqualTo(input.obligation());

        var firstRepair = plans.repair(fixture.owner(), favorite);
        assertThat(firstRepair.status()).isEqualTo(LongTermPlans.Status.AVAILABLE);
        assertThat(firstRepair.plan().snapshot()).isEqualTo(snapshot);
        assertThat(firstRepair.plan().revision()).isEqualTo(STARTING_USER_VERSION + 1);
        assertThat(reviews.findOpenTask(user, favorite)).isEqualTo(earlier);
        assertThat(eligibility.currentStatus(earlier, 1)).isEqualTo(LearningTask.Eligibility.UNCHECKED);
        var dueEvidence = eligibility.inspect(user, reviews.findFavoriteCandidate(user, favorite),
                snapshot.actualDue(), 1);
        assertThat(plans.due(dueEvidence, snapshot.actualDue().minusMillis(1)).reason())
                .isEqualTo(LongTermPlans.Reason.PLAN_NOT_DUE);
        assertThat(plans.due(dueEvidence, snapshot.actualDue()).evidence().generation()).isEqualTo(2);
        var ready = plans.qualify(candidate -> new GroupEligibility.Proof(candidate.obligation(),
                LearningTask.Qualification.READY, candidate.activeVersion(), "fixture", null)).verify(dueEvidence);
        assertThat(ready.qualification()).isEqualTo(LearningTask.Qualification.READY);

        jdbc.update("UPDATE review_plan SET difficulty=7.5 WHERE user_id=? AND favorite_id=?", bytes(user), bytes(favorite));
        assertThat(plans.assess(user, favorite).status()).isEqualTo(LongTermPlans.Status.REPAIRABLE);
        var secondRepair = plans.repair(fixture.owner(), favorite);
        assertThat(secondRepair.plan().snapshot()).isEqualTo(snapshot);
        assertThat(secondRepair.plan().revision()).isEqualTo(firstRepair.plan().revision() + 1);
        assertThat(plans.repair(fixture.owner(), favorite)).isEqualTo(secondRepair);
        assertThat(reviews.findUserState(user).version()).isEqualTo(STARTING_USER_VERSION + 2);
        assertThat(reviews.findLatestPlanEvent(user, favorite).id()).isEqualTo(fixture.current().eventId());
        assertThat(reviews.findOpenTask(user, favorite)).isEqualTo(earlier);
    }

    @Test void rejectsUnsafeSourcesAndRevisionsAndKeepsCanceledHistoryFromRecreatingAPlan() {
        var fixture = fixture();
        var owner = fixture.owner();
        UUID user = owner.userId();
        UUID favorite = fixture.favorite();
        var current = reviews.findPlan(user, favorite);
        var replacement = CompletionPlanSnapshot.row(user, favorite, fixture.current().eventId(),
                fixture.current().snapshot(), current.revision() + 1, current.updatedAt());
        assertThatThrownBy(() -> inUserTransaction(owner, () -> reviews.updatePlan(replacement, 1, current.revision())))
                .isInstanceOfSatisfying(ApiProblem.class, error -> assertThat(error.code()).isEqualTo("REVIEW_STATE_STALE"));
        transaction.executeWithoutResult(status -> coordinator.withUserLock(owner, locked -> {
            reviews.updatePlan(replacement, 2, current.revision());
            status.setRollbackOnly();
            return null;
        }));
        assertThat(reviews.findPlan(user, favorite)).isEqualTo(current);
        assertThat(plans.assess(user(), favorite).status()).isEqualTo(LongTermPlans.Status.NO_ACTIVE_PLAN);

        byte[] event = bytes(fixture.current().eventId());
        jdbc.update("UPDATE review_event SET plan_snapshot=JSON_SET(plan_snapshot,'$.modelVersion','unsupported') WHERE id=?", event);
        assertThat(plans.assess(user, favorite).reason()).isEqualTo(LongTermPlans.Reason.PLAN_MODEL_UNSUPPORTED);
        var possibleNewDue = eligibility.inspect(user, reviews.findFavoriteCandidate(user, favorite),
                fixture.current().snapshot().actualDue(), 1);
        var uncertain = plans.qualify(input -> {
            throw new AssertionError("An unapproved plan cannot materialize a new obligation");
        }).verify(possibleNewDue);
        assertThat(uncertain.qualification()).isEqualTo(LearningTask.Qualification.UNCHECKED);
        assertThat(uncertain.verifiedObligation()).isNull();
        assertThat(plans.repair(owner, favorite).status()).isEqualTo(LongTermPlans.Status.BLOCKED);
        jdbc.update("UPDATE review_event SET plan_snapshot=JSON_REMOVE(plan_snapshot,'$.rawDue') WHERE id=?", event);
        assertThat(plans.repair(owner, favorite).reason()).isEqualTo(LongTermPlans.Reason.PLAN_PROVENANCE_INVALID);
        jdbc.update("UPDATE review_event SET plan_snapshot=? WHERE id=?",
                CompletionPlanSnapshot.encode(fixture.current().snapshot()), event);
        jdbc.update("UPDATE review_plan SET last_completion_event_id=? WHERE user_id=? AND favorite_id=?",
                bytes(fixture.profile().firstCompletionEventId()), bytes(user), bytes(favorite));
        assertThat(plans.repair(owner, favorite).reason()).isEqualTo(LongTermPlans.Reason.PLAN_OBLIGATION_CONFLICT);
        assertThat(reviews.findUserState(user).version()).isEqualTo(STARTING_USER_VERSION);

        // With both the plan and its user revision high-water mark missing, an old qualification cannot be fenced.
        reviews.deletePlan(user, favorite);
        jdbc.update("DELETE FROM review_user_state WHERE user_id=?", bytes(user));
        assertThat(plans.repair(owner, favorite).reason()).isEqualTo(LongTermPlans.Reason.PLAN_OBLIGATION_CONFLICT);
        assertThat(reviews.findUserState(user)).isNull();
        assertThat(reviews.findPlan(user, favorite)).isNull();

        inUserTransaction(owner, () -> {
            reviews.deletePlan(user, favorite);
            reviews.revokeProfile(user, favorite, fixture.current().snapshot().actualDue());
            jdbc.update("DELETE FROM user_favorite_word WHERE user_id=? AND id=?", bytes(user), bytes(favorite));
        });
        UUID recollected = UUID.randomUUID();
        insertFavorite(user, recollected);
        reviews.insertProfile(new ReviewRows.Profile(recollected, user, "NEW", CREATED, null, null, null, 1));
        assertThat(plans.repair(owner, favorite).status()).isEqualTo(LongTermPlans.Status.NO_ACTIVE_PLAN);
        assertThat(plans.repair(owner, recollected).status()).isEqualTo(LongTermPlans.Status.NO_ACTIVE_PLAN);
        assertThat(reviews.findPlan(user, favorite)).isNull();
        assertThat(reviews.findPlan(user, recollected)).isNull();
        assertThat(reviews.findLatestPlanEvent(user, favorite).id()).isEqualTo(fixture.current().eventId());
    }

    private Fixture fixture() {
        UUID user = user();
        var owner = new ReadictPrincipal(user, 0, T0);
        UUID favorite = UUID.randomUUID();
        insertFavorite(user, favorite);
        var newProfile = new ReviewRows.Profile(favorite, user, "NEW", CREATED, null, null, null, 1);
        reviews.insertProfile(newProfile);
        var n3 = new LearningTask(UUID.randomUUID(), new LearningTask.Obligation(user, favorite, Kind.INITIAL, 0, null),
                LearningTask.Phase.N3, LearningTask.Status.OPEN, LearningTask.Qualification.READY, null, null, null, null);
        var first = practice(n3, Result.PASS, T0);
        var proposal = calculator.calculate(first.completion().orElseThrow(), n3, newProfile, null, null);
        var initialGroup = historicalGroup(user, favorite, first.next(), "INITIAL", 1);
        appendEvent(user, favorite, initialGroup, proposal.eventId(), "N3", Result.PASS, T0, 1, proposal, 3);
        jdbc.update("UPDATE review_profile SET lifecycle='LEARNED', first_completed_at=?, first_completion_event_id=?, revision=2 WHERE favorite_id=? AND user_id=?",
                Timestamp.from(T0), bytes(proposal.eventId()), bytes(favorite), bytes(user));
        var learned = reviews.findProfile(user, favorite);
        reviews.insertPlan(CompletionPlanSnapshot.row(user, favorite, proposal.eventId(), proposal.snapshot(), 1, T0));
        var previous = plans.assess(user, favorite).plan();
        assertThat(previous).isNotNull();

        var o1 = dueTask(previous);
        Instant at = T0.plus(Duration.ofDays(14));
        var failure = practice(o1, Result.FAIL, at);
        var o3 = practice(failure.next(), Result.PASS, at.plusSeconds(1)).next();
        Instant completedAt = at.plus(Duration.ofDays(2));
        var done = practice(o3, Result.PASS, completedAt);
        var later = calculator.calculate(done.completion().orElseThrow(), o3, learned, previous, previous.revision());
        inUserTransaction(owner, () -> {
            var dueGroup = historicalGroup(user, favorite, done.next(), "DUE", 2);
            appendEvent(user, favorite, dueGroup, failure.next().firstObservation().eventId(), "O1", Result.FAIL, at, 1,
                    null, null);
            appendEvent(user, favorite, dueGroup, later.eventId(), "O3", Result.PASS, completedAt, 2, later, 1);
            reviews.updatePlan(CompletionPlanSnapshot.row(user, favorite, later.eventId(), later.snapshot(), 2, completedAt),
                    1, 1);
            var row = reviews.findUserState(user);
            assertThat(reviews.advanceUserVersion(user, row.version(), STARTING_USER_VERSION, completedAt)).isTrue();
        });
        return new Fixture(owner, favorite, learned,
                new MemoryPlan(user, favorite, later.eventId(), 2, later.snapshot()));
    }

    private GroupFixture historicalGroup(UUID owner, UUID favorite, LearningTask task, String kind, long count) {
        var group = UUID.randomUUID();
        var at = task.completedAt() == null ? task.obligation().originalDueAt() : task.completedAt();
        jdbc.update("""
                INSERT INTO review_group(id,user_id,kind,status,original_size,practice_seq,wait_high_water,outcome,
                  settlement_json,ended_at,created_at,updated_at)
                VALUES (?,?,?,'TERMINAL',1,?,1,?,'{}',?,?,?)
                """, bytes(group), bytes(owner), kind, count, task.completedAt() == null ? "SYSTEM_BLOCKED" : "COMPLETE",
                Timestamp.from(at), Timestamp.from(at), Timestamp.from(at));
        reviews.insertTask(row(task, at, "UNCHECKED", null));
        reviews.insertMember(new ReviewRows.Member(group, task.id(), owner, favorite, 1, 1, count,
                task.completedAt() == null ? "WAITING" : "DONE", false));
        return new GroupFixture(group, task.id());
    }

    private void appendEvent(UUID owner, UUID favorite, GroupFixture group, UUID event, String phase,
                             Result result, Instant at, long seq, LongTermCompletion.Proposal plan, Integer rating) {
        var exercise = UUID.randomUUID();
        reviews.insertExercise(new ReviewRows.Exercise(exercise, owner, group.group(), group.task(), favorite, phase,
                "CONFIRMED", "FREE_RECALL", null, UUID.randomUUID(), 1, "fixture", seq, 1, 1, null,
                null, null, null, null, null, at, at, at));
        reviews.insertEvent(new ReviewRows.Event(event, owner, exercise, group.group(), group.task(), favorite,
                seq, phase, result.name(), 1, 1, at, plan == null ? null : plan.snapshot().generation() == 1 ? "INITIAL" : "DUE",
                plan == null ? null : LocalDate.ofInstant(at, java.time.ZoneOffset.UTC), plan == null ? null : "UTC",
                rating, plan == null ? null : plan.snapshot().state().lastReviewAt(),
                plan == null ? null : plan.snapshot().generation(),
                plan == null ? null : CompletionPlanSnapshot.encode(plan.snapshot())));
    }

    private static ReviewRows.Task row(LearningTask task, Instant at, String state, String basis) {
        var observation = task.firstObservation();
        return new ReviewRows.Task(task.id(), task.obligation().userId(), task.obligation().favoriteId(),
                task.obligation().kind().name(), task.obligation().generation(), task.obligation().originalDueAt(),
                task.phase().name(), task.status().name(), observation == null ? null
                        : observation.rating() == LearningTask.Rating.AGAIN ? 1 : 3,
                observation == null ? null : observation.observedAt(), observation == null ? null : observation.eventId(),
                state, "[]", basis, basis == null ? null : at, task.completionEventId(), task.completedAt(), task.canceledAt(),
                basis == null ? 1 : 2, at, at);
    }

    private static String checkBasis(MemoryPlan plan) {
        return "{\"activeVersion\":1,\"profileRevision\":2,\"ruleVersion\":\"fixture\",\"phase\":\"O2\",\"planRevision\":"
                + plan.revision() + "}";
    }

    private UUID user() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO app_user(id,email,email_key,password_hash,created_at,updated_at) VALUES (?,?,?,'fixture',?,?)",
                bytes(id), email(id), email(id), Timestamp.from(CREATED), Timestamp.from(CREATED));
        owners.add(id);
        return id;
    }

    private void insertFavorite(UUID owner, UUID favorite) {
        jdbc.update("""
                INSERT INTO user_favorite_word
                (id,user_id,lemma_key,lemma,first_surface,pos_snapshot,meaning_snapshot,lemma_method,normalization_version,created_at)
                VALUES (?,?,?,'fixture','fixture','noun','fixture','fixture','fixture',?)
                """, bytes(favorite), bytes(owner), favorite.toString(), Timestamp.from(CREATED));
    }

    private void inUserTransaction(ReadictPrincipal principal, Runnable body) {
        transaction.executeWithoutResult(status -> coordinator.withUserLock(principal, locked -> {
            body.run();
            return null;
        }));
    }

    private static String email(UUID user) { return "it_rv05_" + user + "@example.test"; }

    private static byte[] bytes(UUID id) { return UuidBinaryTypeHandler.encode(id); }

    private static String arg(String value) { return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""; }

    private record Fixture(ReadictPrincipal owner, UUID favorite, ReviewRows.Profile profile, MemoryPlan current) {}
    private record GroupFixture(UUID group, UUID task) {}

    private static MemoryPlan.Snapshot next(LearningTask task, MemoryPlan plan, ReviewRows.Profile profile,
                                            LongTermCompletion completion) {
        var intent = practice(task, Result.PASS, plan.snapshot().actualDue()).completion().orElseThrow();
        return completion.calculate(intent, task, profile, plan, plan.revision()).snapshot();
    }

    public static final class RecoveryReader {
        public static void main(String[] args) throws Exception {
            try (var app = new SpringApplicationBuilder(ReadictApplication.class).profiles("test")
                    .initializers(new TestDatabaseInitializer()).web(WebApplicationType.SERVLET)
                    .properties("server.port=0", "spring.main.banner-mode=off", "logging.level.root=WARN").run()) {
                var user = UUID.fromString(args[0]);
                var favorite = UUID.fromString(args[1]);
                var plan = app.getBean(LongTermPlans.class).assess(user, favorite).plan();
                var profile = app.getBean(ReviewRepository.class).findProfile(user, favorite);
                var next = next(dueTask(plan), plan, profile, app.getBean(LongTermCompletion.class));
                Files.writeString(Path.of(args[2]), plan.revision() + "\n" + CompletionPlanSnapshot.encode(plan.snapshot())
                        + "\n" + CompletionPlanSnapshot.encode(next) + "\n");
            }
        }
    }
}
