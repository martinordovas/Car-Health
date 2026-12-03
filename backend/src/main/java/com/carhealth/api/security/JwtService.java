package com.carhealth.api.security;

import com.carhealth.api.domain.User;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Date;
import java.util.UUID;

@Service
public class JwtService {

    private static final Logger log = LoggerFactory.getLogger(JwtService.class);
    private static final String TOKEN_TYPE = "access";

    private final SecretKey key;
    private final long accessExpirationMinutes;
    private final Clock clock;

    @Autowired
    public JwtService(
            @Value("${app.jwt.secret:}") String secret,
            @Value("${app.jwt.access-expiration-minutes:15}") long accessExpirationMinutes,
            Environment environment) {
        this(secret, accessExpirationMinutes, environment, Clock.systemUTC());
    }

    JwtService(String secret, long accessExpirationMinutes, Environment environment, Clock clock) {
        String resolvedSecret = resolveSecret(secret, environment);
        if (accessExpirationMinutes <= 0) {
            throw new IllegalStateException("app.jwt.access-expiration-minutes debe ser mayor que cero");
        }
        this.key = Keys.hmacShaKeyFor(resolvedSecret.getBytes(StandardCharsets.UTF_8));
        this.accessExpirationMinutes = accessExpirationMinutes;
        this.clock = clock;
    }

    public String generate(User user) {
        Instant now = clock.instant();
        return Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject(user.getId().toString())
                .claim("email", user.getEmail())
                .claim("name", user.getDisplayName())
                .claim("token_type", TOKEN_TYPE)
                .claim("ver", user.getTokenVersion())
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(accessExpirationMinutes, ChronoUnit.MINUTES)))
                .signWith(key)
                .compact();
    }

    public ParsedAccessToken parseAccessToken(String token) {
        Claims claims = Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .getPayload();

        if (!TOKEN_TYPE.equals(claims.get("token_type", String.class))) {
            throw new IllegalArgumentException("El token no es un token de acceso");
        }

        Object rawVersion = claims.get("ver");
        int tokenVersion = rawVersion instanceof Number number ? number.intValue() : 0;
        return new ParsedAccessToken(Long.parseLong(claims.getSubject()), tokenVersion);
    }

    public long getAccessExpirationSeconds() {
        return accessExpirationMinutes * 60;
    }

    private String resolveSecret(String secret, Environment environment) {
        String resolved = secret == null ? "" : secret.trim();
        if (resolved.getBytes(StandardCharsets.UTF_8).length >= 32) {
            return resolved;
        }
        if (resolved.isEmpty() && environment.acceptsProfiles(Profiles.of("dev", "test"))) {
            byte[] ephemeral = new byte[48];
            new SecureRandom().nextBytes(ephemeral);
            log.warn("JWT_SECRET no está configurado. Se usa un secreto efímero solo en el perfil de desarrollo. "
                    + "Las sesiones se invalidarán al reiniciar el backend.");
            return Base64.getEncoder().encodeToString(ephemeral);
        }
        throw new IllegalStateException(
                "JWT_SECRET es obligatorio y debe tener al menos 32 bytes. "
                        + "Configúralo antes de arrancar el backend.");
    }

    public record ParsedAccessToken(Long userId, int tokenVersion) {
    }
}
