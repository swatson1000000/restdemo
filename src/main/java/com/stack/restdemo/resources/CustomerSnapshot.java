package com.stack.restdemo.resources;

public record CustomerSnapshot(Long customerId, String firstName, String lastName,
                               String address, Integer age, boolean deleted) {
}
