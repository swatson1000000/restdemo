package com.stack.restdemo.resources;

public record UserHistoryEntry(int seq, String at, String op, String previousValue,
                               String username, Boolean superuser, String changedBy) {
}
