package com.readict.review.application;

import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FavoriteReviewLifecycleTest {
    @Test
    void selectsTheLegacyOrCoordinatedPathOnlyWithADefiniteMigrationState() {
        assertThat(FavoriteReviewLifecycle.enabled(Map.of("12", true), 0)).isFalse();
        assertThatThrownBy(() -> FavoriteReviewLifecycle.enabled(Map.of("12", true), 1))
                .isInstanceOf(IllegalStateException.class);
        assertThat(FavoriteReviewLifecycle.enabled(Map.of("12", true, "13", true, "14", true), 9)).isTrue();
        assertThatThrownBy(() -> FavoriteReviewLifecycle.enabled(Map.of("12", true, "13", true), 9))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> FavoriteReviewLifecycle.enabled(Map.of("12", true, "13", true, "14", false), 9))
                .isInstanceOf(IllegalStateException.class);
    }
}
