package com.carhealth.api.repository.projection;

import java.math.BigDecimal;

/**
 * Totales agregados de combustible de un vehículo. Se calcula en la base de
 * datos para no cargar el histórico completo en memoria.
 */
public record FuelAggregate(
        BigDecimal spent,
        BigDecimal liters,
        BigDecimal savings,
        Long fills,
        Integer minOdometer) {
}
