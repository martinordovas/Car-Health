package com.carhealth.api.repository;

import com.carhealth.api.domain.FuelLog;
import com.carhealth.api.repository.projection.ConsumptionPointRow;
import com.carhealth.api.repository.projection.FuelAggregate;
import com.carhealth.api.repository.projection.FuelPeriodTotals;
import com.carhealth.api.repository.projection.MonthlyFuelAggregate;
import com.carhealth.api.repository.projection.PricePointRow;
import com.carhealth.api.repository.projection.StationAggregate;
import com.carhealth.api.repository.projection.StationPriceAggregate;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface FuelLogRepository extends JpaRepository<FuelLog, Long> {

    List<FuelLog> findByVehicleIdOrderByDateDescOdometerDesc(Long vehicleId);

    List<FuelLog> findByVehicleIdOrderByOdometerAsc(Long vehicleId);

    Optional<FuelLog> findFirstByVehicleIdOrderByOdometerDesc(Long vehicleId);

    Optional<FuelLog> findFirstByVehicleIdOrderByDateDescOdometerDesc(Long vehicleId);

    Optional<FuelLog> findByVehicleIdAndClientMutationId(Long vehicleId, String clientMutationId);

    // --- Paginación por cursor -------------------------------------------------

    @Query("""
            select f from FuelLog f
            where f.vehicle.id = :vehicleId
            order by f.date desc, f.odometer desc, f.id desc
            """)
    List<FuelLog> findFirstPage(@Param("vehicleId") Long vehicleId, Pageable pageable);

    @Query("""
            select f from FuelLog f
            where f.vehicle.id = :vehicleId
              and (f.date < :date
                   or (f.date = :date and f.odometer < :odometer)
                   or (f.date = :date and f.odometer = :odometer and f.id < :id))
            order by f.date desc, f.odometer desc, f.id desc
            """)
    List<FuelLog> findPageAfter(
            @Param("vehicleId") Long vehicleId,
            @Param("date") LocalDateTime date,
            @Param("odometer") Integer odometer,
            @Param("id") Long id,
            Pageable pageable);

    @Query("""
            select f from FuelLog f
            where f.vehicle.id = :vehicleId
            order by f.date desc, f.odometer desc, f.id desc
            """)
    List<FuelLog> findRecent(@Param("vehicleId") Long vehicleId, Pageable pageable);

    // --- Agregados para dashboard y estadísticas -------------------------------

    @Query("""
            select new com.carhealth.api.repository.projection.FuelAggregate(
                coalesce(sum(f.totalCost), 0),
                coalesce(sum(f.liters), 0),
                coalesce(sum(f.savingsAmount), 0),
                count(f),
                min(f.odometer))
            from FuelLog f
            where f.vehicle.id = :vehicleId
            """)
    FuelAggregate aggregateByVehicle(@Param("vehicleId") Long vehicleId);

    @Query("""
            select new com.carhealth.api.repository.projection.FuelPeriodTotals(
                coalesce(sum(case when f.date >= :monthStart then f.totalCost else 0 end), 0),
                coalesce(sum(case when f.date >= :last30Start then f.totalCost else 0 end), 0),
                coalesce(sum(case when f.date >= :yearStart then f.savingsAmount else 0 end), 0))
            from FuelLog f
            where f.vehicle.id = :vehicleId
            """)
    FuelPeriodTotals periodTotals(
            @Param("vehicleId") Long vehicleId,
            @Param("monthStart") LocalDateTime monthStart,
            @Param("last30Start") LocalDateTime last30Start,
            @Param("yearStart") LocalDateTime yearStart);

    @Query("""
            select new com.carhealth.api.repository.projection.MonthlyFuelAggregate(
                year(f.date), month(f.date),
                sum(f.totalCost), sum(f.liters), coalesce(sum(f.savingsAmount), 0),
                avg(f.computedConsumption))
            from FuelLog f
            where f.vehicle.id = :vehicleId and f.date >= :from
            group by year(f.date), month(f.date)
            """)
    List<MonthlyFuelAggregate> monthlyAggregates(
            @Param("vehicleId") Long vehicleId,
            @Param("from") LocalDateTime from);

    @Query("""
            select new com.carhealth.api.repository.projection.ConsumptionPointRow(
                f.date, f.odometer, f.computedConsumption)
            from FuelLog f
            where f.vehicle.id = :vehicleId and f.computedConsumption is not null
            order by f.date desc, f.id desc
            """)
    List<ConsumptionPointRow> findRecentConsumptionPoints(
            @Param("vehicleId") Long vehicleId, Pageable pageable);

    Optional<FuelLog> findFirstByVehicleIdAndComputedConsumptionIsNotNullOrderByDateDescOdometerDescIdDesc(
            Long vehicleId);

    @Query("""
            select new com.carhealth.api.repository.projection.PricePointRow(f.date, f.pricePerLiter)
            from FuelLog f
            where f.vehicle.id = :vehicleId
            order by f.date desc, f.id desc
            """)
    List<PricePointRow> findRecentPricePoints(@Param("vehicleId") Long vehicleId, Pageable pageable);

    @Query("""
            select new com.carhealth.api.repository.projection.StationAggregate(
                lower(trim(coalesce(nullif(trim(f.stationLocation), ''), nullif(trim(f.stationName), ''), 'sin-gasolinera'))),
                max(f.stationName),
                max(f.stationLocation),
                count(f),
                sum(f.liters),
                sum(f.totalCost),
                min(f.pricePerLiter),
                coalesce(sum(f.savingsAmount), 0))
            from FuelLog f
            where f.vehicle.id = :vehicleId
            group by lower(trim(coalesce(nullif(trim(f.stationLocation), ''), nullif(trim(f.stationName), ''), 'sin-gasolinera')))
            """)
    List<StationAggregate> stationAggregates(@Param("vehicleId") Long vehicleId);

    /**
     * Último precio por gasolinera usando ROW_NUMBER(), portable entre
     * PostgreSQL y H2 en modo PostgreSQL.
     */
    @Query(value = """
            SELECT station_key, price_per_liter
            FROM (
                SELECT LOWER(TRIM(COALESCE(NULLIF(TRIM(station_location), ''), NULLIF(TRIM(station_name), ''), 'sin-gasolinera'))) AS station_key,
                       price_per_liter,
                       ROW_NUMBER() OVER (
                           PARTITION BY LOWER(TRIM(COALESCE(NULLIF(TRIM(station_location), ''), NULLIF(TRIM(station_name), ''), 'sin-gasolinera')))
                           ORDER BY fuel_date DESC, odometer DESC, id DESC
                       ) AS rn
                FROM fuel_logs
                WHERE vehicle_id = :vehicleId
            ) ranked
            WHERE rn = 1
            """, nativeQuery = true)
    List<Object[]> findLastPricesByStation(@Param("vehicleId") Long vehicleId);

    @Query("""
            select new com.carhealth.api.repository.projection.StationPriceAggregate(
                coalesce(sum(f.pricePerLiter * f.liters), 0),
                coalesce(sum(f.liters), 0))
            from FuelLog f
            where f.vehicle.id = :vehicleId
              and lower(trim(coalesce(nullif(trim(f.stationLocation), ''), nullif(trim(f.stationName), ''), ''))) = :stationKey
            """)
    StationPriceAggregate stationAverage(
            @Param("vehicleId") Long vehicleId,
            @Param("stationKey") String stationKey);

    @Query("""
            select coalesce(sum(f.liters), 0) from FuelLog f
            where f.vehicle.id = :vehicleId and f.odometer > :odometer
            """)
    BigDecimal sumLitersAfter(
            @Param("vehicleId") Long vehicleId,
            @Param("odometer") Integer odometer);

    Optional<FuelLog> findFirstByVehicleIdAndFullTankTrueAndOdometerLessThanOrderByOdometerDescIdDesc(
            Long vehicleId, Integer odometer);
}
