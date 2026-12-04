package com.stack.restdemo.resources;

public record MyCustomerDetails(Long customerId, String firstName, String lastName,
                                String address, Integer age) {
}
