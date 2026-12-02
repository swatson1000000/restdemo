package com.stack.restdemo.resources;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

@Path("logout")
public class Logout {

    @Context
    private HttpServletRequest request;

    void setRequest(HttpServletRequest request) {
        this.request = request;
    }

    @POST
    @Produces(MediaType.APPLICATION_JSON)
    public Response logout() {
        HttpSession session = request.getSession(false);
        if (session != null) session.invalidate();
        return Response.ok(new Message("logged out")).build();
    }
}
