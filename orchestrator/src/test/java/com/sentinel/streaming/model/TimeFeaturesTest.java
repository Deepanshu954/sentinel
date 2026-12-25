package com.sentinel.streaming.model;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The expected values follow build_features() in ml-service/scripts/prepare_dataset.py. */
class TimeFeaturesTest {

    @Test
    void mondayIsDayZeroAsInTraining() {
        TimeFeatures monday = TimeFeatures.at(Instant.parse("2026-01-05T06:30:00Z"));

        assertEquals(0.0, monday.dowSin(), 1e-9);
        assertEquals(1.0, monday.dowCos(), 1e-9);
        assertEquals(1.0, monday.hourSin(), 1e-9);
        assertEquals(0.0, monday.hourCos(), 1e-9);
        assertEquals(0.0, monday.isWeekend());
        assertEquals(2.0, monday.weekOfYear());
        assertEquals(5.0, monday.dayOfMonth());
    }

    @Test
    void theWeekendStartsOnSaturday() {
        assertEquals(0.0, TimeFeatures.at(Instant.parse("2026-01-09T23:59:59Z")).isWeekend());
        assertEquals(1.0, TimeFeatures.at(Instant.parse("2026-01-10T00:00:00Z")).isWeekend());
        assertEquals(1.0, TimeFeatures.at(Instant.parse("2026-01-11T12:00:00Z")).isWeekend());
    }
}
