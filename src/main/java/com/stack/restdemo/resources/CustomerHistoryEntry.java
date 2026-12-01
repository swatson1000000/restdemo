package com.stack.restdemo.resources;

public record CustomerHistoryEntry(int seq, String at, String op, String previousValue,
                                   String firstName, String lastName, String address,
                                   Integer age, String changedBy) {
}
