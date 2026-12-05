package com.stack.restdemo.resources;

import java.sql.SQLException;

import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * Covers the soft-FK validation branches of {@link Orders#add(OrderCreate)}
 * that short-circuit before touching the DataSource: an unknown customerId
 * or itemId must return 400 with a specific message.
 *
 * Uses stub subclasses of {@link Customers} and {@link Inventory} that
 * override the exists helpers so no SQL runs.
 */
class OrdersFkValidationTest {

    private static final class StubCustomers extends Customers {
        private final boolean exists;
        StubCustomers(boolean exists) { this.exists = exists; }
        @Override boolean customerExists(long customerId) { return exists; }
    }

    private static final class StubInventory extends Inventory {
        private final boolean exists;
        StubInventory(boolean exists) { this.exists = exists; }
        @Override boolean itemExists(long itemId) { return exists; }
    }

    private static Orders newResource(boolean customer, boolean item) {
        Orders r = new Orders();
        r.setCustomers(new StubCustomers(customer));
        r.setInventory(new StubInventory(item));
        return r;
    }

    private static void assertMessage(String expected, Response r) {
        Object entity = r.getEntity();
        Message m = assertInstanceOf(Message.class, entity);
        assertEquals(expected, m.message());
    }

    @Test
    void addRejectsUnknownCustomerId() throws SQLException {
        Orders r = newResource(false, true);
        Response resp = r.add(new OrderCreate(999L, 1L, 1));
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), resp.getStatus());
        assertMessage("customerId 999 does not exist", resp);
    }

    @Test
    void addRejectsUnknownItemId() throws SQLException {
        Orders r = newResource(true, false);
        Response resp = r.add(new OrderCreate(1L, 777L, 1));
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), resp.getStatus());
        assertMessage("itemId 777 does not exist", resp);
    }

    @Test
    void addReportsCustomerErrorFirstWhenBothMissing() throws SQLException {
        Orders r = newResource(false, false);
        Response resp = r.add(new OrderCreate(5L, 7L, 1));
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), resp.getStatus());
        assertMessage("customerId 5 does not exist", resp);
    }
}
