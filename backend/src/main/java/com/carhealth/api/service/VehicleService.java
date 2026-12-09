package com.carhealth.api.service;

import com.carhealth.api.domain.FuelType;
import com.carhealth.api.domain.MaintenanceRule;
import com.carhealth.api.domain.ServiceCategory;
import com.carhealth.api.domain.User;
import com.carhealth.api.domain.Vehicle;
import com.carhealth.api.domain.VehiclePhoto;
import com.carhealth.api.dto.VehicleDtos;
import com.carhealth.api.error.ApiException;
import com.carhealth.api.repository.MaintenanceRuleRepository;
import com.carhealth.api.repository.UserRepository;
import com.carhealth.api.repository.VehiclePhotoRepository;
import com.carhealth.api.repository.VehicleRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
public class VehicleService {

    private final VehicleRepository vehicleRepository;
    private final UserRepository userRepository;
    private final MaintenanceRuleRepository maintenanceRuleRepository;
    private final VehiclePhotoRepository vehiclePhotoRepository;
    private final AuditLogService auditLogService;

    public VehicleService(VehicleRepository vehicleRepository,
                          UserRepository userRepository,
                          MaintenanceRuleRepository maintenanceRuleRepository,
                          VehiclePhotoRepository vehiclePhotoRepository,
                          AuditLogService auditLogService) {
        this.vehicleRepository = vehicleRepository;
        this.userRepository = userRepository;
        this.maintenanceRuleRepository = maintenanceRuleRepository;
        this.vehiclePhotoRepository = vehiclePhotoRepository;
        this.auditLogService = auditLogService;
    }

    @Transactional(readOnly = true)
    public List<VehicleDtos.VehicleDto> list(Long userId) {
        return vehicleRepository.findByUserIdOrderByCreatedAtAsc(userId).stream()
                .map(vehicle -> toDto(vehicle, false))
                .toList();
    }

    @Transactional(readOnly = true)
    public VehicleDtos.VehicleDto get(Long vehicleId, Long userId) {
        return toDto(requireVehicle(vehicleId, userId), true);
    }

    @Transactional
    public VehicleDtos.VehicleDto create(Long userId, VehicleDtos.VehicleRequest request) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> ApiException.unauthorized("La sesión ya no es válida."));
        Vehicle vehicle = new Vehicle(user);
        apply(vehicle, request);
        vehicleRepository.save(vehicle);
        savePhoto(vehicle.getId(), request.photoData());
        seedDefaultRules(vehicle);
        auditLogService.record("VEHICLE", vehicle.getId(), userId, AuditLogService.CREATE,
                vehicleSnapshot(vehicle, request.photoData() != null));
        return toDto(vehicle, true);
    }

    @Transactional
    public VehicleDtos.VehicleDto update(Long vehicleId, Long userId, VehicleDtos.VehicleRequest request) {
        Vehicle vehicle = requireVehicle(vehicleId, userId);
        Map<String, Object> before = vehicleSnapshot(vehicle, vehiclePhotoRepository.existsById(vehicleId));
        apply(vehicle, request);
        savePhoto(vehicle.getId(), request.photoData());
        // Fuerza el incremento de versión (y un posible conflicto optimista)
        // antes de construir la respuesta y registrar la auditoría.
        vehicleRepository.flush();
        Map<String, Object> after = vehicleSnapshot(vehicle, request.photoData() != null);
        auditLogService.record("VEHICLE", vehicleId, userId, AuditLogService.UPDATE, diff(before, after));
        return toDto(vehicle, true);
    }

    @Transactional
    public void delete(Long vehicleId, Long userId) {
        Vehicle vehicle = requireVehicle(vehicleId, userId);
        Map<String, Object> snapshot = vehicleSnapshot(vehicle, vehiclePhotoRepository.existsById(vehicleId));
        vehicleRepository.delete(vehicle);
        auditLogService.record("VEHICLE", vehicleId, userId, AuditLogService.DELETE, snapshot);
    }

    @Transactional(readOnly = true)
    public Vehicle requireVehicle(Long vehicleId, Long userId) {
        return vehicleRepository.findByIdAndUserId(vehicleId, userId)
                .orElseThrow(() -> ApiException.notFound("Vehículo no encontrado."));
    }

    /**
     * Igual que {@link #requireVehicle(Long, Long)} pero adquiere un bloqueo
     * pesimista sobre la fila. El bloqueo se mantiene hasta que confirma la
     * transacción del servicio que lo llama (repostajes o intervenciones).
     */
    @Transactional
    public Vehicle requireVehicleForUpdate(Long vehicleId, Long userId) {
        return vehicleRepository.findByIdAndUserIdForUpdate(vehicleId, userId)
                .orElseThrow(() -> ApiException.notFound("Vehículo no encontrado."));
    }

    public VehicleDtos.VehicleDto toDto(Vehicle vehicle) {
        return toDto(vehicle, true);
    }

    public VehicleDtos.VehicleDto toDto(Vehicle vehicle, boolean includePhoto) {
        String name = vehicle.getNickname() != null && !vehicle.getNickname().isBlank()
                ? vehicle.getNickname().trim()
                : vehicle.getBrand() + " " + vehicle.getModel();
        String photoData = includePhoto
                ? vehiclePhotoRepository.findById(vehicle.getId()).map(VehiclePhoto::getDataUrl).orElse(null)
                : null;
        return new VehicleDtos.VehicleDto(
                vehicle.getId(),
                name,
                vehicle.getNickname(),
                vehicle.getBrand(),
                vehicle.getModel(),
                vehicle.getYear(),
                vehicle.getEngineCode(),
                vehicle.getVin(),
                vehicle.getLicensePlate(),
                vehicle.getCurrentOdometer(),
                vehicle.getPurchaseDate(),
                vehicle.getPurchasePrice(),
                vehicle.getFuelType(),
                vehicle.getColor(),
                photoData,
                vehicle.getVersion(),
                vehicle.getUpdatedAt(),
                vehicle.getCreatedAt());
    }

    private void apply(Vehicle vehicle, VehicleDtos.VehicleRequest request) {
        vehicle.setBrand(request.brand().trim());
        vehicle.setModel(request.model().trim());
        vehicle.setYear(request.year());
        vehicle.setNickname(trimToNull(request.nickname()));
        vehicle.setEngineCode(trimToNull(request.engineCode()));
        vehicle.setVin(trimToNull(request.vin()));
        vehicle.setLicensePlate(trimToNull(request.licensePlate()));
        vehicle.setCurrentOdometer(request.currentOdometer());
        vehicle.setPurchaseDate(request.purchaseDate());
        vehicle.setPurchasePrice(request.purchasePrice());
        vehicle.setFuelType(request.fuelType() != null ? request.fuelType() : FuelType.GASOLINE_95);
        vehicle.setColor(trimToNull(request.color()));
    }

    private void savePhoto(Long vehicleId, String photoData) {
        String normalized = normalizePhoto(photoData);
        if (normalized == null) {
            vehiclePhotoRepository.deleteByVehicleId(vehicleId);
            return;
        }
        VehiclePhoto photo = vehiclePhotoRepository.findById(vehicleId)
                .orElseGet(() -> new VehiclePhoto(vehicleId));
        photo.update(contentType(normalized), normalized);
        vehiclePhotoRepository.save(photo);
    }

    private String contentType(String dataUrl) {
        if (dataUrl.startsWith("data:image/png;base64,")) {
            return "image/png";
        }
        if (dataUrl.startsWith("data:image/webp;base64,")) {
            return "image/webp";
        }
        if (dataUrl.startsWith("data:image/avif;base64,")) {
            return "image/avif";
        }
        return "image/jpeg";
    }

    @Transactional(readOnly = true)
    public Photo getPhoto(Long vehicleId, Long userId) {
        requireVehicle(vehicleId, userId);
        VehiclePhoto photo = vehiclePhotoRepository.findById(vehicleId)
                .orElseThrow(() -> ApiException.notFound("Este vehículo no tiene foto."));
        byte[] bytes = decodePhoto(photo.getDataUrl());
        return new Photo(bytes, photo.getContentType(), sha256(bytes));
    }

    private byte[] decodePhoto(String dataUrl) {
        int comma = dataUrl.indexOf(',');
        if (comma < 0) {
            throw ApiException.badRequest("La foto del vehículo no es válida.");
        }
        try {
            return Base64.getDecoder().decode(dataUrl.substring(comma + 1));
        } catch (IllegalArgumentException ex) {
            throw ApiException.badRequest("La foto del vehículo no es válida.");
        }
    }

    private String sha256(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 no está disponible", ex);
        }
    }

    private String normalizePhoto(String photoData) {
        String value = trimToNull(photoData);
        if (value == null) {
            return null;
        }
        boolean supported = value.startsWith("data:image/jpeg;base64,")
                || value.startsWith("data:image/png;base64,")
                || value.startsWith("data:image/webp;base64,")
                || value.startsWith("data:image/avif;base64,");
        if (!supported) {
            throw ApiException.badRequest("La foto del vehículo debe ser una imagen JPEG, PNG, WebP o AVIF.");
        }
        return value;
    }

    private void seedDefaultRules(Vehicle vehicle) {
        addRule(vehicle, "Aceite y filtro", ServiceCategory.PREVENTIVE, 15_000, 12);
        addRule(vehicle, "Filtro de aire", ServiceCategory.PREVENTIVE, 30_000, 24);
        addRule(vehicle, "Filtro de habitáculo", ServiceCategory.PREVENTIVE, 20_000, 12);
        addRule(vehicle, "Líquido de frenos", ServiceCategory.PREVENTIVE, 40_000, 24);
        addRule(vehicle, "Bujías", ServiceCategory.PREVENTIVE, 60_000, 48);
        addRule(vehicle, "ITV", ServiceCategory.LEGAL, null, 24);
    }

    private void addRule(Vehicle vehicle, String name, ServiceCategory category, Integer intervalKm, Integer intervalMonths) {
        MaintenanceRule rule = new MaintenanceRule(vehicle, name);
        rule.setCategory(category);
        rule.setIntervalKm(intervalKm);
        rule.setIntervalMonths(intervalMonths);
        rule.setBaselineOdometer(vehicle.getCurrentOdometer());
        rule.setBaselineDate(LocalDate.now());
        maintenanceRuleRepository.save(rule);
    }

    private String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private Map<String, Object> vehicleSnapshot(Vehicle vehicle, boolean photo) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("brand", vehicle.getBrand());
        snapshot.put("model", vehicle.getModel());
        snapshot.put("year", vehicle.getYear());
        snapshot.put("nickname", vehicle.getNickname());
        snapshot.put("engineCode", vehicle.getEngineCode());
        snapshot.put("vin", vehicle.getVin());
        snapshot.put("licensePlate", vehicle.getLicensePlate());
        snapshot.put("currentOdometer", vehicle.getCurrentOdometer());
        snapshot.put("purchaseDate", vehicle.getPurchaseDate());
        snapshot.put("purchasePrice", vehicle.getPurchasePrice());
        snapshot.put("fuelType", vehicle.getFuelType() != null ? vehicle.getFuelType().name() : null);
        snapshot.put("color", vehicle.getColor());
        snapshot.put("photo", photo);
        return snapshot;
    }

    private Map<String, Object> diff(Map<String, Object> before, Map<String, Object> after) {
        Map<String, Object> changes = new LinkedHashMap<>();
        for (String key : before.keySet()) {
            if (!Objects.equals(before.get(key), after.get(key))) {
                Map<String, Object> change = new LinkedHashMap<>();
                change.put("before", before.get(key));
                change.put("after", after.get(key));
                changes.put(key, change);
            }
        }
        return changes;
    }

    public record Photo(byte[] bytes, String contentType, String etag) {
    }
}
