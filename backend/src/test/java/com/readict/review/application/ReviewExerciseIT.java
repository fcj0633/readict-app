package com.readict.review.application;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

import com.readict.identity.domain.ReadictPrincipal;
import com.zaxxer.hikari.HikariDataSource;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import com.readict.lexical.application.ReviewLexicon;
import com.readict.lexical.core.BundleFixtures;
import com.readict.lexical.core.BundleValidator;
import com.readict.lexical.core.DictionaryImporter;
import com.readict.lexical.core.DictionaryJson;
import com.readict.lexical.infrastructure.persistence.mapper.DictionaryMapper;
import com.readict.review.application.ReviewCommand.Operation;
import com.readict.review.application.ReviewCommandExecutor.Confirmed;
import com.readict.review.application.ReviewConfirmation.Outcome;
import com.readict.review.domain.learning.LearningTask.Kind;
import com.readict.review.infrastructure.persistence.ReviewRepository;
import com.readict.review.infrastructure.persistence.ReviewRows;
import com.readict.shared.persistence.typehandler.UuidBinaryTypeHandler;
import com.readict.shared.web.ApiProblem;
import com.readict.support.TestDatabaseInitializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(initializers = TestDatabaseInitializer.class)
@EnabledIfSystemProperty(named = "oald10.bundle", matches = ".+")
class ReviewExerciseIT {
    private static final UUID PACKAGE = UUID.fromString("3ebef0c1-175b-8611-98cf-9bc9e33e938b");
    private static final String HASH = "4d5b65df48690f53052dcc4983bd82d49bba5c2c0f240af1c141a0850f26b78b";
    private static final Instant AT = Instant.parse("2026-01-01T00:00:00.123Z");

    @LocalServerPort int port;
    @Autowired ReviewClock clock;
    @Autowired org.springframework.security.crypto.password.PasswordEncoder passwords;
    @Autowired org.springframework.session.jdbc.JdbcIndexedSessionRepository sessions;
    @Autowired com.readict.identity.infrastructure.security.AuthSecrets authSecrets;
    @MockitoSpyBean ReviewViews views;
    private final java.util.Set<String> sessionsToRemove = java.util.concurrent.ConcurrentHashMap.newKeySet();

    @Autowired JdbcTemplate jdbc;
    @Autowired SqlReads sql;
    @Autowired DictionaryMapper dictionary;
    @Autowired DictionaryImporter importer;
    @Autowired TransactionTemplate tx;
    @Autowired ReviewLexicon lexicon;
    @Autowired ReviewOptionIndex index;
    @Autowired ReviewMaterialResolver materials;
    @Autowired GroupStartService starts;
    @Autowired ReviewExerciseService exercises;
    @Autowired GroupCommandService groups;
    @Autowired GroupTransactions groupTx;
    @Autowired ReviewWriteCoordinator coordinator;
    @Autowired ReviewCommandExecutor commands;
    @Autowired GroupEligibility eligibility;
    @Autowired LongTermPlans plans;
    @Autowired ReviewAnswers answers;
    @Autowired com.readict.favorites.application.FavoriteService favoritesService;
    @Autowired FavoriteReviewLifecycle favoriteLifecycle;
    @MockitoSpyBean ReviewQuestionFactory factory;
    @MockitoSpyBean ReviewRepository reviews;
    @TempDir Path temp;
    private final List<UUID> users = new ArrayList<>();
    private byte[] original;
    private long originalVersion;
    private volatile UUID ownedDataset;
    private volatile long ownedVersion = -1;
    private UUID synthetic;

    @BeforeEach void verifyAndReadBaseline() {
        verifyConnection();
        var active = dictionary.active();
        clock.at = Instant.parse("2026-01-02T12:00:00Z");
        originalVersion = DictionaryImporter.number(active, "version");
        original = (byte[]) active.get("dataset_id");
        assertThat(lexicon.dataset(PACKAGE).contentHash()).isEqualTo(HASH);
    }

    @AfterEach void restorePointerAndRemoveOwnedFixtures() {
        verifyConnection();
        sessionsToRemove.forEach(sessions::deleteById);
        if (ownedVersion >= 0) {
            tx.executeWithoutResult(status -> {
                var pointer = dictionary.lockActive();
                assertThat(DictionaryImporter.number(pointer, "version")).isEqualTo(ownedVersion);
                assertThat((byte[]) pointer.get("dataset_id")).isEqualTo(bytes(ownedDataset));
                assertThat(dictionary.activate(original, ownedVersion)).isEqualTo(1);
            });
        }
        tx.executeWithoutResult(status -> {
            for (UUID user : users) {
                byte[] key = bytes(user);
                assertThat(jdbc.queryForObject("SELECT email_key FROM app_user WHERE id=?", String.class, key))
                        .isEqualTo(email(user));
                for (String table : List.of("review_receipt", "review_event", "review_exercise", "review_group_member",
                        "review_group", "review_plan", "review_task", "review_profile", "review_user_state", "user_favorite_word")) {
                    jdbc.update("DELETE FROM " + table + " WHERE user_id=?", key);
                }
                jdbc.update("DELETE FROM rate_bucket WHERE scope='login-account' AND key_hmac=?", authSecrets.rate(email(user)));
                jdbc.update("DELETE FROM app_user WHERE id=? AND email_key=?", key, email(user));
            }
            if (synthetic != null) {
                byte[] id = bytes(synthetic);
                assertThat(jdbc.queryForObject("SELECT dataset_version FROM dictionary_dataset WHERE id=?",
                        String.class, id)).startsWith("it_");
                jdbc.update("DELETE FROM dictionary_form_mapping WHERE dataset_id=?", id);
                jdbc.update("DELETE FROM dictionary_sense WHERE dataset_id=?", id);
                jdbc.update("DELETE FROM dictionary_entry WHERE dataset_id=?", id);
                jdbc.update("DELETE FROM dictionary_dataset WHERE id=?", id);
            }
        });
    }

    @Test void formalRowsAndFrozenSampleOutcomesMatchIndependentBundleChecks() throws Exception {
        activate(PACKAGE);
        var dataset = lexicon.active().dataset();
        Path bundle = Path.of(System.getProperty("oald10.bundle"));
        Path experiment = Path.of(System.getProperty("readict.a1.samples"));
        var manifest = DictionaryJson.parse(Files.readString(bundle.resolve("manifest.json")));
        assertThat(manifest.path("contentHash").asText()).isEqualTo(dataset.contentHash());
        assertThat(dataset.counts()).isEqualTo(new ReviewLexicon.Counts(67696, 100910, 212037));

        var coldIndex = new ReviewOptionIndex(lexicon);
        long heapBefore = heap();
        var peak = new AtomicLong(heapBefore);
        var peakConnections = new AtomicLong();
        var pool = jdbc.getDataSource().unwrap(HikariDataSource.class).getHikariPoolMXBean();
        A1IndexHolder measured;
        try (var monitor = Executors.newSingleThreadScheduledExecutor()) {
            var sampling = monitor.scheduleAtFixedRate(() -> {
                peak.accumulateAndGet(heap(), Math::max);
                peakConnections.accumulateAndGet(pool.getActiveConnections(), Math::max);
            }, 0, 10, TimeUnit.MILLISECONDS);
            try {
                long begin = System.nanoTime();
                long readsBefore = sql.total();
                var built = coldIndex.forDataset(dataset);
                long coldReads = sql.total() - readsBefore;
                long coldMs = (System.nanoTime() - begin) / 1_000_000;
                var sample = built.generate("fragile", new Random(4), new Random(5));
                assertThat(sample.generated()).isTrue();
                begin = System.nanoTime();
                readsBefore = sql.total();
                for (int i = 0; i < 100; i++) coldIndex.forDataset(dataset).generate("fragile", new Random(i), new Random(i));
                long warmMicros = (System.nanoTime() - begin) / 1000;
                long warmReads = sql.total() - readsBefore;
                assertThat(warmReads).isZero();
                assertThat(coldReads).isEqualTo(383);
                var syntheticDataset = syntheticDataset();
                activate(syntheticDataset);
                begin = System.nanoTime();
                readsBefore = sql.total();
                var replacement = coldIndex.forDataset(lexicon.active().dataset());
                long switchReads = sql.total() - readsBefore;
                long switchMs = (System.nanoTime() - begin) / 1_000_000;
                assertThat(replacement).isNotSameAs(built);
                measured = new A1IndexHolder(built, coldMs, warmMicros, switchMs, coldReads, warmReads, switchReads);
            } finally {
                sampling.cancel(false);
            }
        }

        var report = new java.util.LinkedHashMap<>(new A1FrozenSamples(bundle).verify(experiment, measured.index()));
        report.put("coldIndexMs", measured.coldMs());
        report.put("warm100GeneratorMicros", measured.warmMicros());
        report.put("switchToSyntheticMs", measured.switchMs());
        report.put("observedHeapGrowthBytes", Math.max(0, peak.get() - heapBefore));
        report.put("coldMapperReads", measured.coldReads());
        report.put("warmGeneratorSql", measured.warmReads());
        report.put("switchMapperReads", measured.switchReads());
        report.put("peakConcurrentAppConnections", peakConnections.get());
        report.put("datasetId", PACKAGE);
        report.put("dictionaryCounts", dataset.counts());
        String output = System.getProperty("readict.a1.report");
        if (output != null) Files.writeString(Path.of(output), JsonMapper.builder().build().writeValueAsString(report));
    }

    private record A1IndexHolder(com.readict.review.domain.question.A1Index index, long coldMs,
                                 long warmMicros, long switchMs, long coldReads, long warmReads, long switchReads) {}

    @TestConfiguration
    static class MetricsConfiguration {
        @Bean @Primary ReviewClock reviewClock() { return new ReviewClock(); }
        @Bean SqlReads sqlReads() { return new SqlReads(); }
    }

    @Intercepts(@Signature(type = Executor.class, method = "query",
            args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class}))
    static class SqlReads implements Interceptor {
        private final AtomicLong count = new AtomicLong();
        long total() { return count.get(); }
        @Override public Object intercept(Invocation invocation) throws Throwable {
            count.incrementAndGet();
            return invocation.proceed();
        }
    }

    @Test void aPublishHoldingTheSharedDictionaryLockFinishesBeforeActivationAndFreezesOneExercise() throws Exception {
        activate(PACKAGE);
        UUID alternate = syntheticDataset();
        var user = user();
        var favorite = favorite(user, "fragile");
        UUID group = select(user);
        var publish = publishCommand(user, group);
        long originalSlot = (long) publish.body().get("slotRevision");
        var inserted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            inserted.countDown();
            await(release);
            return call.callRealMethod();
        }).when(reviews).insertExercise(any());
        Confirmed first;
        try (var pool = Executors.newFixedThreadPool(3)) {
            var published = pool.submit(() -> (Confirmed) exercises.publish(user, publish));
            try {
                await(inserted);
                var activating = pool.submit(() -> activate(alternate));
                assertThatThrownBy(() -> activating.get(180, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                release.countDown();
                first = published.get(45, TimeUnit.SECONDS);
                activating.get(20, TimeUnit.SECONDS);
            } finally {
                release.countDown();
                reset(reviews);
            }
        }
        UUID exercise = first.original().facts().exerciseId();
        var persisted = reviews.findExercise(user.userId(), exercise);
        assertThat(persisted.favoriteId()).isEqualTo(favorite);
        assertThat(persisted.slotRevision()).isEqualTo(originalSlot);
        assertThat(exercises.current(user, group).state()).isEqualTo(ReviewExerciseService.CurrentState.NEED_RECONCILE);
        assertThat(exercises.publish(user, publish)).isEqualTo(new Confirmed(first.original(), true));
        activate(PACKAGE);
        assertThat(exercises.current(user, group).state()).isEqualTo(ReviewExerciseService.CurrentState.NEED_RECONCILE);
        var input = groups.qualificationInput(user, group, persisted.taskId());
        var verified = new GroupCommandService.Verified(input, materials.probe(value -> false).verify(input));
        var retry = new ReviewCommand(UUID.randomUUID(), Operation.RETRY, group,
                Map.of("expectedGroupRevision", groups.snapshot(user, group).group().revision()));
        groups.retry(user, retry, List.of(verified),
                new GroupCommandService.RejectedPublication(exercise, originalSlot, 1, 0));
        assertThat(reviews.findExercise(user.userId(), exercise).frozenPayload()).isNull();
        assertThat(groups.snapshot(user, group).progress().p()).isZero();
        groups.select(user, new ReviewCommand(UUID.randomUUID(), Operation.SELECT, group,
                Map.of("expectedGroupRevision", groups.snapshot(user, group).group().revision())));
        var nextPublish = publishCommand(user, group);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var firstCall = pool.submit(() -> (Confirmed) exercises.publish(user, nextPublish));
            var secondCall = pool.submit(() -> (Confirmed) exercises.publish(user, publishCommand(user, group)));
            var one = firstCall.get(30, TimeUnit.SECONDS);
            var two = secondCall.get(30, TimeUnit.SECONDS);
            assertThat(List.of(one.original().facts().outcome(), two.original().facts().outcome()))
                    .containsExactlyInAnyOrder(Outcome.APPLIED, Outcome.REUSED_EXERCISE);
            assertThat(one.original().facts().exerciseId()).isEqualTo(two.original().facts().exerciseId());
            assertThat(one.original().facts().exerciseId()).isNotEqualTo(exercise);
        }
        var prompt = exercises.current(user, group).prompt();
        assertThat(prompt.options()).hasSize(4);
        var freshProcess = new ReviewExerciseService(reviews, coordinator, commands, groupTx, groups, eligibility,
                materials, new ReviewQuestionFactory(new ReviewOptionIndex(lexicon)), lexicon, plans, tx);
        assertThat(freshProcess.current(user, group).prompt()).isEqualTo(prompt);
        String json = JsonMapper.builder().build().writeValueAsString(prompt);
        assertThat(json).doesNotContain("correctOptionId", "sourceLemma", "sourceSenseIds", "answerSenseIds", "seed");
    }

    @Test void activationAndCancellationBeforeTheWriteRejectPreparedDrafts() throws Exception {
        activate(PACKAGE);
        UUID alternate = syntheticDataset();
        var user = user();
        UUID favorite = favorite(user, "fragile");
        UUID group = select(user);
        var command = publishCommand(user, group);
        assertLateDraftRejected(user, command, () -> activate(alternate));
        assertThat(groups.snapshot(user, group).slot().exerciseId()).isNull();
        assertThat(reviews.findReceipt(user.userId(), command.requestId())).isNull();

        activate(PACKAGE);
        var next = publishCommand(user, group);
        assertLateDraftRejected(user, next, () -> tx.execute(status -> favoriteLifecycle.withWrite(user, review -> {
            review.removing(favorite, AT);
            jdbc.update("DELETE FROM user_favorite_word WHERE user_id=? AND id=?", bytes(user.userId()), bytes(favorite));
            return null;
        })));
        assertThat(reviews.findGroup(user.userId(), group).outcome()).isEqualTo("INVALID");
        assertThat(reviews.findReceipt(user.userId(), next.requestId())).isNull();
    }

    @Test void reliableContextUsesOneEnglishExampleAndMissingContextOrOverBudgetKeepsItsPhase() {
        activate(PACKAGE);
        var user = user();
        UUID favorite = favorite(user, "fragile");
        var example = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO favorite_word_context(id,favorite_word_id,context_kind,sentence_snapshot,
                    surface_snapshot,word_start,word_end,book_title_snapshot,created_at)
                VALUES (?,?,'sentence','𠀀 fragile','fragile',3,10,'Fixture',?)
                """, bytes(example), bytes(favorite), Timestamp.from(AT));
        seedN2(user, favorite);
        var group = select(user);
        exercises.publish(user, publishCommand(user, group));
        var context = exercises.current(user, group).prompt();
        assertThat(context.questionType()).isEqualTo(ReviewQuestionFactory.QuestionType.CONTEXT_RECALL);
        assertThat(context.context().exampleId()).isEqualTo(example);
        assertThat(context.context().start()).isEqualTo(3);
        assertThat(context.options()).isEmpty();
        assertThat(context.headword()).isNull();
        var row = reviews.findExercise(user.userId(), context.exerciseId());
        assertThat(row.frozenPayload()).doesNotContain("𠀀 fragile");
        assertThat(row.exampleDigest()).hasSize(32);

        var noContext = user();
        seedN2(noContext, favorite(noContext, "fragile"));
        var secondGroup = select(noContext);
        exercises.publish(noContext, publishCommand(noContext, secondGroup));
        var fallback = exercises.current(noContext, secondGroup).prompt();
        assertThat(fallback.phase()).isEqualTo("N2");
        assertThat(fallback.questionType()).isEqualTo(ReviewQuestionFactory.QuestionType.FALLBACK_RECALL);

        var longChoice = user();
        favorite(longChoice, "e-pluribus-unum");
        var thirdGroup = select(longChoice);
        exercises.publish(longChoice, publishCommand(longChoice, thirdGroup));
        var longFallback = exercises.current(longChoice, thirdGroup).prompt();
        assertThat(longFallback.phase()).isEqualTo("N1");
        assertThat(longFallback.questionType()).isEqualTo(ReviewQuestionFactory.QuestionType.FALLBACK_RECALL);
    }

    @Test void unavailableGenerationKeepsAnOccupiedSlotAndConfirmedWordMismatchBlocksOnlyItsMember() {
        long version = activate(PACKAGE);
        var evidenceOwner = user();
        var dataset = lexicon.dataset(PACKAGE);
        var child = lexicon.entries(dataset, "child").stream()
                .filter(entry -> lexicon.trustedForm(dataset, "children", entry.id())).findFirst().orElseThrow();
        UUID childFavorite = favorite(evidenceOwner, "child");
        var childSense = lexicon.senses(dataset, "child").stream()
                .filter(sense -> sense.entryId().equals(child.id()) && sense.order() == 0).findFirst().orElseThrow();
        jdbc.update("UPDATE user_favorite_word SET first_surface='children', lemma=?, entry_key=?, sense_key=? WHERE id=?",
                child.headword(), child.key(), childSense.key(), bytes(childFavorite));
        assertThat(materials.resolve(evidenceOwner.userId(), childFavorite, version, false))
                .isInstanceOf(ReviewMaterialResolver.Ready.class);
        var navigation = jdbc.queryForMap("""
                SELECT f.surface_key,e.lemma_key,e.headword,e.entry_key
                FROM dictionary_form_mapping f JOIN dictionary_entry e ON e.dataset_id=f.dataset_id AND e.id=f.entry_id
                WHERE f.dataset_id=? AND f.relation='NAVIGATION' AND f.surface_key<>e.lemma_key
                  AND NOT EXISTS (SELECT 1 FROM dictionary_form_mapping t WHERE t.dataset_id=f.dataset_id
                    AND t.surface_key=f.surface_key AND t.entry_id=f.entry_id AND t.identity_confirmed)
                LIMIT 1
                """, bytes(PACKAGE));
        UUID navigationFavorite = favorite(evidenceOwner, (String) navigation.get("lemma_key"));
        jdbc.update("UPDATE user_favorite_word SET first_surface=?, lemma=?, entry_key=?, sense_key='p0' WHERE id=?",
                navigation.get("surface_key"), navigation.get("headword"), navigation.get("entry_key"), bytes(navigationFavorite));
        assertThat(materials.resolve(evidenceOwner.userId(), navigationFavorite, version, false))
                .isInstanceOfSatisfying(ReviewMaterialResolver.Blocked.class,
                        blocked -> assertThat(blocked.reason()).isEqualTo("UNVERIFIED_FAVORITE"));

        var user = user();
        UUID favorite = favorite(user, "fragile");
        UUID group = select(user);
        var command = publishCommand(user, group);
        long slotRevision = groups.snapshot(user, group).slot().slotRevision();
        org.mockito.Mockito.doThrow(new org.springframework.dao.DataAccessResourceFailureException("Index read unavailable"))
                .when(factory).prepare(any(), any());
        try {
            assertThatThrownBy(() -> exercises.publish(user, command)).isInstanceOfSatisfying(ApiProblem.class,
                    problem -> assertThat(problem.code()).isEqualTo("REVIEW_MATERIAL_RETRY_REQUIRED"));
        } finally {
            reset(factory);
        }
        assertThat(groups.snapshot(user, group).slot().slotRevision()).isEqualTo(slotRevision);
        assertThat(reviews.findReceipt(user.userId(), command.requestId())).isNull();

        // Deliberately contradict the immutable favorite evidence in this isolated fixture.
        jdbc.update("UPDATE user_favorite_word SET first_surface='rvbadfixture' WHERE user_id=? AND id=?",
                bytes(user.userId()), bytes(favorite));
        var result = (Confirmed) exercises.publish(user, command);
        assertThat(result.original().facts().outcome()).isEqualTo(Outcome.APPLIED);
        assertThat(result.original().facts().exerciseId()).isNull();
        assertThat(reviews.findOpenTask(user.userId(), favorite).eligibility()).isEqualTo("BLOCKED");
        var terminal = reviews.findGroup(user.userId(), group);
        assertThat(terminal.outcome()).isEqualTo("SYSTEM_BLOCKED");
        assertThat(terminal.practiceSeq()).isZero();
    }

    private void assertLateDraftRejected(ReadictPrincipal user, ReviewCommand command, Runnable firstWriter) throws Exception {
        var prepared = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            var draft = call.callRealMethod();
            prepared.countDown();
            await(release);
            return draft;
        }).when(factory).prepare(any(), any());
        try (var pool = Executors.newSingleThreadExecutor()) {
            var publish = pool.submit(() -> exercises.publish(user, command));
            try {
                await(prepared);
                firstWriter.run();
                release.countDown();
                assertThatThrownBy(() -> publish.get(30, TimeUnit.SECONDS)).hasCauseInstanceOf(ApiProblem.class)
                        .satisfies(failure -> assertThat(((ApiProblem) failure.getCause()).code())
                                .isEqualTo("REVIEW_STATE_STALE"));
            } finally {
                release.countDown();
                reset(factory);
            }
        }
    }


    @Test void reviewApiCompletesNewAndBothOldPathsWithRecoverableFeedbackAndHistory() throws Exception {
        activate(PACKAGE);
        var user = user();
        var other = user();
        var favorite = favorite(user, "fragile");
        UUID example = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO favorite_word_context(id,favorite_word_id,context_kind,sentence_snapshot,surface_snapshot,
                  word_start,word_end,book_title_snapshot,created_at) VALUES (?,?,'sentence','It is fragile.','fragile',6,13,'Fixture',?)
                """, bytes(example), bytes(favorite), Timestamp.from(AT));
        var browser = login(user);
        var stranger = login(other);
        var home = browser.get("/home");
        assertThat(home.path("initial").path("pending").asLong()).isEqualTo(1);
        assertThat(home.path("initial").path("completedToday").asLong(-1)).isZero();
        assertThat(home.path("zoneId").asText()).isEqualTo("Asia/Shanghai");
        assertThat(new Browser().call("GET", "/review/home", null, null, false).statusCode()).isEqualTo(401);
        var invalid = browser.call("PUT", "/review/preferences",
                "{\"expectedUserVersion\":0,\"autoAudio\":true,\"zoneId\":\"Asia/Shanghai\"}", UUID.randomUUID(), true);
        assertThat(invalid.statusCode()).isEqualTo(400);
        var missing = browser.call("POST", "/review/groups/start",
                "{\"kind\":\"INITIAL\",\"expectedUserVersion\":\"0\"}", UUID.randomUUID(), false);
        assertThat(missing.statusCode()).isEqualTo(403);
        assertThat(json(missing).path("code").asText()).isIn("CSRF_MISSING", "CSRF_INVALID");
        String sourceKey = InitialSources.key(user.userId(), "Fixture");
        jdbc.update("""
                INSERT INTO favorite_word_context(id,favorite_word_id,context_kind,sentence_snapshot,surface_snapshot,
                  word_start,word_end,book_title_snapshot,created_at) VALUES (?,?,'sentence','So fragile.','fragile',3,10,'Earlier',?)
                """, bytes(UUID.randomUUID()), bytes(favorite), Timestamp.from(AT.minusSeconds(1)));
        var scoped = browser.get("/home?sourceKeys=" + sourceKey);
        assertThat(scoped.path("initial").path("pending").asLong()).isEqualTo(1);
        var started = browser.write("POST", "/groups/start", UUID.randomUUID(), Map.of("kind", "INITIAL",
                "expectedUserVersion", scoped.path("userVersion").asText(), "sourceKeys", sourceKey));
        var group = UUID.fromString(started.path("confirmation").path("groupId").asText());
        assertThat(browser.get("/groups/" + group).path("sourceKeys").asText()).isEqualTo(sourceKey);
        assertThat(stranger.call("GET", "/review/groups/" + group, null, null, true).statusCode()).isEqualTo(404);
        for (String phase : List.of("N1", "N2", "N3")) {
            var prompt = next(browser, group);
            assertThat(prompt.path("phase").asText()).isEqualTo(phase);
            assertThat(prompt.path("favoriteId").asText()).isEqualTo(favorite.toString());
            assertThat(prompt.has("correctOptionId") || prompt.has("senses")).isFalse();
            if ("N2".equals(phase)) {
                assertThat(prompt.path("context").path("exampleId").asText()).isEqualTo(example.toString());
                assertThat(prompt.path("headword").isNull()).isTrue();
            } else {
                assertThat(prompt.path("headword").asText()).isEqualTo("fragile");
            }
            var feedback = reveal(browser, group, prompt, true);
            if ("N2".equals(phase)) {
                assertThat(feedback.path("examples").get(0).path("exampleId").asText()).isEqualTo(example.toString());
                var projected = browser.get("/groups/" + group);
                browser.write("POST", "/groups/" + group + "/pause", UUID.randomUUID(),
                        Map.of("expectedGroupRevision", projected.path("groupRevision").asText()));
                projected = browser.get("/groups/" + group);
                assertThat(projected.path("exercise")).isEqualTo(feedback);
                browser.write("POST", "/groups/" + group + "/resume", UUID.randomUUID(),
                        Map.of("expectedGroupRevision", projected.path("groupRevision").asText()));
            }
            UUID key = UUID.randomUUID();
            var response = "N1".equals(phase) ? cancelResponseAfterCommit(browser, feedback, key)
                    : browser.write("POST", exercisePath(feedback, "submit"), key, revisions(feedback));
            if ("N1".equals(phase)) assertNextFailureDoesNotRepeatSubmit(browser, group, key);
            boolean done = "N3".equals(phase);
            assertThat(response.path("confirmation").path("taskCompleted").asBoolean()).isEqualTo(done);
            if (done) {
                assertThat(response.path("current").path("settlement").path("outcome").asText()).isEqualTo("COMPLETE");
                assertThat(response.path("current").path("settlement").path("members").get(0).path("headword").asText()).isEqualTo("fragile");
                assertThat(stranger.get("/requests/" + key).path("status").asText()).isEqualTo("NOT_FOUND_YET");
                wire("submit-complete", response);
            }
        }
        assertThat(browser.get("/home").path("initial").path("completedToday").asLong()).isEqualTo(1);
        for (boolean forget : List.of(false, true)) {
            var previous = reviews.findPlan(user.userId(), favorite);
            clock.at = previous.actualDueAt().minusMillis(1);
            browser = login(user);
            assertThat(browser.get("/home").path("due").path("pending").asLong()).isZero();
            clock.at = previous.actualDueAt();
            assertThat(browser.get("/home").path("due").path("pending").asLong()).isEqualTo(1);
            assertThat(browser.get("/home?sourceKeys=" + "a".repeat(64)).path("due").path("pending").asLong()).isEqualTo(1);
            var due = start(browser, "DUE");
            var prompt = next(browser, due);
            var feedback = reveal(browser, due, prompt, true);
            Instant firstObservedAt = clock.at;
            if (forget) {
                var corrected = browser.write("POST", exercisePath(feedback, "correct"), UUID.randomUUID(), revisions(feedback));
                feedback = corrected.path("current").path("exercise");
                assertThat(feedback.path("provisionalResult").asText()).isEqualTo("FAIL");
                assertThat(feedback.path("answerRevision").asText()).isEqualTo("2");
            }
            var submitted = browser.write("POST", exercisePath(feedback, "submit"), UUID.randomUUID(), revisions(feedback));
            assertThat(submitted.path("confirmation").path("taskCompleted").asBoolean()).isEqualTo(!forget);
            if (forget) {
                assertThat(reviews.findPlan(user.userId(), favorite)).isEqualTo(previous);
                clock.at = clock.at.plusSeconds(24 * 60 * 60);
                browser = login(user);
                for (String phase : List.of("O2", "O3")) {
                    prompt = next(browser, due);
                    assertThat(prompt.path("phase").asText()).isEqualTo(phase);
                    feedback = reveal(browser, due, prompt, true);
                    submitted = browser.write("POST", exercisePath(feedback, "submit"), UUID.randomUUID(), revisions(feedback));
                }
            }
            var next = reviews.findPlan(user.userId(), favorite);
            assertThat(next.generation()).isEqualTo(previous.generation() + 1);
            var generated = reviews.findEvent(user.userId(), next.lastCompletionEventId());
            assertThat(generated.observedAt()).isEqualTo(firstObservedAt);
            assertThat(generated.longTermRating()).isEqualTo(forget ? 1 : 3);
        }
        wire("home", browser.get("/home"));
        long oldDone = browser.get("/home").path("due").path("completedToday").asLong();
        favoritesService.delete(user, favorite);
        assertThat(browser.get("/home").path("due").path("completedToday").asLong()).isEqualTo(oldDone);
        var history = browser.get("/groups/" + group).path("settlement");
        assertThat(history.path("progress").path("C").asInt()).isEqualTo(1);
        assertThat(history.path("members").get(0).path("headword").isNull()).isTrue();
        wire("settlement-after-cancel", history);
    }

    @Test void reviewApiRollsBackAcrossAllWritesAndRecoversCommittedSubmissionWithoutCurrent() throws Exception {
        activate(PACKAGE);
        var user = user();
        var favorite = favorite(user, "fragile");
        readyFinalTask(user, favorite);
        var group = select(user);
        exercises.publish(user, publishCommand(user, group));
        var browser = login(user);
        var feedback = reveal(browser, group, browser.get("/groups/" + group).path("exercise"), true);
        var exerciseId = UUID.fromString(feedback.path("exerciseId").asText());
        UUID key = UUID.randomUUID();
        var body = revisions(feedback);
        var before = reviews.findUserState(user.userId());
        doAnswer(invocation -> {
            ReviewRows.Receipt receipt = invocation.getArgument(0);
            if (key.equals(receipt.requestId())) throw new IllegalStateException("injected before receipt");
            return invocation.callRealMethod();
        }).when(reviews).insertReceipt(any());
        try {
            var failed = browser.call("POST", "/review" + exercisePath(feedback, "submit"), JSON.writeValueAsString(body), key, true);
            assertThat(failed.statusCode()).isEqualTo(500);
            assertThat(reviews.findEventByExercise(user.userId(), exerciseId)).isNull();
            assertThat(reviews.findPlan(user.userId(), favorite)).isNull();
            assertThat(reviews.findProfile(user.userId(), favorite).lifecycle()).isEqualTo("NEW");
            assertThat(reviews.findGroup(user.userId(), group).practiceSeq()).isZero();
            assertThat(reviews.findOpenTask(user.userId(), favorite).phase()).isEqualTo("N3");
            assertThat(reviews.findUserState(user.userId())).isEqualTo(before);
            assertThat(browser.get("/requests/" + key).path("status").asText()).isEqualTo("NOT_FOUND_YET");
            assertThat(browser.get("/groups/" + group).path("exercise")).isEqualTo(feedback);
        } finally {
            reset(reviews);
        }
        Instant accepted = Instant.parse("2026-01-02T19:59:59.900Z");
        clock.at = accepted;
        doAnswer(invocation -> {
            if (key.equals(((ReviewRows.Receipt) invocation.getArgument(0)).requestId())) {
                clock.at = accepted.plusMillis(200);
            }
            return invocation.callRealMethod();
        }).when(reviews).insertReceipt(any());
        doAnswer(invocation -> { throw new org.springframework.dao.DataAccessResourceFailureException("injected current read"); })
                .when(views).group(any(), any());
        var confirmed = browser.write("POST", exercisePath(feedback, "submit"), key, body);
        assertThat(confirmed.path("currentUnavailable").asBoolean()).isTrue();
        assertThat(confirmed.path("current").isNull()).isTrue();
        wire("submit-current-unavailable", confirmed);
        // The caller discards the first response and only retains its original key.
        reset(views, reviews);
        var lookup = browser.get("/requests/" + key);
        assertThat(lookup.path("confirmation")).isEqualTo(confirmed.path("confirmation"));
        wire("request-confirmed", lookup);
        var event = reviews.findEventByExercise(user.userId(), exerciseId);
        assertThat(event.occurredAt()).isEqualTo(accepted);
        assertThat(event.learningDate().toString()).isEqualTo("2026-01-02");
        assertThat(event.learningZone()).isEqualTo("Asia/Shanghai");
        assertThat(browser.write("POST", exercisePath(feedback, "submit"), key, body).path("replayed").asBoolean()).isTrue();
        var otherKey = browser.call("POST", "/review" + exercisePath(feedback, "submit"), JSON.writeValueAsString(body), UUID.randomUUID(), true);
        assertThat(json(otherKey).path("code").asText()).isEqualTo("EXERCISE_ALREADY_CONFIRMED");
        wire("exercise-already-confirmed", json(otherKey));
        var conflict = browser.call("POST", "/review" + exercisePath(feedback, "reopen"), JSON.writeValueAsString(body), key, true);
        assertThat(json(conflict).path("code").asText()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        var after = browser.get("/home");
        assertThat(after.path("learningDate").asText()).isEqualTo("2026-01-03");
        var preferenceKey = UUID.randomUUID();
        var legacyPreference = Map.of("autoAudio", false, "zoneId", "America/New_York",
                "expectedUserVersion", after.path("userVersion").asText());
        browser.write("PUT", "/preferences", preferenceKey, legacyPreference);
        assertThat(browser.write("PUT", "/preferences", preferenceKey, legacyPreference).path("replayed").asBoolean()).isTrue();
        assertThat(browser.get("/home").path("initial").path("completedToday").asLong(-1)).isZero();
        assertThat(browser.get("/preferences").path("zoneId").asText()).isEqualTo("Asia/Shanghai");
        browser.write("PUT", "/preferences", UUID.randomUUID(), Map.of("autoAudio", true,
                "expectedUserVersion", browser.get("/preferences").path("userVersion").asText()));
        assertThat(browser.get("/preferences").path("autoAudio").asBoolean()).isTrue();
        assertThat(reviews.findEventByExercise(user.userId(), exerciseId)).isEqualTo(event);
    }


    @Test void reviewApiSerializesSubmitAgainstReopenCancelAndDictionaryActivation() throws Exception {
        activate(PACKAGE);
        var secondDataset = syntheticDataset();
        assertRace("reopen", true, secondDataset);
        assertRace("reopen", false, secondDataset);
        assertRace("cancel", true, secondDataset);
        assertRace("cancel", false, secondDataset);
        assertRace("activate", true, secondDataset);
        activate(PACKAGE);
        assertRace("activate", false, secondDataset);
        activate(PACKAGE);
        assertRace("duplicate", true, secondDataset);
        assertTimeAfterWaitingForUserLock();
    }

    private void assertTimeAfterWaitingForUserLock() throws Exception {
        var user = user();
        var favorite = favorite(user, "fragile");
        readyFinalTask(user, favorite);
        var group = select(user);
        var published = (Confirmed) exercises.publish(user, publishCommand(user, group));
        var id = published.original().facts().exerciseId();
        var row = reviews.findExercise(user.userId(), id);
        answers.execute(user, new ReviewCommand(UUID.randomUUID(), Operation.REVEAL, id,
                Map.of("slotRevision", row.slotRevision(), "attemptRevision", 1L, "action", ReviewCommand.Action.KNOW)));
        var command = new ReviewCommand(UUID.randomUUID(), Operation.SUBMIT, id,
                Map.of("slotRevision", row.slotRevision(), "attemptRevision", 1L, "answerRevision", 1L));
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        clock.at = Instant.parse("2026-01-02T19:59:59.999Z");
        try (var pool = Executors.newFixedThreadPool(2)) {
            var holder = pool.submit(() -> tx.executeWithoutResult(status ->
                    coordinator.withUserLock(user, state -> {
                        hold(locked, release);
                        return null;
                    })));
            try {
                await(locked);
                var submit = pool.submit(() -> answers.execute(user, command));
                assertThatThrownBy(() -> submit.get(250, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                clock.at = Instant.parse("2026-01-02T20:00:00Z");
                release.countDown();
                holder.get(30, TimeUnit.SECONDS);
                assertThat(submit.get(30, TimeUnit.SECONDS)).isInstanceOf(Confirmed.class);
            } finally {
                release.countDown();
            }
        }
        var event = reviews.findEventByExercise(user.userId(), id);
        assertThat(event.occurredAt()).isEqualTo(clock.at);
        assertThat(event.learningDate().toString()).isEqualTo("2026-01-03");
    }

    private void assertRace(String kind, boolean submitFirst, UUID secondDataset) throws Exception {
        var user = user();
        var favorite = favorite(user, "fragile");
        readyFinalTask(user, favorite);
        var group = select(user);
        var published = (Confirmed) exercises.publish(user, publishCommand(user, group));
        var id = published.original().facts().exerciseId();
        var row = reviews.findExercise(user.userId(), id);
        answers.execute(user, new ReviewCommand(UUID.randomUUID(), Operation.REVEAL, id,
                Map.of("slotRevision", row.slotRevision(), "attemptRevision", row.attemptRevision(), "action", ReviewCommand.Action.KNOW)));
        var versions = Map.of("slotRevision", row.slotRevision(), "attemptRevision", row.attemptRevision(), "answerRevision", 1L);
        var submit = new ReviewCommand(UUID.randomUUID(), Operation.SUBMIT, id, versions);
        var otherSubmit = new ReviewCommand(UUID.randomUUID(), Operation.SUBMIT, id, versions);
        var reopen = new ReviewCommand(UUID.randomUUID(), Operation.REOPEN, id, versions);
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var contender = new CountDownLatch(1);
        if (submitFirst) {
            doAnswer(invocation -> {
                var result = invocation.callRealMethod();
                var event = (ReviewRows.Event) invocation.getArgument(0);
                if (id.equals(event.exerciseId())) hold(locked, release);
                return result;
            }).when(reviews).insertEvent(any());
        } else if ("reopen".equals(kind)) {
            doAnswer(invocation -> {
                var result = invocation.callRealMethod();
                var old = (ReviewRows.Exercise) invocation.getArgument(0);
                if (id.equals(old.id()) && "UNANSWERED".equals(invocation.getArgument(1))) hold(locked, release);
                return result;
            }).when(reviews).saveExerciseAnswer(any(), any(), org.mockito.ArgumentMatchers.anyLong(),
                    org.mockito.ArgumentMatchers.anyLong(), any(), any(), any());
        } else if ("cancel".equals(kind)) {
            doAnswer(invocation -> {
                var result = invocation.callRealMethod();
                if (favorite.equals(invocation.getArgument(1))) hold(locked, release);
                return result;
            }).when(reviews).revokeProfile(any(), any(), any());
        }
        Runnable submitWork = () -> answers.execute(user, submit);
        Runnable otherWork = switch (kind) {
            case "reopen" -> () -> answers.execute(user, reopen);
            case "cancel" -> () -> favoritesService.delete(user, favorite);
            case "duplicate" -> () -> answers.execute(user, otherSubmit);
            case "activate" -> () -> tx.executeWithoutResult(status -> {
                activate(secondDataset);
                if (!submitFirst) hold(locked, release);
            });
            default -> throw new IllegalArgumentException(kind);
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(submitFirst ? submitWork : otherWork);
            try {
                await(locked);
                var second = pool.submit(() -> {
                    contender.countDown();
                    (submitFirst ? otherWork : submitWork).run();
                });
                await(contender);
                assertThatThrownBy(() -> second.get(250, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                release.countDown();
                first.get(30, TimeUnit.SECONDS);
                if (submitFirst && ("cancel".equals(kind) || "activate".equals(kind))) {
                    second.get(30, TimeUnit.SECONDS);
                } else {
                    String code = submitFirst ? "EXERCISE_ALREADY_CONFIRMED"
                            : "activate".equals(kind) ? "REVIEW_MATERIAL_CHANGED" : "REVIEW_STATE_STALE";
                    assertThatThrownBy(() -> second.get(30, TimeUnit.SECONDS))
                            .hasCauseInstanceOf(ApiProblem.class).cause()
                            .extracting(failure -> ((ApiProblem) failure).code()).isEqualTo(code);
                }
            } finally {
                release.countDown();
            }
        } finally {
            reset(reviews);
        }
        var event = reviews.findEventByExercise(user.userId(), id);
        if (submitFirst) {
            assertThat(event.completionKind()).isEqualTo("INITIAL");
            assertThat(reviews.findReceipt(user.userId(), submit.requestId()).formalEventId()).isEqualTo(event.id());
        } else {
            assertThat(event).isNull();
            assertThat(reviews.findReceipt(user.userId(), submit.requestId())).isNull();
            assertThat(reviews.findPlan(user.userId(), favorite)).isNull();
        }
        if ("cancel".equals(kind)) {
            assertThat(reviews.findProfile(user.userId(), favorite).revokedAt()).isNotNull();
            assertThat(reviews.findPlan(user.userId(), favorite)).isNull();
        }
        if ("reopen".equals(kind) && !submitFirst) {
            var reopened = reviews.findExercise(user.userId(), id);
            assertThat(reopened.attemptRevision()).isEqualTo(row.attemptRevision() + 1);
            assertThat(reopened.frozenPayload()).isEqualTo(row.frozenPayload());
        }
    }

    private static void hold(CountDownLatch locked, CountDownLatch release) {
        locked.countDown();
        await(release);
    }


    private tools.jackson.databind.JsonNode cancelResponseAfterCommit(Browser browser, tools.jackson.databind.JsonNode feedback,
                                                                      UUID key) throws Exception {
        var committed = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            hold(committed, release);
            return invocation.callRealMethod();
        }).when(views).group(any(), any());
        try (var pool = Executors.newSingleThreadExecutor()) {
            var response = pool.submit(() -> browser.write("POST", exercisePath(feedback, "submit"), key, revisions(feedback)));
            try {
                await(committed);
                var observed = browser.get("/requests/" + key);
                assertThat(observed.path("status").asText()).isEqualTo("CONFIRMED");
                assertThat(response.cancel(true)).isTrue();
                wire("request-after-lost-response", observed);
                return observed;
            } finally {
                release.countDown();
            }
        } finally {
            reset(views);
        }
    }

    private void assertNextFailureDoesNotRepeatSubmit(Browser browser, UUID group, UUID priorKey) throws Exception {
        var before = browser.get("/groups/" + group);
        var selected = browser.write("POST", "/groups/" + group + "/select", UUID.randomUUID(),
                Map.of("expectedGroupRevision", before.path("groupRevision").asText()));
        String slot = selected.path("current").path("slot").path("slotRevision").asText();
        UUID publishKey = UUID.randomUUID();
        doAnswer(invocation -> { throw new ReviewLexicon.Unavailable("INDEX_RETRY"); }).when(factory).prepare(any(), any());
        try {
            var failed = browser.call("POST", "/review/groups/" + group + "/publish",
                    JSON.writeValueAsString(Map.of("slotRevision", slot)), publishKey, true);
            assertThat(failed.statusCode()).isEqualTo(503);
            assertThat(json(failed).path("code").asText()).isEqualTo("REVIEW_PREPARATION_UNAVAILABLE");
            wire("next-preparation-failed", json(failed));
            assertThat(browser.get("/requests/" + priorKey).path("status").asText()).isEqualTo("CONFIRMED");
            assertThat(browser.get("/requests/" + publishKey).path("status").asText()).isEqualTo("NOT_FOUND_YET");
            assertThat(browser.get("/groups/" + group).path("progress").path("P").asText()).isEqualTo("1");
        } finally {
            reset(factory);
        }
        browser.write("POST", "/groups/" + group + "/publish", publishKey, Map.of("slotRevision", slot));
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private class Browser {
        final java.net.CookieManager cookies = new java.net.CookieManager(null, java.net.CookiePolicy.ACCEPT_ALL);
        final java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder().cookieHandler(cookies)
                .connectTimeout(java.time.Duration.ofSeconds(10)).build();
        String csrf;

        java.net.http.HttpResponse<String> call(String method, String path, String payload, UUID key, boolean sendCsrf) throws Exception {
            var builder = java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + port + "/api/v1" + path))
                    .timeout(java.time.Duration.ofSeconds(90)).header("Accept", "application/json");
            if (payload != null) builder.header("Content-Type", "application/json");
            if (key != null) builder.header("Idempotency-Key", key.toString());
            if (sendCsrf && csrf != null) builder.header("X-CSRF-TOKEN", csrf);
            var response = client.send(builder.method(method, payload == null
                    ? java.net.http.HttpRequest.BodyPublishers.noBody()
                    : java.net.http.HttpRequest.BodyPublishers.ofString(payload)).build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            for (var cookie : cookies.getCookieStore().getCookies()) {
                if (cookie.getName().equals("readict-dev-session")) {
                    sessionsToRemove.add(new String(java.util.Base64.getDecoder().decode(cookie.getValue()), java.nio.charset.StandardCharsets.UTF_8));
                }
            }
            return response;
        }

        tools.jackson.databind.JsonNode get(String path) throws Exception {
            return ok(call("GET", "/review" + path, null, null, false));
        }

        tools.jackson.databind.JsonNode write(String method, String path, UUID key, Object body) throws Exception {
            return ok(call(method, "/review" + path, JSON.writeValueAsString(body), key, true));
        }

        void loadCsrf() throws Exception {
            csrf = ok(call("GET", "/auth/csrf", null, null, false)).path("token").asText();
        }
    }

    private Browser login(ReadictPrincipal user) throws Exception {
        jdbc.update("UPDATE app_user SET password_hash=? WHERE id=?", passwords.encode("abc12345"), bytes(user.userId()));
        var browser = new Browser();
        browser.loadCsrf();
        ok(browser.call("POST", "/auth/login", JSON.writeValueAsString(Map.of("identifierType", "email",
                "identifier", email(user.userId()), "password", "abc12345")), null, true));
        browser.loadCsrf();
        return browser;
    }

    private static tools.jackson.databind.JsonNode ok(java.net.http.HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(response.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        return json(response);
    }

    private static tools.jackson.databind.JsonNode json(java.net.http.HttpResponse<String> response) {
        return JSON.readTree(response.body());
    }

    private UUID start(Browser browser, String kind) throws Exception {
        var home = browser.get("/home");
        var result = browser.write("POST", "/groups/start", UUID.randomUUID(),
                Map.of("kind", kind, "expectedUserVersion", home.path("userVersion").asText()));
        return UUID.fromString(result.path("confirmation").path("groupId").asText());
    }

    private tools.jackson.databind.JsonNode next(Browser browser, UUID group) throws Exception {
        var before = browser.get("/groups/" + group);
        if ("PUBLISHED".equals(before.path("slot").path("state").asText())) {
            var current = before.path("exercise");
            wire("prompt-" + current.path("questionType").asText().toLowerCase(java.util.Locale.ROOT), current);
            return current;
        }
        var selected = browser.write("POST", "/groups/" + group + "/select", UUID.randomUUID(),
                Map.of("expectedGroupRevision", before.path("groupRevision").asText()));
        var published = browser.write("POST", "/groups/" + group + "/publish", UUID.randomUUID(),
                Map.of("slotRevision", selected.path("current").path("slot").path("slotRevision").asText()));
        var prompt = published.path("current").path("exercise");
        wire("prompt-" + prompt.path("questionType").asText().toLowerCase(java.util.Locale.ROOT), prompt);
        return prompt;
    }

    private tools.jackson.databind.JsonNode reveal(Browser browser, UUID group, tools.jackson.databind.JsonNode prompt,
                                                    boolean pass) throws Exception {
        var data = new java.util.HashMap<String, String>();
        data.put("slotRevision", prompt.path("slotRevision").asText());
        data.put("attemptRevision", prompt.path("attemptRevision").asText());
        if ("CHOICE".equals(prompt.path("questionType").asText())) {
            UUID exercise = UUID.fromString(prompt.path("exerciseId").asText());
            UUID answer = jdbc.queryForObject("SELECT correct_option_id FROM review_exercise WHERE id=?",
                    (rs, row) -> UuidBinaryTypeHandler.decode(rs.getBytes(1)), bytes(exercise));
            data.put("action", "SELECT_OPTION");
            data.put("optionId", answer.toString());
        } else data.put("action", pass ? "KNOW" : "DONT_KNOW");
        var result = browser.write("POST", exercisePath(prompt, "reveal"), UUID.randomUUID(), data);
        var feedback = browser.get("/groups/" + group).path("exercise");
        assertThat(feedback).isEqualTo(result.path("current").path("exercise"));
        assertThat(feedback.path("state").asText()).isEqualTo("REVEALED");
        assertThat(feedback.path("senses").size()).isPositive();
        wire("feedback-" + feedback.path("questionType").asText().toLowerCase(java.util.Locale.ROOT), feedback);
        return feedback;
    }

    private static String exercisePath(tools.jackson.databind.JsonNode row, String action) {
        return "/exercises/" + row.path("exerciseId").asText() + "/" + action;
    }

    private static Map<String, String> revisions(tools.jackson.databind.JsonNode row) {
        return Map.of("slotRevision", row.path("slotRevision").asText(),
                "attemptRevision", row.path("attemptRevision").asText(), "answerRevision", row.path("answerRevision").asText());
    }

    private void readyFinalTask(ReadictPrincipal user, UUID favorite) {
        views.updatePreferences(user, new ReviewCommand(UUID.randomUUID(), Operation.PUT_PREFERENCES, null,
                Map.of("expectedUserVersion", 0L, "autoAudio", true, "zoneId", "Asia/Shanghai")));
        reviews.insertTask(new ReviewRows.Task(UUID.randomUUID(), user.userId(), favorite, "INITIAL", 0, null,
                "N3", "OPEN", null, null, null, "UNCHECKED", "[]", null, null, null, null, null, 1, AT, AT));
    }

    private static void wire(String label, tools.jackson.databind.JsonNode node) throws Exception {
        String folder = System.getProperty("readict.rv06.wire");
        if (folder == null) return;
        var path = Path.of(folder);
        Files.createDirectories(path);
        Files.writeString(path.resolve(label + ".json"), JSON.writerWithDefaultPrettyPrinter().writeValueAsString(node));
    }

    static final class ReviewClock extends java.time.Clock {
        volatile Instant at = Instant.parse("2026-01-02T12:00:00Z");
        @Override public Instant instant() { return at; }
        @Override public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
        @Override public java.time.Clock withZone(java.time.ZoneId zone) {
            if (!getZone().equals(zone)) return java.time.Clock.fixed(instant(), zone);
            return this;
        }
    }

    private void verifyConnection() {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("readict_test");
        assertThat(jdbc.queryForObject("SELECT CURRENT_USER()", String.class)).isEqualTo("readict_test_app@127.0.0.1");
    }

    private long activate(UUID dataset) {
        long expected = ownedVersion < 0 ? originalVersion : ownedVersion;
        long version = ((Number) importer.activate(dataset.toString(), expected).get("activeVersion")).longValue();
        ownedDataset = dataset;
        ownedVersion = version;
        return version;
    }

    private UUID syntheticDataset() throws Exception {
        var bundle = new BundleValidator().validate(BundleFixtures.create(temp.resolve("fixture"), 3));
        synthetic = UUID.fromString(bundle.manifest().path("datasetId").asText());
        importer.importBundle(bundle, false);
        return synthetic;
    }

    private UUID select(ReadictPrincipal user) {
        var first = new ReviewCommand(UUID.randomUUID(), Operation.START, null,
                Map.of("expectedUserVersion", reviews.findUserState(user.userId()) == null
                        ? 0L : reviews.findUserState(user.userId()).version(), "kind", Kind.INITIAL));
        var start = (GroupStartService.Resolved) starts.start(user, first, null, materials.probe(input -> false));
        var group = ((Confirmed) start.result()).original().facts().groupId();
        assertThat(group).isNotNull();
        groups.select(user, new ReviewCommand(UUID.randomUUID(), Operation.SELECT, group,
                Map.of("expectedGroupRevision", groups.snapshot(user, group).group().revision())));
        return group;
    }

    private ReviewCommand publishCommand(ReadictPrincipal user, UUID group) {
        return new ReviewCommand(UUID.randomUUID(), Operation.PUBLISH, group,
                Map.of("slotRevision", groups.snapshot(user, group).slot().slotRevision()));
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

    private UUID favorite(ReadictPrincipal user, String lemma) {
        var dataset = lexicon.dataset(PACKAGE);
        var entry = lexicon.entries(dataset, lemma).getFirst();
        var sense = lexicon.senses(dataset, lemma).stream().filter(s -> s.entryId().equals(entry.id()) && s.order() == 0)
                .findFirst().orElseThrow();
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO user_favorite_word(id,user_id,lemma_key,lemma,first_surface,pos_snapshot,meaning_snapshot,
                  dictionary_provider,dictionary_version,dictionary_dataset_id,dataset_version,entry_key,sense_key,lemma_method,
                  normalization_version,created_at)
                VALUES (?,?,?,?,?,?,'fixture',?,?,?,?,?,?,'SOURCE_HEADWORD',?,?)
                """, bytes(id), bytes(user.userId()), lemma, entry.headword(), entry.headword(), sense.pos(), dataset.provider(),
                dataset.version(), bytes(dataset.id()), dataset.version(), entry.key(), sense.key(), dataset.normalization(), Timestamp.from(AT));
        reviews.insertProfile(new ReviewRows.Profile(id, user.userId(), "NEW", AT, null, null, null, 1));
        return id;
    }

    private void seedN2(ReadictPrincipal user, UUID favorite) {
        reviews.insertTask(new ReviewRows.Task(UUID.randomUUID(), user.userId(), favorite, "INITIAL", 0, null,
                "N2", "OPEN", null, null, null, "UNCHECKED", "[]", null, null, null, null, null, 1, AT, AT));
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(90, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private static long heap() { return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(); }
    private static String email(UUID user) { return "it_rv04_" + user + "@example.test"; }
    private static byte[] bytes(UUID value) { return UuidBinaryTypeHandler.encode(value); }
}
