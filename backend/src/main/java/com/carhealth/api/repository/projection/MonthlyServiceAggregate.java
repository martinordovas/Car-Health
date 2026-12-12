package com.carhealth.api.repository.projection;

import java.math.BigDecimal;

public record MonthlyServiceAggregate(
        Integer year,
        Integer month,
        BigDecimal spent) {
}
