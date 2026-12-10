package com.carhealth.api.repository.projection;

import java.math.BigDecimal;

public record MonthlyFuelAggregate(
        Integer year,
        Integer month,
        BigDecimal spent,
        BigDecimal liters,
        BigDecimal savings,
        Double avgConsumption) {
}
