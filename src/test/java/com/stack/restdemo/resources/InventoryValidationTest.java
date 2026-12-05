package com.stack.restdemo.resources;

import java.math.BigDecimal;
import java.util.List;

import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Covers the input-validation branches of {@link Inventory} that return a
 * BAD_REQUEST response before touching the injected DataSource.
 * Bean-Validation triggered failures (null/empty body, @NotBlank on add) are
 * exercised via the ExceptionMapper in integration/regression tests.
 */
class InventoryValidationTest {

    private final Inventory resource = new Inventory();

    private static void assertMessage(String expected, Response r) {
        Object entity = r.getEntity();
        Message m = assertInstanceOf(Message.class, entity);
        assertEquals(expected, m.message());
    }

    @Test
    void deleteRejectsNullProduct() throws Exception {
        Response r = resource.deleteproducts(null);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("Product cannot be null or empty", r);
    }

    @Test
    void deleteRejectsEmptyProduct() throws Exception {
        Response r = resource.deleteproducts("");
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("Product cannot be null or empty", r);
    }

    @Test
    void restoreRejectsNullProduct() throws Exception {
        Response r = resource.restoreproduct(null);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("Product cannot be null or empty", r);
    }

    @Test
    void restoreRejectsEmptyProduct() throws Exception {
        Response r = resource.restoreproduct("");
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("Product cannot be null or empty", r);
    }

    @Test
    void historyRejectsNullProduct() throws Exception {
        Response r = resource.historyFor(null);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("Product cannot be null or empty", r);
    }

    @Test
    void historyRejectsEmptyProduct() throws Exception {
        Response r = resource.historyFor("");
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("Product cannot be null or empty", r);
    }

    @Test
    void updateRejectsNullOldProduct() throws Exception {
        Response r = resource.updateproduct(null, new Product("new", null, null, null));
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("Path product is required", r);
    }

    @Test
    void updateRejectsEmptyOldProduct() throws Exception {
        Response r = resource.updateproduct("", new Product("new", null, null, null));
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("Path product is required", r);
    }

    @Test
    void updateRejectsNullBody() throws Exception {
        Response r = resource.updateproduct("old", null);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("At least one of product, quantity, price, reorderAt must be supplied", r);
    }

    @Test
    void updateRejectsAllNullFields() throws Exception {
        Response r = resource.updateproduct("old", new Product(null, null, null, null));
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("At least one of product, quantity, price, reorderAt must be supplied", r);
    }

    @Test
    void updateRejectsEmptyNewProduct() throws Exception {
        Response r = resource.updateproduct("old", new Product("", null, null, null));
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("product in body must be non-empty", r);
    }

    @Test
    void updateRejectsNegativeReorderAt() throws Exception {
        Response r = resource.updateproduct("old", new Product(null, null, null, -1));
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("reorderAt must be >= 0", r);
    }

    @Test
    void getRejectsInvalidLimit() throws Exception {
        Response r = resource.getproducts(null, 0, 0);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("limit must be between 1 and 1000", r);
    }

    @Test
    void getRejectsNegativeOffset() throws Exception {
        Response r = resource.getproducts(null, 10, -1);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("offset must be >= 0", r);
    }

    @Test
    void lowStockRejectsInvalidLimit() throws Exception {
        Response r = resource.lowStock(0, 0);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("limit must be between 1 and 1000", r);
    }

    @Test
    void lowStockRejectsNegativeOffset() throws Exception {
        Response r = resource.lowStock(10, -1);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("offset must be >= 0", r);
    }

    @Test
    void bulkRejectsNull() {
        Response r = Inventory.validateBulk(null);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("body must be a non-empty array", r);
    }

    @Test
    void bulkRejectsEmptyList() {
        Response r = Inventory.validateBulk(List.of());
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("body must be a non-empty array", r);
    }

    @Test
    void bulkRejectsNullItemId() {
        Response r = Inventory.validateBulk(List.of(
                new BulkItemUpdate(null, null, 1, null, null)));
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("itemId is required at index 0", r);
    }

    @Test
    void bulkRejectsAllNullFields() {
        Response r = Inventory.validateBulk(List.of(
                new BulkItemUpdate(1L, null, null, null, null)));
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("at least one of product, quantity, price, reorderAt"
                + " must be supplied at index 0", r);
    }

    @Test
    void bulkRejectsEmptyProduct() {
        Response r = Inventory.validateBulk(List.of(
                new BulkItemUpdate(1L, "", null, null, null)));
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("product must be non-empty at index 0", r);
    }

    @Test
    void bulkRejectsNegativeQuantity() {
        Response r = Inventory.validateBulk(List.of(
                new BulkItemUpdate(1L, null, -1, null, null)));
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("quantity must be >= 0 at index 0", r);
    }

    @Test
    void bulkRejectsNegativePrice() {
        Response r = Inventory.validateBulk(List.of(
                new BulkItemUpdate(1L, null, null, new BigDecimal("-0.01"), null)));
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("price must be >= 0 at index 0", r);
    }

    @Test
    void bulkRejectsNegativeReorderAt() {
        Response r = Inventory.validateBulk(List.of(
                new BulkItemUpdate(1L, null, null, null, -5)));
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("reorderAt must be >= 0 at index 0", r);
    }

    @Test
    void bulkReportsOffendingIndex() {
        Response r = Inventory.validateBulk(List.of(
                new BulkItemUpdate(1L, null, 5, null, null),
                new BulkItemUpdate(2L, null, -1, null, null)));
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("quantity must be >= 0 at index 1", r);
    }

    @Test
    void bulkAcceptsValidList() {
        Response r = Inventory.validateBulk(List.of(
                new BulkItemUpdate(1L, null, 5, null, null),
                new BulkItemUpdate(2L, "widget", null, new BigDecimal("1.99"), 10)));
        assertNull(r, "a valid bulk list must return null (no short-circuit response)");
    }

    @Test
    void bulkRejectsOversizedList() {
        java.util.ArrayList<BulkItemUpdate> big = new java.util.ArrayList<>();
        for (int i = 0; i <= Inventory.BULK_MAX; i++) {
            big.add(new BulkItemUpdate((long) i, null, 1, null, null));
        }
        Response r = Inventory.validateBulk(big);
        assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), r.getStatus());
        assertMessage("too many items (max " + Inventory.BULK_MAX + ")", r);
    }
}
