package com.readict.review.application;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;

public final class ReviewTime {
    private static final LocalTime BOUNDARY = LocalTime.of(4, 0);

    private ReviewTime() {}

    static ZoneId zone(String value) {
        return value != null && value.length() <= 64 && ZoneId.getAvailableZoneIds().contains(value)
                ? ZoneId.of(value) : null;
    }

    public static LocalDate learningDate(Instant at, ZoneId zone) {
        LocalDate day = at.atZone(zone).toLocalDate();
        while (at.isBefore(day.atTime(BOUNDARY).atZone(zone).toInstant())) day = day.minusDays(1);
        return day;
    }
}
