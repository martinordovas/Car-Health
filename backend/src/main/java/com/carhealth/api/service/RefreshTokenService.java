package com.carhealth.api.service;

import com.carhealth.api.domain.RefreshToken;
import com.carhealth.api.error.ApiException;
import com.carhealth.api.repository.RefreshTokenRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

@Service
public class RefreshTokenService {

    private static final Logger log = LoggerFactory.getLogger(RefreshTokenService.class);
    private static final String INVALID_SESSION_MESSAGE = "La sesión ha caducado. Inicia sesión de nuevo.";

    private final RefreshTokenRepository repository;
    private final AuthEventService authEventService;
    private final SecureRandom secureRandom = new SecureRandom();
    private final Duration refreshTtl;

    public RefreshTokenService(
            RefreshTokenRepository repository,
            AuthEventService authEventService,
            @Value("${app.jwt.refresh-expiration-days:30}") long refreshExpirationDays) {
        this.repository = repository;
        this.authEventService = authEventService;
        this.refreshTtl = Duration.ofDays(Math.max(1, refreshExpirationDays));
    }

    @Transactional
    public IssuedRefreshToken issue(
            Long userId,
            String familyId,
            Long rotatedFrom,
            String ip,
            String userAgent) {
        String rawToken = generateRawToken();
        String family = familyId == null || familyId.isBlank() ? UUID.randomUUID().toString() : familyId;
        Instant expiresAt = Instant.now().plus(refreshTtl);
        repository.save(new RefreshToken(
                userId,
                hash(rawToken),
                family,
                expiresAt,
                rotatedFrom,
                ip,
                userAgent));
        return new IssuedRefreshToken(rawToken, family, expiresAt);
    }

    /**
     * Rota el refresh token. La transacción se confirma incluso cuando se
     * detecta reutilización, para que la revocación de la familia no se pierda.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, noRollbackFor = ApiException.class)
    public RotatedRefreshToken rotate(String rawToken, String ip, String userAgent) {
        Instant now = Instant.now();
        RefreshToken current = repository.findByTokenHash(hash(rawToken))
                .orElseThrow(() -> ApiException.unauthorized(INVALID_SESSION_MESSAGE));

        if (current.getRevokedAt() != null) {
            repository.revokeFamily(current.getFamilyId(), now);
            authEventService.record(
                    AuthEventService.TOKEN_REUSE_DETECTED,
                    current.getUserId(),
                    null,
                    ip,
                    userAgent,
                    "family=" + current.getFamilyId());
            log.warn("Reutilización de refresh token detectada. Familia {} revocada.", current.getFamilyId());
            throw ApiException.unauthorized(INVALID_SESSION_MESSAGE);
        }

        if (!current.isUsable(now)) {
            current.revoke(now);
            throw ApiException.unauthorized(INVALID_SESSION_MESSAGE);
        }

        current.revoke(now);
        IssuedRefreshToken next = issue(
                current.getUserId(),
                current.getFamilyId(),
                current.getId(),
                ip,
                userAgent);
        return new RotatedRefreshToken(current.getUserId(), next);
    }

    @Transactional
    public Long revoke(String rawToken, Instant now) {
        if (rawToken == null || rawToken.isBlank()) {
            return null;
        }
        return repository.findByTokenHash(hash(rawToken))
                .map(token -> {
                    token.revoke(now);
                    return token.getUserId();
                })
                .orElse(null);
    }

    @Transactional
    public void revokeAllForUser(Long userId, Instant now) {
        repository.revokeAllForUser(userId, now);
    }

    public long getRefreshExpirationSeconds() {
        return refreshTtl.toSeconds();
    }

    @Scheduled(cron = "${app.auth.token-cleanup-cron:0 30 4 * * *}")
    @Transactional
    public void deleteExpiredTokens() {
        int deleted = repository.deleteExpiredBefore(Instant.now().minus(Duration.ofDays(1)));
        if (deleted > 0) {
            log.info("Eliminados {} refresh tokens caducados.", deleted);
        }
    }

    private String generateRawToken() {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String hash(String rawToken) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(rawToken.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 no está disponible", ex);
        }
    }

    public record IssuedRefreshToken(String rawToken, String familyId, Instant expiresAt) {
    }

    public record RotatedRefreshToken(Long userId, IssuedRefreshToken token) {
    }
}
