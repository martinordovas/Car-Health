package com.carhealth.api.service;

import com.carhealth.api.error.RateLimitException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Limita los intentos de login por combinación IP + correo y por IP.
 *
 * El estado vive en memoria: es suficiente para el despliegue actual de una
 * sola instancia. Si algún día se escala horizontalmente, este servicio debe
 * sustituirse por un almacén compartido (Redis) manteniendo la misma interfaz.
 */
@Service
public class LoginRateLimiter {

    private static final int MAX_BACKOFF_EXPONENT = 10;

    private final int maxAttemptsPerAccount;
    private final int maxAttemptsPerIp;
    private final Duration window;
    private final Duration baseBlock;
    private final Duration maxBlock;

    private final Map<String, AttemptWindow> byAccount = new ConcurrentHashMap<>();
    private final Map<String, AttemptWindow> byIp = new ConcurrentHashMap<>();

    public LoginRateLimiter(
            @Value("${app.auth.rate-limit.max-attempts:5}") int maxAttemptsPerAccount,
            @Value("${app.auth.rate-limit.max-attempts-per-ip:30}") int maxAttemptsPerIp,
            @Value("${app.auth.rate-limit.window-minutes:15}") long windowMinutes,
            @Value("${app.auth.rate-limit.block-minutes:15}") long blockMinutes,
            @Value("${app.auth.rate-limit.max-block-hours:24}") long maxBlockHours) {
        this.maxAttemptsPerAccount = Math.max(1, maxAttemptsPerAccount);
        this.maxAttemptsPerIp = Math.max(1, maxAttemptsPerIp);
        this.window = Duration.ofMinutes(Math.max(1, windowMinutes));
        this.baseBlock = Duration.ofMinutes(Math.max(1, blockMinutes));
        this.maxBlock = Duration.ofHours(Math.max(1, maxBlockHours));
    }

    public void checkAllowed(String ip, String email) {
        Instant now = Instant.now();
        enforce(byAccount.get(accountKey(ip, email)), now);
        enforce(byIp.get(ipKey(ip)), now);
    }

    public void recordFailure(String ip, String email) {
        Instant now = Instant.now();
        register(byAccount, accountKey(ip, email), now, maxAttemptsPerAccount);
        register(byIp, ipKey(ip), now, maxAttemptsPerIp);
    }

    public void recordSuccess(String ip, String email) {
        byAccount.remove(accountKey(ip, email));
    }

    @Scheduled(fixedDelay = 3_600_000L)
    public void cleanup() {
        Instant now = Instant.now();
        Duration retention = maxBlock.compareTo(window) > 0 ? maxBlock : window;
        byAccount.entrySet().removeIf(entry -> expired(entry.getValue(), now, retention));
        byIp.entrySet().removeIf(entry -> expired(entry.getValue(), now, retention));
    }

    private void register(Map<String, AttemptWindow> map, String key, Instant now, int threshold) {
        map.compute(key, (ignored, current) -> {
            AttemptWindow windowState = current == null ? new AttemptWindow() : current;
            windowState.lastSeen = now;
            windowState.failures.removeIf(attempt -> attempt.isBefore(now.minus(window)));
            windowState.failures.addLast(now);
            if (windowState.failures.size() >= threshold) {
                windowState.strikes++;
                long blockSeconds = blockSeconds(windowState.strikes);
                windowState.blockedUntil = now.plusSeconds(blockSeconds);
                windowState.failures.clear();
            }
            return windowState;
        });
    }

    private long blockSeconds(int strikes) {
        int exponent = Math.min(MAX_BACKOFF_EXPONENT, Math.max(0, strikes - 1));
        long seconds = baseBlock.toSeconds() * (1L << exponent);
        return Math.min(seconds, maxBlock.toSeconds());
    }

    private void enforce(AttemptWindow windowState, Instant now) {
        if (windowState == null || windowState.blockedUntil == null) {
            return;
        }
        if (windowState.blockedUntil.isAfter(now)) {
            long retryAfter = Math.max(1, Duration.between(now, windowState.blockedUntil).toSeconds());
            throw new RateLimitException(
                    retryAfter,
                    "Demasiados intentos de inicio de sesión. Inténtalo de nuevo en "
                            + formatRetryAfter(retryAfter) + ".");
        }
        windowState.blockedUntil = null;
    }

    private boolean expired(AttemptWindow windowState, Instant now, Duration retention) {
        return (windowState.blockedUntil == null || !windowState.blockedUntil.isAfter(now))
                && windowState.lastSeen.isBefore(now.minus(retention));
    }

    private String accountKey(String ip, String email) {
        return ipKey(ip) + "|" + (email == null ? "" : email.toLowerCase(Locale.ROOT));
    }

    private String ipKey(String ip) {
        return ip == null || ip.isBlank() ? "unknown" : ip;
    }

    private String formatRetryAfter(long seconds) {
        if (seconds < 60) {
            return seconds + " segundos";
        }
        long minutes = (seconds + 59) / 60;
        if (minutes < 60) {
            return minutes + " minutos";
        }
        long hours = (minutes + 59) / 60;
        return hours + " horas";
    }

    private static final class AttemptWindow {
        private final Deque<Instant> failures = new ArrayDeque<>();
        private Instant blockedUntil;
        private Instant lastSeen = Instant.now();
        private int strikes;
    }
}
