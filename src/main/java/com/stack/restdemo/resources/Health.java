package com.stack.restdemo.resources;

import java.sql.Connection;

import javax.sql.DataSource;

import jakarta.annotation.Resource;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

@Path("health")
public class Health {

    @Resource(lookup = "jdbc/steve")
    private DataSource ds;

    public record Status(String status, String db) {}

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public Response check() {
        try (Connection c = ds.getConnection()) {
            if (c.isValid(2)) {
                return Response.ok(new Status("UP", "UP")).build();
            }
            return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                    .entity(new Status("DOWN", "DOWN")).build();
        } catch (Exception e) {
            return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                    .entity(new Status("DOWN", "DOWN")).build();
        }
    }
}
