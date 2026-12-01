package com.stack.restdemo.resources;

public record Order(Long orderId, Long customerId, Long itemId, Integer quantity,
                    String dateOrdered, String dateShipped, boolean cancelled,
                    String changedAt, String changedBy) {
}
