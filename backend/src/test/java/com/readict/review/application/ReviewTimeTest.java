package com.readict.review.application;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ReviewTimeTest {
    @Test void beijingLearningDayChangesAtFourInTheMorning() {
        var day = LocalDate.of(2026, 12, 25);
        var boundary = Instant.parse("2026-12-24T20:00:00Z");
        assertThat(ReviewTime.startsOn(day)).isEqualTo(boundary);
        assertThat(ReviewTime.learningDate(boundary.minusMillis(1))).isEqualTo(day.minusDays(1));
        assertThat(ReviewTime.learningDate(boundary)).isEqualTo(day);
    }

    @Test void usesTheInstantOfTheEarlyOffsetAndMovesAClockGapForward() {
        var baku = ZoneId.of("Asia/Baku");
        assertThat(ReviewTime.learningDate(Instant.parse("2015-03-28T23:59:59.999Z"), baku))
                .isEqualTo(LocalDate.of(2015, 3, 28));
        assertThat(ReviewTime.learningDate(Instant.parse("2015-03-29T00:00:00Z"), baku))
                .isEqualTo(LocalDate.of(2015, 3, 29));
        assertThat(ReviewTime.learningDate(Instant.parse("2015-10-24T22:59:59.999Z"), baku))
                .isEqualTo(LocalDate.of(2015, 10, 24));
        assertThat(ReviewTime.learningDate(Instant.parse("2015-10-24T23:00:00Z"), baku))
                .isEqualTo(LocalDate.of(2015, 10, 25));
        assertThat(ReviewTime.learningDate(Instant.parse("2015-10-25T00:00:00Z"), baku))
                .isEqualTo(LocalDate.of(2015, 10, 25));
    }
}
