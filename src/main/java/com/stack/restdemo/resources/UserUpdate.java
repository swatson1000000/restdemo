package com.stack.restdemo.resources;

public record UserUpdate(String username, String password, Boolean superuser) {
}
