package com.carhealth.api.postgres;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Comprueba que las migraciones Flyway se aplican de verdad en PostgreSQL 17:
 * desde cero y sobre una base de datos que ya tiene datos, que es el escenario
 * real de cualquier despliegue con usuarios existentes.
 */
class FlywayMigrationIT extends AbstractPostgresIT {

    private static final String MIGRATION_LOCATION = "classpath:db/migration";

    @Autowired
    private Flyway flyway;

    @Autowired
    private DataSource dataSource;

    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUpJdbcTemplate() {
        jdbcTemplate = new JdbcTemplate(dataSource);
    }

    @Test
    void appliesEveryMigrationOnAFreshDatabase() {
        MigrationInfo[] applied = flyway.info().applied();

        assertThat(applied)
                .extracting((MigrationInfo info) -> info.getVersion().getVersion())
                .containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9");
        assertThat(applied).allMatch(info -> info.getState() == MigrationState.SUCCESS);
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("9");
        assertThat(flyway.info().pending()).isEmpty();

        // Falla si una migración ya aplicada se editó (checksum distinto) o si
        // el repositorio y la base de datos han divergido.
        flyway.validate();
    }

    @Test
    void createsTheSchemaWithProductionTypesIndexesAndConstraints() {
        // Tipos exactos que H2 no reproduce: NUMERIC con escala, TIMESTAMPTZ y
        // VARCHAR de gran tamaño.
        assertThat(columnType("fuel_logs", "liters")).isEqualTo("numeric(8,3)");
        assertThat(columnType("fuel_logs", "price_per_liter")).isEqualTo("numeric(7,3)");
        assertThat(columnType("fuel_logs", "total_cost")).isEqualTo("numeric(10,2)");
        assertThat(columnType("fuel_logs", "board_computer_avg")).isEqualTo("numeric(5,2)");
        assertThat(columnType("vehicles", "purchase_price")).isEqualTo("numeric(12,2)");
        assertThat(columnType("vehicle_photos", "data_url")).isEqualTo("character varying(1000000)");
        assertThat(columnExists("vehicles", "photo_data")).isFalse();
        assertThat(columnType("vehicles", "updated_at")).isEqualTo("timestamp(6) with time zone");
        assertThat(columnType("vehicles", "version")).isEqualTo("bigint");
        assertThat(columnType("audit_log", "created_at")).isEqualTo("timestamp(6) with time zone");
        assertThat(columnType("users", "created_at")).isEqualTo("timestamp(6) with time zone");
        assertThat(columnType("refresh_tokens", "expires_at")).isEqualTo("timestamp(6) with time zone");
        assertThat(columnType("service_records", "service_date")).isEqualTo("date");
        assertThat(columnType("users", "id")).isEqualTo("bigint");
        assertThat(isIdentityColumn("users", "id")).isTrue();
        assertThat(isIdentityColumn("fuel_logs", "id")).isTrue();

        assertThat(indexesOf("fuel_logs"))
                .contains("idx_fuel_vehicle_cursor", "idx_fuel_vehicle_odo")
                .doesNotContain("idx_fuel_vehicle_date");
        assertThat(indexesOf("service_records"))
                .contains("idx_service_rule_cursor", "idx_service_vehicle_cursor")
                .doesNotContain("idx_service_rule_date", "idx_service_vehicle_order", "idx_service_vehicle_date");
        assertThat(indexesOf("maintenance_rules")).contains("uk_rules_vehicle_name_key");
        assertThat(indexesOf("audit_log"))
                .contains("idx_audit_entity", "idx_audit_user", "idx_audit_created");
        assertThat(indexesOf("auth_events"))
                .contains("idx_auth_events_user", "idx_auth_events_created", "idx_auth_events_type");
        assertThat(indexesOf("refresh_tokens"))
                .contains("idx_refresh_user", "idx_refresh_family", "idx_refresh_expires");

        assertThat(constraintsOf("users")).contains("uk_users_email");
        assertThat(constraintsOf("vehicles"))
                .contains("ck_vehicles_current_odometer", "ck_vehicles_purchase_price");
        assertThat(constraintsOf("service_records"))
                .contains("ck_service_category", "ck_service_performed_by",
                        "ck_service_odometer", "ck_service_total", "ck_service_labor",
                        "uk_service_vehicle_client_mutation")
                .doesNotContain("uk_service_client_mutation");
        assertThat(constraintsOf("fuel_logs"))
                .contains("uk_fuel_vehicle_client_mutation", "ck_fuel_odometer", "ck_fuel_liters",
                        "ck_fuel_price", "ck_fuel_total", "ck_fuel_board_avg")
                .doesNotContain("uk_fuel_client_mutation");
        assertThat(constraintsOf("maintenance_rules"))
                .contains("ck_rules_interval_km", "ck_rules_interval_months", "ck_rules_baseline_odometer");
        assertThat(constraintsOf("part_items"))
                .contains("ck_part_quantity", "ck_part_unit_price");

        // Las FK tienen que borrar en cascada igual que asume la aplicación.
        assertThat(deleteRulesOf("fuel_logs")).containsExactly("CASCADE");
        assertThat(deleteRulesOf("service_records")).contains("CASCADE");
        assertThat(deleteRulesOf("part_items")).containsExactly("CASCADE");
        assertThat(deleteRulesOf("vehicle_photos")).containsExactly("CASCADE");
    }

    @Test
    void migratesAnExistingDatabaseWithDataWithoutLosingIt() throws SQLException {
        String database = "carhealth_upgrade_" + UUID.randomUUID().toString().substring(0, 8);
        createDatabase(database);

        // 1. Esquema antiguo (hasta V2), el que tendría una instalación previa.
        Flyway.configure()
                .dataSource(PostgresTestSupport.jdbcUrlFor(database), username(), password())
                .locations(MIGRATION_LOCATION)
                .target("2")
                .load()
                .migrate();

        BigDecimal liters = new BigDecimal("42.750");
        String legacyPhoto = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAAB";
        long userId;
        long vehicleId;
        long fuelLogId;
        long firstRuleId;
        long duplicateRuleId;
        try (Connection connection = connect(database)) {
            userId = insertReturningId(connection,
                    "INSERT INTO users (email, password_hash, display_name) VALUES (?, ?, ?) RETURNING id",
                    "legacy-" + UUID.randomUUID() + "@carhealth.test", "{noop}legacy", "Usuario heredado");
            vehicleId = insertReturningId(connection,
                    "INSERT INTO vehicles (user_id, brand, model, model_year, current_odometer, photo_data) "
                            + "VALUES (?, ?, ?, ?, ?, ?) RETURNING id",
                    userId, "Seat", "Ibiza", 2019, 50000, legacyPhoto);
            fuelLogId = insertReturningId(connection,
                    "INSERT INTO fuel_logs (vehicle_id, fuel_date, odometer, liters, price_per_liter, total_cost, client_mutation_id) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING id",
                    vehicleId, Timestamp.valueOf(LocalDateTime.now().withNano(0)), 50000,
                    liters, new BigDecimal("1.550"), new BigDecimal("66.26"), "legacy-mutation");
            firstRuleId = insertReturningId(connection,
                    "INSERT INTO maintenance_rules (vehicle_id, name) VALUES (?, ?) RETURNING id",
                    vehicleId, "Aceite");
            duplicateRuleId = insertReturningId(connection,
                    "INSERT INTO maintenance_rules (vehicle_id, name) VALUES (?, ?) RETURNING id",
                    vehicleId, "aceite");
        }

        // 2. Migración a la última versión sobre esos datos.
        MigrateResult upgrade = Flyway.configure()
                .dataSource(PostgresTestSupport.jdbcUrlFor(database), username(), password())
                .locations(MIGRATION_LOCATION)
                .load()
                .migrate();

        assertThat(upgrade.success).isTrue();
        assertThat(upgrade.migrationsExecuted).isEqualTo(7);
        assertThat(upgrade.targetSchemaVersion).isEqualTo("9");

        // 3. Los datos siguen ahí y las columnas nuevas tienen sus valores por defecto.
        try (Connection connection = connect(database)) {
            assertThat(queryInt(connection, "SELECT token_version FROM users WHERE id = ?", userId)).isZero();
            assertThat(queryBoolean(connection, "SELECT email_verified FROM users WHERE id = ?", userId)).isFalse();
            assertThat(queryString(connection, "SELECT brand FROM vehicles WHERE id = ?", vehicleId)).isEqualTo("Seat");
            assertThat(queryInt(connection, "SELECT version FROM vehicles WHERE id = ?", vehicleId)).isZero();
            assertThat(queryString(connection, "SELECT updated_at::text FROM vehicles WHERE id = ?", vehicleId))
                    .isNotBlank();
            assertThat(tableExists(connection, "audit_log")).isTrue();
            long auditId = insertReturningId(connection,
                    "INSERT INTO audit_log (entity_type, entity_id, user_id, action, changed_fields) "
                            + "VALUES (?, ?, ?, ?, ?) RETURNING id",
                    "VEHICLE", vehicleId, userId, "CREATE", "{}");
            assertThat(auditId).isPositive();
            assertThat(columnExists(connection, "vehicles", "photo_data")).isFalse();
            assertThat(queryString(connection,
                    "SELECT content_type FROM vehicle_photos WHERE vehicle_id = ?", vehicleId)).isEqualTo("image/png");
            assertThat(queryString(connection,
                    "SELECT data_url FROM vehicle_photos WHERE vehicle_id = ?", vehicleId)).isEqualTo(legacyPhoto);
            assertThat(queryBigDecimal(connection, "SELECT liters FROM fuel_logs WHERE id = ?", fuelLogId))
                    .isEqualTo(liters);
            assertThat(queryString(connection, "SELECT client_mutation_id FROM fuel_logs WHERE id = ?", fuelLogId))
                    .isEqualTo("legacy-mutation");

            // V5 conserva las dos reglas duplicadas y renombra la segunda.
            assertThat(queryInt(connection,
                    "SELECT COUNT(*) FROM maintenance_rules WHERE vehicle_id = ?", vehicleId)).isEqualTo(2);
            assertThat(queryString(connection, "SELECT name_key FROM maintenance_rules WHERE id = ?", firstRuleId))
                    .isEqualTo("aceite");
            assertThat(queryString(connection, "SELECT name FROM maintenance_rules WHERE id = ?", duplicateRuleId))
                    .contains(" (" + duplicateRuleId + ")");
            assertThat(queryString(connection, "SELECT name_key FROM maintenance_rules WHERE id = ?", duplicateRuleId))
                    .startsWith("aceite (");

            // Tras V4 la misma clave de idempotencia puede repetirse en otro vehículo.
            long secondVehicleId = insertReturningId(connection,
                    "INSERT INTO vehicles (user_id, brand, model, model_year, current_odometer) "
                            + "VALUES (?, ?, ?, ?, ?) RETURNING id",
                    userId, "Toyota", "Corolla", 2020, 30000);
            long secondFuelLogId = insertReturningId(connection,
                    "INSERT INTO fuel_logs (vehicle_id, fuel_date, odometer, liters, price_per_liter, total_cost, client_mutation_id) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING id",
                    secondVehicleId, Timestamp.valueOf(LocalDateTime.now().withNano(0)), 30000,
                    new BigDecimal("35.000"), new BigDecimal("1.600"), new BigDecimal("56.00"),
                    "legacy-mutation");
            assertThat(secondFuelLogId).isPositive();

            assertThat(tableExists(connection, "refresh_tokens")).isTrue();
            assertThat(tableExists(connection, "password_reset_tokens")).isTrue();
            assertThat(tableExists(connection, "auth_events")).isTrue();

            // Las tablas nuevas son utilizables tras migrar datos existentes.
            long eventId = insertReturningId(connection,
                    "INSERT INTO auth_events (user_id, email, event_type) VALUES (?, ?, ?) RETURNING id",
                    userId, "legacy@carhealth.test", "LOGIN");
            assertThat(eventId).isPositive();
        }
    }

    private String columnType(String table, String column) {
        return jdbcTemplate.queryForObject("""
                SELECT format_type(attribute.atttypid, attribute.atttypmod)
                FROM pg_attribute attribute
                JOIN pg_class relation ON relation.oid = attribute.attrelid
                JOIN pg_namespace namespace ON namespace.oid = relation.relnamespace
                WHERE namespace.nspname = 'public'
                  AND relation.relname = ?
                  AND attribute.attname = ?
                """, String.class, table, column);
    }

    private boolean columnExists(String table, String column) {
        Boolean exists = jdbcTemplate.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM information_schema.columns
                    WHERE table_schema = 'public' AND table_name = ? AND column_name = ?
                )
                """, Boolean.class, table, column);
        return Boolean.TRUE.equals(exists);
    }

    private boolean isIdentityColumn(String table, String column) {
        Boolean identity = jdbcTemplate.queryForObject("""
                SELECT is_identity = 'YES'
                FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = ? AND column_name = ?
                """, Boolean.class, table, column);
        return Boolean.TRUE.equals(identity);
    }

    private List<String> indexesOf(String table) {
        return jdbcTemplate.queryForList("""
                SELECT indexname FROM pg_indexes
                WHERE schemaname = 'public' AND tablename = ?
                """, String.class, table);
    }

    private List<String> constraintsOf(String table) {
        return jdbcTemplate.queryForList("""
                SELECT conname FROM pg_constraint
                WHERE conrelid = ?::regclass
                """, String.class, "public." + table);
    }

    private List<String> deleteRulesOf(String table) {
        return jdbcTemplate.queryForList("""
                SELECT rc.delete_rule
                FROM information_schema.referential_constraints rc
                JOIN information_schema.table_constraints tc
                  ON tc.constraint_schema = rc.constraint_schema
                 AND tc.constraint_name = rc.constraint_name
                WHERE tc.table_schema = 'public'
                  AND tc.table_name = ?
                """, String.class, table);
    }

    private void createDatabase(String database) throws SQLException {
        try (Connection connection = connect("carhealth");
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + database);
        }
    }

    private Connection connect(String database) throws SQLException {
        return DriverManager.getConnection(
                PostgresTestSupport.jdbcUrlFor(database), username(), password());
    }

    private String username() {
        return PostgresTestSupport.username();
    }

    private String password() {
        return PostgresTestSupport.password();
    }

    private long insertReturningId(Connection connection, String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < values.length; index++) {
                statement.setObject(index + 1, values[index]);
            }
            try (ResultSet resultSet = statement.executeQuery()) {
                assertThat(resultSet.next()).isTrue();
                return resultSet.getLong(1);
            }
        }
    }

    private int queryInt(Connection connection, String sql, Object value) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, value);
            try (ResultSet resultSet = statement.executeQuery()) {
                assertThat(resultSet.next()).isTrue();
                return resultSet.getInt(1);
            }
        }
    }

    private boolean queryBoolean(Connection connection, String sql, Object value) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, value);
            try (ResultSet resultSet = statement.executeQuery()) {
                assertThat(resultSet.next()).isTrue();
                return resultSet.getBoolean(1);
            }
        }
    }

    private String queryString(Connection connection, String sql, Object value) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, value);
            try (ResultSet resultSet = statement.executeQuery()) {
                assertThat(resultSet.next()).isTrue();
                return resultSet.getString(1);
            }
        }
    }

    private BigDecimal queryBigDecimal(Connection connection, String sql, Object value) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, value);
            try (ResultSet resultSet = statement.executeQuery()) {
                assertThat(resultSet.next()).isTrue();
                return resultSet.getBigDecimal(1);
            }
        }
    }

    private boolean columnExists(Connection connection, String table, String column) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT EXISTS (
                    SELECT 1 FROM information_schema.columns
                    WHERE table_schema = 'public' AND table_name = ? AND column_name = ?
                )
                """)) {
            statement.setString(1, table);
            statement.setString(2, column);
            try (ResultSet resultSet = statement.executeQuery()) {
                assertThat(resultSet.next()).isTrue();
                return resultSet.getBoolean(1);
            }
        }
    }

    private boolean tableExists(Connection connection, String table) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT EXISTS (
                    SELECT 1 FROM information_schema.tables
                    WHERE table_schema = 'public' AND table_name = ?
                )
                """)) {
            statement.setString(1, table);
            try (ResultSet resultSet = statement.executeQuery()) {
                assertThat(resultSet.next()).isTrue();
                return resultSet.getBoolean(1);
            }
        }
    }
}
