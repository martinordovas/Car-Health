package com.carhealth.api.service;

import com.carhealth.api.domain.AuthEvent;
import com.carhealth.api.repository.AuthEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthEventService {

    public static final String LOGIN_SUCCESS = "LOGIN_SUCCESS";
    public static final String LOGIN_FAILED = "LOGIN_FAILED";
    public static final String LOGIN_BLOCKED = "LOGIN_BLOCKED";
    public static final String EMAIL_VERIFIED = "EMAIL_VERIFIED";
    public static final String EMAIL_VERIFICATION_FAILED = "EMAIL_VERIFICATION_FAILED";
    public static final String TOKEN_REFRESHED = "TOKEN_REFRESHED";
    public static final String TOKEN_REUSE_DETECTED = "TOKEN_REUSE_DETECTED";
    public static final String LOGOUT = "LOGOUT";
    public static final String LOGOUT_ALL = "LOGOUT_ALL";
    public static final String PASSWORD_CHANGED = "PASSWORD_CHANGED";

    private static final Logger log = LoggerFactory.getLogger(AuthEventService.class);

    private final AuthEventRepository repository;

    public AuthEventService(AuthEventRepository repository) {
        this.repository = repository;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(
            String eventType,
            Long userId,
            String email,
            String ip,
            String userAgent,
            String details) {
        try {
            repository.saveAndFlush(new AuthEvent(
                    userId,
                    truncate(email, 180),
                    eventType,
                    truncate(ip, 64),
                    truncate(userAgent, 255),
                    truncate(details, 500)));
        } catch (RuntimeException ex) {
            // La auditoría nunca debe romper el flujo de autenticación.
            log.warn("No se pudo registrar el evento de autenticación {}", eventType, ex);
        }
    }

    private String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
