package com.stack.restdemo.resources;

import java.math.BigDecimal;

public record Product(String product, Integer quantity, BigDecimal price, Integer reorderAt) {
}
