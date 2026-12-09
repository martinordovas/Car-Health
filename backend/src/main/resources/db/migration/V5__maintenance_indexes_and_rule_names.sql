-- Índices para las consultas del plan y del historial.
CREATE INDEX idx_service_rule_date
    ON service_records (rule_id, service_date DESC, odometer DESC);
CREATE INDEX idx_service_vehicle_order
    ON service_records (vehicle_id, service_date DESC, odometer DESC);
DROP INDEX idx_service_vehicle_date;

-- Nombre normalizado para impedir reglas duplicadas por vehículo sin depender
-- de índices funcionales, que no son portables entre H2 y PostgreSQL.
ALTER TABLE maintenance_rules ADD COLUMN name_key VARCHAR(120);

-- Renombra los duplicados existentes conservando todas las reglas. El primero
-- por id mantiene el nombre; el resto recibe un sufijo con su id.
UPDATE maintenance_rules r
SET name = SUBSTRING(r.name, 1, 95) || ' (' || CAST(r.id AS VARCHAR) || ')'
WHERE EXISTS (
    SELECT 1
    FROM maintenance_rules other
    WHERE other.vehicle_id = r.vehicle_id
      AND LOWER(TRIM(other.name)) = LOWER(TRIM(r.name))
      AND other.id < r.id
);

UPDATE maintenance_rules SET name_key = LOWER(TRIM(name));
ALTER TABLE maintenance_rules ALTER COLUMN name_key SET NOT NULL;

CREATE UNIQUE INDEX uk_rules_vehicle_name_key
    ON maintenance_rules (vehicle_id, name_key);
