package com.stack.restdemo.resources;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record CustomerCreate(
        @NotBlank String firstName,
        @NotBlank String lastName,
        String address,
        @NotNull @Min(0) @Max(150) Integer age) {
}
