package com.carhealth.api.repository.projection;

import com.carhealth.api.domain.ServiceCategory;

import java.math.BigDecimal;

public record CategoryAggregate(
        ServiceCategory category,
        BigDecimal total,
        Long count) {
}
