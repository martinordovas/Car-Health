package com.carhealth.api.repository;

import com.carhealth.api.domain.VehiclePhoto;
import org.springframework.data.jpa.repository.JpaRepository;

public interface VehiclePhotoRepository extends JpaRepository<VehiclePhoto, Long> {

    void deleteByVehicleId(Long vehicleId);
}
