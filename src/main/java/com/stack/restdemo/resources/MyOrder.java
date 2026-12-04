package com.stack.restdemo.resources;

public record MyOrder(Long orderId, Long itemId, String itemName, Integer quantity,
                      Integer inStock,
                      String dateOrdered, String dateShipped, boolean cancelled) {
}
