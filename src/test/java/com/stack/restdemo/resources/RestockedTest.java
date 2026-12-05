package com.stack.restdemo.resources;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins subject/body composition for {@link Restocked#buildMessage}, the
 * upward-crossing counterpart to {@link LowStock}. SMTP transport is
 * fire-and-forget and exercised end-to-end by a real receive-across-threshold.
 */
class RestockedTest {

    private static final Instant WHEN =
            Instant.parse("2026-12-05T04:00:00Z");

    @Test
    void subjectCarriesItemAndCounts() {
        Restocked.RestockedMessage m = Restocked.buildMessage(
                "Widget", 42L, 25, 10, "Steve", WHEN);

        assertEquals("Restocked: Widget (#42) - 25 on hand (threshold 10)", m.subject());
    }

    @Test
    void bodyContainsAllFields() {
        Restocked.RestockedMessage m = Restocked.buildMessage(
                "Widget", 42L, 25, 10, "Steve", WHEN);

        assertTrue(m.body().contains("Item:         Widget\n"));
        assertTrue(m.body().contains("Item ID:      42\n"));
        assertTrue(m.body().contains("Quantity:     25\n"));
        assertTrue(m.body().contains("Threshold:    10\n"));
        assertTrue(m.body().contains("Triggered by: Steve\n"));
        assertTrue(m.body().contains("At:           " + WHEN + "\n"));
        assertTrue(m.body().contains("replenished back above its reorder-at threshold"));
    }
}
