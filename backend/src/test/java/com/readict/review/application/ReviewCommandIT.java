package com.readict.review.application;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import com.readict.identity.domain.ReadictPrincipal;
import com.readict.identity.infrastructure.persistence.IdentityRepository;
import com.readict.review.application.ReviewCommand.Operation;
import com.readict.review.application.ReviewCommandExecutor.Confirmed;
import com.readict.review.application.ReviewCommandExecutor.Deferred;
import com.readict.review.application.ReviewCommandExecutor.Found;
import com.readict.review.application.ReviewCommandExecutor.NotFoundYet;
import com.readict.review.application.ReviewCommandExecutor.Terminal;
import com.readict.review.application.ReviewCommandExecutor.Unknown;
import com.readict.review.application.ReviewConfirmation.Facts;
import com.readict.review.application.ReviewConfirmation.Outcome;
import com.readict.review.domain.learning.LearningTask.Kind;
import com.readict.review.infrastructure.persistence.ReviewRepository;
import com.readict.review.infrastructure.persistence.ReviewRows.Profile;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ContextConfiguration(initializers = TestDatabaseInitializer.class)
class ReviewCommandIT {
    private final Set<UUID> created = new HashSet<>();

    @Autowired ReviewCommandExecutor commands;
    @Autowired ReviewWriteCoordinator coordinator;
    @Autowired ReviewRepository reviews;
    @Autowired IdentityRepository identities;
    @Autowired TransactionTemplate transactions;
    @Autowired JdbcTemplate jdbc;
    @Autowired Clock clock;

    @BeforeEach
    void verifyTestDatabase() {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("readict_test");
        assertThat(jdbc.queryForObject("SELECT CURRENT_USER()", String.class)).isEqualTo("readict_test_app@127.0.0.1");
        assertThat(jdbc.queryForObject("SELECT @@session.transaction_isolation", String.class)).isEqualTo("READ-COMMITTED");
    }

    @AfterEach
    void removeOwnFixtures() {
        verifyTestDatabase();
        transactions.executeWithoutResult(status -> {
            for (UUID id : created) {
                byte[] key = bytes(id);
                assertThat(jdbc.queryForObject("SELECT email_key FROM app_user WHERE id = ?", String.class, key))
                        .isEqualTo(email(id));
                jdbc.update("DELETE FROM review_receipt WHERE user_id = ?", key);
                jdbc.update("DELETE FROM review_profile WHERE user_id = ?", key);
                jdbc.update("DELETE FROM review_user_state WHERE user_id = ?", key);
                jdbc.update("DELETE FROM app_user WHERE id = ? AND email_key = ?", key, email(id));
            }
        });
    }

    @Test
    void serializesFirstUseAndReplaysAnOriginalReceiptBeforeCheckingCurrentState() throws Exception {
        var user = user();
        var other = user();
        var command = start(UUID.randomUUID(), 0L);
        var group = UUID.randomUUID();
        var calls = new AtomicInteger();
        var entered = new CountDownLatch(1);
        var secondStarted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> commands.execute(user, command, scope -> {
                calls.incrementAndGet();
                assertThat(scope.userVersion()).isZero();
                entered.countDown();
                await(release);
                return terminal(group, true);
            }));
            try {
                await(entered);
                var second = pool.submit(() -> {
                    secondStarted.countDown();
                    return commands.execute(user, command, scope -> { throw new AssertionError("Replayed business work"); });
                });
                await(secondStarted);
                assertThatThrownBy(() -> second.get(200, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                release.countDown();
                var applied = (Confirmed) first.get(8, TimeUnit.SECONDS);
                var replayed = (Confirmed) second.get(8, TimeUnit.SECONDS);
                assertThat(replayed).isEqualTo(new Confirmed(applied.original(), true));
                assertThat(applied.original().userVersion()).isEqualTo(1);
                assertThat(applied.original().facts().groupId()).isEqualTo(group);
            } finally {
                release.countDown();
            }
        }
        assertThat(calls).hasValue(1);
        assertThat(reviews.findUserState(user.userId()).version()).isEqualTo(1);
        assertThatThrownBy(() -> commands.execute(user, start(command.requestId(), 1L),
                scope -> { throw new AssertionError("Conflicting business work"); }))
                .isInstanceOfSatisfying(ApiProblem.class, problem ->
                        assertThat(problem.code()).isEqualTo("IDEMPOTENCY_KEY_REUSED"));
        var differentOperation = new ReviewCommand(command.requestId(), Operation.PAUSE, group,
                Map.of("expectedGroupRevision", 1L));
        assertThatThrownBy(() -> commands.execute(user, differentOperation,
                scope -> { throw new AssertionError("Conflicting operation"); }))
                .isInstanceOfSatisfying(ApiProblem.class, problem ->
                        assertThat(problem.code()).isEqualTo("IDEMPOTENCY_KEY_REUSED"));
        assertThat(commands.lookup(other, command.requestId())).isInstanceOf(NotFoundYet.class);
        assertThat(reviews.findUserState(other.userId())).isNull();

        var own = (Confirmed) commands.execute(other, command, scope -> terminal(null, false));
        assertThat(own.replayed()).isFalse();
        assertThat(own.original().userVersion()).isZero();
        assertThat(own.original().facts().groupId()).isNull();
        assertThat(commands.lookup(user, command.requestId())).isInstanceOfSatisfying(Found.class,
                found -> assertThat(found.original().facts().groupId()).isEqualTo(group));
    }

    @Test
    void waitsForTheAccountLockAndRejectsTheOldAuthenticationVersion() throws Exception {
        var user = user();
        var command = start(UUID.randomUUID(), 0);
        var accountLocked = new CountDownLatch(1);
        var requesting = new CountDownLatch(1);
        var release = new CountDownLatch(1);

        try (var pool = Executors.newFixedThreadPool(2)) {
            var change = pool.submit(() -> transactions.executeWithoutResult(status -> {
                assertThat(identities.lockUser(user.userId())).isNotNull();
                accountLocked.countDown();
                await(release);
                assertThat(identities.changePassword(user.userId(), "changed", user.authVersion(), clock.instant()))
                        .isEqualTo(1);
            }));
            try {
                await(accountLocked);
                var stale = pool.submit(() -> {
                    requesting.countDown();
                    return commands.execute(user, command, scope -> { throw new AssertionError("Stale principal"); });
                });
                await(requesting);
                assertThatThrownBy(() -> stale.get(200, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                release.countDown();
                change.get(8, TimeUnit.SECONDS);
                assertThatThrownBy(() -> stale.get(8, TimeUnit.SECONDS)).cause()
                        .isInstanceOfSatisfying(ApiProblem.class, problem ->
                                assertThat(problem.code()).isEqualTo("SESSION_EXPIRED"));
            } finally {
                release.countDown();
            }
        }
        assertThat(reviews.findUserState(user.userId())).isNull();
        var updatedPrincipal = new ReadictPrincipal(user.userId(), 1, clock.instant());
        assertThat(commands.lookup(updatedPrincipal, command.requestId())).isInstanceOf(NotFoundYet.class);
        assertThat(commands.execute(updatedPrincipal, command, scope -> terminal(null, false)))
                .isInstanceOf(Confirmed.class);
    }

    @Test
    void rollsBackTheBusinessMutationVersionAndReceiptTogether() {
        var user = user();
        var favorite = UUID.randomUUID();
        var initial = start(UUID.randomUUID(), 0);
        assertThat(commands.execute(user, initial, scope -> terminal(null, false))).isInstanceOf(Confirmed.class);
        var command = start(UUID.randomUUID(), 0);

        assertThatThrownBy(() -> commands.execute(user, command, scope -> {
            insertProfile(user, favorite);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void beforeCommit(boolean readOnly) {
                    assertThat(reviews.findUserState(user.userId()).version()).isEqualTo(1);
                    assertThat(reviews.findReceipt(user.userId(), command.requestId())).isNotNull();
                    throw new IllegalStateException("Controlled failure before commit");
                }
            });
            return terminal(null, true);
        })).isInstanceOf(IllegalStateException.class).hasMessage("Controlled failure before commit");
        assertThat(reviews.findProfile(user.userId(), favorite)).isNull();
        assertThat(reviews.findUserState(user.userId()).version()).isZero();
        assertThat(commands.lookup(user, command.requestId())).isInstanceOf(NotFoundYet.class);

        var deferred = start(UUID.randomUUID(), 0);
        assertThat(commands.execute(user, deferred, scope -> {
            insertProfile(user, favorite);
            return new Deferred();
        })).isInstanceOf(Deferred.class);
        assertThat(reviews.findProfile(user.userId(), favorite)).isNull();
        assertThat(commands.lookup(user, deferred.requestId())).isInstanceOf(NotFoundYet.class);

        var retried = (Confirmed) commands.execute(user, command, scope -> {
            insertProfile(user, favorite);
            return terminal(null, true);
        });
        assertThat(retried.original().userVersion()).isEqualTo(1);
        assertThat(reviews.findProfile(user.userId(), favorite)).isNotNull();
    }

    @Test
    void recoversTheOriginalAfterACommittedTransactionLosesItsConfirmation() {
        var user = user();
        var command = start(UUID.randomUUID(), 0);
        var calls = new AtomicInteger();
        PlatformTransactionManager actual = transactions.getTransactionManager();
        var losesAcknowledgement = new PlatformTransactionManager() {
            @Override public TransactionStatus getTransaction(TransactionDefinition def) {
                return actual.getTransaction(def);
            }
            @Override public void commit(TransactionStatus status) {
                actual.commit(status);
                throw new TransactionSystemException("Controlled loss after actual database commit");
            }
            @Override public void rollback(TransactionStatus status) {
                actual.rollback(status);
            }
        };
        var uncertain = new ReviewCommandExecutor(coordinator, reviews, new TransactionTemplate(losesAcknowledgement));
        var recovered = (Confirmed) uncertain.execute(user, command, scope -> {
            calls.incrementAndGet();
            return terminal(null, true);
        });
        assertThat(recovered.replayed()).isTrue();
        assertThat(recovered.original().userVersion()).isEqualTo(1);
        assertThat(calls).hasValue(1);
        assertThat(commands.lookup(user, command.requestId())).isEqualTo(new Found(recovered.original()));

        jdbc.update("UPDATE review_receipt SET confirmation_json = '{}' WHERE user_id = ? AND request_id = ?",
                bytes(user.userId()), bytes(command.requestId()));
        assertThat(commands.lookup(user, command.requestId())).isEqualTo(new Unknown(command.requestId()));
        assertThat(commands.execute(user, command, scope -> { throw new AssertionError("Corrupt history"); }))
                .isEqualTo(new Unknown(command.requestId()));
    }

    private ReadictPrincipal user() {
        UUID id = UUID.randomUUID();
        String email = email(id);
        Timestamp time = Timestamp.from(clock.instant());
        jdbc.update("""
                INSERT INTO app_user (id, email, email_key, password_hash, created_at, updated_at)
                VALUES (?, ?, ?, 'fixture', ?, ?)
                """, bytes(id), email, email, time, time);
        created.add(id);
        return new ReadictPrincipal(id, 0, clock.instant());
    }

    private void insertProfile(ReadictPrincipal user, UUID favorite) {
        reviews.insertProfile(new Profile(favorite, user.userId(), "NEW", clock.instant(), null, null, null, 1));
    }

    private static ReviewCommand start(UUID request, long version) {
        return new ReviewCommand(request, Operation.START, null, Map.of("kind", Kind.DUE, "expectedUserVersion", version));
    }

    private static Terminal terminal(UUID group, boolean changed) {
        return new Terminal(new Facts(group == null && !changed ? Outcome.NO_DUE_WORK : Outcome.APPLIED,
                group, null, null, null), changed);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(8, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private static byte[] bytes(UUID id) {
        return UuidBinaryTypeHandler.encode(id);
    }

    private static String email(UUID id) {
        return "it_rv02_" + id + "@example.test";
    }
}
