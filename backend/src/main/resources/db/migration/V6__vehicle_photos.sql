-- La foto deja de vivir en la tabla principal de vehículos.
-- Se conserva el data URL ya validado por la aplicación y sus metadatos.
CREATE TABLE vehicle_photos (
    vehicle_id BIGINT PRIMARY KEY REFERENCES vehicles (id) ON DELETE CASCADE,
    content_type VARCHAR(64) NOT NULL,
    data_url VARCHAR(1000000) NOT NULL,
    updated_at TIMESTAMP(6) WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

INSERT INTO vehicle_photos (vehicle_id, content_type, data_url)
SELECT id,
       CASE
           WHEN photo_data LIKE 'data:image/png;base64,%' THEN 'image/png'
           WHEN photo_data LIKE 'data:image/webp;base64,%' THEN 'image/webp'
           WHEN photo_data LIKE 'data:image/avif;base64,%' THEN 'image/avif'
           ELSE 'image/jpeg'
       END,
       photo_data
FROM vehicles
WHERE photo_data IS NOT NULL;

ALTER TABLE vehicles DROP COLUMN photo_data;
