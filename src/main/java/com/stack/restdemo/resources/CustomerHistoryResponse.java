package com.stack.restdemo.resources;

import java.util.List;

public record CustomerHistoryResponse(long customerId, List<CustomerHistoryEntry> entries) {
    public CustomerHistoryResponse {
        entries = List.copyOf(entries);
    }
}
