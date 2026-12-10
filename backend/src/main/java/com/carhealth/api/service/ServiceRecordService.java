package com.carhealth.api.service;

import com.carhealth.api.domain.MaintenanceRule;
import com.carhealth.api.domain.PartItem;
import com.carhealth.api.domain.ServiceRecord;
import com.carhealth.api.domain.Vehicle;
import com.carhealth.api.dto.ServiceDtos;
import com.carhealth.api.error.ApiException;
import com.carhealth.api.repository.MaintenanceRuleRepository;
import com.carhealth.api.repository.ServiceRecordRepository;
import com.carhealth.api.repository.projection.ServiceAggregate;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class ServiceRecordService {

    private final ServiceRecordRepository serviceRecordRepository;
    private final MaintenanceRuleRepository ruleRepository;
    private final VehicleService vehicleService;
    private final AuditLogService auditLogService;

    public ServiceRecordService(ServiceRecordRepository serviceRecordRepository,
                                MaintenanceRuleRepository ruleRepository,
                                VehicleService vehicleService,
                                AuditLogService auditLogService) {
        this.serviceRecordRepository = serviceRecordRepository;
        this.ruleRepository = ruleRepository;
        this.vehicleService = vehicleService;
        this.auditLogService = auditLogService;
    }

    @Transactional(readOnly = true)
    public ServiceDtos.ServiceRecordPage list(Long vehicleId, Long userId, String cursor, int limit) {
        vehicleService.requireVehicle(vehicleId, userId);
        int pageSize = Math.min(100, Math.max(1, limit));
        List<Long> ids;
        if (cursor == null || cursor.isBlank()) {
            ids = serviceRecordRepository.findFirstPageIds(vehicleId, PageRequest.of(0, pageSize + 1));
        } else {
            CursorCodec.ServiceCursor decoded = CursorCodec.decodeService(cursor);
            ids = serviceRecordRepository.findPageAfterIds(
                    vehicleId,
                    decoded.date(),
                    decoded.odometer(),
                    decoded.id(),
                    PageRequest.of(0, pageSize + 1));
        }

        boolean hasMore = ids.size() > pageSize;
        if (hasMore) {
            ids = ids.subList(0, pageSize);
        }
        List<ServiceRecord> records = serviceRecordRepository.findWithDetailsByIds(ids).stream()
                .sorted(Comparator
                        .comparing(ServiceRecord::getDate)
                        .thenComparing(ServiceRecord::getOdometer)
                        .thenComparing(ServiceRecord::getId)
                        .reversed())
                .toList();
        String nextCursor = hasMore && !records.isEmpty()
                ? CursorCodec.encode(
                        records.get(records.size() - 1).getDate(),
                        records.get(records.size() - 1).getOdometer(),
                        records.get(records.size() - 1).getId())
                : null;
        ServiceAggregate aggregate = serviceRecordRepository.aggregateByVehicle(vehicleId);
        BigDecimal totalCost = aggregate.spent() != null ? aggregate.spent() : BigDecimal.ZERO;

        return new ServiceDtos.ServiceRecordPage(
                records.stream().map(this::toDto).toList(),
                nextCursor,
                hasMore,
                totalCost.setScale(2, RoundingMode.HALF_UP),
                aggregate.records() != null ? aggregate.records() : 0);
    }

    @Transactional
    public ServiceDtos.ServiceRecordDto create(Long vehicleId, Long userId, ServiceDtos.ServiceRecordRequest request) {
        String clientMutationId = trimToNull(request.clientMutationId());
        // Bloquea el vehículo para serializar reintentos concurrentes con la
        // misma clave de idempotencia antes de comprobar si ya existe.
        Vehicle vehicle = vehicleService.requireVehicleForUpdate(vehicleId, userId);

        if (clientMutationId != null) {
            var existing = serviceRecordRepository
                    .findByVehicleIdAndClientMutationId(vehicleId, clientMutationId);
            if (existing.isPresent()) {
                return toDto(existing.get());
            }
        }

        if (request.date().isAfter(LocalDate.now().plusDays(1))) {
            throw ApiException.badRequest("La fecha de la intervención no puede estar en el futuro.");
        }

        MaintenanceRule rule = null;
        if (request.ruleId() != null) {
            rule = ruleRepository.findById(request.ruleId())
                    .filter(candidate -> candidate.getVehicle().getId().equals(vehicleId))
                    .orElseThrow(() -> ApiException.badRequest("La regla de mantenimiento no pertenece a este vehículo."));
        }

        ServiceRecord record = new ServiceRecord(vehicle);
        record.setDate(request.date());
        record.setOdometer(request.odometer());
        record.setCategory(request.category());
        record.setTitle(request.title().trim());
        record.setRule(rule);
        record.setPerformedBy(request.performedBy());
        record.setNotes(trimToNull(request.notes()));
        record.setInvoiceFilePath(trimToNull(request.invoiceFilePath()));
        record.setClientMutationId(clientMutationId);

        BigDecimal labor = request.laborCost() != null ? request.laborCost().setScale(2, RoundingMode.HALF_UP) : BigDecimal.ZERO.setScale(2);
        record.setLaborCost(labor);

        List<ServiceDtos.PartRequest> parts = request.parts() != null ? request.parts() : List.of();
        for (ServiceDtos.PartRequest partRequest : parts) {
            PartItem part = new PartItem(partRequest.partName().trim());
            part.setOemReference(trimToNull(partRequest.oemReference()));
            part.setBrand(trimToNull(partRequest.brand()));
            part.setQuantity(partRequest.quantity());
            part.setUnitPrice(partRequest.unitPrice().setScale(2, RoundingMode.HALF_UP));
            record.addPart(part);
        }

        BigDecimal partsCost = partsCost(record.getParts());
        BigDecimal total = request.totalCost() != null
                ? request.totalCost().setScale(2, RoundingMode.HALF_UP)
                : labor.add(partsCost).setScale(2, RoundingMode.HALF_UP);
        record.setTotalCost(total);

        serviceRecordRepository.save(record);
        if (request.odometer() > vehicle.getCurrentOdometer()) {
            vehicle.setCurrentOdometer(request.odometer());
        }
        auditLogService.record("SERVICE_RECORD", record.getId(), userId,
                AuditLogService.CREATE, serviceRecordSnapshot(record));
        return toDto(record);
    }

    public ServiceDtos.ServiceRecordDto toDto(ServiceRecord record) {
        List<ServiceDtos.PartDto> parts = record.getParts().stream()
                .map(part -> new ServiceDtos.PartDto(
                        part.getId(),
                        part.getPartName(),
                        part.getOemReference(),
                        part.getBrand(),
                        part.getQuantity(),
                        part.getUnitPrice(),
                        part.lineTotal().setScale(2, RoundingMode.HALF_UP)))
                .toList();
        BigDecimal partsCost = partsCost(record.getParts());
        return new ServiceDtos.ServiceRecordDto(
                record.getId(),
                record.getDate(),
                record.getOdometer(),
                record.getCategory(),
                record.getTitle(),
                record.getRule() != null ? record.getRule().getId() : null,
                record.getRule() != null ? record.getRule().getName() : null,
                record.getTotalCost().setScale(2, RoundingMode.HALF_UP),
                record.getLaborCost().setScale(2, RoundingMode.HALF_UP),
                partsCost,
                record.getPerformedBy(),
                record.getNotes(),
                record.getInvoiceFilePath(),
                parts,
                record.getCreatedAt());
    }

    private BigDecimal partsCost(List<PartItem> parts) {
        return parts.stream()
                .map(PartItem::lineTotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
    }

    private String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private Map<String, Object> serviceRecordSnapshot(ServiceRecord record) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("vehicleId", record.getVehicle() != null ? record.getVehicle().getId() : null);
        snapshot.put("date", record.getDate());
        snapshot.put("odometer", record.getOdometer());
        snapshot.put("category", record.getCategory() != null ? record.getCategory().name() : null);
        snapshot.put("title", record.getTitle());
        snapshot.put("ruleId", record.getRule() != null ? record.getRule().getId() : null);
        snapshot.put("totalCost", record.getTotalCost());
        snapshot.put("laborCost", record.getLaborCost());
        snapshot.put("performedBy", record.getPerformedBy() != null ? record.getPerformedBy().name() : null);
        snapshot.put("notes", record.getNotes());
        snapshot.put("clientMutationId", record.getClientMutationId());
        snapshot.put("partsCount", record.getParts().size());
        return snapshot;
    }
}
