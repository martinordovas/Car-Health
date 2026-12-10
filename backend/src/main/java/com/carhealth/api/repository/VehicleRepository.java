package com.carhealth.api.repository;

import com.carhealth.api.domain.Vehicle;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface VehicleRepository extends JpaRepository<Vehicle, Long> {

    List<Vehicle> findByUserIdOrderByCreatedAtAsc(Long userId);

    Optional<Vehicle> findByIdAndUserId(Long id, Long userId);

    /**
     * Bloquea la fila del vehículo durante la transacción. Se usa para
     * serializar las creaciones idempotentes de repostajes e intervenciones
     * del mismo vehículo y evitar que dos reintentos concurrentes choquen
     * contra la unique de client_mutation_id.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select vehicle from Vehicle vehicle where vehicle.id = :id and vehicle.user.id = :userId")
    Optional<Vehicle> findByIdAndUserIdForUpdate(@Param("id") Long id, @Param("userId") Long userId);
}
