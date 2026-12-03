package com.stack.restdemo.resources;

import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Covers the body-validation branches of {@link Customers#validateUpdate(Customer)}
 * — the same checks that back PUT /api/customer/update/{id} for both BASIC and
 * session callers. Bean Validation on CustomerCreate runs through the
 * ExceptionMapper in the regression flow.
 */
class CustomersValidationTest {

    private static void assertMessage(String expected, Response r) {
        Object entity = r.getEntity();
        Message m = assertInstanceOf(Message.class, entity);
        assertEquals(expected, m.message());
    }

    @Test
    void rejectsNullBody() {
        Response r = Customers.validateUpdate(null);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("At least one of firstName, lastName, address, age must be supplied", r);
    }

    @Test
    void rejectsEmptyBody() {
        Response r = Customers.validateUpdate(new Customer(null, null, null, null, null));
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("At least one of firstName, lastName, address, age must be supplied", r);
    }

    @Test
    void rejectsEmptyFirstName() {
        Response r = Customers.validateUpdate(new Customer(null, "", null, null, null));
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("firstName must be non-empty", r);
    }

    @Test
    void rejectsEmptyLastName() {
        Response r = Customers.validateUpdate(new Customer(null, null, "", null, null));
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("lastName must be non-empty", r);
    }

    @Test
    void rejectsAgeBelowZero() {
        Response r = Customers.validateUpdate(new Customer(null, null, null, null, -1));
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("age must be between 0 and 150", r);
    }

    @Test
    void rejectsAgeAbove150() {
        Response r = Customers.validateUpdate(new Customer(null, null, null, null, 151));
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("age must be between 0 and 150", r);
    }

    @Test
    void acceptsFirstNameOnly() {
        assertNull(Customers.validateUpdate(new Customer(null, "Alice", null, null, null)));
    }

    @Test
    void acceptsAgeInRange() {
        assertNull(Customers.validateUpdate(new Customer(null, null, null, null, 30)));
    }
}
