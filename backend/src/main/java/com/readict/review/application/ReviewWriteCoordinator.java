package com.readict.review.application;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

import com.readict.identity.domain.ReadictPrincipal;
import com.readict.identity.infrastructure.persistence.IdentityRepository;
import com.readict.review.infrastructure.persistence.ReviewRepository;
import com.readict.shared.web.ApiProblem;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
public class ReviewWriteCoordinator {
    private final IdentityRepository identities;
    private final ReviewRepository reviews;
    private final Clock clock;

    public ReviewWriteCoordinator(IdentityRepository identities, ReviewRepository reviews, Clock clock) {
        this.identities = identities;
        this.reviews = reviews;
        this.clock = clock;
    }

    /** Joins the caller's write transaction. Call before taking any book, dictionary or review resource lock. */
    public <T> T withUserLock(ReadictPrincipal principal, Function<LockedUser, T> work) {
        requireWriteTransaction();
        UUID userId = Objects.requireNonNull(principal).userId();
        var auth = identities.lockAuthStateForShare(userId);
        if (auth == null || !"ACTIVE".equals(auth.status()) || auth.authVersion() != principal.authVersion()) {
            throw new ApiProblem(401, "SESSION_EXPIRED", "会话已过期，请重新登录");
        }
        var state = reviews.initializeAndLockUserState(userId, now());
        if (state == null) {
            throw new IllegalStateException("Missing review coordination row under lock");
        }
        var locked = new LockedUser(userId, state.version());
        try {
            return work.apply(locked);
        } finally {
            locked.active = false;
        }
    }

    Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }

    private static void requireWriteTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new IllegalStateException("Review coordination requires an active write transaction");
        }
    }

    public final class LockedUser {
        private final UUID userId;
        private final long startingVersion;
        private final Thread owner = Thread.currentThread();
        private boolean active = true;
        private boolean advanced;

        private LockedUser(UUID userId, long startingVersion) {
            this.userId = userId;
            this.startingVersion = startingVersion;
        }

        public UUID userId() {
            return userId;
        }

        public long startingVersion() {
            return startingVersion;
        }

        /** For a confirmed change to authoritative review state in the enclosing transaction. */
        public long advanceVersion() {
            requireWriteTransaction();
            if (!active || advanced || owner != Thread.currentThread()) {
                throw new IllegalStateException("Review version can only advance once within the locked callback");
            }
            long next = Math.addExact(startingVersion, 1);
            if (!reviews.advanceUserVersion(userId, startingVersion, next, now())) {
                throw new ApiProblem(409, "REVIEW_STATE_STALE", "复习状态已变化，请刷新后重试");
            }
            advanced = true;
            return next;
        }
    }
}
