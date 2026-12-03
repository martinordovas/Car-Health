package com.carhealth.api.security;

import com.carhealth.api.domain.User;
import io.jsonwebtoken.ExpiredJwtException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtServiceTest {

    @Test
    void failsToStartWithoutSecretOutsideDevOrTest() {
        assertThatThrownBy(() -> new JwtService("", 15, new MockEnvironment()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWT_SECRET");
    }

    @Test
    void rejectsAnExplicitSecretShorterThan32BytesEvenInDev() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("dev");

        assertThatThrownBy(() -> new JwtService("demasiado-corto", 15, environment))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWT_SECRET");
    }

    @Test
    void generatesAnEphemeralSecretOnlyInDevAndKeepsTokenVersion() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("dev");
        JwtService service = new JwtService("", 15, environment);

        User user = new User("driver@carhealth.test", "hash", "Driver");
        ReflectionTestUtils.setField(user, "id", 42L);
        user.incrementTokenVersion();
        user.incrementTokenVersion();

        JwtService.ParsedAccessToken parsed = service.parseAccessToken(service.generate(user));

        assertThat(parsed.userId()).isEqualTo(42L);
        assertThat(parsed.tokenVersion()).isEqualTo(2);
        assertThat(service.getAccessExpirationSeconds()).isEqualTo(900);
    }

    @Test
    void rejectsExpiredAccessTokens() {
        JwtService service = new JwtService(
                "carhealth-test-secret-with-enough-length-for-hmac-sha-2026",
                15,
                new MockEnvironment(),
                Clock.fixed(Instant.now().minus(30, ChronoUnit.MINUTES), ZoneOffset.UTC));

        User user = new User("driver@carhealth.test", "hash", "Driver");
        ReflectionTestUtils.setField(user, "id", 7L);
        String expiredToken = service.generate(user);

        assertThatThrownBy(() -> service.parseAccessToken(expiredToken))
                .isInstanceOf(ExpiredJwtException.class);
    }
}
