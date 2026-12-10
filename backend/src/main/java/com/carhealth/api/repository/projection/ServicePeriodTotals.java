package com.carhealth.api.repository.projection;

import java.math.BigDecimal;

public record ServicePeriodTotals(
        BigDecimal monthSpent,
        BigDecimal last30DaysSpent) {
}
