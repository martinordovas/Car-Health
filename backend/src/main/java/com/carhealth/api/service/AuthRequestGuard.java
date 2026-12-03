package com.carhealth.api.service;

import com.carhealth.api.error.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.util.Arrays;
import java.util.List;

/**
 * Protección CSRF para los endpoints que se autentican con la cookie de
 * refresh. Además de SameSite=Strict, se comprueba que el Origin de la
 * petición sea el mismo host o uno de los orígenes permitidos por CORS.
 */
@Service
public class AuthRequestGuard {

    private final List<String> allowedOrigins;

    public AuthRequestGuard(@Value("${app.cors.allowed-origins:}") String allowedOrigins) {
        this.allowedOrigins = Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(origin -> !origin.isEmpty())
                .toList();
    }

    public void ensureAllowedOrigin(HttpServletRequest request) {
        String origin = request.getHeader("Origin");
        if (origin == null || origin.isBlank()) {
            return;
        }
        if (allowedOrigins.stream().anyMatch(allowed -> allowed.equalsIgnoreCase(origin))) {
            return;
        }
        if (matchesHost(origin, requestHost(request))) {
            return;
        }
        throw ApiException.forbidden("Origen no permitido.");
    }

    private String requestHost(HttpServletRequest request) {
        String host = request.getHeader("Host");
        if (host != null && !host.isBlank()) {
            return host;
        }
        int port = request.getServerPort();
        String server = request.getServerName();
        if (port <= 0 || port == 80 || port == 443) {
            return server;
        }
        return server + ":" + port;
    }

    private boolean matchesHost(String origin, String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(origin);
            return host.equalsIgnoreCase(uri.getAuthority());
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
