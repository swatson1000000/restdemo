package com.stack.restdemo.resources;

import java.math.BigDecimal;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

public record ProductCreate(
        @NotBlank String product,
        @Min(0) Integer quantity,
        @DecimalMin("0.0") BigDecimal price,
        @Min(0) Integer reorderAt) {
}
