package com.carhealth.api.service;

import com.carhealth.api.error.RateLimitException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/**
 * Protege la generación del dossier: limita las peticiones por usuario y el
 * número de PDFs que se generan a la vez para que una ráfaga no agote los
 * hilos ni la CPU del servidor.
 */
@Service
public class DossierRateLimiter {

    private final int maxRequests;
    private final Duration window;
    private final Semaphore inFlight;
    private final Map<Long, Deque<Instant>> requests = new ConcurrentHashMap<>();

    public DossierRateLimiter(
            @Value("${app.dossier.max-requests:3}") int maxRequests,
            @Value("${app.dossier.window-minutes:5}") long windowMinutes,
            @Value("${app.dossier.max-concurrent:2}") int maxConcurrent) {
        this.maxRequests = Math.max(1, maxRequests);
        this.window = Duration.ofMinutes(Math.max(1, windowMinutes));
        this.inFlight = new Semaphore(Math.max(1, maxConcurrent));
    }

    public void acquire(Long userId) {
        Instant now = Instant.now();
        Deque<Instant> userRequests = requests.computeIfAbsent(userId, ignored -> new ArrayDeque<>());
        synchronized (userRequests) {
            userRequests.removeIf(request -> request.isBefore(now.minus(window)));
            if (userRequests.size() >= maxRequests) {
                Instant oldest = userRequests.peekFirst();
                long retryAfter = Math.max(1, Duration.between(now, oldest.plus(window)).toSeconds());
                throw new RateLimitException(
                        retryAfter,
                        "Has generado demasiados dossieres. Inténtalo de nuevo en "
                                + retryAfter + " segundos.");
            }
            if (!inFlight.tryAcquire()) {
                throw new RateLimitException(
                        5,
                        "Se están generando otros dossieres. Inténtalo de nuevo en unos segundos.");
            }
            userRequests.addLast(now);
        }
    }

    public void release() {
        inFlight.release();
    }

    @Scheduled(fixedDelay = 900_000L)
    public void cleanup() {
        Instant threshold = Instant.now().minus(window);
        requests.entrySet().removeIf(entry -> {
            Deque<Instant> userRequests = entry.getValue();
            synchronized (userRequests) {
                userRequests.removeIf(request -> request.isBefore(threshold));
                return userRequests.isEmpty();
            }
        });
    }
}
