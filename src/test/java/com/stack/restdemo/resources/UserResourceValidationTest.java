package com.stack.restdemo.resources;

import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * Covers the input-validation branches of {@link UserResource} that return
 * a BAD_REQUEST response before touching the injected DataSource. Bean
 * Validation (@NotBlank on UserCreate.username and .password) runs through
 * the ExceptionMapper in the regression/integration flow; we exercise the
 * resource-level checks on /update and /get here.
 */
class UserResourceValidationTest {

    private final UserResource resource = new UserResource();

    private static void assertMessage(String expected, Response r) {
        Object entity = r.getEntity();
        Message m = assertInstanceOf(Message.class, entity);
        assertEquals(expected, m.message());
    }

    @Test
    void listRejectsLimitBelowOne() throws Exception {
        Response r = resource.list(null, 0, 0);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("limit must be between 1 and 1000", r);
    }

    @Test
    void listRejectsLimitAboveMax() throws Exception {
        Response r = resource.list(null, 1001, 0);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("limit must be between 1 and 1000", r);
    }

    @Test
    void listRejectsNegativeOffset() throws Exception {
        Response r = resource.list(null, 10, -1);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("offset must be >= 0", r);
    }

    @Test
    void updateRejectsNullBody() throws Exception {
        Response r = resource.update(1L, null);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("At least one of username, password, superuser must be supplied", r);
    }

    @Test
    void updateRejectsEmptyBody() throws Exception {
        Response r = resource.update(1L, new UserUpdate(null, null, null));
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("At least one of username, password, superuser must be supplied", r);
    }

    @Test
    void updateRejectsBlankUsername() throws Exception {
        Response r = resource.update(1L, new UserUpdate("  ", null, null));
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("username must not be blank", r);
    }

    @Test
    void updateRejectsBlankPassword() throws Exception {
        Response r = resource.update(1L, new UserUpdate(null, "", null));
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("password must not be blank", r);
    }

}
