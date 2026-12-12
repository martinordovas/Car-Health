package com.carhealth.api.repository.projection;

import java.math.BigDecimal;

public record StationAggregate(
        String key,
        String name,
        String location,
        Long fills,
        BigDecimal liters,
        BigDecimal spent,
        BigDecimal bestPrice,
        BigDecimal savings) {
}
