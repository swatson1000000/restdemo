package com.stack.restdemo.resources;

import java.security.Principal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;

import javax.sql.DataSource;

import jakarta.annotation.Resource;
import jakarta.inject.Inject;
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

@Path("orders")
public class Orders {

    private static final String TABLE = "\"REST\".orders";

    private static final String SELECT_COLUMNS =
            "id, customer_id, item_id, quantity, date_ordered, date_shipped,"
                    + " cancelled, changed_at, changed_by";

    @Resource(lookup = "jdbc/steve")
    private DataSource ds;

    @Context
    private SecurityContext security;

    @Inject
    private Customers customers;

    @Inject
    private Inventory inventory;

    void setDataSource(DataSource ds) {
        this.ds = ds;
    }

    void setSecurityContext(SecurityContext ctx) {
        this.security = ctx;
    }

    void setCustomers(Customers customers) {
        this.customers = customers;
    }

    void setInventory(Inventory inventory) {
        this.inventory = inventory;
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
    public Response add(@NotNull @Valid OrderCreate body) throws SQLException {
        if (!customers.customerExists(body.customerId())) {
            return bad("customerId " + body.customerId() + " does not exist");
        }
        if (!inventory.itemExists(body.itemId())) {
            return bad("itemId " + body.itemId() + " does not exist");
        }
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO " + TABLE
                             + " (customer_id, item_id, quantity, changed_by)"
                             + " VALUES (?, ?, ?, ?)"
                             + " RETURNING id, date_ordered, changed_at")) {
            ps.setLong(1, body.customerId());
            ps.setLong(2, body.itemId());
            ps.setInt(3, body.quantity());
            ps.setString(4, currentUser());
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return Response.ok(new Order(
                        rs.getLong(1),
                        body.customerId(),
                        body.itemId(),
                        body.quantity(),
                        asInstant(rs.getTimestamp(2)),
                        null,
                        false,
                        asInstant(rs.getTimestamp(3)),
                        currentUser())).build();
            }
        }
    }

    @GET
    @Path("get")
    @Produces(MediaType.APPLICATION_JSON)
    public Response list(
            @QueryParam("customerId") Long customerId,
            @QueryParam("itemId") Long itemId,
            @QueryParam("status") String status,
            @QueryParam("limit") @DefaultValue("100") int limit,
            @QueryParam("offset") @DefaultValue("0") int offset) throws SQLException {
        if (limit < 1 || limit > 1000) {
            return bad("limit must be between 1 and 1000");
        }
        if (offset < 0) {
            return bad("offset must be >= 0");
        }
        if (status != null && !status.isEmpty()
                && !status.equals("shipped") && !status.equals("pending")
                && !status.equals("cancelled")) {
            return bad("status must be one of: shipped, pending, cancelled");
        }
        String s = status == null || status.isEmpty() ? null : status;

        String where =
                " WHERE (CAST(? AS BIGINT) IS NULL OR customer_id = ?)"
                        + "   AND (CAST(? AS BIGINT) IS NULL OR item_id = ?)"
                        + "   AND (CAST(? AS TEXT) IS NULL"
                        + "        OR (? = 'shipped'   AND date_shipped IS NOT NULL AND NOT cancelled)"
                        + "        OR (? = 'pending'   AND date_shipped IS NULL     AND NOT cancelled)"
                        + "        OR (? = 'cancelled' AND cancelled))";

        try (Connection c = ds.getConnection()) {
            long total;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT COUNT(*) FROM " + TABLE + where)) {
                bindListFilters(ps, customerId, itemId, s, 1);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    total = rs.getLong(1);
                }
            }

            List<Order> items = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT " + SELECT_COLUMNS + " FROM " + TABLE + where
                            + " ORDER BY id LIMIT ? OFFSET ?")) {
                int idx = bindListFilters(ps, customerId, itemId, s, 1);
                ps.setInt(idx++, limit);
                ps.setInt(idx, offset);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        items.add(readOrder(rs));
                    }
                }
            }
            return Response.ok(items).header("X-Total-Count", total).build();
        }
    }

    private static int bindListFilters(PreparedStatement ps, Long customerId, Long itemId,
                                       String status, int startIdx) throws SQLException {
        int i = startIdx;
        if (customerId == null) {
            ps.setNull(i++, Types.BIGINT);
            ps.setNull(i++, Types.BIGINT);
        } else {
            ps.setLong(i++, customerId);
            ps.setLong(i++, customerId);
        }
        if (itemId == null) {
            ps.setNull(i++, Types.BIGINT);
            ps.setNull(i++, Types.BIGINT);
        } else {
            ps.setLong(i++, itemId);
            ps.setLong(i++, itemId);
        }
        if (status == null) {
            ps.setNull(i++, Types.VARCHAR);
            ps.setNull(i++, Types.VARCHAR);
            ps.setNull(i++, Types.VARCHAR);
            ps.setNull(i++, Types.VARCHAR);
        } else {
            ps.setString(i++, status);
            ps.setString(i++, status);
            ps.setString(i++, status);
            ps.setString(i++, status);
        }
        return i;
    }

    @GET
    @Path("get/{id}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response getOne(@PathParam("id") long id) throws SQLException {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT " + SELECT_COLUMNS + " FROM " + TABLE + " WHERE id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return notFound("Order " + id + " not found");
                }
                return Response.ok(readOrder(rs)).build();
            }
        }
    }

    @PUT
    @Path("update/{id}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response update(@PathParam("id") long id, @Valid OrderUpdate body)
            throws SQLException {
        if (body == null || body.quantity() == null) {
            return bad("quantity is required");
        }
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE " + TABLE
                             + " SET quantity = ?, changed_by = ?"
                             + " WHERE id = ? AND date_shipped IS NULL AND NOT cancelled")) {
            ps.setInt(1, body.quantity());
            ps.setString(2, currentUser());
            ps.setLong(3, id);
            if (ps.executeUpdate() > 0) {
                return Response.ok(new Message("Order " + id + " updated")).build();
            }
            return stateConflictOrNotFound(c, id, "updated");
        }
    }

    @DELETE
    @Path("delete/{id}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response delete(@PathParam("id") long id) throws SQLException {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM " + TABLE + " WHERE id = ?")) {
            ps.setLong(1, id);
            if (ps.executeUpdate() > 0) {
                return Response.ok(new Message("Order " + id + " deleted")).build();
            }
            return notFound("Order " + id + " not found");
        }
    }

    @POST
    @Path("ship/{id}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response ship(@PathParam("id") long id) throws SQLException {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE " + TABLE
                             + " SET date_shipped = now(), changed_by = ?"
                             + " WHERE id = ? AND date_shipped IS NULL AND NOT cancelled")) {
            ps.setString(1, currentUser());
            ps.setLong(2, id);
            if (ps.executeUpdate() > 0) {
                return Response.ok(new Message("Order " + id + " shipped")).build();
            }
            return stateConflictOrNotFound(c, id, "shipped");
        }
    }

    @POST
    @Path("cancel/{id}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response cancel(@PathParam("id") long id) throws SQLException {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE " + TABLE
                             + " SET cancelled = TRUE, changed_by = ?"
                             + " WHERE id = ? AND NOT cancelled AND date_shipped IS NULL")) {
            ps.setString(1, currentUser());
            ps.setLong(2, id);
            if (ps.executeUpdate() > 0) {
                return Response.ok(new Message("Order " + id + " cancelled")).build();
            }
            return stateConflictOrNotFound(c, id, "cancelled");
        }
    }

    // Diagnose why an UPDATE affected 0 rows: missing row -> 404, shipped or
    // cancelled -> 409 with a specific reason. The op string is used only to
    // build a tidy 409 message like "Order 42 is already shipped".
    private static Response stateConflictOrNotFound(Connection c, long id, String op)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT date_shipped IS NOT NULL, cancelled FROM " + TABLE + " WHERE id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return notFound("Order " + id + " not found");
                }
                boolean shipped = rs.getBoolean(1);
                boolean cancelled = rs.getBoolean(2);
                if (shipped) {
                    return conflict("Order " + id + " already shipped; cannot be " + op);
                }
                if (cancelled) {
                    return conflict("Order " + id + " is cancelled; cannot be " + op);
                }
                return conflict("Order " + id + " is in a state that prevents " + op);
            }
        }
    }

    private static Order readOrder(ResultSet rs) throws SQLException {
        return new Order(
                rs.getLong("id"),
                rs.getLong("customer_id"),
                rs.getLong("item_id"),
                rs.getInt("quantity"),
                asInstant(rs.getTimestamp("date_ordered")),
                asInstant(rs.getTimestamp("date_shipped")),
                rs.getBoolean("cancelled"),
                asInstant(rs.getTimestamp("changed_at")),
                rs.getString("changed_by"));
    }

    private static String asInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant().toString();
    }

    private static Response bad(String msg) {
        return Response.status(Response.Status.BAD_REQUEST).entity(new Message(msg)).build();
    }

    private static Response notFound(String msg) {
        return Response.status(Response.Status.NOT_FOUND).entity(new Message(msg)).build();
    }

    private static Response conflict(String msg) {
        return Response.status(Response.Status.CONFLICT).entity(new Message(msg)).build();
    }
}
