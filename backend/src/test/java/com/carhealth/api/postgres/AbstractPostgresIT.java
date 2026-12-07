package com.carhealth.api.postgres;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Base de los tests de integración que levantan la aplicación contra el
 * PostgreSQL 17 de {@link PostgresTestSupport}.
 *
 * <p>El contexto usa el mismo perfil que la suite H2 más {@code postgres-test},
 * de modo que Flyway aplica las migraciones reales y Hibernate valida el mapeo
 * JPA ({@code ddl-auto: validate}) contra el motor de producción.</p>
 */
@SpringBootTest
@ActiveProfiles({"test", "postgres-test"})
public abstract class AbstractPostgresIT {

    @DynamicPropertySource
    static void postgresDataSource(DynamicPropertyRegistry registry) {
        PostgresTestSupport.registerDataSource(registry);
    }
}
