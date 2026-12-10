package com.carhealth.api.repository;

import com.carhealth.api.domain.ServiceRecord;
import com.carhealth.api.repository.projection.CategoryAggregate;
import com.carhealth.api.repository.projection.MonthlyServiceAggregate;
import com.carhealth.api.repository.projection.ServiceActivity;
import com.carhealth.api.repository.projection.ServiceAggregate;
import com.carhealth.api.repository.projection.ServicePeriodTotals;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface ServiceRecordRepository extends JpaRepository<ServiceRecord, Long> {

    @EntityGraph(attributePaths = {"parts", "rule"})
    List<ServiceRecord> findByVehicleIdOrderByDateDescOdometerDesc(Long vehicleId);

    @EntityGraph(attributePaths = {"parts", "rule"})
    Optional<ServiceRecord> findByVehicleIdAndClientMutationId(Long vehicleId, String clientMutationId);

    @EntityGraph(attributePaths = {"rule"})
    List<ServiceRecord> findByVehicleIdOrderByDateAscOdometerAsc(Long vehicleId);

    @EntityGraph(attributePaths = {"parts", "rule"})
    Optional<ServiceRecord> findFirstByRuleIdOrderByDateDescOdometerDesc(Long ruleId);

    // --- Paginación por cursor -------------------------------------------------

    @Query("""
            select s.id from ServiceRecord s
            where s.vehicle.id = :vehicleId
            order by s.date desc, s.odometer desc, s.id desc
            """)
    List<Long> findFirstPageIds(@Param("vehicleId") Long vehicleId, Pageable pageable);

    @Query("""
            select s.id from ServiceRecord s
            where s.vehicle.id = :vehicleId
              and (s.date < :date
                   or (s.date = :date and s.odometer < :odometer)
                   or (s.date = :date and s.odometer = :odometer and s.id < :id))
            order by s.date desc, s.odometer desc, s.id desc
            """)
    List<Long> findPageAfterIds(
            @Param("vehicleId") Long vehicleId,
            @Param("date") LocalDate date,
            @Param("odometer") Integer odometer,
            @Param("id") Long id,
            Pageable pageable);

    @EntityGraph(attributePaths = {"parts", "rule"})
    @Query("select distinct s from ServiceRecord s where s.id in :ids")
    List<ServiceRecord> findWithDetailsByIds(@Param("ids") List<Long> ids);

    @Query("""
            select s.id from ServiceRecord s
            where s.vehicle.id = :vehicleId
            order by s.date desc, s.odometer desc, s.id desc
            """)
    List<Long> findRecentIds(@Param("vehicleId") Long vehicleId, Pageable pageable);

    // --- Agregados para dashboard y estadísticas -------------------------------

    @Query("""
            select new com.carhealth.api.repository.projection.ServiceAggregate(
                coalesce(sum(s.totalCost), 0),
                count(s),
                min(s.odometer))
            from ServiceRecord s
            where s.vehicle.id = :vehicleId
            """)
    ServiceAggregate aggregateByVehicle(@Param("vehicleId") Long vehicleId);

    @Query("""
            select new com.carhealth.api.repository.projection.ServicePeriodTotals(
                coalesce(sum(case when s.date >= :monthStart then s.totalCost else 0 end), 0),
                coalesce(sum(case when s.date >= :last30Start then s.totalCost else 0 end), 0))
            from ServiceRecord s
            where s.vehicle.id = :vehicleId
            """)
    ServicePeriodTotals periodTotals(
            @Param("vehicleId") Long vehicleId,
            @Param("monthStart") LocalDate monthStart,
            @Param("last30Start") LocalDate last30Start);

    @Query("""
            select new com.carhealth.api.repository.projection.MonthlyServiceAggregate(
                year(s.date), month(s.date), sum(s.totalCost))
            from ServiceRecord s
            where s.vehicle.id = :vehicleId and s.date >= :from
            group by year(s.date), month(s.date)
            """)
    List<MonthlyServiceAggregate> monthlyAggregates(
            @Param("vehicleId") Long vehicleId,
            @Param("from") LocalDate from);

    @Query("""
            select new com.carhealth.api.repository.projection.CategoryAggregate(
                s.category, sum(s.totalCost), count(s))
            from ServiceRecord s
            where s.vehicle.id = :vehicleId
            group by s.category
            """)
    List<CategoryAggregate> categoryAggregates(@Param("vehicleId") Long vehicleId);

    /**
     * Última intervención de cada regla en una sola consulta. Evita el N+1 de
     * consultar la última intervención regla a regla.
     */
    @Query(value = """
            SELECT rule_id, service_date, odometer, title
            FROM (
                SELECT sr.rule_id,
                       sr.service_date,
                       sr.odometer,
                       sr.title,
                       ROW_NUMBER() OVER (
                           PARTITION BY sr.rule_id
                           ORDER BY sr.service_date DESC, sr.odometer DESC, sr.id DESC
                       ) AS rn
                FROM service_records sr
                WHERE sr.vehicle_id = :vehicleId
                  AND sr.rule_id IS NOT NULL
            ) ranked
            WHERE rn = 1
            """, nativeQuery = true)
    List<Object[]> findLatestServicesByRule(@Param("vehicleId") Long vehicleId);

    @Query("""
            select new com.carhealth.api.repository.projection.ServiceActivity(
                s.id, s.date, s.title, s.category, s.performedBy, s.totalCost)
            from ServiceRecord s
            where s.vehicle.id = :vehicleId
            order by s.date desc, s.odometer desc, s.id desc
            """)
    List<ServiceActivity> findRecentActivity(@Param("vehicleId") Long vehicleId, Pageable pageable);
}
