package com.carhealth.api.service;

import com.carhealth.api.domain.AuditLog;
import com.carhealth.api.repository.AuditLogRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.stream.Collectors;

@Service
public class AuditLogService {

    public static final String CREATE = "CREATE";
    public static final String UPDATE = "UPDATE";
    public static final String DELETE = "DELETE";

    private static final int MAX_CHANGED_FIELDS = 2000;

    private final AuditLogRepository repository;

    public AuditLogService(AuditLogRepository repository) {
        this.repository = repository;
    }

    /**
     * Guarda el cambio en la misma transacción que la modificación de negocio:
     * si la operación falla, la auditoría también se revierte.
     */
    @Transactional
    public void record(
            String entityType,
            Long entityId,
            Long userId,
            String action,
            Map<String, Object> changedFields) {
        repository.save(new AuditLog(
                entityType,
                entityId,
                userId,
                action,
                truncate(serialize(changedFields))));
    }

    private String serialize(Map<String, Object> changedFields) {
        if (changedFields == null || changedFields.isEmpty()) {
            return null;
        }
        return changedFields.entrySet().stream()
                .map(entry -> entry.getKey() + "=" + format(entry.getValue()))
                .collect(Collectors.joining("; "));
    }

    private String format(Object value) {
        return value == null ? "null" : String.valueOf(value);
    }

    private String truncate(String value) {
        if (value == null || value.length() <= MAX_CHANGED_FIELDS) {
            return value;
        }
        return value.substring(0, MAX_CHANGED_FIELDS);
    }
}
