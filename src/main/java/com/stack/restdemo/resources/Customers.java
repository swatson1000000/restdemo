package com.stack.restdemo.resources;

import java.security.Principal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;

import javax.sql.DataSource;

import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;

@Path("customer")
public class Customers {

    private static final String TABLE = "\"STEVE\".customer";

    private static final String SNAPSHOT_JSON =
            "json_build_object("
                    + "'first_name', first_name,"
                    + "'last_name', last_name,"
                    + "'address', address,"
                    + "'age', age)::text";

    @Resource(lookup = "jdbc/steve")
    private DataSource ds;

    @Context
    private SecurityContext security;

    void setDataSource(DataSource ds) {
        this.ds = ds;
    }

    void setSecurityContext(SecurityContext ctx) {
        this.security = ctx;
    }

    private String currentUser() {
        if (security == null) return "anonymous";
        Principal p = security.getUserPrincipal();
        return p == null ? "anonymous" : p.getName();
    }

    @POST
    @Path("add")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response add(@NotNull @Valid CustomerCreate body) throws SQLException {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO " + TABLE
                             + " (first_name, last_name, address, age, previous_value, op, changed_by)"
                             + " VALUES (?, ?, ?, ?, NULL, 'add', ?)"
                             + " RETURNING customer_id")) {
            ps.setString(1, body.firstName());
            ps.setString(2, body.lastName());
            ps.setString(3, body.address());
            ps.setInt(4, body.age());
            ps.setString(5, currentUser());
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                long customerId = rs.getLong(1);
                return Response.ok(new Customer(customerId, body.firstName(),
                        body.lastName(), body.address(), body.age())).build();
            }
        }
    }

    @GET
    @Path("get")
    @Produces(MediaType.APPLICATION_JSON)
    public Response list(
            @QueryParam("q") String q,
            @QueryParam("limit") @DefaultValue("100") int limit,
            @QueryParam("offset") @DefaultValue("0") int offset) throws SQLException {
        if (limit < 1 || limit > 1000) {
            return bad("limit must be between 1 and 1000");
        }
        if (offset < 0) {
            return bad("offset must be >= 0");
        }
        String like = q == null || q.isEmpty() ? null : "%" + q + "%";
        try (Connection c = ds.getConnection()) {
            long total;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT COUNT(*) FROM " + TABLE
                            + " WHERE is_current AND first_name IS NOT NULL"
                            + "   AND (CAST(? AS TEXT) IS NULL"
                            + "        OR first_name ILIKE ?"
                            + "        OR last_name ILIKE ?"
                            + "        OR address ILIKE ?)")) {
                ps.setString(1, like);
                ps.setString(2, like);
                ps.setString(3, like);
                ps.setString(4, like);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    total = rs.getLong(1);
                }
            }

            List<Customer> items = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT customer_id, first_name, last_name, address, age FROM " + TABLE
                            + " WHERE is_current AND first_name IS NOT NULL"
                            + "   AND (CAST(? AS TEXT) IS NULL"
                            + "        OR first_name ILIKE ?"
                            + "        OR last_name ILIKE ?"
                            + "        OR address ILIKE ?)"
                            + " ORDER BY customer_id LIMIT ? OFFSET ?")) {
                ps.setString(1, like);
                ps.setString(2, like);
                ps.setString(3, like);
                ps.setString(4, like);
                ps.setInt(5, limit);
                ps.setInt(6, offset);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        items.add(new Customer(
                                rs.getLong(1), rs.getString(2), rs.getString(3),
                                rs.getString(4), (Integer) rs.getObject(5)));
                    }
                }
            }
            return Response.ok(items).header("X-Total-Count", total).build();
        }
    }

    @GET
    @Path("get_deleted")
    @Produces(MediaType.APPLICATION_JSON)
    public Response listIncludingDeleted() throws SQLException {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT customer_id,"
                             + " COALESCE(first_name, previous_value::jsonb->>'first_name'),"
                             + " COALESCE(last_name,  previous_value::jsonb->>'last_name'),"
                             + " COALESCE(address,    previous_value::jsonb->>'address'),"
                             + " COALESCE(age, (previous_value::jsonb->>'age')::integer),"
                             + " (first_name IS NULL) AS deleted"
                             + " FROM " + TABLE + " WHERE is_current"
                             + " ORDER BY (first_name IS NULL), customer_id");
             ResultSet rs = ps.executeQuery()) {
            List<CustomerSnapshot> items = new ArrayList<>();
            while (rs.next()) {
                items.add(new CustomerSnapshot(
                        rs.getLong(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), (Integer) rs.getObject(5), rs.getBoolean(6)));
            }
            return Response.ok(items).build();
        }
    }

    @PUT
    @Path("update/{customerId}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response update(@PathParam("customerId") long customerId, Customer body)
            throws SQLException {
        if (body == null
                || (body.firstName() == null && body.lastName() == null
                        && body.address() == null && body.age() == null)) {
            return bad("At least one of firstName, lastName, address, age must be supplied");
        }
        if (body.firstName() != null && body.firstName().isEmpty()) {
            return bad("firstName must be non-empty");
        }
        if (body.lastName() != null && body.lastName().isEmpty()) {
            return bad("lastName must be non-empty");
        }
        if (body.age() != null && (body.age() < 0 || body.age() > 150)) {
            return bad("age must be between 0 and 150");
        }
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO " + TABLE
                             + " (customer_id, first_name, last_name, address, age,"
                             + "  previous_value, op, changed_by, username)"
                             + " SELECT customer_id,"
                             + "        COALESCE(?, first_name),"
                             + "        COALESCE(?, last_name),"
                             + "        COALESCE(?, address),"
                             + "        COALESCE(?, age),"
                             + "        " + SNAPSHOT_JSON + ","
                             + "        'update', ?, username"
                             + " FROM " + TABLE
                             + " WHERE is_current AND customer_id = ? AND first_name IS NOT NULL")) {
            ps.setString(1, body.firstName());
            ps.setString(2, body.lastName());
            ps.setString(3, body.address());
            if (body.age() == null) {
                ps.setNull(4, Types.INTEGER);
            } else {
                ps.setInt(4, body.age());
            }
            ps.setString(5, currentUser());
            ps.setLong(6, customerId);
            int rows = ps.executeUpdate();
            if (rows > 0) {
                return Response.ok(new Message("Customer " + customerId + " updated")).build();
            }
            return notFound("Customer " + customerId + " not found");
        }
    }

    @DELETE
    @Path("delete/{customerId}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response delete(@PathParam("customerId") long customerId) throws SQLException {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO " + TABLE
                             + " (customer_id, first_name, last_name, address, age,"
                             + "  previous_value, op, changed_by, username)"
                             + " SELECT customer_id, NULL, NULL, NULL, NULL,"
                             + "        " + SNAPSHOT_JSON + ","
                             + "        'delete', ?, username"
                             + " FROM " + TABLE
                             + " WHERE is_current AND customer_id = ? AND first_name IS NOT NULL")) {
            ps.setString(1, currentUser());
            ps.setLong(2, customerId);
            int rows = ps.executeUpdate();
            if (rows > 0) {
                return Response.ok(new Message("Customer " + customerId + " removed")).build();
            }
            return notFound("Customer " + customerId + " not found");
        }
    }

    @POST
    @Path("restore/{customerId}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response restore(@PathParam("customerId") long customerId) throws SQLException {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO " + TABLE
                             + " (customer_id, first_name, last_name, address, age,"
                             + "  previous_value, op, changed_by, username)"
                             + " SELECT customer_id,"
                             + "        previous_value::jsonb->>'first_name',"
                             + "        previous_value::jsonb->>'last_name',"
                             + "        previous_value::jsonb->>'address',"
                             + "        (previous_value::jsonb->>'age')::integer,"
                             + "        NULL, 'restore', ?, username"
                             + " FROM " + TABLE
                             + " WHERE is_current AND customer_id = ? AND first_name IS NULL")) {
            ps.setString(1, currentUser());
            ps.setLong(2, customerId);
            int rows = ps.executeUpdate();
            if (rows > 0) {
                return Response.ok(new Message("Customer " + customerId + " restored")).build();
            }
            return notFound("No deleted customer with id " + customerId);
        }
    }

    @GET
    @Path("history/{customerId}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response history(@PathParam("customerId") long customerId) throws SQLException {
        try (Connection c = ds.getConnection()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM " + TABLE + " WHERE customer_id = ? LIMIT 1")) {
                ps.setLong(1, customerId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return notFound("No customer with id " + customerId);
                    }
                }
            }

            List<CustomerHistoryEntry> entries = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT op, first_name, last_name, address, age,"
                            + "       previous_value, changed_at, changed_by"
                            + " FROM " + TABLE + " WHERE customer_id = ? ORDER BY id")) {
                ps.setLong(1, customerId);
                try (ResultSet rs = ps.executeQuery()) {
                    int n = 0;
                    while (rs.next()) {
                        n++;
                        entries.add(new CustomerHistoryEntry(
                                n,
                                rs.getTimestamp("changed_at").toInstant().toString(),
                                rs.getString("op"),
                                rs.getString("previous_value"),
                                rs.getString("first_name"),
                                rs.getString("last_name"),
                                rs.getString("address"),
                                (Integer) rs.getObject("age"),
                                rs.getString("changed_by")));
                    }
                }
            }
            return Response.ok(new CustomerHistoryResponse(customerId, entries)).build();
        }
    }

    private static Response bad(String msg) {
        return Response.status(Response.Status.BAD_REQUEST).entity(new Message(msg)).build();
    }

    private static Response notFound(String msg) {
        return Response.status(Response.Status.NOT_FOUND).entity(new Message(msg)).build();
    }
}
