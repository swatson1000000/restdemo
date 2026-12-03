package com.stack.restdemo.resources;

import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * Covers the input-validation branches of {@link MyCustomers} that return
 * a BAD_REQUEST response before touching the injected DataSource — the
 * pagination bounds on {@code /api/me/items} and the non-negative check
 * on {@code /api/me/items/{id}/quantity}.
 *
 * The session gate is bypassed via a test subclass override; we don't
 * exercise the 401 path here. SQL-touching paths (404 on unknown item,
 * happy-path updates) belong in the curl regression suite.
 */
class MyCustomersValidationTest {

    /** sessionUser() and isSuperuser() are package-private — override so no servlet infrastructure is needed. */
    private static final class StubbedUser extends MyCustomers {
        @Override String sessionUser() { return "Steve"; }
        @Override boolean isSuperuser() { return true; }
    }

    private static final class NonSuperuser extends MyCustomers {
        @Override String sessionUser() { return "Molly"; }
        @Override boolean isSuperuser() { return false; }
    }

    private final MyCustomers resource = new StubbedUser();
    private final MyCustomers nonSuper = new NonSuperuser();

    private static void assertMessage(String expected, Response r) {
        Object entity = r.getEntity();
        Message m = assertInstanceOf(Message.class, entity);
        assertEquals(expected, m.message());
    }

    @Test
    void itemsRejectsLimitBelowOne() throws Exception {
        Response r = resource.myItems(0, 0);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("limit must be in [1, 1000]", r);
    }

    @Test
    void itemsRejectsLimitAboveMax() throws Exception {
        Response r = resource.myItems(1001, 0);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("limit must be in [1, 1000]", r);
    }

    @Test
    void itemsRejectsNegativeOffset() throws Exception {
        Response r = resource.myItems(20, -1);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("offset must be >= 0", r);
    }

    @Test
    void updateItemQuantityRejectsNullQuantity() throws Exception {
        Response r = resource.updateItemQuantity(1L, null);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("quantity must be >= 0", r);
    }

    @Test
    void updateItemQuantityRejectsNegativeQuantity() throws Exception {
        Response r = resource.updateItemQuantity(1L, -1);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("quantity must be >= 0", r);
    }

    @Test
    void customerDetailsRejectsLimitBelowOne() throws Exception {
        Response r = resource.myCustomerDetails(0, 0);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("limit must be in [1, 1000]", r);
    }

    @Test
    void customerDetailsRejectsNegativeOffset() throws Exception {
        Response r = resource.myCustomerDetails(20, -1);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("offset must be >= 0", r);
    }

    @Test
    void updateCustomerRejectsNoFields() throws Exception {
        Response r = resource.updateCustomer(1L, null, null, null, null);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("At least one of firstName, lastName, address, age must be supplied", r);
    }

    @Test
    void updateCustomerRejectsBlankFirstName() throws Exception {
        Response r = resource.updateCustomer(1L, "  ", null, null, null);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("firstName must not be blank", r);
    }

    @Test
    void updateCustomerRejectsBlankLastName() throws Exception {
        Response r = resource.updateCustomer(1L, null, "", null, null);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("lastName must not be blank", r);
    }

    @Test
    void updateCustomerRejectsAgeBelowZero() throws Exception {
        Response r = resource.updateCustomer(1L, null, null, null, -1);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("age must be in [0, 150]", r);
    }

    @Test
    void updateCustomerRejectsAgeAbove150() throws Exception {
        Response r = resource.updateCustomer(1L, null, null, null, 151);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("age must be in [0, 150]", r);
    }

    @Test
    void createCustomerRejectsNullFirstName() throws Exception {
        Response r = resource.createCustomer(null, "Smith", null, 30);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("firstName must not be blank", r);
    }

    @Test
    void createCustomerRejectsBlankFirstName() throws Exception {
        Response r = resource.createCustomer("  ", "Smith", null, 30);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("firstName must not be blank", r);
    }

    @Test
    void createCustomerRejectsNullLastName() throws Exception {
        Response r = resource.createCustomer("Alice", null, null, 30);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("lastName must not be blank", r);
    }

    @Test
    void createCustomerRejectsBlankLastName() throws Exception {
        Response r = resource.createCustomer("Alice", "", null, 30);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("lastName must not be blank", r);
    }

    @Test
    void createCustomerRejectsNullAge() throws Exception {
        Response r = resource.createCustomer("Alice", "Smith", null, null);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("age must be in [0, 150]", r);
    }

    @Test
    void createCustomerRejectsAgeBelowZero() throws Exception {
        Response r = resource.createCustomer("Alice", "Smith", null, -1);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("age must be in [0, 150]", r);
    }

    @Test
    void createCustomerRejectsAgeAbove150() throws Exception {
        Response r = resource.createCustomer("Alice", "Smith", null, 151);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("age must be in [0, 150]", r);
    }

    @Test
    void updateItemQuantityRejectsNonSuperuser() throws Exception {
        Response r = nonSuper.updateItemQuantity(1L, 5);
        assertEquals(Response.Status.FORBIDDEN.getStatusCode(), r.getStatus());
        assertMessage("superuser privilege required", r);
    }

    @Test
    void updateCustomerRejectsNonSuperuser() throws Exception {
        Response r = nonSuper.updateCustomer(1L, "New", null, null, null);
        assertEquals(Response.Status.FORBIDDEN.getStatusCode(), r.getStatus());
        assertMessage("superuser privilege required", r);
    }
}
