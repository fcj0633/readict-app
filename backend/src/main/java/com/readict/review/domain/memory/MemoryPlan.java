package com.readict.review.domain.memory;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import static java.time.temporal.ChronoUnit.MILLIS;

/** A current plan whose event provenance has been verified. */
public record MemoryPlan(UUID userId, UUID favoriteId, UUID eventId, long revision, Snapshot snapshot) {
    public MemoryPlan {
        Objects.requireNonNull(userId);
        Objects.requireNonNull(favoriteId);
        Objects.requireNonNull(eventId);
        Objects.requireNonNull(snapshot);
        if (revision < 1) throw new IllegalArgumentException("Invalid plan revision");
    }

    public record State(double stability, double difficulty, String cardState, Integer step, int cardId,
                        Instant lastReviewAt, Instant rawDue) {
        public State {
            requireMillis(lastReviewAt);
            requireMillis(rawDue);
            if (!Double.isFinite(stability) || stability < .001 || !Double.isFinite(difficulty)
                    || difficulty < 1 || difficulty > 10 || !"REVIEW".equals(cardState) || step != null
                    || cardId != 1 || !rawDue.isAfter(lastReviewAt)) {
                throw new IllegalArgumentException("Invalid memory state");
            }
        }

        public boolean hasNativeInterval(int limit) {
            Duration interval = Duration.between(lastReviewAt, rawDue);
            return interval.getNano() == 0 && interval.getSeconds() % 86400 == 0
                    && interval.toDays() >= 1 && interval.toDays() <= limit;
        }
    }

    public record Snapshot(long generation, Long consumedGeneration, String modelVersion, String duePolicyVersion,
                           String configDigest, State state, Instant actualDue, UUID previousCompletionEventId) {
        public Snapshot {
            Objects.requireNonNull(state);
            requireMillis(actualDue);
            if (generation < 1 || !actualDue.isAfter(state.lastReviewAt()) || modelVersion == null
                    || modelVersion.isBlank() || duePolicyVersion == null || duePolicyVersion.isBlank()
                    || configDigest == null || !configDigest.matches("[0-9a-f]{64}")
                    || (generation == 1 ? consumedGeneration != null || previousCompletionEventId != null
                    : !Objects.equals(consumedGeneration, generation - 1) || previousCompletionEventId == null)) {
                throw new IllegalArgumentException("Invalid completion snapshot");
            }
        }
    }

    public boolean isDueAt(Instant now) {
        return !Objects.requireNonNull(now).isBefore(snapshot.actualDue());
    }

    public static void requireMillis(Instant time) {
        if (time == null || !time.equals(time.truncatedTo(MILLIS))) {
            throw new IllegalArgumentException("Expected a UTC instant with millisecond precision");
        }
    }
}
