package com.carhealth.api;

import com.carhealth.api.domain.User;
import com.carhealth.api.domain.Vehicle;
import com.carhealth.api.dto.FuelDtos;
import com.carhealth.api.dto.ServiceDtos;
import com.carhealth.api.repository.FuelLogRepository;
import com.carhealth.api.repository.ServiceRecordRepository;
import com.carhealth.api.repository.UserRepository;
import com.carhealth.api.repository.VehicleRepository;
import com.carhealth.api.service.AnalyticsService;
import com.carhealth.api.service.FuelLogService;
import com.carhealth.api.service.ServiceRecordService;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Comprueba con datos sintéticos que las consultas no crecen con el histórico:
 * dashboard, listados y creación de repostajes mantienen un número acotado de
 * sentencias SQL.
 */
@SpringBootTest
@ActiveProfiles("test")
class PerformanceQueryIntegrationTest {

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private VehicleRepository vehicleRepository;

    @Autowired
    private FuelLogRepository fuelLogRepository;

    @Autowired
    private ServiceRecordRepository serviceRecordRepository;

    @Autowired
    private AnalyticsService analyticsService;

    @Autowired
    private FuelLogService fuelLogService;

    @Autowired
    private ServiceRecordService serviceRecordService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Test
    void paginatesFuelLogsWithCursorAndAccurateTotals() {
        Scenario scenario = seed(45, 0, 0);

        FuelDtos.FuelLogPage first = fuelLogService.list(scenario.vehicleId(), scenario.userId(), null, 20);
        assertThat(first.items()).hasSize(20);
        assertThat(first.hasMore()).isTrue();
        assertThat(first.totals().fillCount()).isEqualTo(45);
        assertThat(first.totals().totalLiters()).isEqualByComparingTo("1800.000");

        FuelDtos.FuelLogPage second = fuelLogService.list(
                scenario.vehicleId(), scenario.userId(), first.nextCursor(), 20);
        assertThat(second.items()).hasSize(20);
        assertThat(second.hasMore()).isTrue();
        assertThat(second.items()).extracting(FuelDtos.FuelLogDto::id)
                .doesNotContainAnyElementsOf(first.items().stream().map(FuelDtos.FuelLogDto::id).toList());

        FuelDtos.FuelLogPage third = fuelLogService.list(
                scenario.vehicleId(), scenario.userId(), second.nextCursor(), 20);
        assertThat(third.items()).hasSize(5);
        assertThat(third.hasMore()).isFalse();
        assertThat(third.nextCursor()).isNull();
    }

    @Test
    void paginatesServiceRecordsWithoutDuplicatingRowsWithParts() {
        Scenario scenario = seed(0, 30, 0);
        for (Long recordId : jdbcTemplate.queryForList(
                "SELECT id FROM service_records WHERE vehicle_id = ?", Long.class, scenario.vehicleId())) {
            jdbcTemplate.update(
                    "INSERT INTO part_items (service_record_id, part_name, quantity, unit_price, updated_at, version) "
                            + "VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, 0)",
                    recordId, "Filtro", 1, 10);
            jdbcTemplate.update(
                    "INSERT INTO part_items (service_record_id, part_name, quantity, unit_price, updated_at, version) "
                            + "VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, 0)",
                    recordId, "Aceite", 2, 15);
        }

        ServiceDtos.ServiceRecordPage first = serviceRecordService.list(
                scenario.vehicleId(), scenario.userId(), null, 12);
        assertThat(first.items()).hasSize(12);
        assertThat(first.hasMore()).isTrue();
        assertThat(first.totalCount()).isEqualTo(30);
        assertThat(first.totalCost()).isEqualByComparingTo("750.00");

        ServiceDtos.ServiceRecordPage second = serviceRecordService.list(
                scenario.vehicleId(), scenario.userId(), first.nextCursor(), 12);
        assertThat(second.items()).hasSize(12);
        assertThat(second.items()).extracting(ServiceDtos.ServiceRecordDto::id)
                .doesNotContainAnyElementsOf(first.items().stream().map(ServiceDtos.ServiceRecordDto::id).toList());
        assertThat(second.items()).allSatisfy(dto -> assertThat(dto.parts()).hasSize(2));
    }

    @Test
    void dashboardAndFuelCreationKeepABoundedQueryCountWithLargeHistory() {
        Scenario scenario = seed(1_000, 400, 40);

        Statistics statistics = statistics();
        statistics.clear();
        analyticsService.dashboard(scenario.vehicleId(), scenario.userId());
        long dashboardQueries = statistics.getPrepareStatementCount();
        assertThat(dashboardQueries)
                .as("El dashboard no debe hacer una consulta por regla ni por registro")
                .isLessThanOrEqualTo(20);

        statistics.clear();
        fuelLogService.create(scenario.vehicleId(), scenario.userId(), new FuelDtos.FuelLogRequest(
                LocalDateTime.now().withNano(0),
                20_100,
                new BigDecimal("40.000"),
                new BigDecimal("1.500"),
                null,
                "Estación nueva",
                "Estación nueva · Madrid",
                true,
                null,
                "perf-create"));
        long createQueries = statistics.getPrepareStatementCount();
        assertThat(createQueries)
                .as("Crear un repostaje no debe cargar todo el histórico")
                .isLessThanOrEqualTo(20);
    }

    private Statistics statistics() {
        return entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
    }

    private Scenario seed(int fuelLogs, int services, int rules) {
        User user = new User("perf-" + UUID.randomUUID() + "@carhealth.test", "hash", "Rendimiento");
        user.setEmailVerified(true);
        user = userRepository.save(user);

        Vehicle vehicle = new Vehicle(user);
        vehicle.setBrand("Seat");
        vehicle.setModel("León");
        vehicle.setYear(2021);
        vehicle.setNickname("Rendimiento");
        vehicle.setCurrentOdometer(20_000);
        vehicle = vehicleRepository.save(vehicle);

        List<Object[]> fuelRows = new ArrayList<>();
        LocalDateTime base = LocalDateTime.now().minusDays(fuelLogs);
        for (int i = 0; i < fuelLogs; i++) {
            int odometer = 10_000 + i;
            fuelRows.add(new Object[]{
                    vehicle.getId(),
                    Timestamp.valueOf(base.plusHours(i)),
                    odometer,
                    new BigDecimal("40.000"),
                    new BigDecimal("1.550"),
                    new BigDecimal("62.00"),
                    "Estación " + (i % 5),
                    "Estación " + (i % 5) + " · Madrid",
                    true,
                    new BigDecimal("6.20")
            });
        }
        if (!fuelRows.isEmpty()) {
            jdbcTemplate.batchUpdate(
                    "INSERT INTO fuel_logs (vehicle_id, fuel_date, odometer, liters, price_per_liter, total_cost, "
                            + "station_name, station_location, is_full_tank, computed_consumption, created_at, updated_at, version) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)",
                    fuelRows);
        }

        List<Object[]> serviceRows = new ArrayList<>();
        for (int i = 0; i < services; i++) {
            serviceRows.add(new Object[]{
                    vehicle.getId(),
                    Date.valueOf(LocalDate.now().minusDays(services - i)),
                    10_000 + i,
                    "PREVENTIVE",
                    "Intervención " + i,
                    new BigDecimal("25.00"),
                    new BigDecimal("25.00"),
                    "WORKSHOP"
            });
        }
        if (!serviceRows.isEmpty()) {
            jdbcTemplate.batchUpdate(
                    "INSERT INTO service_records (vehicle_id, service_date, odometer, category, title, total_cost, "
                            + "labor_cost, performed_by, created_at, updated_at, version) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)",
                    serviceRows);
        }

        List<Object[]> ruleRows = new ArrayList<>();
        for (int i = 0; i < rules; i++) {
            ruleRows.add(new Object[]{
                    vehicle.getId(),
                    "Regla " + i,
                    "regla " + i,
                    "PREVENTIVE",
                    15_000,
                    12,
                    10_000,
                    Date.valueOf(LocalDate.now().minusMonths(12))
            });
        }
        if (!ruleRows.isEmpty()) {
            jdbcTemplate.batchUpdate(
                    "INSERT INTO maintenance_rules (vehicle_id, name, name_key, category, interval_km, "
                            + "interval_months, baseline_odometer, baseline_date, created_at, updated_at, version) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)",
                    ruleRows);
        }

        return new Scenario(user.getId(), vehicle.getId());
    }

    private record Scenario(Long userId, Long vehicleId) {
    }
}
