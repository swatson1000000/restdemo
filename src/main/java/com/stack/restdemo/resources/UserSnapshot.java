package com.stack.restdemo.resources;

public record UserSnapshot(Long userId, String username, Boolean superuser, boolean deleted) {
}
