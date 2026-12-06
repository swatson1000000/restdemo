package com.stack.restdemo.resources;

import java.util.List;

public record UserHistoryResponse(long userId, List<UserHistoryEntry> entries) {
    public UserHistoryResponse {
        entries = List.copyOf(entries);
    }
}
