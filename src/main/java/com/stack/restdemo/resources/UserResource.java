package com.stack.restdemo.resources;

import java.security.Principal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import javax.sql.DataSource;

import jakarta.annotation.Resource;
import jakarta.enterprise.context.Dependent;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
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
import jakarta.ws.rs.core.SecurityContext;

@Path("user")
@Dependent
public class UserResource {

    private static final String TABLE = "\"REST\".users";

    // Snapshot stored in previous_value on update/delete. Carries the password
    // hash forward so restore can rehydrate without knowing the cleartext.
    private static final String SNAPSHOT_JSON =
            "json_build_object("
                    + "'username', username,"
                    + "'password', password,"
                    + "'superuser', superuser)::text";

    @Resource(lookup = "jdbc/steve")
    private DataSource ds;

    @Context
    private SecurityContext security;

    @Context
    private HttpServletRequest request;

    void setDataSource(DataSource ds) {
        this.ds = ds;
    }

    void setSecurityContext(SecurityContext ctx) {
        this.security = ctx;
    }

    void setRequest(HttpServletRequest request) {
        this.request = request;
    }

    private String currentUser() {
        if (security == null) return "anonymous";
        Principal p = security.getUserPrincipal();
        return p == null ? "anonymous" : p.getName();
    }

    private boolean isSessionAuth() {
        return request != null && "session".equals(request.getAttribute("auth.source"));
    }

    // ---- CRUD endpoints -----------------------------------------------------

    @POST
    @Path("add")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response add(@NotNull @Valid UserCreate body) throws SQLException {
        try {
            long userId = addUser(body.username(),
                    body.password(),
                    body.superuser() != null && body.superuser(),
                    currentUser());
            return Response.ok(new User(userId, body.username(),
                    body.superuser() != null && body.superuser())).build();
        } catch (DuplicateUsernameException e) {
            return Response.status(Response.Status.CONFLICT)
                    .entity(new Message("username '" + body.username() + "' already exists"))
                    .build();
        }
    }

    @GET
    @Path("get")
    @Produces(MediaType.APPLICATION_JSON)
    public Response list(
            @QueryParam("q") String q,
            @QueryParam("limit") @DefaultValue("100") int limit,
            @QueryParam("offset") @DefaultValue("0") int offset) throws SQLException {
        if (limit < 1 || limit > 1000) return bad("limit must be between 1 and 1000");
        if (offset < 0)                 return bad("offset must be >= 0");

        ListResult<User> result = listUsers(q, limit, offset);
        return Response.ok(result.rows).header("X-Total-Count", result.total).build();
    }

    @GET
    @Path("get_deleted")
    @Produces(MediaType.APPLICATION_JSON)
    public Response listIncludingDeleted() throws SQLException {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT user_id,"
                             + " COALESCE(username, previous_value::jsonb->>'username'),"
                             + " COALESCE(superuser, (previous_value::jsonb->>'superuser')::boolean),"
                             + " (username IS NULL) AS deleted"
                             + " FROM " + TABLE + " WHERE is_current"
                             + " ORDER BY (username IS NULL), user_id");
             ResultSet rs = ps.executeQuery()) {
            List<UserSnapshot> items = new ArrayList<>();
            while (rs.next()) {
                items.add(new UserSnapshot(
                        rs.getLong(1), rs.getString(2),
                        (Boolean) rs.getObject(3), rs.getBoolean(4)));
            }
            return Response.ok(items).build();
        }
    }

    @PUT
    @Path("update/{userId}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response update(@PathParam("userId") long userId, UserUpdate body) throws SQLException {
        if (body == null
                || (body.username() == null && body.password() == null && body.superuser() == null)) {
            return bad("At least one of username, password, superuser must be supplied");
        }
        if (body.username() != null && body.username().isBlank()) return bad("username must not be blank");
        if (body.password() != null && body.password().isBlank()) return bad("password must not be blank");
        try {
            int rows = updateUser(userId, body.username(), body.password(),
                    body.superuser(), currentUser());
            if (rows > 0) return Response.ok(new Message("User " + userId + " updated")).build();
            return notFound("User " + userId + " not found");
        } catch (DuplicateUsernameException e) {
            return Response.status(Response.Status.CONFLICT)
                    .entity(new Message("username '" + body.username() + "' already exists"))
                    .build();
        }
    }

    @DELETE
    @Path("delete/{userId}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response delete(@PathParam("userId") long userId) throws SQLException {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO " + TABLE
                             + " (user_id, username, password, previous_value, op,"
                             + "  changed_by, superuser)"
                             + " SELECT user_id, NULL, NULL,"
                             + "        " + SNAPSHOT_JSON + ","
                             + "        'delete', ?, superuser"
                             + " FROM " + TABLE
                             + " WHERE is_current AND user_id = ? AND username IS NOT NULL")) {
            ps.setString(1, currentUser());
            ps.setLong(2, userId);
            int rows = ps.executeUpdate();
            if (rows > 0) return Response.ok(new Message("User " + userId + " removed")).build();
            return notFound("User " + userId + " not found");
        }
    }

    @POST
    @Path("restore/{userId}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response restore(@PathParam("userId") long userId) throws SQLException {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO " + TABLE
                             + " (user_id, username, password, previous_value, op,"
                             + "  changed_by, superuser)"
                             + " SELECT user_id,"
                             + "        previous_value::jsonb->>'username',"
                             + "        previous_value::jsonb->>'password',"
                             + "        NULL, 'restore', ?,"
                             + "        (previous_value::jsonb->>'superuser')::boolean"
                             + " FROM " + TABLE
                             + " WHERE is_current AND user_id = ? AND username IS NULL")) {
            ps.setString(1, currentUser());
            ps.setLong(2, userId);
            try {
                int rows = ps.executeUpdate();
                if (rows > 0) return Response.ok(new Message("User " + userId + " restored")).build();
                return notFound("No deleted user with id " + userId);
            } catch (SQLException e) {
                if ("23505".equals(e.getSQLState())) {
                    return Response.status(Response.Status.CONFLICT)
                            .entity(new Message("a current user with that username already exists"))
                            .build();
                }
                throw e;
            }
        }
    }

    @GET
    @Path("history/{userId}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response history(@PathParam("userId") long userId) throws SQLException {
        try (Connection c = ds.getConnection()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM " + TABLE + " WHERE user_id = ? LIMIT 1")) {
                ps.setLong(1, userId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) return notFound("No user with id " + userId);
                }
            }
            List<UserHistoryEntry> entries = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT op, username, superuser, previous_value, changed_at, changed_by"
                            + " FROM " + TABLE + " WHERE user_id = ? ORDER BY id")) {
                ps.setLong(1, userId);
                try (ResultSet rs = ps.executeQuery()) {
                    int n = 0;
                    while (rs.next()) {
                        n++;
                        entries.add(new UserHistoryEntry(
                                n,
                                rs.getTimestamp("changed_at").toInstant().toString(),
                                rs.getString("op"),
                                rs.getString("previous_value"),
                                rs.getString("username"),
                                (Boolean) rs.getObject("superuser"),
                                rs.getString("changed_by")));
                    }
                }
            }
            return Response.ok(new UserHistoryResponse(userId, entries)).build();
        }
    }

    @POST
    @Path("password")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.APPLICATION_JSON)
    public Response passwordChange(@FormParam("currentPassword") String currentPassword,
                                   @FormParam("newPassword") String newPassword) throws SQLException {
        if (!isSessionAuth()) {
            return Response.status(Response.Status.UNAUTHORIZED)
                    .entity(new Message("session login required")).build();
        }
        if (currentPassword == null || currentPassword.isEmpty()) return bad("currentPassword required");
        if (newPassword == null     || newPassword.isEmpty())     return bad("newPassword required");
        if (currentPassword.equals(newPassword)) return bad("newPassword must differ from currentPassword");
        if (changePassword(currentUser(), currentPassword, newPassword) == 0) {
            return Response.status(Response.Status.UNAUTHORIZED)
                    .entity(new Message("current password is incorrect")).build();
        }
        return Response.ok(new Message("password updated")).build();
    }

    // ---- Internal API used by /api/me/* ------------------------------------
    //
    // Thrown when an INSERT trips the partial-unique index on username.
    // Lets the REST handler map 23505 → 409 without dragging SQLState checks
    // into the business-logic callers.
    static final class DuplicateUsernameException extends Exception {
        DuplicateUsernameException(SQLException cause) { super(cause); }
    }

    static final class ListResult<T> {
        final List<T> rows;
        final long total;
        ListResult(List<T> rows, long total) { this.rows = rows; this.total = total; }
    }

    long addUser(String username, String cleartextPassword, boolean superuser, String changedBy)
            throws SQLException, DuplicateUsernameException {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO " + TABLE
                             + " (username, password, op, changed_by, superuser)"
                             + " VALUES (?, md5(?), 'add', ?, ?) RETURNING user_id")) {
            ps.setString(1, username);
            ps.setString(2, cleartextPassword);
            ps.setString(3, changedBy);
            ps.setBoolean(4, superuser);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) throw new DuplicateUsernameException(e);
            throw e;
        }
    }

    ListResult<User> listUsers(String q, int limit, int offset) throws SQLException {
        String like = (q == null || q.isEmpty()) ? null : "%" + q + "%";
        try (Connection c = ds.getConnection()) {
            long total;
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT COUNT(*) FROM " + TABLE
                            + " WHERE is_current AND username IS NOT NULL"
                            + "   AND (CAST(? AS TEXT) IS NULL OR username ILIKE ?)")) {
                ps.setString(1, like);
                ps.setString(2, like);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    total = rs.getLong(1);
                }
            }
            List<User> rows = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT user_id, username, superuser FROM " + TABLE
                            + " WHERE is_current AND username IS NOT NULL"
                            + "   AND (CAST(? AS TEXT) IS NULL OR username ILIKE ?)"
                            + " ORDER BY user_id LIMIT ? OFFSET ?")) {
                ps.setString(1, like);
                ps.setString(2, like);
                ps.setInt(3, limit);
                ps.setInt(4, offset);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        rows.add(new User(rs.getLong(1), rs.getString(2),
                                (Boolean) rs.getObject(3)));
                    }
                }
            }
            return new ListResult<>(rows, total);
        }
    }

    int updateUser(long userId, String username, String cleartextPassword,
                   Boolean superuser, String changedBy)
            throws SQLException, DuplicateUsernameException {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO " + TABLE
                             + " (user_id, username, password, previous_value, op,"
                             + "  changed_by, superuser)"
                             + " SELECT user_id,"
                             + "        COALESCE(?, username),"
                             + "        COALESCE(md5(?), password),"
                             + "        " + SNAPSHOT_JSON + ","
                             + "        'update', ?, COALESCE(?, superuser)"
                             + " FROM " + TABLE
                             + " WHERE is_current AND user_id = ? AND username IS NOT NULL")) {
            ps.setString(1, username);
            ps.setString(2, cleartextPassword);
            ps.setString(3, changedBy);
            if (superuser == null) ps.setNull(4, java.sql.Types.BOOLEAN);
            else                   ps.setBoolean(4, superuser);
            ps.setLong(5, userId);
            try {
                return ps.executeUpdate();
            } catch (SQLException e) {
                if ("23505".equals(e.getSQLState())) throw new DuplicateUsernameException(e);
                throw e;
            }
        }
    }

    /**
     * Verify-and-rotate for the session-user password-change flow. Returns
     * 0 if the current password didn't match (so the caller can emit 401);
     * otherwise appends a new users row with the new hash and returns 1.
     */
    int changePassword(String username, String currentPassword, String newPassword)
            throws SQLException {
        try (Connection c = ds.getConnection()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT 1 FROM " + TABLE
                            + " WHERE is_current AND username = ? AND password = md5(?)")) {
                ps.setString(1, username);
                ps.setString(2, currentPassword);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) return 0;
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO " + TABLE
                            + " (user_id, username, password, previous_value, op,"
                            + "  changed_by, superuser)"
                            + " SELECT user_id, username, md5(?), password, 'update', ?, superuser"
                            + " FROM " + TABLE
                            + " WHERE is_current AND username = ?")) {
                ps.setString(1, newPassword);
                ps.setString(2, username);
                ps.setString(3, username);
                return ps.executeUpdate();
            }
        }
    }

    // ---- small helpers -----------------------------------------------------

    private static Response bad(String msg) {
        return Response.status(Response.Status.BAD_REQUEST).entity(new Message(msg)).build();
    }

    private static Response notFound(String msg) {
        return Response.status(Response.Status.NOT_FOUND).entity(new Message(msg)).build();
    }
}
