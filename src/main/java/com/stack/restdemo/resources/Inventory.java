package com.stack.restdemo.resources;

import java.math.BigDecimal;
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
import jakarta.enterprise.context.Dependent;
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

@Path("inventory")
@Dependent
public class Inventory {

    private static final String TABLE = "\"REST\".inventory";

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

    /** True when a current, non-deleted inventory row exists for {@code itemId}. */
    boolean itemExists(long itemId) throws SQLException {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT 1 FROM " + TABLE
                             + " WHERE is_current AND product IS NOT NULL AND item_id = ?")) {
            ps.setLong(1, itemId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    @POST
    @Path("add")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response addproducts(@NotNull @Valid ProductCreate body) throws SQLException {
        int qty = body.quantity() == null ? 0 : body.quantity();
        BigDecimal price = body.price() == null ? BigDecimal.ZERO : body.price();
        int reorderAt = body.reorderAt() == null ? 0 : body.reorderAt();
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO " + TABLE
                             + " (product, previous_value, op, quantity, price, reorder_at, changed_by)"
                             + " VALUES (?, NULL, 'add', ?, ?, ?, ?)")) {
            ps.setString(1, body.product());
            ps.setInt(2, qty);
            ps.setBigDecimal(3, price);
            ps.setInt(4, reorderAt);
            ps.setString(5, currentUser());
            ps.executeUpdate();
            return Response.ok(new Product(body.product(), qty, price, reorderAt)).build();
        }
    }

    @GET
    @Path("get")
    @Produces(MediaType.APPLICATION_JSON)
    public Response getproducts(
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
                            + " WHERE is_current AND product IS NOT NULL"
                            + "   AND (CAST(? AS TEXT) IS NULL OR product ILIKE ?)")) {
                ps.setString(1, like);
                ps.setString(2, like);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    total = rs.getLong(1);
                }
            }

            List<Product> items = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT product, quantity, price, reorder_at FROM " + TABLE
                            + " WHERE is_current AND product IS NOT NULL"
                            + "   AND (CAST(? AS TEXT) IS NULL OR product ILIKE ?)"
                            + " ORDER BY item_id LIMIT ? OFFSET ?")) {
                ps.setString(1, like);
                ps.setString(2, like);
                ps.setInt(3, limit);
                ps.setInt(4, offset);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        items.add(new Product(
                                rs.getString(1), rs.getInt(2), rs.getBigDecimal(3), rs.getInt(4)));
                    }
                }
            }
            return Response.ok(items).header("X-Total-Count", total).build();
        }
    }

    @GET
    @Path("get_deleted")
    @Produces(MediaType.APPLICATION_JSON)
    public Response getproductsIncludingDeleted() throws SQLException {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT product, previous_value, quantity, price, reorder_at FROM " + TABLE
                             + " WHERE is_current"
                             + " ORDER BY (product IS NULL), item_id");
             ResultSet rs = ps.executeQuery()) {
            List<ProductSnapshot> items = new ArrayList<>();
            while (rs.next()) {
                String prod = rs.getString(1);
                String prev = rs.getString(2);
                int qty = rs.getInt(3);
                BigDecimal price = rs.getBigDecimal(4);
                int reorderAt = rs.getInt(5);
                if (prod != null) {
                    items.add(new ProductSnapshot(prod, qty, price, reorderAt, false));
                } else {
                    items.add(new ProductSnapshot(
                            prev == null ? "(unknown)" : prev, qty, price, reorderAt, true));
                }
            }
            return Response.ok(items).build();
        }
    }

    @GET
    @Path("low")
    @Produces(MediaType.APPLICATION_JSON)
    public Response lowStock(
            @QueryParam("limit") @DefaultValue("100") int limit,
            @QueryParam("offset") @DefaultValue("0") int offset) throws SQLException {
        if (limit < 1 || limit > 1000) {
            return bad("limit must be between 1 and 1000");
        }
        if (offset < 0) {
            return bad("offset must be >= 0");
        }
        try (Connection c = ds.getConnection()) {
            long total;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT COUNT(*) FROM " + TABLE
                            + " WHERE is_current AND product IS NOT NULL"
                            + "   AND reorder_at > 0 AND quantity <= reorder_at");
                 ResultSet rs = ps.executeQuery()) {
                rs.next();
                total = rs.getLong(1);
            }
            List<Product> items = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT product, quantity, price, reorder_at FROM " + TABLE
                            + " WHERE is_current AND product IS NOT NULL"
                            + "   AND reorder_at > 0 AND quantity <= reorder_at"
                            + " ORDER BY (quantity - reorder_at), product"
                            + " LIMIT ? OFFSET ?")) {
                ps.setInt(1, limit);
                ps.setInt(2, offset);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        items.add(new Product(
                                rs.getString(1), rs.getInt(2), rs.getBigDecimal(3), rs.getInt(4)));
                    }
                }
            }
            return Response.ok(items).header("X-Total-Count", total).build();
        }
    }

    @PUT
    @Path("update/{product}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response updateproduct(@PathParam("product") String oldProduct, Product body)
            throws SQLException {
        if (oldProduct == null || oldProduct.isEmpty()) {
            return bad("Path product is required");
        }
        if (body == null
                || (body.product() == null && body.quantity() == null && body.price() == null
                    && body.reorderAt() == null)) {
            return bad("At least one of product, quantity, price, reorderAt must be supplied");
        }
        if (body.product() != null && body.product().isEmpty()) {
            return bad("product in body must be non-empty");
        }
        if (body.reorderAt() != null && body.reorderAt() < 0) {
            return bad("reorderAt must be >= 0");
        }
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO " + TABLE
                             + " (item_id, product, previous_value, op, quantity, price,"
                             + "  reorder_at, changed_by)"
                             + " SELECT item_id, COALESCE(?, product), product, 'update',"
                             + "        COALESCE(?, quantity), COALESCE(?, price),"
                             + "        COALESCE(?, reorder_at), ?"
                             + " FROM " + TABLE
                             + " WHERE is_current AND product = ?")) {
            ps.setString(1, body.product());
            if (body.quantity() == null) {
                ps.setNull(2, Types.INTEGER);
            } else {
                ps.setInt(2, body.quantity());
            }
            if (body.price() == null) {
                ps.setNull(3, Types.NUMERIC);
            } else {
                ps.setBigDecimal(3, body.price());
            }
            if (body.reorderAt() == null) {
                ps.setNull(4, Types.INTEGER);
            } else {
                ps.setInt(4, body.reorderAt());
            }
            ps.setString(5, currentUser());
            ps.setString(6, oldProduct);
            int rows = ps.executeUpdate();
            if (rows > 0) {
                return Response.ok(new Message("Product: " + oldProduct + " updated")).build();
            }
            return notFound("Product not found");
        }
    }

    static final int BULK_MAX = 1000;

    @PUT
    @Path("bulk")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response bulkUpdate(List<BulkItemUpdate> items) throws SQLException {
        Response err = validateBulk(items);
        if (err != null) return err;
        try (Connection c = ds.getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO " + TABLE
                                + " (item_id, product, previous_value, op, quantity, price,"
                                + "  reorder_at, changed_by)"
                                + " SELECT item_id, COALESCE(?, product), product, 'update',"
                                + "        COALESCE(?, quantity), COALESCE(?, price),"
                                + "        COALESCE(?, reorder_at), ?"
                                + " FROM " + TABLE
                                + " WHERE is_current AND product IS NOT NULL AND item_id = ?")) {
                    String user = currentUser();
                    for (int i = 0; i < items.size(); i++) {
                        BulkItemUpdate it = items.get(i);
                        ps.setString(1, it.product());
                        if (it.quantity() == null) ps.setNull(2, Types.INTEGER);
                        else                       ps.setInt(2, it.quantity());
                        if (it.price() == null)    ps.setNull(3, Types.NUMERIC);
                        else                       ps.setBigDecimal(3, it.price());
                        if (it.reorderAt() == null) ps.setNull(4, Types.INTEGER);
                        else                        ps.setInt(4, it.reorderAt());
                        ps.setString(5, user);
                        ps.setLong(6, it.itemId());
                        if (ps.executeUpdate() == 0) {
                            c.rollback();
                            return Response.status(Response.Status.NOT_FOUND)
                                    .entity(new Message("item " + it.itemId()
                                            + " not found (at index " + i + ")")).build();
                        }
                    }
                }
                c.commit();
                return Response.ok(new Message(
                        items.size() + " items updated")).build();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(true);
            }
        }
    }

    static Response validateBulk(List<BulkItemUpdate> items) {
        if (items == null || items.isEmpty()) {
            return bad("body must be a non-empty array");
        }
        if (items.size() > BULK_MAX) {
            return bad("too many items (max " + BULK_MAX + ")");
        }
        for (int i = 0; i < items.size(); i++) {
            BulkItemUpdate it = items.get(i);
            if (it == null || it.itemId() == null) {
                return bad("itemId is required at index " + i);
            }
            if (it.product() == null && it.quantity() == null
                    && it.price() == null && it.reorderAt() == null) {
                return bad("at least one of product, quantity, price, reorderAt"
                        + " must be supplied at index " + i);
            }
            if (it.product() != null && it.product().isEmpty()) {
                return bad("product must be non-empty at index " + i);
            }
            if (it.quantity() != null && it.quantity() < 0) {
                return bad("quantity must be >= 0 at index " + i);
            }
            if (it.price() != null && it.price().signum() < 0) {
                return bad("price must be >= 0 at index " + i);
            }
            if (it.reorderAt() != null && it.reorderAt() < 0) {
                return bad("reorderAt must be >= 0 at index " + i);
            }
        }
        return null;
    }

    @DELETE
    @Path("delete/{product}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response deleteproducts(@PathParam("product") String product) throws SQLException {
        if (product == null || product.isEmpty()) {
            return bad("Product cannot be null or empty");
        }
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO " + TABLE
                             + " (item_id, product, previous_value, op, quantity, price,"
                             + "  reorder_at, changed_by)"
                             + " SELECT item_id, NULL, product, 'delete', quantity, price,"
                             + "        reorder_at, ?"
                             + " FROM " + TABLE
                             + " WHERE is_current AND product = ?")) {
            ps.setString(1, currentUser());
            ps.setString(2, product);
            int rows = ps.executeUpdate();
            if (rows > 0) {
                return Response.ok(
                        new Message("Product: " + product + " removed successfully")).build();
            }
            return notFound("Product not found");
        }
    }

    @POST
    @Path("restore/{product}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response restoreproduct(@PathParam("product") String product) throws SQLException {
        if (product == null || product.isEmpty()) {
            return bad("Product cannot be null or empty");
        }
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO " + TABLE
                             + " (item_id, product, previous_value, op, quantity, price,"
                             + "  reorder_at, changed_by)"
                             + " SELECT item_id, previous_value, NULL, 'restore', quantity, price,"
                             + "        reorder_at, ?"
                             + " FROM " + TABLE
                             + " WHERE is_current AND product IS NULL AND previous_value = ?"
                             + " ORDER BY id DESC LIMIT 1")) {
            ps.setString(1, currentUser());
            ps.setString(2, product);
            int rows = ps.executeUpdate();
            if (rows > 0) {
                return Response.ok(new Message("Product: " + product + " restored")).build();
            }
            return notFound("No deleted product with value " + product);
        }
    }

    @GET
    @Path("history/{product}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response historyFor(@PathParam("product") String product) throws SQLException {
        if (product == null || product.isEmpty()) {
            return bad("Product cannot be null or empty");
        }
        try (Connection c = ds.getConnection()) {
            long itemId;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT item_id FROM " + TABLE
                            + " WHERE product = ? OR previous_value = ?"
                            + " ORDER BY id DESC LIMIT 1")) {
                ps.setString(1, product);
                ps.setString(2, product);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return notFound("No item with value " + product);
                    }
                    itemId = rs.getLong(1);
                }
            }

            List<HistoryEntry> entries = new ArrayList<>();
            int n = 0;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, op, product, previous_value, quantity, price, reorder_at,"
                            + "       changed_at, changed_by"
                            + " FROM " + TABLE + " WHERE item_id = ? ORDER BY id")) {
                ps.setLong(1, itemId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        n++;
                        entries.add(new HistoryEntry(
                                n,
                                rs.getTimestamp("changed_at").toInstant().toString(),
                                rs.getString("op"),
                                rs.getString("previous_value"),
                                rs.getString("product"),
                                rs.getInt("quantity"),
                                rs.getBigDecimal("price"),
                                rs.getInt("reorder_at"),
                                rs.getString("changed_by")));
                    }
                }
            }
            return Response.ok(new HistoryResponse(itemId, entries)).build();
        }
    }

    private static Response bad(String msg) {
        return Response.status(Response.Status.BAD_REQUEST).entity(new Message(msg)).build();
    }

    private static Response notFound(String msg) {
        return Response.status(Response.Status.NOT_FOUND).entity(new Message(msg)).build();
    }
}
