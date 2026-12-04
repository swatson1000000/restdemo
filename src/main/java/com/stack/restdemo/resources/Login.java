package com.stack.restdemo.resources;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import javax.sql.DataSource;

import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.FormParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

@Path("login")
public class Login {

    private static final String TABLE = "\"REST\".users";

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

    @POST
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    @Produces(MediaType.APPLICATION_JSON)
    public Response login(@FormParam("username") String username,
                          @FormParam("password") String password) throws SQLException {
        if (username == null || username.isBlank() || password == null || password.isEmpty()) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(new Message("username and password required")).build();
        }
        String submittedHash = md5Hex(password);
        boolean superuser;
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT password, superuser FROM " + TABLE
                             + " WHERE username = ? AND is_current")) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || !submittedHash.equalsIgnoreCase(rs.getString("password"))) {
                    return Response.status(Response.Status.UNAUTHORIZED)
                            .entity(new Message("invalid username or password")).build();
                }
                superuser = rs.getBoolean("superuser");
            }
        }
        HttpSession existing = request.getSession(false);
        if (existing != null) existing.invalidate();
        HttpSession session = request.getSession(true);
        session.setAttribute("username", username);
        session.setAttribute("superuser", superuser);
        return Response.ok(new LoginResponse(username, session.getId())).build();
    }

    private static String md5Hex(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("MD5 not available", e);
        }
    }
}
