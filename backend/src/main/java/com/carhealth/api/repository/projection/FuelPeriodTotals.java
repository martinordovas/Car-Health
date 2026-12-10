package com.carhealth.api.repository.projection;

import java.math.BigDecimal;

/**
 * Gastos de combustible del mes en curso, de los últimos 30 días y ahorro
 * acumulado del año, resueltos con una única consulta condicional.
 */
public record FuelPeriodTotals(
        BigDecimal monthSpent,
        BigDecimal last30DaysSpent,
        BigDecimal yearSavings) {
}
