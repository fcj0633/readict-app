package com.readict.review.application;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import com.readict.identity.domain.ReadictPrincipal;
import com.readict.lexical.infrastructure.persistence.mapper.DictionaryMapper;
import com.readict.review.infrastructure.persistence.ReviewRepository;
import com.readict.review.infrastructure.persistence.ReviewRows;
import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@DependsOn("flywayInitializer")
public class FavoriteReviewLifecycle {
    private final boolean enabled;
    private final ReviewWriteCoordinator coordinator;
    private final ReviewRepository reviews;
    private final GroupTransactions groups;
    private final DictionaryMapper dictionary;

    public FavoriteReviewLifecycle(JdbcTemplate jdbc, ReviewWriteCoordinator coordinator, ReviewRepository reviews,
                                   GroupTransactions groups, DictionaryMapper dictionary) {
        var applied = jdbc.query("SELECT version, success FROM flyway_schema_history WHERE version IS NOT NULL",
                (rs, row) -> Map.entry(rs.getString(1), rs.getBoolean(2)));
        int tables = jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.tables
                WHERE table_schema = DATABASE() AND table_type = 'BASE TABLE'
                  AND table_name IN ('review_user_state', 'review_profile', 'review_task', 'review_plan',
                    'review_group', 'review_group_member', 'review_exercise', 'review_event', 'review_receipt')
                """, Integer.class);
        enabled = enabled(applied.stream().collect(java.util.stream.Collectors.toMap(
                Map.Entry::getKey, Map.Entry::getValue)), tables);
        this.coordinator = coordinator;
        this.reviews = reviews;
        this.groups = groups;
        this.dictionary = dictionary;
    }

    static boolean enabled(Map<String, Boolean> versions, int tables) {
        if (versions.containsValue(false) || !Boolean.TRUE.equals(versions.get("12"))
                || versions.containsKey("13") != versions.containsKey("14")
                || !versions.containsKey("13") && !versions.keySet().stream().allMatch(
                        version -> version.matches("[1-9]|1[012]"))) {
            throw new IllegalStateException("Cannot establish favorite review migration state");
        }
        boolean enabled = versions.containsKey("14");
        if (tables != (enabled ? 9 : 0)) throw new IllegalStateException("Incomplete review schema");
        return enabled;
    }

    public boolean reviewSchemaReady() {
        return enabled;
    }

    /** The favorite service owns the existing transaction and calls this before locking a book or favorite. */
    public <T> T withWrite(ReadictPrincipal principal, Function<Write, T> action) {
        return enabled ? coordinator.withUserLock(principal, user -> action.apply(new Write(user)))
                : action.apply(new Write(null));
    }

    public final class Write {
        private final ReviewWriteCoordinator.LockedUser user;

        private Write(ReviewWriteCoordinator.LockedUser user) {
            this.user = user;
        }

        public void saved(UUID favoriteId, Instant createdAt, boolean created) {
            if (user == null) return;
            if (created) {
                reviews.insertProfile(new ReviewRows.Profile(favoriteId, user.userId(), "NEW", createdAt,
                        null, null, null, 1));
                user.advanceVersion();
            } else {
                requireProfile(favoriteId, createdAt);
            }
        }

        public void removing(UUID favoriteId, Instant createdAt) {
            if (user == null) return;
            requireProfile(favoriteId, createdAt);
            Instant now = coordinator.now();
            groups.removeFavorite(user.userId(), favoriteId, dictionary.lockActiveVersionForShare(), now);
            if (reviews.hasLiveExercise(user.userId(), favoriteId)) throw GroupTransactions.reconcile();
            reviews.cancelOpenTask(user.userId(), favoriteId, now);
            reviews.deletePlan(user.userId(), favoriteId);
            reviews.revokeProfile(user.userId(), favoriteId, now);
            user.advanceVersion();
        }

        private void requireProfile(UUID favoriteId, Instant createdAt) {
            var profile = reviews.findProfile(user.userId(), favoriteId);
            if (!GroupEligibility.validProfile(profile, createdAt)) throw GroupTransactions.reconcile();
            var task = reviews.findOpenTask(user.userId(), favoriteId);
            boolean initial = "NEW".equals(profile.lifecycle());
            if (task != null && initial != "INITIAL".equals(task.kind())
                    || initial && (reviews.findPlan(user.userId(), favoriteId) != null
                    || task == null && reviews.findTaskByObligation(user.userId(), favoriteId, 0) != null)) {
                throw GroupTransactions.reconcile();
            }
        }
    }
}
