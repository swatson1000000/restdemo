package com.stack.restdemo.resources;

import jakarta.validation.constraints.Min;

public record OrderUpdate(@Min(1) Integer quantity) {
}
