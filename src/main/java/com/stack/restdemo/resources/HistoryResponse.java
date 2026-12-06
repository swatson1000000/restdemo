package com.stack.restdemo.resources;

import java.util.List;

public record HistoryResponse(long itemId, List<HistoryEntry> entries) {
    public HistoryResponse {
        entries = List.copyOf(entries);
    }
}
