package com.readict.favorites;

import static org.assertj.core.api.Assertions.*;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import com.readict.identity.api.UserView;
import com.readict.identity.application.RegistrationService;
import com.readict.identity.domain.ReadictPrincipal;
import com.readict.library.application.ImportService;
import com.readict.review.infrastructure.persistence.ReviewRepository;
import com.readict.review.infrastructure.persistence.ReviewRows;
import com.readict.shared.web.ApiProblem;
import com.readict.support.TestDatabaseInitializer;

/** CR6 two-state favorites, attached examples, transaction replay and ownership on readict_test. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "readict.auth.rate-hmac-key=favorites-integration-rate-secret-0000000000000000",
        "readict.verification.hmac-key=favorites-integration-code-secret-0000000000000000"})
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@ContextConfiguration(initializers = TestDatabaseInitializer.class)
class FavoriteIT {
    private static final String HREF = "OEBPS/Text/ch1.xhtml";
    private static final Path STORAGE = createStorage();

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) { registry.add("readict.library.storage-root", STORAGE::toString); }

    private static Path createStorage() {
        try { Path root = Files.createTempDirectory("readict-favorites-it").resolve("readict_test"); Files.createDirectories(root); return root; }
        catch (IOException ex) { throw new UncheckedIOException(ex); }
    }

    @Autowired com.readict.translation.infrastructure.TranslationProperties translationConfig;
    @Autowired DataSource dataSource;
    @Autowired RegistrationService registration;
    @Autowired com.readict.favorites.application.FavoriteService favorites;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean com.readict.favorites.infrastructure.persistence.FavoriteRepository repository;
    @Autowired com.readict.favorites.application.FavoriteQueries queries;
    @Autowired com.readict.lexical.application.LookupReceiptStore receipts;
    @Autowired com.readict.library.infrastructure.persistence.mapper.BookArtifactMapper artifacts;
    @Autowired com.readict.lexical.application.LookupSourceValidator validator;
    @org.springframework.boot.test.web.server.LocalServerPort int port;
    private final Set<String> sessionIds = new HashSet<>();
    @Autowired org.springframework.session.jdbc.JdbcIndexedSessionRepository sessions;
    @Autowired ImportService imports;
    @Autowired ReviewRepository reviewRows;
    private JdbcTemplate jdbc;
    private final Set<UUID> users = new HashSet<>();
    private final Set<UUID> books = new HashSet<>();

    @BeforeEach void verifyDatabase() throws Exception {
        jdbc = new JdbcTemplate(dataSource);
        try (var connection = dataSource.getConnection()) {
            assertThat(connection.getCatalog()).isEqualTo("readict_test");
            assertThat(connection.getMetaData().getUserName()).startsWith("readict_test_app@");
        }
    }

    @AfterEach void cleanup() throws Exception {
        verifyDatabase();
        translationConfig.setPersistResults(false);
        for (UUID user : users) { jdbc.update("DELETE FROM translation_request WHERE user_id=?",bytes(user)); jdbc.update("DELETE FROM sentence_translation WHERE user_id=?",bytes(user)); }
        for (String session : sessionIds) sessions.deleteById(session);
        for (UUID user : users) {
            for (String table : List.of("review_receipt", "review_event", "review_exercise", "review_group_member",
                    "review_group", "review_plan", "review_task", "review_profile", "review_user_state")) {
                jdbc.update("DELETE FROM " + table + " WHERE user_id=?", bytes(user));
            }
            jdbc.update("DELETE FROM mutation_receipt WHERE user_id=?", bytes(user));
            jdbc.update("DELETE FROM user_favorite_word WHERE user_id=?", bytes(user));
        }
        for (UUID bookId : books) {
            jdbc.update("UPDATE book SET active_artifact_id=NULL WHERE id=?", bytes(bookId));
            jdbc.update("DELETE FROM reading_progress WHERE book_id=?", bytes(bookId));
            jdbc.update("DELETE FROM book_chapter WHERE artifact_id IN (SELECT id FROM book_artifact WHERE book_id=?)", bytes(bookId));
            jdbc.update("DELETE FROM book_artifact WHERE book_id=?", bytes(bookId));
            jdbc.update("DELETE FROM import_task WHERE book_id=?", bytes(bookId));
            jdbc.update("DELETE FROM book WHERE id=?", bytes(bookId));
        }
        for (UUID userId : users) {
            jdbc.update("DELETE FROM reading_progress WHERE user_id=?", bytes(userId));
            jdbc.update("DELETE FROM user_settings WHERE user_id=?", bytes(userId));
            jdbc.update("DELETE FROM app_user WHERE id=?", bytes(userId));
            deleteTree(STORAGE.resolve("users").resolve(userId.toString()));
        }
        books.clear(); users.clear();
    }

    private static ReadictPrincipal principal(Seed seed) {
        return new ReadictPrincipal(seed.userId(), 0, Instant.now());
    }

    private com.readict.favorites.application.FavoriteService.SaveRequest request(Seed seed, int wordStart, String meaning) {
        return request(seed, wordStart, meaning, "b-1", "The children see children.");
    }

    private com.readict.favorites.application.FavoriteService.SaveRequest request(Seed seed, int wordStart, String meaning, String block, String sentence) {
        var source = new com.readict.lexical.api.DictionaryLookupDtos.SourceContext(seed.artifactId(), HREF, block, 0, sentence.length(),
                sentence, "children", wordStart, wordStart + 8, "epubcfi(/6/2!/4/2/1:" + wordStart + ")",
                "epubcfi(/6/2!/4/2/1:0)", new com.readict.lexical.api.DictionaryLookupDtos.Quote(sentence, "", " 100%_!"));
        var normalized = validator.validate(artifacts.selectById(seed.artifactId()), source);
        var dataset = new com.readict.lexical.api.DictionaryLookupDtos.DatasetView("00000000-0000-4000-8000-000000000001", "synthetic-v1", "lexical-normalize-v1", "local-oald10", "oald10-policy-v1");
        var receipt = receipts.create(seed.userId(), seed.bookId(), normalized, "FOUND", dataset, List.of("entry"), List.of("sense"),
                List.of(new com.readict.lexical.application.LookupReceiptStore.FavoriteDraft("sense", "entry", "s0", "child", "child", "FORM", "/test/", "noun", meaning)));
        return new com.readict.favorites.application.FavoriteService.SaveRequest(receipt.id(), "sense", null, source);
    }

    @Test void firstSaveCreatesExactlyOneExampleAndLaterSavesNeverAppend() throws Exception {
        Seed seed = seed();
        var first = favorites.save(principal(seed), UUID.randomUUID(), request(seed, 4, "first synthetic meaning"));
        assertThat(first.state()).isEqualTo("FAVORITED");
        assertThat(first.createdWord()).isTrue();
        assertThat(favorites.state(seed.userId(), request(seed, 4, "ignored").lookupId(), "sense").state()).isEqualTo("FAVORITED");
        var second = favorites.save(principal(seed), UUID.randomUUID(), request(seed, 17, "second meaning must not win", "b-2", "The children see children."));
        assertThat(second.favoriteId()).isEqualTo(first.favoriteId());
        assertThat(second.createdWord()).isFalse();
        assertThat(second.state()).isEqualTo("FAVORITED");
        var detail = queries.detail(seed.userId(), first.favoriteId());
        assertThat((List<?>) detail.get("examples")).hasSize(1);
        assertThat((List<?>) detail.get("examples")).allSatisfy(value -> assertThat((String) ((Map<?, ?>) value).get("bookTitle")).isEqualTo("Reading Book"));
        assertThat(queries.stats(seed.userId()).get("words")).isEqualTo(1L);
        assertThat((List<?>) queries.list(seed.userId(), "words", "", "Reading Book", "recent", "", 20).get("items")).hasSize(1);
        assertThat((List<?>) queries.sources(seed.userId()).get("items")).hasSize(1);
    }

    @Test void receiptsReplayRejectDifferentPayloadAndDeletedReceiptNeverResurrects() throws Exception {
        Seed seed = seed(); UUID key = UUID.randomUUID();
        var request = request(seed, 4, "first");
        var result = favorites.save(principal(seed), key, request);
        assertThat(favorites.save(principal(seed), key, request).createdWord()).isFalse();
        assertThat(code(() -> favorites.save(principal(seed), key, request(seed, 17, "different")))).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        favorites.delete(principal(seed), result.favoriteId());
        var replay = favorites.save(principal(seed), key, request);
        assertThat(replay.resourceState()).isEqualTo("deleted");
        assertThat(replay.state()).isEqualTo("NOT_FAVORITED");
        assertThat(queries.stats(seed.userId()).get("words")).isEqualTo(0L);
        favorites.delete(principal(seed), result.favoriteId());
    }

    @Test void usersAreIsolatedForReadDeleteAndState() throws Exception {
        Seed seed = seed(); Seed other = seed();
        var saved = favorites.save(principal(seed), UUID.randomUUID(), request(seed, 4, "first"));
        assertThat(code(() -> queries.detail(other.userId(), saved.favoriteId()))).isEqualTo("FAVORITE_NOT_FOUND");
        assertThat(code(() -> favorites.delete(principal(other), saved.favoriteId()))).isEqualTo("FAVORITE_NOT_FOUND");
        assertThat(code(() -> favorites.state(other.userId(), request(seed, 4, "x").lookupId(), "sense"))).isEqualTo("LOOKUP_NOT_FOUND");
        assertThat(code(() -> queries.list(seed.userId(), "words", "%_!", "", "recent", "", 20))).isEqualTo("INVALID_REQUEST");
        assertThat(code(() -> queries.list(seed.userId(), "words", "", "", "recent", "invalid", 20))).isEqualTo("INVALID_REQUEST");
        assertThat(code(() -> queries.list(seed.userId(), "sentences", "", "", "recent", "", 20))).isEqualTo("INVALID_REQUEST");
    }

    @Test void concurrentSavesDeduplicateWithoutAddingExamples() throws Exception {
        Seed seed = seed(); var request = request(seed, 4, "first synthetic meaning");
        var gate = new java.util.concurrent.CountDownLatch(1);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(20)) {
            var work = new ArrayList<java.util.concurrent.Future<com.readict.favorites.application.FavoriteService.Saved>>();
            for (int i = 0; i < 20; i++) work.add(executor.submit(() -> { gate.await(); return favorites.save(principal(seed), UUID.randomUUID(), request); }));
            gate.countDown();
            var results = new ArrayList<com.readict.favorites.application.FavoriteService.Saved>();
            for (var future : work) results.add(future.get(30, java.util.concurrent.TimeUnit.SECONDS));
            assertThat(results).extracting(r -> r.favoriteId()).containsOnly(results.getFirst().favoriteId());
            assertThat(results.stream().filter(r -> r.createdWord()).count()).isEqualTo(1);
            assertThat((List<?>) queries.detail(seed.userId(), results.getFirst().favoriteId()).get("examples")).hasSize(1);
        }
    }

    @Test void exampleInsertFailureRollsBackWordAndReceipt() throws Exception {
        Seed seed = seed();
        var request = request(seed, 4, "first");
        org.mockito.Mockito.doThrow(new org.springframework.dao.DataIntegrityViolationException("controlled synthetic example failure"))
                .when(repository).insertExample(org.mockito.ArgumentMatchers.any(Object[].class));
        try {
            assertThatThrownBy(() -> favorites.save(principal(seed), UUID.randomUUID(), request))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(queries.stats(seed.userId()).get("words")).isEqualTo(0L);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM mutation_receipt WHERE user_id=?", Integer.class, bytes(seed.userId()))).isZero();
        } finally { org.mockito.Mockito.reset(repository); }
    }

    @Test void deletingBookKeepsExampleAndBookTitleWithoutLocationData() throws Exception {
        Seed seed = seed();
        var saved = favorites.save(principal(seed), UUID.randomUUID(), request(seed, 4, "first"));
        imports.requestDelete(new ReadictPrincipal(seed.userId(), 0, Instant.now()), seed.bookId());
        var detail = queries.detail(seed.userId(), saved.favoriteId());
        var examples = (List<?>) detail.get("examples");
        assertThat(examples).hasSize(1);
        assertThat((String) ((Map<?, ?>) examples.getFirst()).get("bookTitle")).isEqualTo("Reading Book");
        assertThat(code(() -> favorites.save(principal(seed), UUID.randomUUID(), request(seed, 4, "new")))).isEqualTo("BOOK_DELETING");
    }

    @Test void confirmedReplayStillWorksWhenAnActiveFavoriteRequiresReconciliation() throws Exception {
        Seed seed = seed();
        var request = request(seed, 4, "first");
        UUID key = UUID.randomUUID();
        var saved = favorites.save(principal(seed), key, request);
        UUID favorite = saved.favoriteId();
        var profile = reviewRows.findProfile(seed.userId(), favorite);
        assertThat(profile.lifecycle()).isEqualTo("NEW");
        assertThat(reviewRows.findUserState(seed.userId()).version()).isEqualTo(1);

        jdbc.update("DELETE FROM review_profile WHERE user_id=? AND favorite_id=?", bytes(seed.userId()), bytes(favorite));
        assertThat(favorites.save(principal(seed), key, request).favoriteId()).isEqualTo(favorite);
        assertThat(code(() -> favorites.save(principal(seed), UUID.randomUUID(), request)))
                .isEqualTo("REVIEW_RECONCILE_REQUIRED");
        assertThat(code(() -> favorites.delete(principal(seed), favorite))).isEqualTo("REVIEW_RECONCILE_REQUIRED");
        assertThat(queries.stats(seed.userId()).get("words")).isEqualTo(1L);
        assertThat(reviewRows.findUserState(seed.userId()).version()).isEqualTo(1);
    }

    @Test void cancellationSweepsBothKindsAndRollsBackEveryFactIfTheLegacyReceiptWriteFails() throws Exception {
        Seed seed = seed();
        var owner = seed.userId();
        var request = request(seed, 4, "first");
        UUID key = UUID.randomUUID();
        UUID favorite = favorites.save(principal(seed), key, request).favoriteId();
        Instant created = reviewRows.findProfile(owner, favorite).favoriteCreatedAt();
        Instant completed = created.plusMillis(1);
        Instant due = created.plusMillis(2);
        Instant observed = created.plusMillis(3);
        var now = java.sql.Timestamp.from(observed);
        UUID initial = UUID.randomUUID(), older = UUID.randomUUID(), initialTask = UUID.randomUUID();
        UUID dueTask = UUID.randomUUID(), completionEvent = UUID.randomUUID(), firstRating = UUID.randomUUID();
        UUID acknowledged = UUID.randomUUID(), dueAcknowledged = UUID.randomUUID(), live = UUID.randomUUID();
        UUID history = UUID.randomUUID(), remaining = UUID.randomUUID(), remainingTask = UUID.randomUUID();
        UUID option = UUID.randomUUID();
        long activeVersion = jdbc.queryForObject("SELECT version FROM dictionary_active WHERE slot=1", Long.class);

        jdbc.update("UPDATE review_profile SET lifecycle='LEARNED',first_completed_at=?,first_completion_event_id=?,revision=2 WHERE favorite_id=?",
                java.sql.Timestamp.from(completed), bytes(completionEvent), bytes(favorite));
        jdbc.update("""
                INSERT INTO user_favorite_word
                (id,user_id,lemma_key,lemma,first_surface,pos_snapshot,meaning_snapshot,lemma_method,normalization_version,created_at)
                VALUES (?,?,'remaining','remaining','remaining','noun','fixture','fixture','fixture',?)
                """, bytes(remaining), bytes(owner), java.sql.Timestamp.from(created));
        reviewRows.insertProfile(new ReviewRows.Profile(remaining, owner, "NEW", created, null, null, null, 1));
        reviewRows.insertTask(new ReviewRows.Task(initialTask, owner, favorite, "INITIAL", 0, null, "N3",
                "COMPLETED", null, null, null, "UNCHECKED", "[]", null, null, completionEvent, completed,
                null, 1, created, completed));
        reviewRows.insertTask(new ReviewRows.Task(dueTask, owner, favorite, "DUE", 1, due, "O2", "OPEN",
                1, observed, firstRating, "UNCHECKED", "[]", null, null, null, null, null, 1, due, observed));
        reviewRows.insertTask(new ReviewRows.Task(remainingTask, owner, remaining, "INITIAL", 0, null, "N1",
                "OPEN", null, null, null, "READY", "[]", """
                {"activeVersion":%d,"profileRevision":1,"planRevision":0,"phase":"N1","ruleVersion":"fixture"}
                """.formatted(activeVersion), observed, null, null, null, 1, created, created));
        jdbc.update("""
                INSERT INTO review_plan
                (user_id,favorite_id,generation,model_version,due_policy_version,stability,difficulty,model_state,
                 model_card_id,last_review_at,raw_due_at,actual_due_at,last_completion_event_id,updated_at)
                VALUES (?,?,1,'fixture','fixture',1,5,'REVIEW',1,?,?,?,?,?)
                """, bytes(owner), bytes(favorite), java.sql.Timestamp.from(completed), java.sql.Timestamp.from(due),
                java.sql.Timestamp.from(due), bytes(completionEvent), now);

        reviewRows.insertGroup(new ReviewRows.Group(initial, owner, "INITIAL", "ACTIVE", 2, 0, 0, 2,
                null, null, 0, 1, null, null, null, created, created));
        reviewRows.insertGroup(new ReviewRows.Group(older, owner, "DUE", "PAUSED", 1, 0, 0, 1,
                null, null, 0, 1, null, null, null, due, due));
        jdbc.update("""
                INSERT INTO review_group(id,user_id,kind,status,original_size,wait_high_water,outcome,
                    settlement_json,ended_at,created_at,updated_at)
                VALUES (?,?,'INITIAL','TERMINAL',1,1,'COMPLETE','{"schemaVersion":1,"C":1}',?,?,?)
                """, bytes(history), bytes(owner), now, now, now);
        reviewRows.insertMember(new ReviewRows.Member(initial, initialTask, owner, favorite, 1, 1, 1L, "DONE", false));
        reviewRows.insertMember(new ReviewRows.Member(initial, remainingTask, owner, remaining, 2, 2, null, "WAITING", true));
        reviewRows.insertMember(new ReviewRows.Member(older, dueTask, owner, favorite, 1, 1, 1L, "WAITING", true));
        reviewRows.insertMember(new ReviewRows.Member(history, initialTask, owner, favorite, 1, 1, null, "DONE", false));
        jdbc.update("UPDATE review_group SET practice_seq=1, slot_task_id=?, slot_revision=1 WHERE id=?", bytes(remainingTask), bytes(initial));
        jdbc.update("UPDATE review_group SET practice_seq=1, error_count=1, slot_task_id=?, slot_exercise_id=?, slot_revision=2 WHERE id=?",
                bytes(dueTask), bytes(live), bytes(older));
        insertClosedExercise(acknowledged, owner, initial, initialTask, favorite, "N3", now);
        insertClosedExercise(dueAcknowledged, owner, older, dueTask, favorite, "O1", now);
        reviewRows.insertEvent(new ReviewRows.Event(completionEvent, owner, acknowledged, initial, initialTask, favorite,
                1, "N3", "PASS", 1, 1, completed, "INITIAL", java.time.LocalDate.of(2026, 12, 12),
                "Asia/Shanghai", 3, completed, 1L, "{\"schemaVersion\":1}"));
        reviewRows.insertEvent(new ReviewRows.Event(firstRating, owner, dueAcknowledged, older, dueTask, favorite,
                1, "O1", "FAIL", 1, 1, observed, null, null, null, null, null, null, null));
        jdbc.update("""
                INSERT INTO review_exercise(id,user_id,group_id,task_id,favorite_id,phase,status,question_type,dataset_id,
                    active_version,rule_version,slot_revision,answer_revision,frozen_payload,correct_option_id,
                    example_id,example_digest,selected_option_id,provisional_result,created_at,updated_at)
                VALUES (?,?,?,?,?,'O2','REVEALED','CHOICE',?,?,'fixture',2,1,'{"private":"synthetic material"}',
                    ?,?,?,?,'PASS',?,?)
                """, bytes(live), bytes(owner), bytes(older), bytes(dueTask), bytes(favorite), bytes(UUID.randomUUID()),
                Math.max(1, activeVersion), bytes(option), bytes(UUID.randomUUID()), new byte[32], bytes(option), now, now);
        var duplicate = favorites.save(principal(seed), UUID.randomUUID(), request);
        assertThat(duplicate.createdWord()).isFalse();
        assertThat(reviewRows.findProfile(owner, favorite).firstCompletionEventId()).isEqualTo(completionEvent);
        assertThat(reviewRows.findUserState(owner).version()).isEqualTo(1);

        var archived = reviewRows.findGroup(owner, history);
        var originalPlan = reviewRows.findPlan(owner, favorite);
        var originalExercise = reviewRows.findExercise(owner, live);
        var originalDueGroup = reviewRows.findGroup(owner, older);
        var originalNewGroup = reviewRows.findGroup(owner, initial);

        org.mockito.Mockito.doAnswer(call -> {
            call.callRealMethod();
            throw new org.springframework.dao.DataIntegrityViolationException("controlled failure after marking receipt");
        }).when(repository).markDeleted(org.mockito.ArgumentMatchers.any(Object[].class));
        try {
            assertThatThrownBy(() -> favorites.delete(principal(seed), favorite))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        } finally {
            org.mockito.Mockito.reset(repository);
        }
        assertThat(reviewRows.findPlan(owner, favorite)).isEqualTo(originalPlan);
        assertThat(reviewRows.findExercise(owner, live)).usingRecursiveComparison().isEqualTo(originalExercise);
        assertThat(reviewRows.findGroup(owner, initial)).isEqualTo(originalNewGroup);
        assertThat(reviewRows.findGroup(owner, older)).isEqualTo(originalDueGroup);
        assertThat(reviewRows.findMember(owner, initial, initialTask).disposition()).isEqualTo("DONE");
        assertThat(reviewRows.findMember(owner, older, dueTask).holdsTask()).isTrue();
        assertThat(reviewRows.findOpenTask(owner, favorite).id()).isEqualTo(dueTask);
        assertThat(reviewRows.findProfile(owner, favorite).revokedAt()).isNull();
        assertThat(reviewRows.findUserState(owner).version()).isEqualTo(1);
        assertThat((List<?>) queries.detail(owner, favorite).get("examples")).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT resource_state FROM mutation_receipt WHERE user_id=? AND request_id=?",
                String.class, bytes(owner), bytes(key))).isEqualTo("active");

        favorites.delete(principal(seed), favorite);
        var initialAfter = reviewRows.findGroup(owner, initial);
        assertThat(initialAfter.slotTaskId()).isEqualTo(remainingTask);
        assertThat(initialAfter.slotRevision()).isEqualTo(originalNewGroup.slotRevision());
        assertThat(initialAfter.practiceSeq()).isEqualTo(1);
        assertThat(reviewRows.findMember(owner, initial, initialTask).disposition()).isEqualTo("REMOVED");
        var olderAfter = reviewRows.findGroup(owner, older);
        assertThat(olderAfter.outcome()).isEqualTo("INVALID");
        assertThat(olderAfter.slotTaskId()).isNull();
        assertThat(olderAfter.slotExerciseId()).isNull();
        assertThat(olderAfter.settlementJson()).contains("\"P\": 1", "\"E\": 1", "\"R\": 1");
        assertThat(reviewRows.findMember(owner, older, dueTask).holdsTask()).isFalse();
        assertThat(reviewRows.findGroup(owner, history)).isEqualTo(archived);
        var canceled = reviewRows.findTask(owner, dueTask);
        assertThat(canceled.status()).isEqualTo("CANCELED");
        assertThat(canceled.firstObservedAt()).isEqualTo(observed);
        assertThat(canceled.firstEventId()).isEqualTo(firstRating);
        assertThat(reviewRows.findEventByExercise(owner, acknowledged).id()).isEqualTo(completionEvent);
        assertThat(reviewRows.findEventByExercise(owner, dueAcknowledged).id()).isEqualTo(firstRating);
        assertThat(reviewRows.findPlan(owner, favorite)).isNull();
        assertThat(reviewRows.findProfile(owner, favorite).revokedAt()).isNotNull();
        assertThat(reviewRows.findProfile(owner, favorite).firstCompletionEventId()).isEqualTo(completionEvent);
        var cleared = reviewRows.findExercise(owner, live);
        assertThat(cleared.status()).isEqualTo("INVALID");
        assertThat(Arrays.asList(cleared.frozenPayload(), cleared.correctOptionId(), cleared.selectedOptionId(),
                cleared.exampleId(), cleared.exampleDigest(), cleared.provisionalResult())).containsOnlyNulls();
        assertThat(code(() -> queries.detail(owner, favorite))).isEqualTo("FAVORITE_NOT_FOUND");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM favorite_word_context WHERE favorite_word_id=?",
                Integer.class, bytes(favorite))).isZero();
        assertThat(reviewRows.findUserState(owner).version()).isEqualTo(2);
        assertThat(favorites.save(principal(seed), key, request).resourceState()).isEqualTo("deleted");
        favorites.delete(principal(seed), favorite);
        assertThat(reviewRows.findUserState(owner).version()).isEqualTo(2);
        var recollected = favorites.save(principal(seed), UUID.randomUUID(), request);
        assertThat(recollected.favoriteId()).isNotEqualTo(favorite);
        assertThat(reviewRows.findProfile(owner, recollected.favoriteId()).lifecycle()).isEqualTo("NEW");
    }

    private void insertClosedExercise(UUID exercise, UUID owner, UUID group, UUID task, UUID favorite,
                                      String phase, java.sql.Timestamp at) {
        jdbc.update("""
                INSERT INTO review_exercise(id,user_id,group_id,task_id,favorite_id,phase,status,question_type,
                    dataset_id,active_version,rule_version,slot_revision,answer_revision,created_at,updated_at,closed_at)
                VALUES (?,?,?,?,?,?,'CONFIRMED','FREE_RECALL',?,1,'fixture',1,1,?,?,?)
                """, bytes(exercise), bytes(owner), bytes(group), bytes(task), bytes(favorite), phase,
                bytes(UUID.randomUUID()), at, at, at);
    }

    private java.net.http.HttpResponse<String> http(java.net.http.HttpClient client, String method, String path, String body, String token) throws Exception {
        var builder = java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + port + "/api/v1" + path));
        if (token != null) builder.header("X-CSRF-TOKEN", token);
        if (body != null) builder.header("Content-Type", "application/json");
        return client.send(builder.method(method, body == null ? java.net.http.HttpRequest.BodyPublishers.noBody() : java.net.http.HttpRequest.BodyPublishers.ofString(body)).build(), java.net.http.HttpResponse.BodyHandlers.ofString());
    }

    @Test void httpRequiresAuthenticationCsrfAndReturnsNoStore() throws Exception {
        Seed seed = seed(); var saved = favorites.save(principal(seed), UUID.randomUUID(), request(seed, 4, "first"));
        var client = java.net.http.HttpClient.newBuilder().cookieHandler(new java.net.CookieManager()).build();
        assertThat(http(client, "GET", "/favorites", null, null).statusCode()).isEqualTo(401);
        var json = com.readict.lexical.core.DictionaryJson.JSON;
        String token = json.readTree(http(client, "GET", "/auth/csrf", null, null).body()).path("token").asString();
        String email = jdbc.queryForObject("SELECT email FROM app_user WHERE id=?", String.class, bytes(seed.userId()));
        assertThat(http(client, "POST", "/auth/login", "{\"identifierType\":\"email\",\"identifier\":\"" + email + "\",\"password\":\"abc12345\"}", token).statusCode()).isEqualTo(200);
        token = json.readTree(http(client, "GET", "/auth/csrf", null, null).body()).path("token").asString();
        var list = http(client, "GET", "/favorites?view=words", null, null);
        assertThat(list.statusCode()).isEqualTo(200);
        assertThat(list.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        assertThat(json.readTree(list.body()).path("items").size()).isEqualTo(1);
        assertThat(http(client, "GET", "/favorites?view=sentences", null, null).statusCode()).isEqualTo(400);
        assertThat(http(client, "GET", "/favorites?q=child", null, null).statusCode()).isEqualTo(400);
        assertThat(http(client, "POST", "/translations", "{\"kind\":\"FAVORITE_EXAMPLE\",\"sourceLang\":\"en\",\"targetLang\":\"zh-CN\",\"favoriteSource\":{\"favoriteId\":\""+saved.favoriteId()+"\",\"exampleId\":\""+UUID.randomUUID()+"\"}}", null).statusCode()).isEqualTo(403);
        assertThat(http(client, "GET", "/favorites/" + saved.favoriteId(), null, null).statusCode()).isEqualTo(200);
        assertThat(http(client, "DELETE", "/favorites/" + saved.favoriteId(), null, null).statusCode()).isEqualTo(403);
        assertThat(http(client, "DELETE", "/favorites/" + saved.favoriteId(), null, token).statusCode()).isEqualTo(204);
        trackSession(client);
    }

    @Test void authorizedFirstSnapshotAndLegacyHashRemainCompatible() throws Exception {
        var seed=seed();var legacy=request(seed,4,"孩子");UUID translation=UUID.randomUUID();
        jdbc.update("INSERT INTO sentence_translation(id,user_id,cache_key,provider,model,policy_version,source_lang,target_lang,source_text,translated_text,translated_at,expires_at) VALUES(?,?,?,'qwen','qwen-mt-flash','m07-v1','en','zh-CN',?,?,UTC_TIMESTAMP(3),DATE_ADD(UTC_TIMESTAMP(3),INTERVAL 1 DAY))",
            bytes(translation),bytes(seed.userId()),new byte[32],legacy.source().sentence(),"孩子们看见孩子们。");
        translationConfig.setPersistResults(true);
        var body=new com.readict.favorites.application.FavoriteService.SaveRequest(legacy.lookupId(),legacy.senseId(),null,legacy.source(),translation);
        var saved=favorites.save(principal(seed),UUID.randomUUID(),body);
        var examples=(java.util.List<?>)queries.detail(seed.userId(),saved.favoriteId()).get("examples");
        assertThat(((Map<?,?>)((Map<?,?>)examples.getFirst()).get("translation")).get("text")).isEqualTo("孩子们看见孩子们。");
        favorites.delete(principal(seed),saved.favoriteId());
        UUID key=UUID.randomUUID();var without=favorites.save(principal(seed),key,legacy);
        var row=jdbc.queryForMap("SELECT request_hash FROM mutation_receipt WHERE user_id=? AND request_id=?",bytes(seed.userId()),bytes(key));
        var old=new LinkedHashMap<String,Object>();old.put("lookupId",legacy.lookupId());old.put("senseId",legacy.senseId());old.put("favoriteId",null);old.put("source",legacy.source());
        assertThat((byte[])row.get("request_hash")).isEqualTo(MessageDigest.getInstance("SHA-256").digest(com.readict.lexical.core.DictionaryJson.json(old).getBytes(StandardCharsets.UTF_8)));
        assertThat(favorites.save(principal(seed),key,legacy).favoriteId()).isEqualTo(without.favoriteId());
    }

    private void trackSession(java.net.http.HttpClient client) {
        for (var cookie : ((java.net.CookieManager) client.cookieHandler().orElseThrow()).getCookieStore().getCookies())
            if (cookie.getName().equals("readict-dev-session")) try { sessionIds.add(new String(Base64.getDecoder().decode(cookie.getValue()), StandardCharsets.UTF_8)); } catch (IllegalArgumentException ignored) { }
    }

    private record Seed(UUID userId, UUID bookId, UUID artifactId) {}
    @Test void emptyQueryKeysetPaginationKeepsLegacyScopeAndRejectsSearchCursors() throws Exception {
        Seed seed=seed();favorites.save(principal(seed),UUID.randomUUID(),request(seed,4,"first"));
        for(String lemma:List.of("it_alpha","it_beta")) jdbc.update("INSERT INTO user_favorite_word(id,user_id,lemma_key,lemma,first_surface,pos_snapshot,meaning_snapshot,lemma_method,normalization_version,created_at) VALUES(?,?,?,?,?,'noun','义项','EXACT','col-normalize-v1',CURRENT_TIMESTAMP(3))",bytes(UUID.randomUUID()),bytes(seed.userId()),lemma,lemma,lemma);
        var seen=new HashSet<Object>();String cursor="";
        do {
            var page=queries.list(seed.userId(),"words","","","recent",cursor,1);
            var rows=(List<?>)page.get("items");assertThat(rows).hasSize(1);assertThat(seen.add(((Map<?,?>)rows.getFirst()).get("id"))).isTrue();
            String next=(String)page.get("nextCursor");if(next==null)break;
            String decoded=new String(Base64.getUrlDecoder().decode(next),StandardCharsets.UTF_8);
            assertThat(decoded).startsWith(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest("cr6|words|recent||".getBytes(StandardCharsets.UTF_8)))+"|");
            cursor=next;
        } while(seen.size()<4);
        assertThat(seen).hasSize(3);
        assertThat((List<?>)queries.list(seed.userId(),"words","","Reading Book","old","",20).get("items")).hasSize(1);
        assertThat((List<?>)queries.list(newUser(),"words","","","recent","",20).get("items")).isEmpty();
        String oldSearch=Base64.getUrlEncoder().withoutPadding().encodeToString(("wrong-scope|2026-01-01T00:00:00Z|"+UUID.randomUUID()).getBytes(StandardCharsets.UTF_8));
        assertThat(code(()->queries.list(seed.userId(),"words","","","recent",oldSearch,20))).isEqualTo("INVALID_REQUEST");
    }
    private Seed seed() throws Exception { return seed(newUser()); }
    private Seed seed(UUID userId) throws Exception {
        UUID bookId = UUID.randomUUID(), artifactId = UUID.randomUUID(), origin = UUID.randomUUID();
        byte[] sourceHash = MessageDigest.getInstance("SHA-256").digest(UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8));
        byte[] artifactHash = MessageDigest.getInstance("SHA-256").digest(bookId.toString().getBytes(StandardCharsets.UTF_8));
        Instant now = Instant.now(); books.add(bookId);
        String indexKey = "users/" + userId + "/artifacts/" + artifactId + "/index.json";
        String epubKey = "users/" + userId + "/artifacts/" + artifactId + "/reader.epub";
        String manifestKey = "users/" + userId + "/artifacts/" + artifactId + "/manifest.json";
        Path indexFile = STORAGE.resolve(indexKey); Files.createDirectories(indexFile.getParent());
        Files.writeString(indexFile, indexJson(), StandardCharsets.UTF_8);
        Files.writeString(STORAGE.resolve(epubKey), "epub", StandardCharsets.UTF_8);
        Files.writeString(STORAGE.resolve(manifestKey), "{}", StandardCharsets.UTF_8);
        jdbc.update("INSERT INTO book(id,user_id,origin_key,source_hash,source_size,title,author,original_filename,status,active_artifact_id,last_read_at,created_at,updated_at) VALUES(?,?,?,?,?,?,NULL,?,?,NULL,?,?,?)",
                bytes(bookId), bytes(userId), bytes(origin), sourceHash, 10L, "Reading Book", "book.epub", "READY", java.sql.Timestamp.from(now), java.sql.Timestamp.from(now), java.sql.Timestamp.from(now));
        jdbc.update("INSERT INTO book_artifact(id,book_id,artifact_hash,pipeline_version,epub_storage_key,index_storage_key,manifest_storage_key,cover_storage_key,cover_mime,cover_hash,total_utf16,status,created_at) VALUES(?,?,?,?,?,?,?,NULL,NULL,NULL,?,'READY',?)",
                bytes(artifactId), bytes(bookId), artifactHash, "epub-safe-v1", epubKey, indexKey, manifestKey, 100L, java.sql.Timestamp.from(now));
        jdbc.update("UPDATE book SET active_artifact_id=? WHERE id=?", bytes(artifactId), bytes(bookId));
        byte[] hrefHash = MessageDigest.getInstance("SHA-256").digest(HREF.getBytes(StandardCharsets.UTF_8));
        jdbc.update("INSERT INTO book_chapter(id,artifact_id,spine_index,spine_href,href_hash,title,text_length,cumulative_text_length,created_at) VALUES(?,?,?,?,?,?,?,?,?)",
                bytes(UUID.randomUUID()), bytes(artifactId), 0, HREF, hrefHash, "Chapter 1", 8L, 20L, java.sql.Timestamp.from(now));
        return new Seed(userId, bookId, artifactId);
    }

    private UUID newUser() {
        String email = "it_" + UUID.randomUUID() + "@readict.test";
        var random = java.util.concurrent.ThreadLocalRandom.current();
        String address = "10." + random.nextInt(1, 250) + "." + random.nextInt(1, 250) + "." + random.nextInt(1, 250);
        UserView user = registration.register("email", email, "abc12345", address);
        users.add(user.id()); return user.id();
    }

    private static String indexJson() throws Exception {
        String text = "The children see children. 100%_!";
        var blocks = new ArrayList<Map<String, Object>>();
        for (String block : List.of("b-1", "b-2")) blocks.add(Map.of("blockId", block, "text", text, "utf16Length", 33, "textHash", hash(text),
                "sentences", List.of(Map.of("start", 0, "end", 26, "kind", "SENTENCE"), Map.of("start", 27, "end", 33, "kind", "FRAGMENT"))));
        return com.readict.lexical.core.DictionaryJson.json(Map.of("chapters", List.of(Map.of("spineHref", HREF, "spineIndex", 0, "totalUtf16", 66, "blocks", blocks))));
    }
    private static String hash(String value) throws Exception { return hex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
    private static String hex(byte[] bytes) { StringBuilder out = new StringBuilder(bytes.length * 2); for (byte value : bytes) out.append(Character.forDigit((value >> 4) & 0xF, 16)).append(Character.forDigit(value & 0xF, 16)); return out.toString(); }
    private static String code(Runnable action) { try { action.run(); return "NO_FAILURE"; } catch (ApiProblem problem) { return problem.code(); } }
    private static byte[] bytes(UUID id) { return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array(); }
    private static void deleteTree(Path path) {
        if (!Files.exists(path)) return;
        try (var walk = Files.walk(path)) { walk.sorted(Comparator.reverseOrder()).forEach(item -> { try { Files.deleteIfExists(item); } catch (IOException ignored) { } }); }
        catch (IOException ignored) { }
    }
}
