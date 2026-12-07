package com.carhealth.api;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * Suite rápida sobre H2 en memoria, el perfil que usan el desarrollo local y
 * la mayoría de tests. El mismo flujo se ejecuta contra PostgreSQL 17 real en
 * {@code com.carhealth.api.postgres.ApiFlowPostgresIT}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RecordingMailConfig.class)
class ApiFlowIntegrationTest extends AbstractApiFlowTest {
}
