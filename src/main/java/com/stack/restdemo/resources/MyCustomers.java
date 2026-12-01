package com.stack.restdemo.resources;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import javax.sql.DataSource;

import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

@Path("me")
public class MyCustomers {

    private static final String CUSTOMER = "\"STEVE\".customer";
    private static final String ORDERS = "\"STEVE\".orders";
    private static final String INVENTORY = "\"STEVE\".inventory";

    @Resource(lookup = "jdbc/steve")
    private DataSource ds;

    @Context
    private HttpServletRequest request;

    void setDataSource(DataSource ds) {
        this.ds = ds;
    }

    void setRequest(HttpServletRequest request) {
        this.request = request;
    }

    private String sessionUser() {
        HttpSession session = request.getSession(false);
        return session == null ? null : (String) session.getAttribute("username");
    }

    private static Response unauthorized() {
        return Response.status(Response.Status.UNAUTHORIZED)
                .entity(new Message("not logged in")).build();
    }

    @GET
    @Path("customers")
    @Produces(MediaType.APPLICATION_JSON)
    public Response myCustomers() throws SQLException {
        String username = sessionUser();
        if (username == null) return unauthorized();
        List<MyCustomer> items = new ArrayList<>();
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT c.customer_id, c.first_name, c.last_name,"
                             + "       COUNT(o.id) AS order_count"
                             + " FROM " + CUSTOMER + " c"
                             + " LEFT JOIN " + ORDERS + " o ON o.customer_id = c.customer_id"
                             + " WHERE c.is_current AND c.first_name IS NOT NULL AND c.username = ?"
                             + " GROUP BY c.customer_id, c.first_name, c.last_name"
                             + " ORDER BY c.last_name, c.first_name, c.customer_id")) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    items.add(new MyCustomer(
                            rs.getLong("customer_id"),
                            rs.getString("first_name"),
                            rs.getString("last_name"),
                            rs.getInt("order_count")));
                }
            }
        }
        return Response.ok(items).header("X-Logged-In-As", username).build();
    }

    @GET
    @Path("customers/{customerId}/orders")
    @Produces(MediaType.APPLICATION_JSON)
    public Response myCustomerOrders(@PathParam("customerId") long customerId) throws SQLException {
        String username = sessionUser();
        if (username == null) return unauthorized();
        try (Connection c = ds.getConnection()) {
            String customerName;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT first_name, last_name FROM " + CUSTOMER
                            + " WHERE is_current AND first_name IS NOT NULL"
                            + "   AND customer_id = ? AND username = ?")) {
                ps.setLong(1, customerId);
                ps.setString(2, username);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return Response.status(Response.Status.NOT_FOUND)
                                .entity(new Message("customer " + customerId
                                        + " not owned by " + username)).build();
                    }
                    customerName = rs.getString(1) + " " + rs.getString(2);
                }
            }
            List<MyOrder> orders = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT o.id, o.item_id, i.product, o.quantity,"
                            + "       o.date_ordered, o.date_shipped, o.cancelled"
                            + " FROM " + ORDERS + " o"
                            + " LEFT JOIN " + INVENTORY + " i"
                            + "   ON i.item_id = o.item_id AND i.is_current AND i.product IS NOT NULL"
                            + " WHERE o.customer_id = ? ORDER BY o.id")) {
                ps.setLong(1, customerId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        java.sql.Timestamp shipped = rs.getTimestamp("date_shipped");
                        orders.add(new MyOrder(
                                rs.getLong("id"),
                                rs.getLong("item_id"),
                                rs.getString("product"),
                                rs.getInt("quantity"),
                                rs.getTimestamp("date_ordered").toInstant().toString(),
                                shipped == null ? null : shipped.toInstant().toString(),
                                rs.getBoolean("cancelled")));
                    }
                }
            }
            return Response.ok(orders).header("X-Customer-Name", customerName).build();
        }
    }

    @PUT
    @Path("orders/{orderId}/quantity")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.APPLICATION_JSON)
    public Response updateQuantity(@PathParam("orderId") long orderId,
                                   @FormParam("quantity") Integer quantity) throws SQLException {
        String username = sessionUser();
        if (username == null) return unauthorized();
        if (quantity == null || quantity < 1) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(new Message("quantity must be >= 1")).build();
        }
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE " + ORDERS + " SET quantity = ?, changed_by = ?"
                             + " WHERE id = ? AND date_shipped IS NULL AND NOT cancelled"
                             + "   AND customer_id IN ("
                             + "     SELECT customer_id FROM " + CUSTOMER
                             + "     WHERE is_current AND first_name IS NOT NULL AND username = ?)")) {
            ps.setInt(1, quantity);
            ps.setString(2, username);
            ps.setLong(3, orderId);
            ps.setString(4, username);
            if (ps.executeUpdate() > 0) {
                return Response.ok(new Message("Order " + orderId + " updated")).build();
            }
            return orderConflictOrNotFound(c, username, orderId, "updated");
        }
    }

    @POST
    @Path("orders/{orderId}/cancel")
    @Produces(MediaType.APPLICATION_JSON)
    public Response cancelOrder(@PathParam("orderId") long orderId) throws SQLException {
        String username = sessionUser();
        if (username == null) return unauthorized();
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE " + ORDERS + " SET cancelled = TRUE, changed_by = ?"
                             + " WHERE id = ? AND NOT cancelled AND date_shipped IS NULL"
                             + "   AND customer_id IN ("
                             + "     SELECT customer_id FROM " + CUSTOMER
                             + "     WHERE is_current AND first_name IS NOT NULL AND username = ?)")) {
            ps.setString(1, username);
            ps.setLong(2, orderId);
            ps.setString(3, username);
            if (ps.executeUpdate() > 0) {
                return Response.ok(new Message("Order " + orderId + " cancelled")).build();
            }
            return orderConflictOrNotFound(c, username, orderId, "cancelled");
        }
    }

    @POST
    @Path("orders/{orderId}/uncancel")
    @Produces(MediaType.APPLICATION_JSON)
    public Response uncancelOrder(@PathParam("orderId") long orderId) throws SQLException {
        String username = sessionUser();
        if (username == null) return unauthorized();
        try (Connection c = ds.getConnection()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE " + ORDERS + " SET cancelled = FALSE, changed_by = ?"
                            + " WHERE id = ? AND cancelled"
                            + "   AND customer_id IN ("
                            + "     SELECT customer_id FROM " + CUSTOMER
                            + "     WHERE is_current AND first_name IS NOT NULL AND username = ?)")) {
                ps.setString(1, username);
                ps.setLong(2, orderId);
                ps.setString(3, username);
                if (ps.executeUpdate() > 0) {
                    return Response.ok(new Message("Order " + orderId + " uncancelled")).build();
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT cancelled FROM " + ORDERS
                            + " WHERE id = ? AND customer_id IN ("
                            + "   SELECT customer_id FROM " + CUSTOMER
                            + "   WHERE is_current AND first_name IS NOT NULL AND username = ?)")) {
                ps.setLong(1, orderId);
                ps.setString(2, username);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return Response.status(Response.Status.NOT_FOUND)
                                .entity(new Message("order " + orderId
                                        + " not found for " + username)).build();
                    }
                    return Response.status(Response.Status.CONFLICT)
                            .entity(new Message("order " + orderId
                                    + " is not cancelled")).build();
                }
            }
        }
    }

    @POST
    @Path("orders/{orderId}/ship")
    @Produces(MediaType.APPLICATION_JSON)
    public Response shipOrder(@PathParam("orderId") long orderId) throws SQLException {
        String username = sessionUser();
        if (username == null) return unauthorized();
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE " + ORDERS + " SET date_shipped = now(), changed_by = ?"
                             + " WHERE id = ? AND date_shipped IS NULL AND NOT cancelled"
                             + "   AND customer_id IN ("
                             + "     SELECT customer_id FROM " + CUSTOMER
                             + "     WHERE is_current AND first_name IS NOT NULL AND username = ?)")) {
            ps.setString(1, username);
            ps.setLong(2, orderId);
            ps.setString(3, username);
            if (ps.executeUpdate() > 0) {
                return Response.ok(new Message("Order " + orderId + " shipped")).build();
            }
            return orderConflictOrNotFound(c, username, orderId, "shipped");
        }
    }

    private Response orderConflictOrNotFound(Connection c, String username, long orderId,
                                             String verb) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT cancelled, date_shipped IS NOT NULL AS shipped FROM " + ORDERS + " o"
                        + " WHERE id = ? AND customer_id IN ("
                        + "   SELECT customer_id FROM " + CUSTOMER
                        + "   WHERE is_current AND first_name IS NOT NULL AND username = ?)")) {
            ps.setLong(1, orderId);
            ps.setString(2, username);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Response.status(Response.Status.NOT_FOUND)
                            .entity(new Message("order " + orderId
                                    + " not found for " + username)).build();
                }
                String why = rs.getBoolean("cancelled") ? "cancelled" : "shipped";
                return Response.status(Response.Status.CONFLICT)
                        .entity(new Message("order " + orderId
                                + " cannot be " + verb + " because it is already " + why)).build();
            }
        }
    }
}
