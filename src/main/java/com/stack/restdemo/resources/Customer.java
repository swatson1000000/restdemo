package com.stack.restdemo.resources;

public record Customer(Long customerId, String firstName, String lastName,
                       String address, Integer age) {
}
