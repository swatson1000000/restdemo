package com.stack.restdemo.resources;

import jakarta.validation.constraints.NotBlank;

public record UserCreate(
        @NotBlank String username,
        @NotBlank String password,
        Boolean superuser) {
}
