package com.carhealth.api;

import com.carhealth.api.config.DemoDataSeeder;
import com.carhealth.api.service.AuthCookieService;
import com.carhealth.api.service.RefreshTokenService;
import com.carhealth.api.service.UnconfiguredMailSender;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SecurityDefaultsTest {

    @Test
    void demoDataIsRejectedOutsideDevOrTest() {
        assertThatThrownBy(() -> new DemoDataSeeder(
                null, null, null, null, null, null, new MockEnvironment()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DEMO_DATA");
    }

    @Test
    void demoDataIsAllowedInDev() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("dev");

        assertThatCode(() -> new DemoDataSeeder(
                null, null, null, null, null, null, environment))
                .doesNotThrowAnyException();
    }

    @Test
    void mailDisabledIsRejectedOutsideDevOrTest() {
        assertThatThrownBy(UnconfiguredMailSender::new)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MAIL_ENABLED");
    }

    @Test
    void refreshCookieIsHttpOnlySecureAndScopedToAuthEndpoints() {
        AuthCookieService cookies = new AuthCookieService(
                new RefreshTokenService(null, null, 30), true);

        assertThat(cookies.create("raw-token").toString())
                .contains("Secure")
                .contains("HttpOnly")
                .contains("SameSite=Strict")
                .contains("Path=/api/v1/auth");
        assertThat(cookies.clear().toString()).contains("Max-Age=0");
    }
}
