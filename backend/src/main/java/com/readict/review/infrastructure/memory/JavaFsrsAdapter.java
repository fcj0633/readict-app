package com.readict.review.infrastructure.memory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;

import com.readict.review.domain.learning.LearningTask.Rating;
import com.readict.review.domain.memory.MemoryModel;
import com.readict.review.domain.memory.MemoryPlan;
import io.github.openspacedrepetition.Card;
import io.github.openspacedrepetition.Scheduler;
import io.github.openspacedrepetition.State;
import org.springframework.stereotype.Component;

@Component
public final class JavaFsrsAdapter implements MemoryModel {
    private static final String VERSION = "fsrs6-java-1.0.0-rv1";
    private static final int CARD_ID = 1;
    private static final int MAX_INTERVAL = 365;
    private static final double RETENTION = .90;
    private static final double[] PARAMETERS = {
        .2172, 1.1771, 3.2602, 16.1507, 7.0114, .57, 2.0966, .0069, 1.5261, .112, 1.0178,
        1.849, .1133, .3127, 2.2934, .2191, 3.0004, .7536, .3332, .1437, .2
    };
    private static final String CONFIG_DIGEST = digest();

    public JavaFsrsAdapter() {
        if (PARAMETERS.length != 21 || !Arrays.stream(PARAMETERS).allMatch(Double::isFinite)) {
            throw new IllegalStateException("Invalid FSRS configuration");
        }
        scheduler();
    }

    @Override public String version() { return VERSION; }
    @Override public String configDigest() { return CONFIG_DIGEST; }
    @Override public int maximumInterval() { return MAX_INTERVAL; }

    @Override
    public MemoryPlan.State review(MemoryPlan.State previous, Rating rating, Instant observedAt) {
        MemoryPlan.requireMillis(observedAt);
        if (rating == null || previous == null && rating != Rating.GOOD || previous != null
                && (observedAt.isBefore(previous.lastReviewAt()) || !previous.hasNativeInterval(MAX_INTERVAL))) {
            throw new IllegalArgumentException("Invalid FSRS observation");
        }
        var card = previous == null ? Card.builder().cardId(CARD_ID).state(State.LEARNING).due(observedAt).build()
                : Card.builder().cardId(previous.cardId()).state(State.REVIEW).step(previous.step())
                    .stability(previous.stability()).difficulty(previous.difficulty())
                    .due(previous.rawDue()).lastReview(previous.lastReviewAt()).build();
        var input = rating == Rating.GOOD ? io.github.openspacedrepetition.Rating.GOOD
                : io.github.openspacedrepetition.Rating.AGAIN;
        var result = scheduler().reviewCard(card, input, observedAt);
        var next = result.card();
        var snapshot = new MemoryPlan.State(next.getStability(), next.getDifficulty(), next.getState().name(),
                next.getStep(), next.getCardId(), next.getLastReview(), next.getDue());
        if (!observedAt.equals(snapshot.lastReviewAt()) || !observedAt.equals(result.reviewLog().reviewDatetime())
                || input != result.reviewLog().rating() || !snapshot.hasNativeInterval(MAX_INTERVAL)) {
            throw new IllegalStateException("FSRS produced an unexpected state");
        }
        return snapshot;
    }

    private static Scheduler scheduler() {
        return Scheduler.builder().parameters(PARAMETERS.clone()).desiredRetention(RETENTION)
                .learningSteps(new Duration[0]).relearningSteps(new Duration[0])
                .maximumInterval(MAX_INTERVAL).enableFuzzing(false).build();
    }

    private static String digest() {
        String canonical = "{\"model\":\"FSRS-6\",\"library\":\"io.github.open-spaced-repetition:fsrs:1.0.0\","
                + "\"parameters\":" + Arrays.toString(PARAMETERS).replace(" ", "")
                + ",\"desiredRetention\":" + RETENTION + ",\"maximumInterval\":" + MAX_INTERVAL
                + ",\"learningSteps\":[],\"relearningSteps\":[],\"enableFuzzing\":false,\"cardId\":" + CARD_ID + "}";
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }
}
