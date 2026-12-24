package com.sentinel.streaming.model;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.IsoFields;

/**
 * The eight calendar features. They must match build_features() in
 * ml-service/scripts/prepare_dataset.py, or the model sees other values than in training.
 */
public record TimeFeatures(
        double hourSin,
        double hourCos,
        double dowSin,
        double dowCos,
        double weekOfYear,
        double isWeekend,
        double isHoliday,
        double dayOfMonth
) {
    public static TimeFeatures at(Instant instant) {
        LocalDateTime time = LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
        double hourAngle = 2 * Math.PI * time.getHour() / 24.0;
        // Monday is 0 in pandas but 1 in java.time.
        double dayAngle = 2 * Math.PI * time.getDayOfWeek().ordinal() / 7.0;
        boolean weekend = time.getDayOfWeek().compareTo(DayOfWeek.SATURDAY) >= 0;

        return new TimeFeatures(
                Math.sin(hourAngle),
                Math.cos(hourAngle),
                Math.sin(dayAngle),
                Math.cos(dayAngle),
                time.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR),
                weekend ? 1.0 : 0.0,
                0.0, // no holiday calendar, same as in training
                time.getDayOfMonth()
        );
    }
}
