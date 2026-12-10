package com.carhealth.api.repository.projection;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record ConsumptionPointRow(
        LocalDateTime date,
        Integer odometer,
        BigDecimal value) {
}
