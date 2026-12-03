package com.carhealth.api;

import com.carhealth.api.domain.AuthEvent;
import com.carhealth.api.repository.AuthEventRepository;
import com.carhealth.api.service.AuthCookieService;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RecordingMailConfig.class)
class AuthSecurityIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private RecordingMailConfig.RecordingVerificationEmailSender emailSender;

    @Autowired
    private AuthEventRepository authEventRepository;

    @Test
    void loginReturnsShortAccessTokenAndHttpOnlyRefreshCookie() throws Exception {
        String email = uniqueEmail("cookie");
        Session session = registerAndVerify(email, "password123");

        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(email, "password123")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expiresInSeconds").value(900))
                .andExpect(jsonPath("$.user.email").value(email))
                .andReturn();

        String setCookie = login.getResponse().getHeader(HttpHeaders.SET_COOKIE);
        assertThat(setCookie)
                .contains("HttpOnly")
                .contains("SameSite=Strict")
                .contains("Path=/api/v1/auth")
                .doesNotContain("Secure");

        String accessToken = JsonPath.read(login.getResponse().getContentAsString(), "$.token");
        String payload = new String(
                Base64.getUrlDecoder().decode(accessToken.split("\\.")[1]),
                StandardCharsets.UTF_8);
        long issuedAt = ((Number) JsonPath.read(payload, "$.iat")).longValue();
        long expiresAt = ((Number) JsonPath.read(payload, "$.exp")).longValue();
        assertThat(expiresAt - issuedAt).isEqualTo(900);
        assertThat(((Number) JsonPath.read(payload, "$.ver")).intValue()).isZero();
        assertThat(session.accessToken()).isNotBlank();
    }

    @Test
    void refreshRotatesTheTokenAndReuseRevokesTheWholeFamily() throws Exception {
        Session session = registerAndVerify(uniqueEmail("rotate"), "password123");

        MvcResult refreshed = mockMvc.perform(post("/api/v1/auth/refresh").cookie(session.refreshCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andReturn();
        Cookie rotatedCookie = refreshed.getResponse().getCookie(AuthCookieService.REFRESH_COOKIE);
        assertThat(rotatedCookie).isNotNull();
        assertThat(rotatedCookie.getValue()).isNotEqualTo(session.refreshCookie().getValue());

        // Reutilizar un token ya rotado debe revocar toda la familia.
        mockMvc.perform(post("/api/v1/auth/refresh").cookie(session.refreshCookie()))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/auth/refresh").cookie(rotatedCookie))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void changePasswordInvalidatesAccessAndRefreshTokens() throws Exception {
        String email = uniqueEmail("change");
        Session session = registerAndVerify(email, "password123");

        mockMvc.perform(post("/api/v1/auth/change-password")
                        .header(HttpHeaders.AUTHORIZATION, bearer(session.accessToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"currentPassword":"password123","newPassword":"newpassword456"}
                                """))
                .andExpect(status().isNoContent())
                .andExpect(header().exists(HttpHeaders.SET_COOKIE));

        mockMvc.perform(get("/api/v1/vehicles")
                        .header(HttpHeaders.AUTHORIZATION, bearer(session.accessToken())))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v1/auth/refresh").cookie(session.refreshCookie()))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(email, "password123")))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(email, "newpassword456")))
                .andExpect(status().isOk());
    }

    @Test
    void logoutAllInvalidatesEveryAccessAndRefreshToken() throws Exception {
        String email = uniqueEmail("logout-all");
        Session session = registerAndVerify(email, "password123");

        mockMvc.perform(post("/api/v1/auth/logout-all")
                        .header(HttpHeaders.AUTHORIZATION, bearer(session.accessToken())))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/vehicles")
                        .header(HttpHeaders.AUTHORIZATION, bearer(session.accessToken())))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/auth/refresh").cookie(session.refreshCookie()))
                .andExpect(status().isUnauthorized());

        // La contraseña sigue siendo válida: solo se han cerrado las sesiones.
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(email, "password123")))
                .andExpect(status().isOk());
    }

    @Test
    void logoutRevokesTheCurrentRefreshTokenAndClearsTheCookie() throws Exception {
        Session session = registerAndVerify(uniqueEmail("logout"), "password123");

        MvcResult logout = mockMvc.perform(post("/api/v1/auth/logout").cookie(session.refreshCookie()))
                .andExpect(status().isNoContent())
                .andReturn();

        assertThat(logout.getResponse().getHeader(HttpHeaders.SET_COOKIE)).contains("Max-Age=0");
        mockMvc.perform(post("/api/v1/auth/refresh").cookie(session.refreshCookie()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void refreshAndLogoutRejectCrossSiteOrigins() throws Exception {
        Session session = registerAndVerify(uniqueEmail("csrf"), "password123");

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(session.refreshCookie())
                        .header(HttpHeaders.ORIGIN, "https://evil.example"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/auth/logout")
                        .cookie(session.refreshCookie())
                        .header(HttpHeaders.ORIGIN, "https://evil.example"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(session.refreshCookie())
                        .header(HttpHeaders.ORIGIN, "http://localhost"))
                .andExpect(status().isOk());
    }

    @Test
    void refreshWithoutCookieIsUnauthorized() throws Exception {
        mockMvc.perform(post("/api/v1/auth/refresh"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rateLimitsFailedLoginsPerAccountAndIpAndAuditsThem() throws Exception {
        String email = uniqueEmail("rate-limit");
        registerAndVerify(email, "password123");
        String blockedIp = "203.0.113.77";

        for (int attempt = 0; attempt < 5; attempt++) {
            mockMvc.perform(post("/api/v1/auth/login")
                            .with(request -> {
                                request.setRemoteAddr(blockedIp);
                                return request;
                            })
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(loginBody(email, "wrong-password")))
                    .andExpect(status().isUnauthorized());
        }

        mockMvc.perform(post("/api/v1/auth/login")
                        .with(request -> {
                            request.setRemoteAddr(blockedIp);
                            return request;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(email, "password123")))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.retryAfterSeconds").value(org.hamcrest.Matchers.greaterThan(0)));

        // El bloqueo es por IP + cuenta: otra IP puede iniciar sesión.
        mockMvc.perform(post("/api/v1/auth/login")
                        .with(request -> {
                            request.setRemoteAddr("203.0.113.78");
                            return request;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(email, "password123")))
                .andExpect(status().isOk());

        List<AuthEvent> events = authEventRepository.findByEmailOrderByIdAsc(email);
        assertThat(events).extracting(AuthEvent::getEventType)
                .contains("LOGIN_FAILED", "LOGIN_BLOCKED", "LOGIN_SUCCESS");
    }

    @Test
    void unknownAccountAndWrongPasswordReturnTheSameMessage() throws Exception {
        String knownEmail = uniqueEmail("known");
        registerAndVerify(knownEmail, "password123");

        MvcResult known = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(knownEmail, "wrong-password")))
                .andExpect(status().isUnauthorized())
                .andReturn();
        MvcResult unknown = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(uniqueEmail("unknown"), "wrong-password")))
                .andExpect(status().isUnauthorized())
                .andReturn();

        assertThat((String) JsonPath.read(known.getResponse().getContentAsString(), "$.detail"))
                .isEqualTo((String) JsonPath.read(unknown.getResponse().getContentAsString(), "$.detail"));
    }

    private Session registerAndVerify(String email, String password) throws Exception {
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s","displayName":"Seguridad"}
                                """.formatted(email, password)))
                .andExpect(status().isCreated());

        String code = emailSender.codeFor(email);
        assertThat(code).matches("\\d{6}");

        MvcResult verify = mockMvc.perform(post("/api/v1/auth/verify-email")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","code":"%s"}
                                """.formatted(email, code)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andReturn();

        Cookie cookie = verify.getResponse().getCookie(AuthCookieService.REFRESH_COOKIE);
        assertThat(cookie).isNotNull();
        String accessToken = JsonPath.read(verify.getResponse().getContentAsString(), "$.token");
        return new Session(accessToken, cookie);
    }

    private String loginBody(String email, String password) {
        return """
                {"email":"%s","password":"%s"}
                """.formatted(email, password);
    }

    private String bearer(String token) {
        return "Bearer " + token;
    }

    private String uniqueEmail(String prefix) {
        return prefix + "-" + UUID.randomUUID() + "@carhealth.test";
    }

    private record Session(String accessToken, Cookie refreshCookie) {
    }
}
