package com.carhealth.api.postgres;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Contenedor PostgreSQL 17 compartido por los tests de integración.
 *
 * <p>Usa la misma imagen que {@code docker-compose.yml} para que la suite
 * valide el esquema, los tipos y las consultas contra el motor real y no solo
 * contra H2. Se arranca una única vez por JVM y Testcontainers (Ryuk) se
 * encarga de pararlo al terminar; así varios tests pueden reutilizar la misma
 * base de datos sin pagar el coste de arrancar un contenedor por clase.</p>
 */
public final class PostgresTestSupport {

    /** Misma versión que el servicio `postgres` de docker-compose.yml. */
    public static final String POSTGRES_IMAGE = "postgres:17-alpine";

    private static final int POSTGRES_PORT = 5432;

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer(DockerImageName.parse(POSTGRES_IMAGE))
                    .withDatabaseName("carhealth")
                    .withUsername("carhealth")
                    .withPassword("carhealth");

    static {
        POSTGRES.start();
    }

    private PostgresTestSupport() {
    }

    /** Registra la conexión del contenedor como datasource del contexto Spring. */
    public static void registerDataSource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
    }

    public static String username() {
        return POSTGRES.getUsername();
    }

    public static String password() {
        return POSTGRES.getPassword();
    }

    /** URL JDBC de otra base de datos dentro del mismo contenedor. */
    public static String jdbcUrlFor(String databaseName) {
        return "jdbc:postgresql://%s:%d/%s"
                .formatted(POSTGRES.getHost(), POSTGRES.getMappedPort(POSTGRES_PORT), databaseName);
    }
}
