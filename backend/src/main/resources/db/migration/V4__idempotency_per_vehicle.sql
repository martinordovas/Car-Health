-- La idempotencia offline es por vehículo, no global.
-- Dos usuarios o dos vehículos pueden generar el mismo client_mutation_id.
ALTER TABLE fuel_logs DROP CONSTRAINT uk_fuel_client_mutation;
ALTER TABLE service_records DROP CONSTRAINT uk_service_client_mutation;

ALTER TABLE fuel_logs
    ADD CONSTRAINT uk_fuel_vehicle_client_mutation UNIQUE (vehicle_id, client_mutation_id);
ALTER TABLE service_records
    ADD CONSTRAINT uk_service_vehicle_client_mutation UNIQUE (vehicle_id, client_mutation_id);
