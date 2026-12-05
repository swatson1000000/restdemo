package com.stack.restdemo.resources;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import javax.sql.DataSource;

import jakarta.annotation.Resource;
import jakarta.ejb.EJB;
import jakarta.inject.Inject;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.FormParam;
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

@Path("me")
public class MyCustomers {

    private static final String CUSTOMER = "\"REST\".customer";
    private static final String ORDERS = "\"REST\".orders";
    private static final String INVENTORY = "\"REST\".inventory";

    @Resource(lookup = "jdbc/steve")
    private DataSource ds;

    @EJB
    private Shipped shippedNotifier;

    @EJB
    private LowStock lowStockNotifier;

    @EJB
    private Restocked restockedNotifier;

    @Inject
    private Inventory inventory;

    @Context
    private HttpServletRequest request;

    void setDataSource(DataSource ds) {
        this.ds = ds;
    }

    void setRequest(HttpServletRequest request) {
        this.request = request;
    }

    void setInventory(Inventory inventory) {
        this.inventory = inventory;
    }

    void setLowStockNotifier(LowStock lowStockNotifier) {
        this.lowStockNotifier = lowStockNotifier;
    }

    void setRestockedNotifier(Restocked restockedNotifier) {
        this.restockedNotifier = restockedNotifier;
    }

    String sessionUser() {
        HttpSession session = request.getSession(false);
        return session == null ? null : (String) session.getAttribute("username");
    }

    boolean isSuperuser() {
        HttpSession session = request.getSession(false);
        if (session == null) return false;
        Boolean b = (Boolean) session.getAttribute("superuser");
        return b != null && b;
    }

    private static Response unauthorized() {
        return Response.status(Response.Status.UNAUTHORIZED)
                .entity(new Message("not logged in")).build();
    }

    private static Response forbidden() {
        return Response.status(Response.Status.FORBIDDEN)
                .entity(new Message("superuser privilege required")).build();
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
                             + "       COUNT(o.id) AS order_count,"
                             + "       COUNT(o.id) FILTER (WHERE o.date_shipped IS NULL"
                             + "                             AND NOT o.cancelled) AS pending_count,"
                             + "       COUNT(o.id) FILTER (WHERE o.date_shipped IS NOT NULL"
                             + "                             AND NOT o.cancelled) AS shipped_count,"
                             + "       COUNT(o.id) FILTER (WHERE o.cancelled) AS cancelled_count"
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
                            rs.getInt("order_count"),
                            rs.getInt("pending_count"),
                            rs.getInt("shipped_count"),
                            rs.getInt("cancelled_count")));
                }
            }
        }
        return Response.ok(items)
                .header("X-Logged-In-As", username)
                .header("X-Superuser", isSuperuser())
                .build();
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
                    "SELECT o.id, o.item_id, i.product, o.quantity, i.quantity AS in_stock,"
                            + "       o.date_ordered, o.date_shipped, o.cancelled"
                            + " FROM " + ORDERS + " o"
                            + " LEFT JOIN " + INVENTORY + " i"
                            + "   ON i.item_id = o.item_id AND i.is_current AND i.product IS NOT NULL"
                            + " WHERE o.customer_id = ? ORDER BY o.id")) {
                ps.setLong(1, customerId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        java.sql.Timestamp shipped = rs.getTimestamp("date_shipped");
                        int inStockRaw = rs.getInt("in_stock");
                        Integer inStock = rs.wasNull() ? null : inStockRaw;
                        orders.add(new MyOrder(
                                rs.getLong("id"),
                                rs.getLong("item_id"),
                                rs.getString("product"),
                                rs.getInt("quantity"),
                                inStock,
                                rs.getTimestamp("date_ordered").toInstant().toString(),
                                shipped == null ? null : shipped.toInstant().toString(),
                                rs.getBoolean("cancelled")));
                    }
                }
            }
            return Response.ok(orders).header("X-Customer-Name", customerName).build();
        }
    }

    @GET
    @Path("items")
    @Produces(MediaType.APPLICATION_JSON)
    public Response myItems(@QueryParam("limit") Integer limit,
                            @QueryParam("offset") Integer offset) throws SQLException {
        String username = sessionUser();
        if (username == null) return unauthorized();
        if (limit != null && (limit < 1 || limit > 1000)) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(new Message("limit must be in [1, 1000]")).build();
        }
        if (offset != null && offset < 0) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(new Message("offset must be >= 0")).build();
        }
        List<MyItem> items = new ArrayList<>();
        try (Connection c = ds.getConnection()) {
            long total;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT COUNT(*) FROM " + INVENTORY
                            + " WHERE is_current AND product IS NOT NULL");
                 ResultSet rs = ps.executeQuery()) {
                rs.next();
                total = rs.getLong(1);
            }
            StringBuilder sql = new StringBuilder(
                    "SELECT item_id, product, quantity, price, reorder_at FROM " + INVENTORY
                            + " WHERE is_current AND product IS NOT NULL"
                            + " ORDER BY product");
            if (limit != null)  sql.append(" LIMIT ").append(limit);
            if (offset != null) sql.append(" OFFSET ").append(offset);
            try (PreparedStatement ps = c.prepareStatement(sql.toString());
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    items.add(new MyItem(
                            rs.getLong("item_id"),
                            rs.getString("product"),
                            rs.getInt("quantity"),
                            rs.getBigDecimal("price"),
                            rs.getInt("reorder_at")));
                }
            }
            return Response.ok(items).header("X-Total-Count", total).build();
        }
    }

    @PUT
    @Path("items/{itemId}/quantity")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.APPLICATION_JSON)
    public Response updateItemQuantity(@PathParam("itemId") long itemId,
                                       @FormParam("quantity") Integer quantity) throws SQLException {
        String username = sessionUser();
        if (username == null) return unauthorized();
        if (!isSuperuser()) return forbidden();
        if (quantity == null || quantity < 0) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(new Message("quantity must be >= 0")).build();
        }
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO " + INVENTORY
                             + " (item_id, product, previous_value, op, quantity, price,"
                             + "  reorder_at, changed_by)"
                             + " SELECT item_id, product, product, 'update', ?, price,"
                             + "        reorder_at, ?"
                             + " FROM " + INVENTORY
                             + " WHERE is_current AND product IS NOT NULL AND item_id = ?")) {
            ps.setInt(1, quantity);
            ps.setString(2, username);
            ps.setLong(3, itemId);
            if (ps.executeUpdate() == 0) {
                return Response.status(Response.Status.NOT_FOUND)
                        .entity(new Message("item " + itemId + " not found")).build();
            }
            return Response.ok(new Message("item " + itemId + " quantity set to " + quantity)).build();
        }
    }

    @PUT
    @Path("items/{itemId}/reorder_at")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.APPLICATION_JSON)
    public Response updateItemReorderAt(@PathParam("itemId") long itemId,
                                        @FormParam("reorderAt") Integer reorderAt) throws SQLException {
        String username = sessionUser();
        if (username == null) return unauthorized();
        if (!isSuperuser()) return forbidden();
        if (reorderAt == null || reorderAt < 0) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(new Message("reorderAt must be >= 0")).build();
        }
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO " + INVENTORY
                             + " (item_id, product, previous_value, op, quantity, price,"
                             + "  reorder_at, changed_by)"
                             + " SELECT item_id, product, product, 'update', quantity, price,"
                             + "        ?, ?"
                             + " FROM " + INVENTORY
                             + " WHERE is_current AND product IS NOT NULL AND item_id = ?")) {
            ps.setInt(1, reorderAt);
            ps.setString(2, username);
            ps.setLong(3, itemId);
            if (ps.executeUpdate() == 0) {
                return Response.status(Response.Status.NOT_FOUND)
                        .entity(new Message("item " + itemId + " not found")).build();
            }
            return Response.ok(new Message(
                    "item " + itemId + " reorderAt set to " + reorderAt)).build();
        }
    }

    @POST
    @Path("items/{itemId}/receive")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.APPLICATION_JSON)
    public Response receiveItem(@PathParam("itemId") long itemId,
                                @FormParam("delta") Integer delta) throws SQLException {
        String username = sessionUser();
        if (username == null) return unauthorized();
        if (!isSuperuser()) return forbidden();
        if (delta == null || delta < 1) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(new Message("delta must be >= 1")).build();
        }
        try (Connection c = ds.getConnection()) {
            c.setAutoCommit(false);
            try {
                String product;
                int preStock;
                int reorderAt;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT product, quantity, reorder_at FROM " + INVENTORY
                                + " WHERE is_current AND product IS NOT NULL AND item_id = ?"
                                + " FOR UPDATE")) {
                    ps.setLong(1, itemId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            c.rollback();
                            return Response.status(Response.Status.NOT_FOUND)
                                    .entity(new Message("item " + itemId + " not found")).build();
                        }
                        product = rs.getString("product");
                        preStock = rs.getInt("quantity");
                        reorderAt = rs.getInt("reorder_at");
                    }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO " + INVENTORY
                                + " (item_id, product, previous_value, op, quantity, price,"
                                + "  reorder_at, changed_by)"
                                + " SELECT item_id, product, product, 'receive',"
                                + "        quantity + ?, price, reorder_at, ?"
                                + " FROM " + INVENTORY
                                + " WHERE is_current AND item_id = ?")) {
                    ps.setInt(1, delta);
                    ps.setString(2, username);
                    ps.setLong(3, itemId);
                    ps.executeUpdate();
                }
                c.commit();
                int postStock = preStock + delta;
                if (reorderAt > 0 && preStock <= reorderAt && postStock > reorderAt) {
                    restockedNotifier.sendRestockedEmail(product, itemId, postStock,
                            reorderAt, username, java.time.Instant.now());
                }
                return Response.ok(new Message(
                        "item " + itemId + " received " + delta
                                + " (now " + postStock + ")")).build();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    @POST
    @Path("customers/{customerId}/orders")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.APPLICATION_JSON)
    public Response createOrder(@PathParam("customerId") long customerId,
                                @FormParam("itemId") Long itemId,
                                @FormParam("quantity") Integer quantity) throws SQLException {
        String username = sessionUser();
        if (username == null) return unauthorized();
        if (itemId == null || itemId < 1) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(new Message("itemId must be >= 1")).build();
        }
        if (quantity == null || quantity < 1) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(new Message("quantity must be >= 1")).build();
        }
        try (Connection c = ds.getConnection()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM " + CUSTOMER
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
                }
            }
            if (!inventory.itemExists(itemId)) {
                return Response.status(Response.Status.BAD_REQUEST)
                        .entity(new Message("item " + itemId + " does not exist")).build();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO " + ORDERS
                            + " (customer_id, item_id, quantity, changed_by)"
                            + " VALUES (?, ?, ?, ?) RETURNING id")) {
                ps.setLong(1, customerId);
                ps.setLong(2, itemId);
                ps.setInt(3, quantity);
                ps.setString(4, username);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    long orderId = rs.getLong(1);
                    return Response.ok(new Message("Order " + orderId + " created")).build();
                }
            }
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

    public record ShipConflict(String message, int available, int ordered) {}

    @POST
    @Path("orders/{orderId}/ship")
    @Produces(MediaType.APPLICATION_JSON)
    public Response shipOrder(@PathParam("orderId") long orderId,
                              @QueryParam("shipQuantity") Integer shipQuantity,
                              @QueryParam("balanceAsNewOrder") @DefaultValue("false")
                              boolean balanceAsNewOrder) throws SQLException {
        String username = sessionUser();
        if (username == null) return unauthorized();
        try (Connection c = ds.getConnection()) {
            c.setAutoCommit(false);
            try {
                long itemId;
                long customerId;
                int orderQty;
                boolean cancelled;
                boolean shipped;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT item_id, customer_id, quantity, cancelled,"
                                + "       date_shipped IS NOT NULL AS shipped"
                                + " FROM " + ORDERS
                                + " WHERE id = ? AND customer_id IN ("
                                + "   SELECT customer_id FROM " + CUSTOMER
                                + "   WHERE is_current AND first_name IS NOT NULL AND username = ?)"
                                + " FOR UPDATE")) {
                    ps.setLong(1, orderId);
                    ps.setString(2, username);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            c.rollback();
                            return Response.status(Response.Status.NOT_FOUND)
                                    .entity(new Message("order " + orderId
                                            + " not found for " + username)).build();
                        }
                        itemId = rs.getLong("item_id");
                        customerId = rs.getLong("customer_id");
                        orderQty = rs.getInt("quantity");
                        cancelled = rs.getBoolean("cancelled");
                        shipped = rs.getBoolean("shipped");
                    }
                }
                if (cancelled || shipped) {
                    c.rollback();
                    String why = cancelled ? "cancelled" : "shipped";
                    return Response.status(Response.Status.CONFLICT)
                            .entity(new Message("order " + orderId
                                    + " cannot be shipped because it is already " + why)).build();
                }

                String product;
                int stock;
                int reorderAt;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT product, quantity, reorder_at FROM " + INVENTORY
                                + " WHERE is_current AND item_id = ? FOR UPDATE")) {
                    ps.setLong(1, itemId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            c.rollback();
                            return Response.status(Response.Status.CONFLICT)
                                    .entity(new ShipConflict("item " + itemId
                                            + " is not in inventory", 0, orderQty)).build();
                        }
                        product = rs.getString("product");
                        stock = rs.getInt("quantity");
                        reorderAt = rs.getInt("reorder_at");
                    }
                }
                if (product == null) {
                    c.rollback();
                    return Response.status(Response.Status.CONFLICT)
                            .entity(new ShipConflict("item " + itemId
                                    + " has been deleted from inventory", 0, orderQty)).build();
                }

                int shipQty;
                if (shipQuantity != null) {
                    if (shipQuantity < 1) {
                        c.rollback();
                        return Response.status(Response.Status.BAD_REQUEST)
                                .entity(new Message("shipQuantity must be >= 1")).build();
                    }
                    if (shipQuantity > orderQty) {
                        c.rollback();
                        return Response.status(Response.Status.BAD_REQUEST)
                                .entity(new Message("shipQuantity " + shipQuantity
                                        + " exceeds ordered quantity " + orderQty)).build();
                    }
                    if (shipQuantity > stock) {
                        c.rollback();
                        return Response.status(Response.Status.CONFLICT)
                                .entity(new ShipConflict("only " + stock + " "
                                        + product + " in inventory", stock, orderQty)).build();
                    }
                    shipQty = shipQuantity;
                } else {
                    if (stock == 0) {
                        c.rollback();
                        return Response.status(Response.Status.CONFLICT)
                                .entity(new ShipConflict("cannot ship order " + orderId
                                        + ": 0 " + product + " in inventory",
                                        0, orderQty)).build();
                    }
                    if (stock < orderQty) {
                        c.rollback();
                        return Response.status(Response.Status.CONFLICT)
                                .entity(new ShipConflict("only " + stock + " "
                                        + product + " in inventory (ordered " + orderQty + ")",
                                        stock, orderQty)).build();
                    }
                    shipQty = orderQty;
                }

                if (shipQty != orderQty) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "UPDATE " + ORDERS + " SET quantity = ?, changed_by = ?"
                                    + " WHERE id = ?")) {
                        ps.setInt(1, shipQty);
                        ps.setString(2, username);
                        ps.setLong(3, orderId);
                        ps.executeUpdate();
                    }
                }

                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO " + INVENTORY
                                + " (item_id, product, previous_value, op, quantity, price,"
                                + "  reorder_at, changed_by)"
                                + " SELECT item_id, product, product, 'update',"
                                + "        quantity - ?, price, reorder_at, ?"
                                + " FROM " + INVENTORY
                                + " WHERE is_current AND item_id = ?")) {
                    ps.setInt(1, shipQty);
                    ps.setString(2, username);
                    ps.setLong(3, itemId);
                    ps.executeUpdate();
                }

                java.sql.Timestamp shippedAt;
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE " + ORDERS + " SET date_shipped = now(), changed_by = ?"
                                + " WHERE id = ? RETURNING date_shipped")) {
                    ps.setString(1, username);
                    ps.setLong(2, orderId);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        shippedAt = rs.getTimestamp(1);
                    }
                }

                Long balanceOrderId = null;
                if (balanceAsNewOrder && shipQty < orderQty) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT INTO " + ORDERS
                                    + " (customer_id, item_id, quantity, changed_by)"
                                    + " VALUES (?, ?, ?, ?) RETURNING id")) {
                        ps.setLong(1, customerId);
                        ps.setLong(2, itemId);
                        ps.setInt(3, orderQty - shipQty);
                        ps.setString(4, username);
                        try (ResultSet rs = ps.executeQuery()) {
                            rs.next();
                            balanceOrderId = rs.getLong(1);
                        }
                    }
                }

                String customerName;
                try (PreparedStatement ps = c.prepareStatement(
                        "SELECT first_name, last_name FROM " + CUSTOMER
                                + " WHERE is_current AND first_name IS NOT NULL"
                                + "   AND customer_id = ?")) {
                    ps.setLong(1, customerId);
                    try (ResultSet rs = ps.executeQuery()) {
                        customerName = rs.next()
                                ? rs.getString(1) + " " + rs.getString(2)
                                : "customer #" + customerId;
                    }
                }

                c.commit();
                shippedNotifier.sendShippedEmail(customerName, product, itemId,
                        shipQty, orderQty, balanceOrderId, shippedAt.toInstant());
                int postStock = stock - shipQty;
                if (reorderAt > 0 && stock > reorderAt && postStock <= reorderAt) {
                    lowStockNotifier.sendLowStockEmail(product, itemId, postStock,
                            reorderAt, username, shippedAt.toInstant());
                }
                String msg = "Order " + orderId + " shipped ("
                        + shipQty + " of " + product + ")";
                if (balanceOrderId != null) {
                    msg += "; balance of " + (orderQty - shipQty)
                            + " queued as order " + balanceOrderId;
                }
                return Response.ok(new Message(msg)).build();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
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
