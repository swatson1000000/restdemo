package com.stack.restdemo.resources;

import java.math.BigDecimal;

public record HistoryEntry(int seq, String at, String op, String from, String to,
                           int quantity, BigDecimal price, int reorderAt, String changedBy) {
}
