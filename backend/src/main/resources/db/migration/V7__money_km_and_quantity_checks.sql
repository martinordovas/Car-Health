-- Reglas de integridad para importes, kilómetros y cantidades.
-- Si una base existente tiene datos inválidos, Flyway falla aquí y hay que
-- corregirlos antes de volver a desplegar; no se modifican datos en silencio.
ALTER TABLE vehicles
    ADD CONSTRAINT ck_vehicles_current_odometer CHECK (current_odometer >= 0);
ALTER TABLE vehicles
    ADD CONSTRAINT ck_vehicles_purchase_price CHECK (purchase_price IS NULL OR purchase_price >= 0);

ALTER TABLE fuel_logs
    ADD CONSTRAINT ck_fuel_odometer CHECK (odometer >= 0);
ALTER TABLE fuel_logs
    ADD CONSTRAINT ck_fuel_liters CHECK (liters > 0);
ALTER TABLE fuel_logs
    ADD CONSTRAINT ck_fuel_price CHECK (price_per_liter > 0);
ALTER TABLE fuel_logs
    ADD CONSTRAINT ck_fuel_total CHECK (total_cost >= 0);
ALTER TABLE fuel_logs
    ADD CONSTRAINT ck_fuel_board_avg CHECK (board_computer_avg IS NULL OR board_computer_avg >= 0);

ALTER TABLE maintenance_rules
    ADD CONSTRAINT ck_rules_interval_km CHECK (interval_km IS NULL OR interval_km > 0);
ALTER TABLE maintenance_rules
    ADD CONSTRAINT ck_rules_interval_months CHECK (interval_months IS NULL OR interval_months > 0);
ALTER TABLE maintenance_rules
    ADD CONSTRAINT ck_rules_baseline_odometer CHECK (baseline_odometer IS NULL OR baseline_odometer >= 0);

ALTER TABLE service_records
    ADD CONSTRAINT ck_service_odometer CHECK (odometer >= 0);
ALTER TABLE service_records
    ADD CONSTRAINT ck_service_total CHECK (total_cost >= 0);
ALTER TABLE service_records
    ADD CONSTRAINT ck_service_labor CHECK (labor_cost >= 0);

ALTER TABLE part_items
    ADD CONSTRAINT ck_part_quantity CHECK (quantity > 0);
ALTER TABLE part_items
    ADD CONSTRAINT ck_part_unit_price CHECK (unit_price >= 0);
