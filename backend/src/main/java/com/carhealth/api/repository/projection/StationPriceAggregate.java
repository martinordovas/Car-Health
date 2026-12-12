package com.carhealth.api.repository.projection;

import java.math.BigDecimal;

public record StationPriceAggregate(
        BigDecimal weightedPrice,
        BigDecimal liters) {
}
