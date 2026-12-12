package com.readict.review.domain.memory;

import java.time.Duration;
import java.time.Instant;

import com.readict.review.domain.learning.LearningTask.Kind;
import com.readict.review.domain.learning.LearningTask.Rating;

public final class ReviewDuePolicy {
    public static final String VERSION = "rv-due-v1";
    private static final Duration DAY = Duration.ofHours(24);

    private ReviewDuePolicy() {}

    public static Instant actualDue(Kind kind, Rating rating, Instant rawDue, Instant completedAt) {
        if (kind == Kind.DUE && rating == Rating.GOOD) return rawDue;
        Instant dayAfter = completedAt.plus(DAY);
        if (kind == Kind.INITIAL) return rawDue.isAfter(dayAfter) ? dayAfter : rawDue;
        return rawDue.isBefore(dayAfter) ? dayAfter : rawDue;
    }
}
