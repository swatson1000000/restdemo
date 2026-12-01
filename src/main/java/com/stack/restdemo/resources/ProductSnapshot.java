package com.stack.restdemo.resources;

import java.math.BigDecimal;

public record ProductSnapshot(String product, int quantity, BigDecimal price, boolean deleted) {
}
