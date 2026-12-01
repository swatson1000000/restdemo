package com.stack.restdemo.resources;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record OrderCreate(
        @NotNull @Min(1) Long customerId,
        @NotNull @Min(1) Long itemId,
        @NotNull @Min(1) Integer quantity) {
}
