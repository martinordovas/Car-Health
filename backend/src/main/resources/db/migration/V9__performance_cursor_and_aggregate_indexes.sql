-- Índices para la paginación por cursor y las consultas agregadas de rendimiento.

-- La paginación ordena por fecha, odómetro e id descendente. Sustituimos el
-- índice anterior por uno que cubre también el desempate por id.
DROP INDEX idx_fuel_vehicle_date;
CREATE INDEX idx_fuel_vehicle_cursor
    ON fuel_logs (vehicle_id, fuel_date DESC, odometer DESC, id DESC);

DROP INDEX idx_service_vehicle_order;
CREATE INDEX idx_service_vehicle_cursor
    ON service_records (vehicle_id, service_date DESC, odometer DESC, id DESC);

-- Las reglas se resuelven con una ventana ROW_NUMBER() particionada por regla.
DROP INDEX idx_service_rule_date;
CREATE INDEX idx_service_rule_cursor
    ON service_records (rule_id, service_date DESC, odometer DESC, id DESC);
