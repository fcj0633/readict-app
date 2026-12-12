package com.readict.review.application;

import java.security.MessageDigest;
import java.sql.SQLException;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;

import com.readict.identity.domain.ReadictPrincipal;
import com.readict.review.application.ReviewWriteCoordinator.LockedUser;
import com.readict.review.infrastructure.persistence.ReviewRepository;
import com.readict.review.infrastructure.persistence.ReviewRows.Receipt;
import com.readict.shared.web.ApiProblem;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class ReviewCommandExecutor {
    private static final int MAX_RETRIES = 2;
    private final ReviewWriteCoordinator coordinator;
    private final ReviewRepository reviews;
    private final TransactionTemplate transaction;

    public ReviewCommandExecutor(ReviewWriteCoordinator coordinator, ReviewRepository reviews,
                                 TransactionTemplate transaction) {
        this.coordinator = coordinator;
        this.reviews = reviews;
        this.transaction = transaction;
    }

    public record Scope(UUID userId, long userVersion) {}

    public sealed interface WorkResult permits Terminal, Deferred {}
    public record Terminal(ReviewConfirmation.Facts facts, boolean stateChanged) implements WorkResult {
        public Terminal {
            Objects.requireNonNull(facts);
        }
    }

    /** Such work has no durable outcome. Record any independent prerequisite in its own coordinated transaction. */
    public record Deferred() implements WorkResult, ExecutionResult {}

    public sealed interface ExecutionResult permits Confirmed, Deferred, Unknown {}
    public record Confirmed(ReviewConfirmation original, boolean replayed) implements ExecutionResult {}
    public sealed interface LookupResult permits Found, NotFoundYet, Unknown {}
    public record Found(ReviewConfirmation original) implements LookupResult {}
    public record NotFoundYet() implements LookupResult {}
    public record Unknown(UUID requestId) implements ExecutionResult, LookupResult {}

    /** Owns the transaction exposing a durable confirmation only after the transaction has completed. */
    public ExecutionResult execute(ReadictPrincipal principal, ReviewCommand command, Function<Scope, WorkResult> work) {
        requireTopLevel();
        byte[] fingerprint = command.fingerprint();
        for (int retry = 0; ; retry++) {
            var attempt = new Attempt();
            try {
                return Objects.requireNonNull(transaction.execute(status -> {
                    TransactionSynchronizationManager.registerSynchronization(attempt);
                    attempt.started = true;
                    return coordinator.withUserLock(principal, user -> {
                        attempt.coordinated = true;
                        var result = apply(user, command, fingerprint, work);
                        if (result instanceof Deferred) {
                            status.setRollbackOnly();
                        }
                        return result;
                    });
                }));
            } catch (RuntimeException failure) {
                if (!attempt.started) {
                    throw failure;
                }
                if (attempt.completion != TransactionSynchronization.STATUS_ROLLED_BACK) {
                    if (!attempt.coordinated) {
                        throw failure;
                    }
                    return resolve(principal.userId(), command, fingerprint, failure, false);
                }
                if (retry < MAX_RETRIES && isMySqlLockFailure(failure) && backOff()) {
                    continue;
                }
                if (failure instanceof DuplicateKeyException || failure instanceof ApiProblem problem
                        && "REVIEW_STATE_STALE".equals(problem.code())) {
                    return resolve(principal.userId(), command, fingerprint, failure, true);
                }
                if (failure instanceof ReviewConfirmation.InvalidReceiptException) {
                    return new Unknown(command.requestId());
                }
                throw failure;
            }
        }
    }

    /** For an already authenticated caller. The absence of a receipt is only a point-in-time observation. */
    public LookupResult lookup(ReadictPrincipal principal, UUID requestId) {
        requireTopLevel();
        Objects.requireNonNull(requestId);
        try {
            var row = reviews.findReceipt(principal.userId(), requestId);
            return row == null ? new NotFoundYet() : new Found(ReviewConfirmation.fromReceipt(row));
        } catch (DataAccessException | TransactionException | ReviewConfirmation.InvalidReceiptException failure) {
            return new Unknown(requestId);
        }
    }

    private ExecutionResult apply(LockedUser user, ReviewCommand command, byte[] fingerprint,
                                  Function<Scope, WorkResult> work) {
        var row = reviews.findReceipt(user.userId(), command.requestId());
        if (row != null) {
            return replay(row, command, fingerprint);
        }
        WorkResult outcome = Objects.requireNonNull(work.apply(new Scope(user.userId(), user.startingVersion())));
        if (outcome instanceof Deferred deferred) {
            return deferred;
        }
        var terminal = (Terminal) outcome;
        long version = terminal.stateChanged() ? user.advanceVersion() : user.startingVersion();
        var confirmation = new ReviewConfirmation(command.requestId(), command.operation(), coordinator.now(),
                version, terminal.facts());
        reviews.insertReceipt(confirmation.receipt(user.userId(), fingerprint));
        return new Confirmed(confirmation, false);
    }

    private ExecutionResult resolve(UUID userId, ReviewCommand command, byte[] fingerprint,
                                    RuntimeException original, boolean rolledBack) {
        Receipt row;
        try {
            row = reviews.findReceipt(userId, command.requestId());
            if (row != null) {
                return replay(row, command, fingerprint);
            }
        } catch (DataAccessException | TransactionException | ReviewConfirmation.InvalidReceiptException unreadable) {
            return new Unknown(command.requestId());
        }
        if (rolledBack) {
            throw original;
        }
        return new Unknown(command.requestId());
    }

    private static Confirmed replay(Receipt row, ReviewCommand command, byte[] fingerprint) {
        if (!command.operation().name().equals(row.operation())
                || !MessageDigest.isEqual(row.requestHash(), fingerprint)) {
            throw new ApiProblem(409, "IDEMPOTENCY_KEY_REUSED", "请求编号已用于其他复习操作");
        }
        return new Confirmed(ReviewConfirmation.fromReceipt(row), true);
    }

    private static void requireTopLevel() {
        if (TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("Review command and receipt lookup require their own transaction boundary");
        }
    }

    private static boolean isMySqlLockFailure(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && (sql.getErrorCode() == 1205 || sql.getErrorCode() == 1213)) {
                return true;
            }
        }
        return false;
    }

    private static boolean backOff() {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextInt(10, 40));
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static final class Attempt implements TransactionSynchronization {
        private boolean started;
        private boolean coordinated;
        private int completion = STATUS_UNKNOWN;

        @Override public void afterCompletion(int status) {
            completion = status;
        }
    }
}
