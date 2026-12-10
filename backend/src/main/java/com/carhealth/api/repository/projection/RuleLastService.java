package com.carhealth.api.repository.projection;

import java.time.LocalDate;

public record RuleLastService(
        Long ruleId,
        LocalDate date,
        Integer odometer,
        String title) {
}
