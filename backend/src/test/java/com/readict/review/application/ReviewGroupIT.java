package com.readict.review.application;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.readict.identity.domain.ReadictPrincipal;
import com.readict.review.application.GroupCommandService.RejectedPublication;
import com.readict.review.application.GroupCommandService.Verified;
import com.readict.review.application.GroupEligibility.Input;
import com.readict.review.application.GroupEligibility.Proof;
import com.readict.review.application.ReviewCommand.Operation;
import com.readict.review.application.ReviewCommandExecutor.Confirmed;
import com.readict.review.application.ReviewConfirmation.Outcome;
import com.readict.review.domain.learning.LearningTask;
import com.readict.review.domain.learning.LearningTask.Eligibility;
import com.readict.review.domain.learning.LearningTransition;
import com.readict.review.domain.learning.LearningTask.Kind;
import com.readict.review.domain.learning.LearningTask.Qualification;
import com.readict.review.infrastructure.persistence.ReviewRepository;
import com.readict.review.infrastructure.persistence.ReviewRows;
import com.readict.shared.persistence.typehandler.UuidBinaryTypeHandler;
import com.readict.shared.web.ApiProblem;
import com.readict.support.TestDatabaseInitializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ContextConfiguration(initializers = TestDatabaseInitializer.class)
class ReviewGroupIT {
    private static final Instant AT = Instant.parse("2026-01-01T00:00:00.123Z");
    private static final Qualification BLOCKED = new Qualification(Eligibility.BLOCKED, Set.of("NO_TRUSTED_MATERIAL"));
    private final List<UUID> users = new ArrayList<>();

    @Autowired GroupStartService starts;
    @Autowired ReviewViews views;
    @Autowired GroupCommandService actions;
    @Autowired GroupTransactions groupTx;
    @Autowired ReviewRepository reviews;
    @Autowired ReviewWriteCoordinator coordinator;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach void verifyDatabase() {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("readict_test");
        assertThat(jdbc.queryForObject("SELECT CURRENT_USER()", String.class)).isEqualTo("readict_test_app@127.0.0.1");
        assertThat(jdbc.queryForObject("SELECT @@session.transaction_isolation", String.class)).isEqualTo("READ-COMMITTED");
    }

    @AfterEach void cleanup() {
        verifyDatabase();
        tx.executeWithoutResult(status -> {
            for (UUID user : users) {
                assertThat(jdbc.queryForObject("SELECT email_key FROM app_user WHERE id=?", String.class, bytes(user)))
                        .isEqualTo(email(user));
                for (String table : List.of("review_receipt", "review_event", "review_exercise", "review_group_member",
                        "review_group", "review_plan", "review_task", "review_profile", "review_user_state", "user_favorite_word")) {
                    jdbc.update("DELETE FROM " + table + " WHERE user_id=?", bytes(user));
                }
                jdbc.update("DELETE FROM app_user WHERE id=? AND email_key=?", bytes(user), email(user));
            }
        });
    }

    @Test void bookSelectionFiltersOnlyInitialBeforePaginationAndSurvivesPauseAndReplay() {
        var user = user();
        var id = user.userId();
        String a = InitialSources.key(id, "书一"), b = InitialSources.key(id, "Book B");
        for (int i = 0; i < 51; i++) favorite(user, UUID.randomUUID(), AT, false);
        var shared = UUID.randomUUID();
        var single = UUID.randomUUID();
        var outside = UUID.randomUUID();
        favorite(user, shared, AT.plusSeconds(1), false);
        favorite(user, single, AT.plusSeconds(2), false);
        favorite(user, outside, AT.plusSeconds(3), false);
        source(shared, "书一");
        source(shared, "Book B");
        source(single, "Book B");
        source(outside, "Book C");
        var home = views.home(user, a);
        assertThat(home.initial().pending()).isEqualTo(1);
        assertThat(home.allInitialPending()).isEqualTo(54);
        assertThat(home.sources()).extracting(ReviewViews.SourceCount::pending).containsExactlyInAnyOrder(1L, 2L, 1L);
        assertThat(views.home(user, b + "," + a).initial().pending()).isEqualTo(2);
        assertThat(views.home(user(), a).sources()).isEmpty();
        var request = UUID.randomUUID();
        var start = new ReviewCommand(request, Operation.START, null, Map.of("kind", Kind.INITIAL,
                "expectedUserVersion", 0L, "sourceKeys", b + "," + a));
        var group = confirmed(starts.start(user, start, null, this::ready)).original().facts().groupId();
        assertThat(reviews.findMembers(id, group)).extracting(ReviewRows.Member::favoriteId).containsExactly(shared, single);
        actions.changePause(user, command(Operation.PAUSE, group, 1));
        assertThat(views.home(user).initial().activeGroup().sourceKeys()).isEqualTo(start.sourceKeys());
        var same = new ReviewCommand(request, Operation.START, null, Map.of("kind", Kind.INITIAL,
                "expectedUserVersion", 0L, "sourceKeys", a + "," + b));
        assertThat(confirmed(starts.start(user, same, null, this::ready)).original().facts().groupId()).isEqualTo(group);
        var changed = Map.of("kind", Kind.INITIAL, "expectedUserVersion", 2L, "sourceKeys", a);
        assertThatThrownBy(() -> starts.start(user, new ReviewCommand(request, Operation.START, null, changed),
                null, this::ready)).isInstanceOfSatisfying(ApiProblem.class, e -> assertThat(e.code()).isEqualTo("IDEMPOTENCY_KEY_REUSED"));
        assertThatThrownBy(() -> starts.start(user, new ReviewCommand(UUID.randomUUID(), Operation.START, null, changed),
                null, this::ready)).isInstanceOfSatisfying(ApiProblem.class, e -> assertThat(e.code()).isEqualTo("REVIEW_SCOPE_CONFLICT"));
        var due = UUID.randomUUID();
        favorite(user, due, AT, true);
        source(due, "Book C");
        plan(user, due, AT.plusSeconds(4), 1);
        assertThatThrownBy(() -> new ReviewCommand(UUID.randomUUID(), Operation.START, null,
                Map.of("kind", Kind.DUE, "expectedUserVersion", 2L, "sourceKeys", a))).isInstanceOf(IllegalArgumentException.class);
        var oldGroup = confirmed(starts.start(user, start(Kind.DUE, 2), null, this::ready)).original().facts().groupId();
        assertThat(reviews.findMembers(id, oldGroup)).extracting(ReviewRows.Member::favoriteId).containsExactly(due);
    }

    private void source(UUID favorite, String title) {
        jdbc.update("""
                INSERT INTO favorite_word_context(id,favorite_word_id,context_kind,sentence_snapshot,surface_snapshot,
                  word_start,word_end,book_title_snapshot,created_at) VALUES (?,?,'sentence','Test.','Test',0,4,?,?)
                """, bytes(UUID.randomUUID()), bytes(favorite), title, Timestamp.from(AT));
    }

    @Test void switchingBooksKeepsOpenTasksAndOnlyReleasesOldGroupWhenNewGroupCanStart() {
        var user = user();
        var id = user.userId();
        var shared = UUID.randomUUID();
        var other = UUID.randomUUID();
        favorite(user, shared, AT, false);
        favorite(user, other, AT.plusMillis(1), false);
        source(shared, "Book A");
        source(shared, "Book B");
        source(other, "Book B");
        var a = InitialSources.key(id, "Book A");
        var b = InitialSources.key(id, "Book B");
        var first = new ReviewCommand(UUID.randomUUID(), Operation.START, null, Map.of("kind", Kind.INITIAL,
                "expectedUserVersion", 0L, "sourceKeys", a));
        var old = confirmed(starts.start(user, first, null, this::ready)).original().facts().groupId();
        actions.select(user, command(Operation.SELECT, old, 1));
        var current = actions.snapshot(user, old);
        var exercise = publishRevealed(user, current);
        var task = reviews.findTask(id, current.slot().taskId());
        long version = reviews.findUserState(id).version();
        var body = Map.of("kind", Kind.INITIAL, "expectedUserVersion", version,
                "replaceGroupId", old, "sourceKeys", b);
        var blocked = new ReviewCommand(UUID.randomUUID(), Operation.START, null, body);
        assertThat(confirmed(starts.start(user, blocked, null, input -> proof(input, BLOCKED)))
                .original().facts().outcome()).isEqualTo(Outcome.BLOCKED_ONLY);
        assertThat(reviews.findActiveGroup(id, Kind.INITIAL).id()).isEqualTo(old);
        assertThat(reviews.findExercise(id, exercise).status()).isEqualTo("REVEALED");

        var change = new ReviewCommand(UUID.randomUUID(), Operation.START, null, body);
        var next = confirmed(starts.start(user, change, null, this::ready)).original().facts().groupId();
        assertThat(next).isNotEqualTo(old);
        assertThat(reviews.findActiveGroup(id, Kind.INITIAL).id()).isEqualTo(next);
        assertThat(reviews.groupSources(id, next)).isEqualTo(b);
        var settlement = tools.jackson.databind.json.JsonMapper.builder().build()
                .readTree(reviews.findGroup(id, old).settlementJson());
        assertThat(settlement.path("switchedSources").asBoolean()).isTrue();
        assertThat(reviews.findExercise(id, exercise).frozenPayload()).isNull();
        assertThat(reviews.findEventByExercise(id, exercise)).isNull();
        assertThat(reviews.findMembers(id, next)).extracting(ReviewRows.Member::favoriteId).containsExactly(shared, other);
        assertThat(reviews.findMember(id, next, task.id()).holdsTask()).isTrue();
        assertThat(reviews.findTask(id, task.id()).phase()).isEqualTo(task.phase());
        assertThat(confirmed(starts.start(user, change, null, this::ready)).original().facts().groupId()).isEqualTo(next);
        assertThatThrownBy(() -> starts.start(user, new ReviewCommand(UUID.randomUUID(), Operation.START, null, body),
                null, this::ready)).isInstanceOfSatisfying(ApiProblem.class, e -> assertThat(e.code()).isEqualTo("REVIEW_STATE_STALE"));
    }

    @Test void concurrentSameKindStartsReuseOneGroupAndOtherKindKeepsOriginalDueAndFirstRating() throws Exception {
        var user = user();
        var other = user();
        // These keys share a timestamp and have opposite Java-signed vs. MySQL binary ordering.
        var lower = new UUID(1, user.userId().getLeastSignificantBits());
        var upper = new UUID(Long.MIN_VALUE, user.userId().getLeastSignificantBits());
        favorite(user, upper, AT, false);
        favorite(user, lower, AT, false);
        var due = UUID.randomUUID();
        var dueLater = UUID.randomUUID();
        var firstEvent = UUID.randomUUID();
        var originalDue = AT.plusSeconds(2);
        favorite(user, due, AT, true);
        favorite(user, dueLater, AT, true);
        plan(user, due, AT.plusSeconds(9), 2);
        plan(user, dueLater, AT.plusSeconds(3), 1);
        var old = UUID.randomUUID();
        reviews.insertTask(new ReviewRows.Task(old, user.userId(), due, "DUE", 1, originalDue, "O2", "OPEN",
                1, originalDue.plusMillis(5), firstEvent, "UNCHECKED", "[]", null, null, null, null, null,
                1, originalDue, originalDue));
        var barrier = new CyclicBarrier(2);
        var first = start(Kind.INITIAL, 0);
        var second = start(Kind.INITIAL, 0);
        Confirmed a;
        Confirmed b;
        try (var pool = Executors.newFixedThreadPool(2)) {
            var fa = pool.submit(() -> raceStart(user, first, barrier));
            var fb = pool.submit(() -> raceStart(user, second, barrier));
            a = fa.get(20, TimeUnit.SECONDS);
            b = fb.get(20, TimeUnit.SECONDS);
        }
        UUID group = a.original().facts().groupId();
        assertThat(b.original().facts().groupId()).isEqualTo(group);
        assertThat(List.of(a.original().facts().outcome(), b.original().facts().outcome()))
                .containsExactlyInAnyOrder(Outcome.APPLIED, Outcome.REUSED_GROUP);
        assertThat(reviews.findMembers(user.userId(), group)).extracting(ReviewRows.Member::favoriteId)
                .containsExactly(lower, upper);
        assertThatThrownBy(() -> actions.snapshot(other, group)).isInstanceOfSatisfying(ApiProblem.class,
                error -> assertThat(error.code()).isEqualTo("REVIEW_RESOURCE_NOT_FOUND"));
        var oldGroup = confirmed(starts.start(user, start(Kind.DUE, 1), null, this::ready)).original().facts().groupId();
        assertThat(oldGroup).isNotEqualTo(group);
        assertThat(reviews.findMembers(user.userId(), oldGroup)).extracting(ReviewRows.Member::favoriteId)
                .containsExactly(due, dueLater);
        var carried = reviews.findTask(user.userId(), old);
        assertThat(carried.originalDueAt()).isEqualTo(originalDue);
        assertThat(carried.phase()).isEqualTo("O2");
        assertThat(carried.firstEventId()).isEqualTo(firstEvent);
        assertThat(carried.firstRating()).isEqualTo(1);

        var choose = command(Operation.SELECT, group, 1);
        var chosen = (Confirmed) actions.select(user, choose);
        var selected = actions.snapshot(user, group);
        assertThat(selected.progress().p()).isZero();
        assertThat(selected.slot().taskId()).isEqualTo(chosen.original().facts().taskId());
        assertThat(selected.slot().phase().name()).isEqualTo("N1");
        assertThat(selected.slot().exerciseId()).isNull();
        var reused = (Confirmed) actions.select(user, command(Operation.SELECT, group, selected.group().revision()));
        assertThat(reused.original().facts().outcome()).isEqualTo(Outcome.REUSED_SLOT);
        assertThat(actions.select(user, choose)).isEqualTo(new Confirmed(chosen.original(), true));

        var exercise = selected.activeVersion() > 0 ? publishRevealed(user, selected) : null;
        var published = actions.snapshot(user, group);
        actions.changePause(user, command(Operation.PAUSE, group, published.group().revision()));
        var paused = actions.snapshot(user, group);
        assertThat(paused.group().status()).isEqualTo("PAUSED");
        assertThat(paused.slot().slotRevision()).isEqualTo(published.slot().slotRevision());
        assertThat(confirmed(starts.start(user, start(Kind.INITIAL, 0), null, this::ready)).original().facts().groupId())
                .isEqualTo(group);
        actions.changePause(user, command(Operation.RESUME, group, paused.group().revision()));
        assertThat(actions.snapshot(user, group).slot().exerciseId()).isEqualTo(exercise);
        if (exercise != null) assertThat(reviews.findExercise(user.userId(), exercise).provisionalResult()).isEqualTo("PASS");
    }

    @Test void boundedContinuationCanCrossTwoHundredBlockersAndRejectsAChangedVersion() {
        var user = user();
        var other = user();
        UUID inconsistent = UUID.randomUUID();
        favorite(other, inconsistent, AT, false);
        reviews.insertTask(new ReviewRows.Task(UUID.randomUUID(), other.userId(), inconsistent, "INITIAL", 0,
                null, "N1", "CANCELED", null, null, null, "UNCHECKED", "[]", null, null, null, null,
                AT, 1, AT, AT));
        var inconsistentStart = start(Kind.INITIAL, 0);
        assertThatThrownBy(() -> starts.start(other, inconsistentStart, null, this::ready))
                .isInstanceOfSatisfying(ApiProblem.class, error -> assertThat(error.code()).isEqualTo("REVIEW_RECONCILE_REQUIRED"));
        assertThat(reviews.findReceipt(other.userId(), inconsistentStart.requestId())).isNull();
        assertThat(reviews.findActiveGroup(other.userId(), Kind.INITIAL)).isNull();

        var last = new UUID(0, 201);
        tx.executeWithoutResult(status -> {
            for (int i = 1; i <= 201; i++) favorite(user, new UUID(0, i), AT, false);
        });
        GroupEligibility.Probe probe = input -> input.candidate().favoriteId().equals(last) ? ready(input) : proof(input, BLOCKED);
        var original = start(Kind.INITIAL, 0);
        var first = (GroupStartService.ScanMore) starts.start(user, original, null, probe);
        assertThat(reviews.findReceipt(user.userId(), original.requestId())).isNull();
        assertThat(reviews.findUserState(user.userId()).version()).isEqualTo(200);
        assertThatThrownBy(() -> starts.start(other, original, first.token(), probe))
                .isInstanceOfSatisfying(ApiProblem.class, error -> assertThat(error.code()).isEqualTo("REVIEW_SCAN_EXPIRED"));
        tx.execute(status -> coordinator.withUserLock(user, ReviewWriteCoordinator.LockedUser::advanceVersion));
        assertThatThrownBy(() -> starts.start(user, original, first.token(), probe))
                .isInstanceOfSatisfying(ApiProblem.class, error -> assertThat(error.code()).isEqualTo("REVIEW_STATE_STALE"));
        assertThat(reviews.findActiveGroup(user.userId(), Kind.INITIAL)).isNull();

        var restarted = start(Kind.INITIAL, 201);
        var continued = (GroupStartService.ScanMore) starts.start(user, restarted, null, probe);
        assertThat(reviews.findUserState(user.userId()).version()).isEqualTo(201);
        var applied = confirmed(starts.start(user, restarted, continued.token(), probe));
        var group = applied.original().facts().groupId();
        assertThat(reviews.findMembers(user.userId(), group)).extracting(ReviewRows.Member::favoriteId).containsExactly(last);
        assertThat(confirmed(starts.start(user, restarted, continued.token(), probe)))
                .isEqualTo(new Confirmed(applied.original(), true));
    }

    @Test void blockedAndBadPublishedMembersReenterInOriginalOrderAndOnlyProvenBlockersSettle() {
        var user = user();
        for (int i = 0; i < 3; i++) favorite(user, UUID.randomUUID(), AT.plusSeconds(i), false);
        var group = confirmed(starts.start(user, start(Kind.INITIAL, 0), null, this::ready)).original().facts().groupId();
        var members = reviews.findMembers(user.userId(), group);
        var first = members.get(0);
        var second = members.get(1);
        var third = members.get(2);
        actions.select(user, command(Operation.SELECT, group, 1));
        var exercise = publishRevealed(user, actions.snapshot(user, group));
        var before = actions.snapshot(user, group);
        actions.retry(user, command(Operation.RETRY, group, before.group().revision()),
                List.of(verified(user, group, second.taskId(), BLOCKED), verified(user, group, third.taskId(), BLOCKED)), null);
        var after = actions.snapshot(user, group);
        assertThat(after.slot().exerciseId()).isEqualTo(exercise);
        assertThat(after.progress().b()).isEqualTo(2);

        var restore = List.of(verified(user, group, third.taskId(), Qualification.READY),
                verified(user, group, second.taskId(), Qualification.READY),
                verified(user, group, first.taskId(), Qualification.READY));
        actions.retry(user, command(Operation.RETRY, group, after.group().revision()), restore,
                new RejectedPublication(exercise, after.slot().slotRevision(), 1, 1));
        var waiting = reviews.findMembers(user.userId(), group);
        assertThat(waiting).extracting(ReviewRows.Member::waitOrder).containsExactly(4L, 5L, 6L);
        assertThat(waiting).extracting(ReviewRows.Member::lastPracticeSeq).containsOnlyNulls();
        assertThat(actions.snapshot(user, group).slot()).isNull();
        assertThat(reviews.findExercise(user.userId(), exercise).frozenPayload()).isNull();
        assertThat(actions.snapshot(user, group).progress().p()).isZero();
        var allBlocked = waiting.stream().map(member -> verified(user, group, member.taskId(), BLOCKED)).toList();
        actions.retry(user, command(Operation.RETRY, group, actions.snapshot(user, group).group().revision()), allBlocked, null);
        var fixed = actions.snapshot(user, group).group();
        assertThat(fixed.outcome()).isEqualTo("SYSTEM_BLOCKED");
        assertThat(fixed.settlementJson()).contains("\"result\": \"BLOCKED\"", "\"P\": 0");
        assertThat(reviews.findMembers(user.userId(), group)).noneMatch(ReviewRows.Member::holdsTask);
        var newGroup = confirmed(starts.start(user, start(Kind.INITIAL, actions.snapshot(user, group).userVersion()),
                null, this::ready)).original().facts().groupId();
        assertThat(newGroup).isNotEqualTo(group);
        assertThat(reviews.findMembers(user.userId(), newGroup)).extracting(ReviewRows.Member::taskId)
                .containsExactly(first.taskId(), second.taskId(), third.taskId());
        assertThat(actions.snapshot(user, group).group().settlementJson()).isEqualTo(fixed.settlementJson());
    }

    @Test void theConfirmedPracticeHookKeepsTheEventAndQueueChangeInOneTransaction() {
        var user = user();
        favorite(user, UUID.randomUUID(), AT, false);
        favorite(user, UUID.randomUUID(), AT.plusMillis(1), false);
        var groupId = confirmed(starts.start(user, start(Kind.INITIAL, 0), null, this::ready)).original().facts().groupId();
        actions.select(user, command(Operation.SELECT, groupId, 1));
        var exercise = publishRevealed(user, actions.snapshot(user, groupId));
        var slot = actions.snapshot(user, groupId).slot();
        var input = actions.qualificationInput(user, groupId, slot.taskId());
        var eventId = UUID.randomUUID();
        var acceptedAt = coordinator.now();
        var task = LearningTask.open(slot.taskId(), input.obligation(), Qualification.READY);
        var decision = LearningTransition.decide(task, new LearningTransition.ConfirmedPractice(slot.taskId(),
                exercise, eventId, slot.phase(), LearningTask.Result.PASS, acceptedAt), null);
        tx.executeWithoutResult(status -> coordinator.withUserLock(user, locked -> {
            jdbc.update("""
                    UPDATE review_exercise SET status='CONFIRMED', frozen_payload=NULL, provisional_result=NULL, closed_at=?
                    WHERE user_id=? AND id=?
                    """, Timestamp.from(acceptedAt), bytes(user.userId()), bytes(exercise));
            long sequence = GroupTransactions.nextPracticeSequence(reviews.findGroup(user.userId(), groupId));
            reviews.insertEvent(new ReviewRows.Event(eventId, user.userId(), exercise, groupId, slot.taskId(),
                    task.obligation().favoriteId(), sequence, "N1", "PASS", 1, 1, acceptedAt,
                    null, null, null, null, null, null, null));
            long confirmed = groupTx.applyConfirmedPractice(new ReviewCommandExecutor.Scope(user.userId(),
                    locked.startingVersion()), groupId, slot.slotRevision(), input.activeVersion(), exercise, eventId,
                    LearningTask.Result.PASS, decision, acceptedAt);
            assertThat(confirmed).isEqualTo(1);
            // This SQL stands in for RV-DEV-06's write of the task transition.
            jdbc.update("UPDATE review_task SET phase=?, revision=revision+1 WHERE user_id=? AND id=?",
                    decision.next().phase().name(), bytes(user.userId()), bytes(slot.taskId()));
            return locked.advanceVersion();
        }));
        var state = actions.snapshot(user, groupId);
        assertThat(state.progress().p()).isEqualTo(1);
        assertThat(state.progress().e()).isZero();
        assertThat(state.slot()).isNull();
        assertThat(reviews.findMember(user.userId(), groupId, slot.taskId()).lastPracticeSeq()).isEqualTo(1L);
        assertThat(reviews.findMember(user.userId(), groupId, slot.taskId()).waitOrder()).isEqualTo(3);
        assertThat(reviews.findEventByExercise(user.userId(), exercise).id()).isEqualTo(eventId);
        assertThat(reviews.findTask(user.userId(), slot.taskId()).phase()).isEqualTo("N2");
        assertThat(state.unknown()).isEqualTo(1);
    }

    private Confirmed raceStart(ReadictPrincipal user, ReviewCommand command, CyclicBarrier barrier) {
        var first = new AtomicBoolean(true);
        return confirmed(starts.start(user, command, null, input -> {
            if (first.getAndSet(false)) {
                try { barrier.await(10, TimeUnit.SECONDS); }
                catch (Exception e) { throw new AssertionError("Both starts must reach unlocked qualification", e); }
            }
            return ready(input);
        }));
    }

    private UUID publishRevealed(ReadictPrincipal user, GroupCommandService.Snapshot snapshot) {
        var slot = snapshot.slot();
        UUID exercise = UUID.randomUUID();
        var task = reviews.findTask(user.userId(), slot.taskId());
        tx.executeWithoutResult(status -> coordinator.withUserLock(user, locked -> {
            jdbc.update("""
                    INSERT INTO review_exercise
                    (id,user_id,group_id,task_id,favorite_id,phase,status,question_type,dataset_id,active_version,
                     rule_version,slot_revision,answer_revision,frozen_payload,provisional_result,created_at,updated_at)
                    VALUES (?,?,?,?,?,?,'REVEALED','FREE_RECALL',?,?,'fixture',?,1,
                            '{"fixture":true}','PASS',?,?)
                    """, bytes(exercise), bytes(user.userId()), bytes(slot.groupId()), bytes(task.id()),
                    bytes(task.favoriteId()), slot.phase().name(), bytes(UUID.randomUUID()), Math.max(1, snapshot.activeVersion()),
                    slot.slotRevision(), Timestamp.from(AT), Timestamp.from(AT));
            jdbc.update("UPDATE review_group SET slot_exercise_id=?, revision=revision+1 WHERE user_id=? AND id=?",
                    bytes(exercise), bytes(user.userId()), bytes(slot.groupId()));
            return locked.advanceVersion();
        }));
        return exercise;
    }

    private Verified verified(ReadictPrincipal user, UUID group, UUID task, Qualification qualification) {
        var input = actions.qualificationInput(user, group, task);
        return new Verified(input, proof(input, qualification));
    }

    private Proof ready(Input input) { return proof(input, Qualification.READY); }

    private static Proof proof(Input input, Qualification result) {
        return new Proof(input.obligation(), result, input.activeVersion(), "fixture-v1", null);
    }

    private ReadictPrincipal user() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO app_user(id,email,email_key,password_hash,created_at,updated_at)
                VALUES (?,?,?,'fixture',?,?)
                """, bytes(id), email(id), email(id), Timestamp.from(AT), Timestamp.from(AT));
        users.add(id);
        return new ReadictPrincipal(id, 0, AT);
    }

    private void favorite(ReadictPrincipal user, UUID favorite, Instant createdAt, boolean learned) {
        jdbc.update("""
                INSERT INTO user_favorite_word
                (id,user_id,lemma_key,lemma,first_surface,pos_snapshot,meaning_snapshot,lemma_method,normalization_version,created_at)
                VALUES (?,?,?,'fixture','fixture','noun','fixture','fixture','fixture',?)
                """, bytes(favorite), bytes(user.userId()), favorite.toString(), Timestamp.from(createdAt));
        reviews.insertProfile(new ReviewRows.Profile(favorite, user.userId(), learned ? "LEARNED" : "NEW",
                createdAt, learned ? createdAt : null, learned ? UUID.randomUUID() : null, null, 1));
    }

    private void plan(ReadictPrincipal user, UUID favorite, Instant actual, long generation) {
        jdbc.update("""
                INSERT INTO review_plan
                (user_id,favorite_id,generation,model_version,due_policy_version,stability,difficulty,model_state,
                 model_card_id,last_review_at,raw_due_at,actual_due_at,last_completion_event_id,updated_at)
                VALUES (?,?,?,'fixture','fixture',1,5,'REVIEW',1,?,?,?,?,?)
                """, bytes(user.userId()), bytes(favorite), generation, Timestamp.from(AT), Timestamp.from(actual),
                Timestamp.from(actual), bytes(UUID.randomUUID()), Timestamp.from(AT));
    }

    private static Confirmed confirmed(GroupStartService.StartResult result) {
        return (Confirmed) ((GroupStartService.Resolved) result).result();
    }

    private static ReviewCommand start(Kind kind, long version) {
        return new ReviewCommand(UUID.randomUUID(), Operation.START, null, Map.of("kind", kind, "expectedUserVersion", version));
    }

    private static ReviewCommand command(Operation operation, UUID group, long version) {
        return new ReviewCommand(UUID.randomUUID(), operation, group, Map.of("expectedGroupRevision", version));
    }

    private static String email(UUID user) { return "it_rv03_" + user + "@example.test"; }

    private static byte[] bytes(UUID id) { return UuidBinaryTypeHandler.encode(id); }
}
