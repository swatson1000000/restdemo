package com.stack.restdemo.resources;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers subject/body composition in {@link Shipped#buildMessage}.
 * SMTP transport is exercised end-to-end by shipping a real order; this
 * test only pins the strings so future tweaks to wording can't silently
 * break the partial-shipment wording or the plural/singular switch.
 */
class ShippedTest {

    private static final Instant WHEN =
            Instant.parse("2026-12-02T22:33:52.834092Z");

    @Test
    void fullShip_hasNoPartialPrefixOrBalanceParagraph() {
        Shipped.ShippedMessage m = Shipped.buildMessage(
                "Alice Smith", "Widget", 42L, 5, 5, null, WHEN);

        assertEquals("Order shipped: 5 x Widget (#42)", m.subject());
        assertTrue(m.body().contains("Customer:     Alice Smith\n"));
        assertTrue(m.body().contains("Item:         Widget\n"));
        assertTrue(m.body().contains("Item ID:      42\n"));
        assertTrue(m.body().contains("Quantity:     5\n"));
        assertTrue(m.body().contains("Date shipped: " + WHEN + "\n"));
        assertFalse(m.body().contains("partial shipment"),
                "full-ship body must not mention partial shipment");
        assertFalse(m.body().contains("still owed"),
                "full-ship body must not mention balance owed");
    }

    @Test
    void partialShip_withBalanceOrder_includesBalanceParagraph() {
        Shipped.ShippedMessage m = Shipped.buildMessage(
                "Alice Smith", "Widget", 42L, 3, 10, 117L, WHEN);

        assertEquals("Partial order shipped: 3 x Widget (#42)", m.subject());
        assertTrue(m.body().contains("Quantity:     3\n"));
        assertTrue(m.body().contains(
                "This is a partial shipment. 7 Widget are still owed and will be"
                        + " shipped when the item is replenished"
                        + " (queued as order #117).\n"),
                "expected balance paragraph with queued order id; got:\n" + m.body());
    }

    @Test
    void partialShip_withoutBalanceOrder_omitsQueuedParenthetical() {
        Shipped.ShippedMessage m = Shipped.buildMessage(
                "Alice Smith", "Widget", 42L, 3, 10, null, WHEN);

        assertTrue(m.body().contains(
                "This is a partial shipment. 7 Widget are still owed and will be"
                        + " shipped when the item is replenished.\n"));
        assertFalse(m.body().contains("queued as order"),
                "no balance order id passed in, so no queued-as clause");
    }

    @Test
    void partialShip_balanceOfOne_usesSingularIs() {
        Shipped.ShippedMessage m = Shipped.buildMessage(
                "Alice Smith", "Widget", 42L, 9, 10, 118L, WHEN);

        assertTrue(m.body().contains("1 Widget is still owed"),
                "balance of 1 must read 'is still owed' (singular)");
        assertFalse(m.body().contains("1 Widget are still owed"),
                "balance of 1 must not use 'are'");
    }

    @Test
    void partialShip_balanceOfTwo_usesPluralAre() {
        Shipped.ShippedMessage m = Shipped.buildMessage(
                "Alice Smith", "Widget", 42L, 8, 10, 118L, WHEN);

        assertTrue(m.body().contains("2 Widget are still owed"),
                "balance > 1 must read 'are still owed' (plural)");
    }
}
