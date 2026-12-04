package com.stack.restdemo.resources;

import java.math.BigDecimal;

public record MyItem(Long itemId, String product, Integer quantity, BigDecimal price,
                     Integer reorderAt) {
}
