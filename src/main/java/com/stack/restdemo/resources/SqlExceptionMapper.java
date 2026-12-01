package com.stack.restdemo.resources;

import java.sql.SQLException;

import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;

@Provider
public class SqlExceptionMapper implements ExceptionMapper<SQLException> {

    private static final String UNIQUE_VIOLATION = "23505";

    @Override
    public Response toResponse(SQLException e) {
        if (UNIQUE_VIOLATION.equals(e.getSQLState())) {
            return Response.status(Response.Status.CONFLICT)
                    .type(MediaType.APPLICATION_JSON)
                    .entity(new Message("resource already exists"))
                    .build();
        }
        String msg = e.getMessage() == null ? "sql error" : e.getMessage();
        return Response.status(Response.Status.INTERNAL_SERVER_ERROR)
                .type(MediaType.APPLICATION_JSON)
                .entity(new Message(msg))
                .build();
    }
}
