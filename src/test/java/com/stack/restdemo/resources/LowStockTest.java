package com.stack.restdemo.resources;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers subject/body composition in {@link LowStock#buildMessage}. SMTP
 * transport is fire-and-forget and exercised end-to-end by a real crossing
 * ship; this test pins the strings so future wording tweaks can't silently
 * break the alert.
 */
class LowStockTest {

    private static final Instant WHEN =
            Instant.parse("2026-12-04T16:00:00Z");

    @Test
    void subjectCarriesItemAndCounts() {
        LowStock.LowStockMessage m = LowStock.buildMessage(
                "Widget", 42L, 3, 10, "Steve", WHEN);

        assertEquals("Low stock: Widget (#42) - 3 remaining (threshold 10)", m.subject());
    }

    @Test
    void bodyContainsAllFields() {
        LowStock.LowStockMessage m = LowStock.buildMessage(
                "Widget", 42L, 3, 10, "Steve", WHEN);

        assertTrue(m.body().contains("Item:         Widget\n"));
        assertTrue(m.body().contains("Item ID:      42\n"));
        assertTrue(m.body().contains("Quantity:     3\n"));
        assertTrue(m.body().contains("Threshold:    10\n"));
        assertTrue(m.body().contains("Triggered by: Steve\n"));
        assertTrue(m.body().contains("At:           " + WHEN + "\n"));
        assertTrue(m.body().contains("crossed its reorder-at threshold"));
    }

    @Test
    void shippedToZeroStillRenders() {
        LowStock.LowStockMessage m = LowStock.buildMessage(
                "Widget", 42L, 0, 5, "Molly", WHEN);

        assertEquals("Low stock: Widget (#42) - 0 remaining (threshold 5)", m.subject());
        assertTrue(m.body().contains("Quantity:     0\n"));
    }
}
