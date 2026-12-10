package com.carhealth.api.postgres;

import com.carhealth.api.domain.FuelLog;
import com.carhealth.api.domain.PartItem;
import com.carhealth.api.domain.PerformedBy;
import com.carhealth.api.domain.RefreshToken;
import com.carhealth.api.domain.ServiceCategory;
import com.carhealth.api.domain.ServiceRecord;
import com.carhealth.api.domain.User;
import com.carhealth.api.domain.Vehicle;
import com.carhealth.api.repository.FuelLogRepository;
import com.carhealth.api.repository.RefreshTokenRepository;
import com.carhealth.api.repository.ServiceRecordRepository;
import com.carhealth.api.repository.UserRepository;
import com.carhealth.api.repository.VehicleRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.RollbackException;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Persistencia y consultas críticas contra PostgreSQL 17 real. Cubre lo que H2
 * no garantiza: precisión de NUMERIC, instantes con zona horaria, constraints,
 * borrado en cascada y las consultas que sostienen las estadísticas.
 */
class PostgresPersistenceIT extends AbstractPostgresIT {

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private VehicleRepository vehicleRepository;

    @Autowired
    private FuelLogRepository fuelLogRepository;

    @Autowired
    private ServiceRecordRepository serviceRecordRepository;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUpJdbcTemplate() {
        jdbcTemplate = new JdbcTemplate(dataSource);
    }

    @Test
    void roundTripsDecimalsAndInstantsWithProductionPrecision() {
        User user = createUser();
        Vehicle vehicle = createVehicle(user);
        LocalDateTime fuelDate = LocalDateTime.now().minusDays(1).withNano(0);

        FuelLog fuelLog = new FuelLog(vehicle);
        fuelLog.setDate(fuelDate);
        fuelLog.setOdometer(1050);
        fuelLog.setLiters(new BigDecimal("40.125"));
        fuelLog.setPricePerLiter(new BigDecimal("1.599"));
        fuelLog.setTotalCost(new BigDecimal("64.15"));
        fuelLog.setBoardComputerAvg(new BigDecimal("6.20"));
        fuelLog.setClientMutationId("pg-decimal-" + UUID.randomUUID());
        fuelLogRepository.saveAndFlush(fuelLog);

        FuelLog reloaded = fuelLogRepository.findById(fuelLog.getId()).orElseThrow();

        // BigDecimal.equals compara también la escala: valida NUMERIC(8,3), etc.
        assertThat(reloaded.getLiters()).isEqualTo(new BigDecimal("40.125"));
        assertThat(reloaded.getPricePerLiter()).isEqualTo(new BigDecimal("1.599"));
        assertThat(reloaded.getTotalCost()).isEqualTo(new BigDecimal("64.15"));
        assertThat(reloaded.getBoardComputerAvg()).isEqualTo(new BigDecimal("6.20"));
        assertThat(reloaded.getDate()).isEqualTo(fuelDate);

        User reloadedUser = userRepository.findById(user.getId()).orElseThrow();
        // TIMESTAMPTZ(6) redondea al microsegundo: la lectura puede diferir como
        // máximo 1 µs de Instant.now(), pero nunca conservar los nanosegundos.
        Duration drift = Duration.between(user.getCreatedAt(), reloadedUser.getCreatedAt()).abs();
        assertThat(drift).isLessThanOrEqualTo(Duration.ofNanos(1_000));
        assertThat(reloadedUser.getTokenVersion()).isZero();

        FuelLog newer = new FuelLog(vehicle);
        newer.setDate(fuelDate.plusDays(1));
        newer.setOdometer(1200);
        newer.setLiters(new BigDecimal("35.500"));
        newer.setPricePerLiter(new BigDecimal("1.649"));
        newer.setTotalCost(new BigDecimal("58.54"));
        fuelLogRepository.saveAndFlush(newer);

        assertThat(fuelLogRepository.findByVehicleIdOrderByOdometerAsc(vehicle.getId()))
                .extracting(FuelLog::getOdometer)
                .containsExactly(1050, 1200);
        assertThat(fuelLogRepository.findFirstByVehicleIdOrderByOdometerDesc(vehicle.getId()))
                .get()
                .extracting(FuelLog::getTotalCost)
                .isEqualTo(new BigDecimal("58.54"));
    }

    @Test
    void rejectsDuplicatedClientMutationIds() {
        Vehicle vehicle = createVehicle(createUser());
        String clientMutationId = "pg-duplicate-" + UUID.randomUUID();

        insertFuelLog(vehicle.getId(), clientMutationId);

        assertThatThrownBy(() -> insertFuelLog(vehicle.getId(), clientMutationId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uk_fuel_vehicle_client_mutation");
    }

    @Test
    void allowsTheSameClientMutationIdOnDifferentVehicles() {
        Vehicle first = createVehicle(createUser());
        Vehicle second = createVehicle(createUser());
        String clientMutationId = "pg-shared-" + UUID.randomUUID();

        insertFuelLog(first.getId(), clientMutationId);
        insertFuelLog(second.getId(), clientMutationId);

        assertThat(fuelLogRepository.findByVehicleIdAndClientMutationId(first.getId(), clientMutationId))
                .isPresent();
        assertThat(fuelLogRepository.findByVehicleIdAndClientMutationId(second.getId(), clientMutationId))
                .isPresent();
    }

    @Test
    void enforcesUniqueMaintenanceRuleNamesPerVehicle() {
        Vehicle first = createVehicle(createUser());
        Vehicle second = createVehicle(createUser());

        jdbcTemplate.update("INSERT INTO maintenance_rules (vehicle_id, name, name_key) VALUES (?, ?, ?)",
                first.getId(), "Aceite", "aceite");

        assertThatThrownBy(() -> jdbcTemplate.update(
                        "INSERT INTO maintenance_rules (vehicle_id, name, name_key) VALUES (?, ?, ?)",
                        first.getId(), "aceite", "aceite"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uk_rules_vehicle_name_key");

        jdbcTemplate.update("INSERT INTO maintenance_rules (vehicle_id, name, name_key) VALUES (?, ?, ?)",
                second.getId(), "Aceite", "aceite");

        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM maintenance_rules WHERE vehicle_id IN (?, ?)",
                Integer.class, first.getId(), second.getId());
        assertThat(count).isEqualTo(2);
    }

    @Test
    void detectsConcurrentVehicleUpdatesWithOptimisticLocking() {
        Vehicle vehicle = createVehicle(createUser());
        EntityManager first = entityManagerFactory.createEntityManager();
        EntityManager second = entityManagerFactory.createEntityManager();
        try {
            first.getTransaction().begin();
            second.getTransaction().begin();

            Vehicle firstCopy = first.find(Vehicle.class, vehicle.getId());
            Vehicle secondCopy = second.find(Vehicle.class, vehicle.getId());
            firstCopy.setNickname("Primero");
            secondCopy.setNickname("Segundo");

            first.getTransaction().commit();
            assertThatThrownBy(() -> second.getTransaction().commit())
                    .isInstanceOf(RollbackException.class)
                    .hasCauseInstanceOf(OptimisticLockException.class);
        } finally {
            if (first.getTransaction().isActive()) {
                first.getTransaction().rollback();
            }
            if (second.getTransaction().isActive()) {
                second.getTransaction().rollback();
            }
            first.close();
            second.close();
        }

        Vehicle reloaded = vehicleRepository.findById(vehicle.getId()).orElseThrow();
        assertThat(reloaded.getNickname()).isEqualTo("Primero");
        assertThat(reloaded.getVersion()).isEqualTo(1L);
    }

    @Test
    void enforcesServiceRecordCheckConstraints() {
        Vehicle vehicle = createVehicle(createUser());

        assertThatThrownBy(() -> jdbcTemplate.update("""
                        INSERT INTO service_records
                            (vehicle_id, service_date, odometer, category, title, performed_by)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """,
                        vehicle.getId(), Date.valueOf(LocalDate.now()), 1000,
                        "INVALID_CATEGORY", "Categoría inválida", "WORKSHOP"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_service_category");

        assertThatThrownBy(() -> jdbcTemplate.update("""
                        INSERT INTO service_records
                            (vehicle_id, service_date, odometer, category, title, performed_by)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """,
                        vehicle.getId(), Date.valueOf(LocalDate.now()), 1000,
                        "PREVENTIVE", "Taller inválido", "FRIEND"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_service_performed_by");
    }

    @Test
    void enforcesMoneyKmAndQuantityCheckConstraints() {
        User user = createUser();
        Vehicle vehicle = createVehicle(user);
        ServiceRecord record = new ServiceRecord(vehicle);
        record.setDate(LocalDate.now());
        record.setOdometer(1000);
        record.setCategory(ServiceCategory.PREVENTIVE);
        record.setTitle("Registro válido");
        record.setPerformedBy(PerformedBy.WORKSHOP);
        serviceRecordRepository.saveAndFlush(record);

        LocalDateTime now = LocalDateTime.now().withNano(0);
        assertCheckViolation("ck_vehicles_current_odometer", () -> jdbcTemplate.update(
                "INSERT INTO vehicles (user_id, brand, model, model_year, current_odometer) VALUES (?, ?, ?, ?, ?)",
                user.getId(), "Seat", "Ibiza", 2020, -1));
        assertCheckViolation("ck_vehicles_purchase_price", () -> jdbcTemplate.update(
                "UPDATE vehicles SET purchase_price = -1 WHERE id = ?", vehicle.getId()));

        assertCheckViolation("ck_fuel_odometer", () -> jdbcTemplate.update("""
                INSERT INTO fuel_logs (vehicle_id, fuel_date, odometer, liters, price_per_liter, total_cost)
                VALUES (?, ?, ?, ?, ?, ?)
                """, vehicle.getId(), Timestamp.valueOf(now), -1,
                new BigDecimal("40.000"), new BigDecimal("1.500"), new BigDecimal("60.00")));
        assertCheckViolation("ck_fuel_liters", () -> jdbcTemplate.update("""
                INSERT INTO fuel_logs (vehicle_id, fuel_date, odometer, liters, price_per_liter, total_cost)
                VALUES (?, ?, ?, ?, ?, ?)
                """, vehicle.getId(), Timestamp.valueOf(now), 1000,
                BigDecimal.ZERO, new BigDecimal("1.500"), new BigDecimal("60.00")));
        assertCheckViolation("ck_fuel_price", () -> jdbcTemplate.update("""
                INSERT INTO fuel_logs (vehicle_id, fuel_date, odometer, liters, price_per_liter, total_cost)
                VALUES (?, ?, ?, ?, ?, ?)
                """, vehicle.getId(), Timestamp.valueOf(now), 1000,
                new BigDecimal("40.000"), BigDecimal.ZERO, new BigDecimal("60.00")));
        assertCheckViolation("ck_fuel_total", () -> jdbcTemplate.update("""
                INSERT INTO fuel_logs (vehicle_id, fuel_date, odometer, liters, price_per_liter, total_cost)
                VALUES (?, ?, ?, ?, ?, ?)
                """, vehicle.getId(), Timestamp.valueOf(now), 1000,
                new BigDecimal("40.000"), new BigDecimal("1.500"), new BigDecimal("-1.00")));
        assertCheckViolation("ck_fuel_board_avg", () -> jdbcTemplate.update("""
                INSERT INTO fuel_logs (vehicle_id, fuel_date, odometer, liters, price_per_liter, total_cost, board_computer_avg)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, vehicle.getId(), Timestamp.valueOf(now), 1000,
                new BigDecimal("40.000"), new BigDecimal("1.500"), new BigDecimal("60.00"), new BigDecimal("-1.00")));

        assertCheckViolation("ck_rules_interval_km", () -> jdbcTemplate.update(
                "INSERT INTO maintenance_rules (vehicle_id, name, name_key, interval_km) VALUES (?, ?, ?, ?)",
                vehicle.getId(), "Regla km", "regla km", 0));
        assertCheckViolation("ck_rules_interval_months", () -> jdbcTemplate.update(
                "INSERT INTO maintenance_rules (vehicle_id, name, name_key, interval_months) VALUES (?, ?, ?, ?)",
                vehicle.getId(), "Regla meses", "regla meses", 0));
        assertCheckViolation("ck_rules_baseline_odometer", () -> jdbcTemplate.update(
                "INSERT INTO maintenance_rules (vehicle_id, name, name_key, baseline_odometer) VALUES (?, ?, ?, ?)",
                vehicle.getId(), "Regla base", "regla base", -1));

        assertCheckViolation("ck_service_odometer", () -> jdbcTemplate.update("""
                INSERT INTO service_records (vehicle_id, service_date, odometer, category, title, performed_by)
                VALUES (?, ?, ?, ?, ?, ?)
                """, vehicle.getId(), Date.valueOf(LocalDate.now()), -1, "PREVENTIVE", "Odómetro negativo", "WORKSHOP"));
        assertCheckViolation("ck_service_total", () -> jdbcTemplate.update("""
                INSERT INTO service_records (vehicle_id, service_date, odometer, category, title, performed_by, total_cost)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, vehicle.getId(), Date.valueOf(LocalDate.now()), 1000, "PREVENTIVE", "Total negativo", "WORKSHOP",
                new BigDecimal("-1.00")));
        assertCheckViolation("ck_service_labor", () -> jdbcTemplate.update("""
                INSERT INTO service_records (vehicle_id, service_date, odometer, category, title, performed_by, labor_cost)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, vehicle.getId(), Date.valueOf(LocalDate.now()), 1000, "PREVENTIVE", "Mano de obra negativa", "WORKSHOP",
                new BigDecimal("-1.00")));

        assertCheckViolation("ck_part_quantity", () -> jdbcTemplate.update("""
                INSERT INTO part_items (service_record_id, part_name, quantity, unit_price)
                VALUES (?, ?, ?, ?)
                """, record.getId(), "Pieza", BigDecimal.ZERO, new BigDecimal("10.00")));
        assertCheckViolation("ck_part_unit_price", () -> jdbcTemplate.update("""
                INSERT INTO part_items (service_record_id, part_name, quantity, unit_price)
                VALUES (?, ?, ?, ?)
                """, record.getId(), "Pieza", BigDecimal.ONE, new BigDecimal("-1.00")));
    }

    @Test
    void cascadesVehicleDeletionInTheDatabase() {
        User user = createUser();
        Vehicle vehicle = createVehicle(user);

        FuelLog fuelLog = new FuelLog(vehicle);
        fuelLog.setDate(LocalDateTime.now().withNano(0));
        fuelLog.setOdometer(1000);
        fuelLog.setLiters(new BigDecimal("40.000"));
        fuelLog.setPricePerLiter(new BigDecimal("1.500"));
        fuelLog.setTotalCost(new BigDecimal("60.00"));
        fuelLogRepository.saveAndFlush(fuelLog);

        ServiceRecord serviceRecord = new ServiceRecord(vehicle);
        serviceRecord.setDate(LocalDate.now());
        serviceRecord.setOdometer(1000);
        serviceRecord.setCategory(ServiceCategory.PREVENTIVE);
        serviceRecord.setTitle("Cambio de aceite");
        serviceRecord.setPerformedBy(PerformedBy.WORKSHOP);
        PartItem part = new PartItem("Filtro de aceite");
        serviceRecord.addPart(part);
        serviceRecordRepository.saveAndFlush(serviceRecord);

        jdbcTemplate.update("INSERT INTO maintenance_rules (vehicle_id, name, name_key) VALUES (?, ?, ?)",
                vehicle.getId(), "Aceite cada 15.000 km", "aceite cada 15.000 km");

        vehicleRepository.deleteById(vehicle.getId());

        assertThat(fuelLogRepository.findById(fuelLog.getId())).isEmpty();
        assertThat(serviceRecordRepository.findById(serviceRecord.getId())).isEmpty();
        assertThat(count("SELECT count(*) FROM part_items WHERE service_record_id = ?", serviceRecord.getId()))
                .isZero();
        assertThat(count("SELECT count(*) FROM maintenance_rules WHERE vehicle_id = ?", vehicle.getId()))
                .isZero();
        assertThat(count("SELECT count(*) FROM fuel_logs WHERE vehicle_id = ?", vehicle.getId()))
                .isZero();
    }

    @Test
    void revokesRefreshTokenFamiliesAndPurgesExpiredTokens() {
        User user = createUser();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        String familyId = UUID.randomUUID().toString();

        RefreshToken first = refreshTokenRepository.save(new RefreshToken(
                user.getId(), tokenHash(), familyId, now.plusSeconds(3600), null, "127.0.0.1", "JUnit"));
        RefreshToken rotated = refreshTokenRepository.save(new RefreshToken(
                user.getId(), tokenHash(), familyId, now.plusSeconds(3600), first.getId(), "127.0.0.1", "JUnit"));
        RefreshToken otherFamily = refreshTokenRepository.save(new RefreshToken(
                user.getId(), tokenHash(), UUID.randomUUID().toString(), now.plusSeconds(3600), null, null, null));
        RefreshToken expired = refreshTokenRepository.save(new RefreshToken(
                user.getId(), tokenHash(), UUID.randomUUID().toString(), now.minusSeconds(60), null, null, null));

        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.executeWithoutResult(status -> {
            assertThat(refreshTokenRepository.revokeFamily(familyId, now)).isEqualTo(2);
            assertThat(refreshTokenRepository.deleteExpiredBefore(now)).isGreaterThanOrEqualTo(1);
        });

        assertThat(refreshTokenRepository.findById(first.getId()))
                .get()
                .extracting(RefreshToken::getRevokedAt)
                .isEqualTo(now);
        assertThat(refreshTokenRepository.findById(rotated.getId()))
                .get()
                .extracting(RefreshToken::getRevokedAt)
                .isEqualTo(now);
        assertThat(refreshTokenRepository.findById(otherFamily.getId()))
                .get()
                .extracting(RefreshToken::getRevokedAt)
                .isNull();
        assertThat(refreshTokenRepository.findById(expired.getId())).isEmpty();
    }

    @Test
    void loadsServiceRecordsWithTheirParts() {
        Vehicle vehicle = createVehicle(createUser());

        ServiceRecord serviceRecord = new ServiceRecord(vehicle);
        serviceRecord.setDate(LocalDate.now().minusDays(2));
        serviceRecord.setOdometer(1100);
        serviceRecord.setCategory(ServiceCategory.PREVENTIVE);
        serviceRecord.setTitle("Cambio de aceite");
        serviceRecord.setPerformedBy(PerformedBy.WORKSHOP);
        serviceRecord.setLaborCost(new BigDecimal("30.00"));
        serviceRecord.setTotalCost(new BigDecimal("80.00"));

        PartItem oil = new PartItem("Aceite 5W30");
        oil.setQuantity(new BigDecimal("2.00"));
        oil.setUnitPrice(new BigDecimal("15.00"));
        serviceRecord.addPart(oil);
        PartItem filter = new PartItem("Filtro de aceite");
        filter.setQuantity(new BigDecimal("1.00"));
        filter.setUnitPrice(new BigDecimal("20.00"));
        serviceRecord.addPart(filter);
        serviceRecordRepository.saveAndFlush(serviceRecord);

        ServiceRecord loaded = serviceRecordRepository
                .findByVehicleIdOrderByDateDescOdometerDesc(vehicle.getId())
                .getFirst();

        assertThat(loaded.getTitle()).isEqualTo("Cambio de aceite");
        assertThat(Hibernate.isInitialized(loaded.getParts())).isTrue();
        assertThat(loaded.getParts())
                .extracting(PartItem::getPartName)
                .containsExactly("Aceite 5W30", "Filtro de aceite");
        assertThat(loaded.getParts().getFirst().getQuantity()).isEqualTo(new BigDecimal("2.00"));
    }

    private void assertCheckViolation(String constraint, Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining(constraint);
    }

    private User createUser() {
        return userRepository.save(new User(
                "pg-" + UUID.randomUUID() + "@carhealth.test", "{noop}password", "PostgreSQL"));
    }

    private Vehicle createVehicle(User user) {
        Vehicle vehicle = new Vehicle(user);
        vehicle.setBrand("Seat");
        vehicle.setModel("León");
        vehicle.setYear(2021);
        vehicle.setCurrentOdometer(1000);
        return vehicleRepository.save(vehicle);
    }

    private void insertFuelLog(long vehicleId, String clientMutationId) {
        jdbcTemplate.update("""
                        INSERT INTO fuel_logs
                            (vehicle_id, fuel_date, odometer, liters, price_per_liter, total_cost, client_mutation_id)
                        VALUES (?, ?, ?, ?, ?, ?, ?)
                        """,
                vehicleId, Timestamp.valueOf(LocalDateTime.now().withNano(0)), 1000,
                new BigDecimal("40.000"), new BigDecimal("1.500"), new BigDecimal("60.00"),
                clientMutationId);
    }

    private String tokenHash() {
        return UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", "");
    }

    private int count(String sql, Object value) {
        Integer result = jdbcTemplate.queryForObject(sql, Integer.class, value);
        return result == null ? 0 : result;
    }
}
