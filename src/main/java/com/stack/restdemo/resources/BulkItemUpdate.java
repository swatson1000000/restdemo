package com.stack.restdemo.resources;

import java.math.BigDecimal;

/**
 * One row in a {@code PUT /api/inventory/bulk} body. Any null field is
 * carried forward via {@code COALESCE} (same partial-update semantics as
 * {@code PUT /api/inventory/update/{product}}); at least one of
 * {@code product}, {@code quantity}, {@code price}, {@code reorderAt}
 * must be non-null for a given item.
 */
public record BulkItemUpdate(
        Long itemId,
        String product,
        Integer quantity,
        BigDecimal price,
        Integer reorderAt) {
}
