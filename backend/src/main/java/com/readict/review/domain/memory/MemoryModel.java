package com.readict.review.domain.memory;

import java.time.Instant;

import com.readict.review.domain.learning.LearningTask.Rating;

public interface MemoryModel {
    String version();
    String configDigest();
    int maximumInterval();
    MemoryPlan.State review(MemoryPlan.State previous, Rating rating, Instant observedAt);
}
