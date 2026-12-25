package com.readict.review.application;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;

public final class ReviewTime {
    public static final ZoneId STUDY_ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalTime BOUNDARY = LocalTime.of(4, 0);

    private ReviewTime() {}

    static LocalDate learningDate(Instant at) {
        return learningDate(at, STUDY_ZONE);
    }

    static Instant startsOn(LocalDate day) {
        return day.atTime(BOUNDARY).atZone(STUDY_ZONE).toInstant();
    }

    public static LocalDate learningDate(Instant at, ZoneId zone) {
        LocalDate day = at.atZone(zone).toLocalDate();
        while (at.isBefore(day.atTime(BOUNDARY).atZone(zone).toInstant())) day = day.minusDays(1);
        return day;
    }
}
