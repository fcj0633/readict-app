package com.readict.review.application;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import com.readict.identity.domain.ReadictPrincipal;
import com.readict.identity.infrastructure.persistence.IdentityRepository;
import com.readict.identity.infrastructure.persistence.mapper.UserMapper.AuthState;
import com.readict.review.application.ReviewCommand.Operation;
import com.readict.review.application.ReviewCommandExecutor.Confirmed;
import com.readict.review.application.ReviewCommandExecutor.Terminal;
import com.readict.review.application.ReviewCommandExecutor.Unknown;
import com.readict.review.application.ReviewConfirmation.Facts;
import com.readict.review.application.ReviewConfirmation.Outcome;
import com.readict.review.domain.learning.LearningTask.Kind;
import com.readict.review.infrastructure.persistence.ReviewRepository;
import com.readict.review.infrastructure.persistence.ReviewRows.UserState;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ReviewCommandExecutorTest {
    private final Instant now = Instant.parse("2026-12-12T12:00:00.123Z");
    private final ReadictPrincipal principal = new ReadictPrincipal(UUID.randomUUID(), 2, now);
    private final ReviewRepository reviews = mock(ReviewRepository.class);
    private final IdentityRepository identities = mock(IdentityRepository.class);
    private final ReviewCommand command = new ReviewCommand(UUID.randomUUID(), Operation.START, null,
            Map.of("kind", Kind.DUE, "expectedUserVersion", 0L));

    @Test
    void unknownCommitWithNoObservedReceiptDoesNotRepeatTheCallback() {
        var transaction = new TestTransaction(true);
        var executor = executor(transaction);
        var calls = new AtomicInteger();
        var result = executor.execute(principal, command, scope -> {
            calls.incrementAndGet();
            return terminal();
        });
        assertThat(result).isEqualTo(new Unknown(command.requestId()));
        assertThat(calls).hasValue(1);
        assertThat(transaction.rollbacks).isZero();
        verify(reviews, times(2)).findReceipt(principal.userId(), command.requestId());

        when(reviews.findReceipt(principal.userId(), command.requestId()))
                .thenThrow(new DataAccessResourceFailureException("Controlled lookup failure"));
        assertThat(executor.lookup(principal, command.requestId())).isEqualTo(new Unknown(command.requestId()));
    }

    @Test
    void retriesKnownMySqlLockRollbackWithinTheBound() {
        var transaction = new TestTransaction(false);
        var executor = executor(transaction);
        var calls = new AtomicInteger();
        var result = executor.execute(principal, command, scope -> {
            if (calls.incrementAndGet() < 3) {
                throw new CannotAcquireLockException("Controlled deadlock", new SQLException("deadlock", "40001", 1213));
            }
            return terminal();
        });
        assertThat(result).isInstanceOf(Confirmed.class);
        assertThat(calls).hasValue(3);
        assertThat(transaction.rollbacks).isEqualTo(2);
        verify(reviews).insertReceipt(any());
    }

    private ReviewCommandExecutor executor(TestTransaction transaction) {
        when(identities.lockAuthStateForShare(principal.userId())).thenReturn(new AuthState("ACTIVE", 2));
        when(reviews.initializeAndLockUserState(principal.userId(), now))
                .thenReturn(new UserState(principal.userId(), null, true, 0, now, now));
        return new ReviewCommandExecutor(new ReviewWriteCoordinator(identities, reviews, Clock.fixed(now, ZoneOffset.UTC)),
                reviews, new TransactionTemplate(transaction));
    }

    private static Terminal terminal() {
        return new Terminal(new Facts(Outcome.NO_DUE_WORK, null, null, null, null), false);
    }

    private static final class TestTransaction extends AbstractPlatformTransactionManager {
        private final boolean unknownCommit;
        private int rollbacks;

        private TestTransaction(boolean unknownCommit) {
            this.unknownCommit = unknownCommit;
        }

        @Override protected Object doGetTransaction() {
            return new Object();
        }

        @Override protected void doBegin(Object transaction, TransactionDefinition definition) {}

        @Override protected void doCommit(DefaultTransactionStatus status) {
            if (unknownCommit) {
                throw new TransactionSystemException("Controlled unknown commit", new SQLException("connection lost", "08S01"));
            }
        }

        @Override protected void doRollback(DefaultTransactionStatus status) {
            rollbacks++;
        }
    }
}
