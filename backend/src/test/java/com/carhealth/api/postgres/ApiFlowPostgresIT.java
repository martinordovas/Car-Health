package com.carhealth.api.postgres;

import com.carhealth.api.AbstractApiFlowTest;
import com.carhealth.api.RecordingMailConfig;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * El flujo funcional completo de la API contra PostgreSQL 17 real: Flyway,
 * validación del mapeo JPA, tipos NUMERIC/TIMESTAMPTZ, constraints y las
 * consultas que usa la aplicación.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles({"test", "postgres-test"})
@Import(RecordingMailConfig.class)
class ApiFlowPostgresIT extends AbstractApiFlowTest {

    @DynamicPropertySource
    static void postgresDataSource(DynamicPropertyRegistry registry) {
        PostgresTestSupport.registerDataSource(registry);
    }
}
