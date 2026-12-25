package com.readict.review;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import com.readict.review.infrastructure.persistence.ReviewRepository;
import com.readict.review.infrastructure.persistence.ReviewRows;
import com.readict.shared.persistence.typehandler.UuidBinaryTypeHandler;
import com.readict.support.TestDatabaseInitializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ContextConfiguration(initializers = TestDatabaseInitializer.class)
@Transactional
class ReviewPersistenceIT {
    private static final Instant START = Instant.parse("2026-12-12T07:08:09.123Z");
    private static final Instant DUE = Instant.parse("2026-12-13T07:08:09.456Z");

    @Autowired ReviewRepository reviews;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void verifyTestConnection() {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("readict_test");
        assertThat(jdbc.queryForObject("SELECT CURRENT_USER()", String.class)).startsWith("readict_test_app@");
        assertThat(jdbc.queryForObject("SELECT @@session.transaction_isolation", String.class))
                .isEqualTo("READ-COMMITTED");
        assertThat(jdbc.queryForObject("SELECT @@session.time_zone", String.class)).isIn("+00:00", "UTC");
    }

    @Test
    void userCoordinationAndReceiptRoundTripWithoutLosingOriginalFacts() {
        UUID owner = insertUser();
        UUID other = insertUser();

        assertThat(reviews.findUserState(owner)).isNull();
        var original = reviews.initializeAndLockUserState(owner, START);
        assertThat(original).isEqualTo(new ReviewRows.UserState(owner, null, true, 0, START, START));
        assertThat(reviews.initializeAndLockUserState(owner, DUE)).isEqualTo(original);
        assertThat(reviews.findUserState(other)).isNull();

        UUID request = UUID.randomUUID();
        byte[] hash = new byte[32];
        hash[0] = (byte) 0xf1;
        hash[31] = 0x43;
        reviews.insertReceipt(new ReviewRows.Receipt(owner, request, "PUT_PREFERENCES", hash,
                null, null, null, null, """
                {"schemaVersion":1,"result":"APPLIED"}
                """, START));

        var receipt = reviews.findReceipt(owner, request);
        assertThat(receipt.userId()).isEqualTo(owner);
        assertThat(receipt.requestId()).isEqualTo(request);
        assertThat(receipt.operation()).isEqualTo("PUT_PREFERENCES");
        assertThat(receipt.requestHash()).containsExactly(hash);
        assertThat(receipt.confirmationJson()).contains("schemaVersion", "APPLIED");
        assertThat(receipt.confirmedAt()).isEqualTo(START);
        assertThat(receipt.formalEventId()).isNull();
        assertThat(reviews.findReceipt(other, request)).isNull();
    }

    @Test
    void mapsOwnedLifecycleGroupExerciseAndCompletionRows() {
        UUID owner = insertUser();
        UUID other = insertUser();
        UUID favorite = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        UUID groupId = UUID.randomUUID();
        UUID exerciseId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        UUID datasetId = UUID.randomUUID();

        // Seed historical rows directly. The lifecycle and submit transactions belong to later tasks.
        var profile = new ReviewRows.Profile(favorite, owner, "LEARNED", START,
                START, eventId, null, 2);
        reviews.insertProfile(profile);
        var task = new ReviewRows.Task(taskId, owner, favorite, "INITIAL", 0, null, "N3",
                "COMPLETED", null, null, null, "UNCHECKED", "[]", null, null,
                eventId, START, null, 2, START, START);
        reviews.insertTask(task);
        insertHistoricalGroup(owner, favorite, taskId, groupId, exerciseId, datasetId);
        reviews.insertEvent(new ReviewRows.Event(eventId, owner, exerciseId, groupId, taskId,
                favorite, 1, "N3", "PASS", 1, 1, START, "INITIAL",
                LocalDate.of(2026, 12, 11), "America/New_York", 3, START, 1L,
                """
                {"schemaVersion":1,"stability":5.125}
                """));
        jdbc.update("""
                INSERT INTO review_plan
                    (favorite_id, user_id, generation, model_version, due_policy_version, stability,
                     difficulty, model_state, model_card_id, last_review_at, raw_due_at, actual_due_at,
                     last_completion_event_id, updated_at)
                VALUES (?, ?, 1, 'fixture', 'fixture', 5.125, 6.375, 'REVIEW', 1, ?, ?, ?, ?, ?)
                """, bytes(favorite), bytes(owner), Timestamp.from(START), Timestamp.from(DUE),
                Timestamp.from(DUE), bytes(eventId), Timestamp.from(START));

        assertThat(reviews.findProfile(owner, favorite)).isEqualTo(profile);
        assertThat(reviews.findTaskByObligation(owner, favorite, 0)).isEqualTo(task);
        assertThat(reviews.findOpenTask(owner, favorite)).isNull();

        var plan = reviews.findPlan(owner, favorite);
        assertThat(plan).isEqualTo(new ReviewRows.Plan(favorite, owner, 1, "fixture", "fixture",
                5.125, 6.375, "REVIEW", null, 1, START, DUE, DUE, eventId, 1, START));

        var group = reviews.findGroup(owner, groupId);
        assertThat(group.status()).isEqualTo("TERMINAL");
        assertThat(group.settlementJson()).contains("schemaVersion");
        assertThat(group.endedAt()).isEqualTo(START);
        assertThat(group.slotExerciseId()).isNull();
        assertThat(reviews.findMember(owner, groupId, taskId))
                .isEqualTo(new ReviewRows.Member(groupId, taskId, owner, favorite, 1, 1, 1L, "DONE", false));

        var exercise = reviews.findExercise(owner, exerciseId);
        assertThat(exercise.datasetId()).isEqualTo(datasetId);
        assertThat(exercise.status()).isEqualTo("CONFIRMED");
        assertThat(exercise.frozenPayload()).isNull();
        assertThat(exercise.exampleDigest()).isNull();
        assertThat(exercise.closedAt()).isEqualTo(START);

        var event = reviews.findEventByExercise(owner, exerciseId);
        assertThat(event.id()).isEqualTo(eventId);
        assertThat(event.learningDate()).isEqualTo(LocalDate.of(2026, 12, 11));
        assertThat(event.learningZone()).isEqualTo("America/New_York");
        var day = LocalDate.of(2026, 12, 12);
        var start = Instant.parse("2026-12-11T20:00:00Z");
        var end = Instant.parse("2026-12-12T20:00:00Z");
        assertThat(reviews.completionsDuring(owner, day, start, end,
                com.readict.review.domain.learning.LearningTask.Kind.INITIAL)).isEqualTo(1);
        assertThat(reviews.completionsDuring(owner, day, start, START,
                com.readict.review.domain.learning.LearningTask.Kind.INITIAL)).isZero();
        assertThat(reviews.completionsDuring(owner, day, START, end,
                com.readict.review.domain.learning.LearningTask.Kind.INITIAL)).isEqualTo(1);
        assertThat(reviews.findEventByExercise(owner, exerciseId)).isEqualTo(event);
        assertThat(event.observedAt()).isEqualTo(START);
        assertThat(event.producedGeneration()).isEqualTo(1L);
        assertThat(event.planSnapshot()).contains("schemaVersion", "5.125");

        assertThat(reviews.findProfile(other, favorite)).isNull();
        assertThat(reviews.findTaskByObligation(other, favorite, 0)).isNull();
        assertThat(reviews.findOpenTask(other, favorite)).isNull();
        assertThat(reviews.findPlan(other, favorite)).isNull();
        assertThat(reviews.findGroup(other, groupId)).isNull();
        assertThat(reviews.findMember(other, groupId, taskId)).isNull();
        assertThat(reviews.findExercise(other, exerciseId)).isNull();
        assertThat(reviews.findEventByExercise(other, exerciseId)).isNull();

        var dueTask = new ReviewRows.Task(UUID.randomUUID(), owner, favorite, "DUE", 1, DUE,
                "O1", "OPEN", null, null, null, "UNCHECKED", "[]", null, null, null, null, null,
                1, DUE, DUE);
        reviews.insertTask(dueTask);
        assertThat(reviews.findOpenTask(owner, favorite)).isEqualTo(dueTask);
        assertThat(reviews.findOpenTask(other, favorite)).isNull();
    }

    private UUID insertUser() {
        UUID id = UUID.randomUUID();
        String email = "it_rv01_" + id + "@example.test";
        jdbc.update("""
                INSERT INTO app_user (id, email, email_key, password_hash, created_at, updated_at)
                VALUES (?, ?, ?, 'fixture', ?, ?)
                """, bytes(id), email, email, Timestamp.from(START), Timestamp.from(START));
        return id;
    }

    private void insertHistoricalGroup(UUID owner, UUID favorite, UUID taskId, UUID groupId,
                                       UUID exerciseId, UUID datasetId) {
        Timestamp now = Timestamp.from(START);
        jdbc.update("""
                INSERT INTO review_group
                    (id, user_id, kind, status, original_size, practice_seq, wait_high_water,
                     outcome, settlement_json, ended_at, created_at, updated_at)
                VALUES (?, ?, 'INITIAL', 'TERMINAL', 1, 1, 1, 'COMPLETE',
                        '{"schemaVersion":1,"N":1,"R":0,"C":1,"P":1,"E":0,"B":0,"members":[]}', ?, ?, ?)
                """, bytes(groupId), bytes(owner), now, now, now);
        jdbc.update("""
                INSERT INTO review_group_member
                    (group_id, task_id, user_id, favorite_id, initial_position, wait_order,
                     last_practice_seq, disposition, holds_task)
                VALUES (?, ?, ?, ?, 1, 1, 1, 'DONE', 0)
                """, bytes(groupId), bytes(taskId), bytes(owner), bytes(favorite));
        jdbc.update("""
                INSERT INTO review_exercise
                    (id, user_id, group_id, task_id, favorite_id, phase, status, question_type,
                     dataset_id, active_version, rule_version, slot_revision, answer_revision,
                     created_at, updated_at, closed_at)
                VALUES (?, ?, ?, ?, ?, 'N3', 'CONFIRMED', 'FREE_RECALL', ?, 1, 'fixture', 1, 1, ?, ?, ?)
                """, bytes(exerciseId), bytes(owner), bytes(groupId), bytes(taskId), bytes(favorite),
                bytes(datasetId), now, now, now);
    }

    private static byte[] bytes(UUID id) {
        return UuidBinaryTypeHandler.encode(id);
    }
}
