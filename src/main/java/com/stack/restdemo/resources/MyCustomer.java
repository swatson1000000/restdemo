package com.stack.restdemo.resources;

public record MyCustomer(Long customerId, String firstName, String lastName,
                         int orderCount, int pendingCount, int shippedCount,
                         int cancelledCount) {
}
