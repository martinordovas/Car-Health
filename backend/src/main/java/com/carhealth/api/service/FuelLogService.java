package com.carhealth.api.service;

import com.carhealth.api.domain.FuelLog;
import com.carhealth.api.domain.Vehicle;
import com.carhealth.api.dto.FuelDtos;
import com.carhealth.api.error.ApiException;
import com.carhealth.api.repository.FuelLogRepository;
import com.carhealth.api.repository.projection.FuelAggregate;
import com.carhealth.api.repository.projection.StationPriceAggregate;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

@Service
public class FuelLogService {

    private static final Locale ES = Locale.forLanguageTag("es-ES");
    private static final BigDecimal ONE_HUNDRED = BigDecimal.valueOf(100);

    private final FuelLogRepository fuelLogRepository;
    private final VehicleService vehicleService;
    private final AuditLogService auditLogService;

    public FuelLogService(FuelLogRepository fuelLogRepository,
                          VehicleService vehicleService,
                          AuditLogService auditLogService) {
        this.fuelLogRepository = fuelLogRepository;
        this.vehicleService = vehicleService;
        this.auditLogService = auditLogService;
    }

    @Transactional(readOnly = true)
    public FuelDtos.FuelLogPage list(Long vehicleId, Long userId, String cursor, int limit) {
        vehicleService.requireVehicle(vehicleId, userId);
        int pageSize = sanitizeLimit(limit);
        List<FuelLog> logs;
        if (cursor == null || cursor.isBlank()) {
            logs = fuelLogRepository.findFirstPage(vehicleId, PageRequest.of(0, pageSize + 1));
        } else {
            CursorCodec.FuelCursor decoded = CursorCodec.decodeFuel(cursor);
            logs = fuelLogRepository.findPageAfter(
                    vehicleId,
                    decoded.date(),
                    decoded.odometer(),
                    decoded.id(),
                    PageRequest.of(0, pageSize + 1));
        }

        boolean hasMore = logs.size() > pageSize;
        if (hasMore) {
            logs = logs.subList(0, pageSize);
        }
        String nextCursor = hasMore
                ? CursorCodec.encode(
                        logs.get(logs.size() - 1).getDate(),
                        logs.get(logs.size() - 1).getOdometer(),
                        logs.get(logs.size() - 1).getId())
                : null;

        return new FuelDtos.FuelLogPage(
                logs.stream().map(this::toDto).toList(),
                nextCursor,
                hasMore,
                totals(vehicleId));
    }

    @Transactional
    public FuelDtos.FuelLogDto create(Long vehicleId, Long userId, FuelDtos.FuelLogRequest request) {
        String clientMutationId = trimToNull(request.clientMutationId());
        // Bloquea el vehículo para serializar reintentos concurrentes con la
        // misma clave de idempotencia antes de comprobar si ya existe.
        Vehicle vehicle = vehicleService.requireVehicleForUpdate(vehicleId, userId);

        if (clientMutationId != null) {
            Optional<FuelLog> existing = fuelLogRepository
                    .findByVehicleIdAndClientMutationId(vehicleId, clientMutationId);
            if (existing.isPresent()) {
                return toDto(existing.get());
            }
        }

        if (request.date().isAfter(LocalDateTime.now().plusDays(1))) {
            throw ApiException.badRequest("La fecha del repostaje no puede estar en el futuro.");
        }
        if (request.odometer() < vehicle.getCurrentOdometer()) {
            throw ApiException.badRequest("El odómetro no puede ser inferior al kilometraje actual del coche ("
                    + formatKm(vehicle.getCurrentOdometer()) + ").");
        }
        if (request.pricePerLiter() == null && request.totalCost() == null) {
            throw ApiException.badRequest("Indica el precio por litro o el importe total del repostaje.");
        }

        BigDecimal liters = request.liters().setScale(3, RoundingMode.HALF_UP);
        BigDecimal price = request.pricePerLiter();
        BigDecimal total = request.totalCost();
        if (price == null) {
            price = total.divide(liters, 3, RoundingMode.HALF_UP);
        }
        if (total == null) {
            total = price.multiply(liters).setScale(2, RoundingMode.HALF_UP);
        }
        price = price.setScale(3, RoundingMode.HALF_UP);
        total = total.setScale(2, RoundingMode.HALF_UP);

        boolean fullTank = request.fullTank() == null || request.fullTank();

        FuelLog log = new FuelLog(vehicle);
        log.setDate(request.date());
        log.setOdometer(request.odometer());
        log.setLiters(liters);
        log.setPricePerLiter(price);
        log.setTotalCost(total);
        log.setStationName(trimToNull(request.stationName()));
        log.setStationLocation(trimToNull(request.stationLocation()));
        log.setFullTank(fullTank);
        log.setBoardComputerAvg(request.boardComputerAvg());
        log.setClientMutationId(clientMutationId);

        applySavings(log, vehicleId, liters, price);
        log.setComputedConsumption(computeConsumption(vehicleId, request.odometer(), liters, fullTank));

        fuelLogRepository.save(log);
        if (request.odometer() > vehicle.getCurrentOdometer()) {
            vehicle.setCurrentOdometer(request.odometer());
        }
        auditLogService.record("FUEL_LOG", log.getId(), userId, AuditLogService.CREATE, fuelLogSnapshot(log));
        return toDto(log);
    }

    private void applySavings(FuelLog log, Long vehicleId, BigDecimal liters, BigDecimal price) {
        String stationKey = stationKey(log.getStationLocation(), log.getStationName());
        BigDecimal reference = null;
        String comparisonType = null;

        if (stationKey != null) {
            StationPriceAggregate station = fuelLogRepository.stationAverage(vehicleId, stationKey);
            if (station != null && station.liters() != null && station.liters().signum() > 0) {
                reference = station.weightedPrice().divide(station.liters(), 3, RoundingMode.HALF_UP);
                comparisonType = "STATION_AVERAGE";
            }
        }

        if (reference == null) {
            reference = fuelLogRepository.findFirstByVehicleIdOrderByDateDescOdometerDesc(vehicleId)
                    .map(FuelLog::getPricePerLiter)
                    .orElse(null);
            comparisonType = reference != null ? "PREVIOUS_FILL" : null;
        }

        if (reference == null || reference.signum() <= 0) {
            return;
        }

        BigDecimal difference = reference.subtract(price);
        BigDecimal savings = difference.signum() > 0
                ? difference.multiply(liters).setScale(2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

        log.setReferencePrice(reference);
        log.setSavingsAmount(savings);
        log.setSavingsType(comparisonType);
    }

    private BigDecimal computeConsumption(Long vehicleId, Integer odometer, BigDecimal liters, boolean fullTank) {
        if (!fullTank) {
            return null;
        }
        Optional<FuelLog> previousFull = fuelLogRepository
                .findFirstByVehicleIdAndFullTankTrueAndOdometerLessThanOrderByOdometerDescIdDesc(
                        vehicleId, odometer);
        if (previousFull.isEmpty()) {
            return null;
        }
        int distance = odometer - previousFull.get().getOdometer();
        if (distance <= 0) {
            return null;
        }
        BigDecimal litersSincePrevious = fuelLogRepository
                .sumLitersAfter(vehicleId, previousFull.get().getOdometer())
                .add(liters);

        return litersSincePrevious
                .divide(BigDecimal.valueOf(distance), 4, RoundingMode.HALF_UP)
                .multiply(ONE_HUNDRED)
                .setScale(2, RoundingMode.HALF_UP);
    }

    @Transactional(readOnly = true)
    public FuelDtos.FuelTotals totals(Long vehicleId) {
        FuelAggregate aggregate = fuelLogRepository.aggregateByVehicle(vehicleId);
        List<BigDecimal> recentConsumptions = fuelLogRepository
                .findRecentConsumptionPoints(vehicleId, PageRequest.of(0, 6)).stream()
                .map(point -> point.value())
                .toList();
        BigDecimal avgConsumption = recentConsumptions.isEmpty()
                ? null
                : recentConsumptions.stream()
                        .reduce(BigDecimal.ZERO, BigDecimal::add)
                        .divide(BigDecimal.valueOf(recentConsumptions.size()), 2, RoundingMode.HALF_UP);
        BigDecimal lastConsumption = fuelLogRepository
                .findFirstByVehicleIdAndComputedConsumptionIsNotNullOrderByDateDescOdometerDescIdDesc(vehicleId)
                .map(FuelLog::getComputedConsumption)
                .orElse(null);
        BigDecimal liters = aggregate.liters() != null ? aggregate.liters() : BigDecimal.ZERO;
        BigDecimal spent = aggregate.spent() != null ? aggregate.spent() : BigDecimal.ZERO;
        BigDecimal avgPrice = liters.signum() > 0
                ? spent.divide(liters, 3, RoundingMode.HALF_UP)
                : null;
        BigDecimal savings = aggregate.savings() != null ? aggregate.savings() : BigDecimal.ZERO;

        return new FuelDtos.FuelTotals(
                spent.setScale(2, RoundingMode.HALF_UP),
                liters.setScale(3, RoundingMode.HALF_UP),
                avgPrice,
                avgConsumption,
                lastConsumption,
                savings.setScale(2, RoundingMode.HALF_UP),
                aggregate.fills() != null ? Math.toIntExact(aggregate.fills()) : 0);
    }

    private int sanitizeLimit(int limit) {
        return Math.min(100, Math.max(1, limit));
    }

    public FuelDtos.FuelLogDto toDto(FuelLog log) {
        return new FuelDtos.FuelLogDto(
                log.getId(),
                log.getDate(),
                log.getOdometer(),
                log.getLiters().setScale(3, RoundingMode.HALF_UP),
                log.getPricePerLiter().setScale(3, RoundingMode.HALF_UP),
                log.getTotalCost().setScale(2, RoundingMode.HALF_UP),
                log.getStationName(),
                log.getStationLocation(),
                log.isFullTank(),
                log.getBoardComputerAvg(),
                log.getComputedConsumption(),
                savingsSummary(log),
                log.getCreatedAt());
    }

    private FuelDtos.SavingsSummary savingsSummary(FuelLog log) {
        if (log.getReferencePrice() == null) {
            return null;
        }
        BigDecimal current = log.getPricePerLiter();
        BigDecimal reference = log.getReferencePrice();
        BigDecimal difference = reference.subtract(current);
        BigDecimal percent = difference
                .divide(reference, 4, RoundingMode.HALF_UP)
                .multiply(ONE_HUNDRED)
                .setScale(1, RoundingMode.HALF_UP);
        BigDecimal storedSavings = log.getSavingsAmount() != null ? log.getSavingsAmount() : BigDecimal.ZERO;
        BigDecimal amount = difference.signum() > 0 ? storedSavings : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        BigDecimal unitSavings = difference.signum() > 0 ? difference.setScale(3, RoundingMode.HALF_UP) : BigDecimal.ZERO.setScale(3);
        String station = log.getStationName() != null ? log.getStationName() : "esta gasolinera";

        String message;
        if (difference.signum() > 0) {
            message = "Has ahorrado " + money(amount) + " (" + decimalComma(percent) + " %) frente a "
                    + referenceLabel(log.getSavingsType(), station) + ".";
        } else if (difference.signum() < 0) {
            message = "Has pagado un " + decimalComma(percent.abs()) + " % más que "
                    + referenceLabel(log.getSavingsType(), station) + ".";
        } else {
            message = "Has pagado lo mismo que " + referenceLabel(log.getSavingsType(), station) + ".";
        }

        return new FuelDtos.SavingsSummary(
                reference,
                current,
                unitSavings,
                amount,
                percent,
                log.getSavingsType(),
                message);
    }

    private String referenceLabel(String type, String station) {
        if ("STATION_AVERAGE".equals(type)) {
            return "tu media en " + station;
        }
        if ("PREVIOUS_FILL".equals(type)) {
            return "tu último repostaje";
        }
        return "tu precio de referencia";
    }

    private String money(BigDecimal value) {
        return String.format(ES, "%.2f €", value);
    }

    private String decimalComma(BigDecimal value) {
        return value.toPlainString().replace('.', ',');
    }

    private String formatKm(Integer km) {
        return String.format(ES, "%,d km", km);
    }

    private String stationKey(String location, String name) {
        String value = location != null && !location.isBlank() ? location : name;
        return value == null || value.isBlank() ? null : value.trim().toLowerCase(ES);
    }

    private String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private Map<String, Object> fuelLogSnapshot(FuelLog log) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("vehicleId", log.getVehicle() != null ? log.getVehicle().getId() : null);
        snapshot.put("date", log.getDate());
        snapshot.put("odometer", log.getOdometer());
        snapshot.put("liters", log.getLiters());
        snapshot.put("pricePerLiter", log.getPricePerLiter());
        snapshot.put("totalCost", log.getTotalCost());
        snapshot.put("stationName", log.getStationName());
        snapshot.put("stationLocation", log.getStationLocation());
        snapshot.put("fullTank", log.isFullTank());
        snapshot.put("boardComputerAvg", log.getBoardComputerAvg());
        snapshot.put("computedConsumption", log.getComputedConsumption());
        snapshot.put("clientMutationId", log.getClientMutationId());
        return snapshot;
    }
}
