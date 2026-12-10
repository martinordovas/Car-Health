package com.carhealth.api.repository.projection;

import com.carhealth.api.domain.PerformedBy;
import com.carhealth.api.domain.ServiceCategory;

import java.math.BigDecimal;
import java.time.LocalDate;

public record ServiceActivity(
        Long id,
        LocalDate date,
        String title,
        ServiceCategory category,
        PerformedBy performedBy,
        BigDecimal totalCost) {
}
