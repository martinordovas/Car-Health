package com.carhealth.api.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "vehicle_photos")
public class VehiclePhoto {

    @Id
    @Column(name = "vehicle_id")
    private Long vehicleId;

    @Column(name = "content_type", nullable = false, length = 64)
    private String contentType;

    @Column(name = "data_url", nullable = false, length = 1_000_000)
    private String dataUrl;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected VehiclePhoto() {
    }

    public VehiclePhoto(Long vehicleId) {
        this.vehicleId = vehicleId;
    }

    public Long getVehicleId() {
        return vehicleId;
    }

    public String getContentType() {
        return contentType;
    }

    public String getDataUrl() {
        return dataUrl;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void update(String contentType, String dataUrl) {
        this.contentType = contentType;
        this.dataUrl = dataUrl;
        this.updatedAt = Instant.now();
    }
}
