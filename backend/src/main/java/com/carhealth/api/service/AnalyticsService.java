package com.carhealth.api.service;

import com.carhealth.api.domain.FuelLog;
import com.carhealth.api.domain.ServiceCategory;
import com.carhealth.api.domain.Vehicle;
import com.carhealth.api.dto.FuelDtos;
import com.carhealth.api.dto.MaintenanceDtos;
import com.carhealth.api.dto.StatsDtos;
import com.carhealth.api.dto.VehicleDtos;
import com.carhealth.api.repository.FuelLogRepository;
import com.carhealth.api.repository.ServiceRecordRepository;
import com.carhealth.api.repository.projection.CategoryAggregate;
import com.carhealth.api.repository.projection.ConsumptionPointRow;
import com.carhealth.api.repository.projection.FuelAggregate;
import com.carhealth.api.repository.projection.FuelPeriodTotals;
import com.carhealth.api.repository.projection.MonthlyFuelAggregate;
import com.carhealth.api.repository.projection.MonthlyServiceAggregate;
import com.carhealth.api.repository.projection.PricePointRow;
import com.carhealth.api.repository.projection.ServiceActivity;
import com.carhealth.api.repository.projection.ServiceAggregate;
import com.carhealth.api.repository.projection.ServicePeriodTotals;
import com.carhealth.api.repository.projection.StationAggregate;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Calcula KPIs y estadísticas con consultas agregadas. No carga el histórico
 * completo del vehículo en memoria.
 */
@Service
public class AnalyticsService {

    private static final String[] MONTH_LABELS = {
            "Ene", "Feb", "Mar", "Abr", "May", "Jun",
            "Jul", "Ago", "Sep", "Oct", "Nov", "Dic"
    };
    private static final DateTimeFormatter MONTH_KEY = DateTimeFormatter.ofPattern("yyyy-MM");
    private static final int MAX_CONSUMPTION_POINTS = 120;
    private static final int MAX_PRICE_POINTS = 180;
    private static final int RECENT_ACTIVITY = 5;

    private final FuelLogRepository fuelLogRepository;
    private final ServiceRecordRepository serviceRecordRepository;
    private final VehicleService vehicleService;
    private final MaintenanceService maintenanceService;

    public AnalyticsService(FuelLogRepository fuelLogRepository,
                            ServiceRecordRepository serviceRecordRepository,
                            VehicleService vehicleService,
                            MaintenanceService maintenanceService) {
        this.fuelLogRepository = fuelLogRepository;
        this.serviceRecordRepository = serviceRecordRepository;
        this.vehicleService = vehicleService;
        this.maintenanceService = maintenanceService;
    }

    @Transactional(readOnly = true)
    public VehicleDtos.DashboardDto dashboard(Long vehicleId, Long userId) {
        Vehicle vehicle = vehicleService.requireVehicle(vehicleId, userId);
        FuelAggregate fuel = fuelLogRepository.aggregateByVehicle(vehicleId);
        ServiceAggregate services = serviceRecordRepository.aggregateByVehicle(vehicleId);

        LocalDate today = LocalDate.now();
        LocalDate monthStartDate = today.withDayOfMonth(1);
        LocalDate last30Date = today.minusDays(30);
        LocalDate yearStartDate = today.withDayOfYear(1);
        FuelPeriodTotals fuelPeriod = fuelLogRepository.periodTotals(
                vehicleId,
                monthStartDate.atStartOfDay(),
                last30Date.atStartOfDay(),
                yearStartDate.atStartOfDay());
        ServicePeriodTotals servicePeriod = serviceRecordRepository.periodTotals(
                vehicleId, monthStartDate, last30Date);

        BigDecimal avgConsumption = averageConsumption(vehicleId, 6);
        BigDecimal lastConsumption = lastConsumption(vehicleId);
        List<MaintenanceDtos.RuleDto> upcoming = maintenanceService.upcoming(vehicle, 4);
        List<FuelLog> recentFuel = fuelLogRepository.findRecent(vehicleId, PageRequest.of(0, RECENT_ACTIVITY));
        List<ServiceActivity> recentServices = serviceRecordRepository.findRecentActivity(
                vehicleId, PageRequest.of(0, RECENT_ACTIVITY));

        return new VehicleDtos.DashboardDto(
                vehicleService.toDto(vehicle, false),
                buildKpis(vehicle, fuel, services, fuelPeriod, servicePeriod, avgConsumption, lastConsumption),
                upcoming,
                recentActivity(recentFuel, recentServices));
    }

    @Transactional(readOnly = true)
    public StatsDtos.VehicleStatsDto vehicleStats(Long vehicleId, Long userId) {
        Vehicle vehicle = vehicleService.requireVehicle(vehicleId, userId);
        FuelAggregate fuel = fuelLogRepository.aggregateByVehicle(vehicleId);
        ServiceAggregate services = serviceRecordRepository.aggregateByVehicle(vehicleId);
        BigDecimal avgConsumption = averageConsumption(vehicleId, 6);
        BigDecimal lastConsumption = lastConsumption(vehicleId);
        StatsDtos.Totals totals = buildTotals(vehicle, fuel, services, avgConsumption, lastConsumption);

        YearMonth currentMonth = YearMonth.now();
        YearMonth firstMonth = currentMonth.minusMonths(11);
        List<MonthlyFuelAggregate> fuelMonthly = fuelLogRepository.monthlyAggregates(
                vehicleId, firstMonth.atDay(1).atStartOfDay());
        List<MonthlyServiceAggregate> serviceMonthly = serviceRecordRepository.monthlyAggregates(
                vehicleId, firstMonth.atDay(1));
        List<StatsDtos.MonthlyPoint> monthly = buildMonthly(fuelMonthly, serviceMonthly);

        List<StatsDtos.ConsumptionPoint> consumption = fuelLogRepository
                .findRecentConsumptionPoints(vehicleId, PageRequest.of(0, MAX_CONSUMPTION_POINTS)).stream()
                .sorted(Comparator.comparing(ConsumptionPointRow::date))
                .map(row -> new StatsDtos.ConsumptionPoint(row.date(), row.odometer(), row.value()))
                .toList();
        List<StatsDtos.PricePoint> prices = fuelLogRepository
                .findRecentPricePoints(vehicleId, PageRequest.of(0, MAX_PRICE_POINTS)).stream()
                .sorted(Comparator.comparing(PricePointRow::date))
                .map(row -> new StatsDtos.PricePoint(row.date(), row.value()))
                .toList();
        List<StatsDtos.StationStats> stations = buildStations(vehicleId);
        List<StatsDtos.CategoryStat> categories = buildCategories(vehicleId);

        return new StatsDtos.VehicleStatsDto(totals, monthly, consumption, prices, stations, categories);
    }

    @Transactional(readOnly = true)
    public FuelDtos.FuelStatsDto fuelStats(Long vehicleId, Long userId) {
        StatsDtos.VehicleStatsDto stats = vehicleStats(vehicleId, userId);
        StatsDtos.Totals totals = stats.totals();
        FuelDtos.FuelTotals fuelTotals = new FuelDtos.FuelTotals(
                totals.fuelSpent(),
                totals.totalLiters(),
                totals.avgFuelPrice(),
                totals.avgConsumption(),
                totals.lastConsumption(),
                totals.totalSavings(),
                totals.fillCount());
        return new FuelDtos.FuelStatsDto(
                fuelTotals,
                stats.monthly(),
                stats.consumption(),
                stats.prices(),
                stats.stations());
    }

    private VehicleDtos.Kpis buildKpis(
            Vehicle vehicle,
            FuelAggregate fuel,
            ServiceAggregate services,
            FuelPeriodTotals fuelPeriod,
            ServicePeriodTotals servicePeriod,
            BigDecimal avgConsumption,
            BigDecimal lastConsumption) {
        BigDecimal fuelSpent = value(fuel.spent());
        BigDecimal serviceSpent = value(services.spent());
        BigDecimal totalSpent = fuelSpent.add(serviceSpent);
        BigDecimal totalLiters = value(fuel.liters());
        BigDecimal avgFuelPrice = totalLiters.signum() > 0
                ? fuelSpent.divide(totalLiters, 3, RoundingMode.HALF_UP)
                : null;
        BigDecimal spentThisMonth = value(fuelPeriod.monthSpent()).add(value(servicePeriod.monthSpent()));
        BigDecimal spentLast30Days = value(fuelPeriod.last30DaysSpent()).add(value(servicePeriod.last30DaysSpent()));
        BigDecimal savingsThisYear = value(fuelPeriod.yearSavings());

        return new VehicleDtos.Kpis(
                avgConsumption,
                lastConsumption,
                spentThisMonth.setScale(2, RoundingMode.HALF_UP),
                spentLast30Days.setScale(2, RoundingMode.HALF_UP),
                savingsThisYear.setScale(2, RoundingMode.HALF_UP),
                totalSpent.setScale(2, RoundingMode.HALF_UP),
                fuelSpent.setScale(2, RoundingMode.HALF_UP),
                serviceSpent.setScale(2, RoundingMode.HALF_UP),
                costPerKm(vehicle, fuel.minOdometer(), services.minOdometer(), totalSpent),
                totalLiters.setScale(3, RoundingMode.HALF_UP),
                avgFuelPrice,
                fuel.fills() != null ? fuel.fills() : 0,
                services.records() != null ? services.records() : 0);
    }

    private StatsDtos.Totals buildTotals(
            Vehicle vehicle,
            FuelAggregate fuel,
            ServiceAggregate services,
            BigDecimal avgConsumption,
            BigDecimal lastConsumption) {
        BigDecimal fuelSpent = value(fuel.spent());
        BigDecimal serviceSpent = value(services.spent());
        BigDecimal totalSpent = fuelSpent.add(serviceSpent);
        BigDecimal liters = value(fuel.liters());
        BigDecimal avgPrice = liters.signum() > 0
                ? fuelSpent.divide(liters, 3, RoundingMode.HALF_UP)
                : null;

        return new StatsDtos.Totals(
                fuelSpent.setScale(2, RoundingMode.HALF_UP),
                serviceSpent.setScale(2, RoundingMode.HALF_UP),
                totalSpent.setScale(2, RoundingMode.HALF_UP),
                liters.setScale(3, RoundingMode.HALF_UP),
                avgPrice,
                avgConsumption,
                lastConsumption,
                value(fuel.savings()).setScale(2, RoundingMode.HALF_UP),
                costPerKm(vehicle, fuel.minOdometer(), services.minOdometer(), totalSpent),
                fuel.fills() != null ? Math.toIntExact(fuel.fills()) : 0,
                services.records() != null ? Math.toIntExact(services.records()) : 0);
    }

    private List<StatsDtos.MonthlyPoint> buildMonthly(
            List<MonthlyFuelAggregate> fuelMonthly,
            List<MonthlyServiceAggregate> serviceMonthly) {
        Map<String, MonthlyFuelAggregate> fuelByMonth = fuelMonthly.stream()
                .collect(Collectors.toMap(
                        aggregate -> monthKey(aggregate.year(), aggregate.month()),
                        aggregate -> aggregate,
                        (first, second) -> first));
        Map<String, MonthlyServiceAggregate> serviceByMonth = serviceMonthly.stream()
                .collect(Collectors.toMap(
                        aggregate -> monthKey(aggregate.year(), aggregate.month()),
                        aggregate -> aggregate,
                        (first, second) -> first));

        List<StatsDtos.MonthlyPoint> result = new ArrayList<>();
        YearMonth current = YearMonth.now();
        for (int i = 11; i >= 0; i--) {
            YearMonth month = current.minusMonths(i);
            String key = month.format(MONTH_KEY);
            MonthlyFuelAggregate fuel = fuelByMonth.get(key);
            MonthlyServiceAggregate service = serviceByMonth.get(key);

            BigDecimal fuelSpent = fuel != null ? value(fuel.spent()).setScale(2, RoundingMode.HALF_UP) : BigDecimal.ZERO.setScale(2);
            BigDecimal serviceSpent = service != null ? value(service.spent()).setScale(2, RoundingMode.HALF_UP) : BigDecimal.ZERO.setScale(2);
            BigDecimal total = fuelSpent.add(serviceSpent);
            BigDecimal liters = fuel != null ? value(fuel.liters()).setScale(3, RoundingMode.HALF_UP) : BigDecimal.ZERO.setScale(3);
            BigDecimal savings = fuel != null ? value(fuel.savings()).setScale(2, RoundingMode.HALF_UP) : BigDecimal.ZERO.setScale(2);
            BigDecimal consumption = fuel != null && fuel.avgConsumption() != null
                    ? BigDecimal.valueOf(fuel.avgConsumption()).setScale(2, RoundingMode.HALF_UP)
                    : null;

            result.add(new StatsDtos.MonthlyPoint(
                    key,
                    MONTH_LABELS[month.getMonthValue() - 1],
                    fuelSpent,
                    serviceSpent,
                    total,
                    liters,
                    savings,
                    consumption));
        }
        return result;
    }

    private List<StatsDtos.StationStats> buildStations(Long vehicleId) {
        Map<String, BigDecimal> lastPrices = new LinkedHashMap<>();
        for (Object[] row : fuelLogRepository.findLastPricesByStation(vehicleId)) {
            lastPrices.put((String) row[0], toBigDecimal(row[1]));
        }

        List<StatsDtos.StationStats> result = new ArrayList<>();
        for (StationAggregate station : fuelLogRepository.stationAggregates(vehicleId)) {
            BigDecimal lastPrice = lastPrices.get(station.key());
            BigDecimal bestPrice = station.bestPrice() != null ? station.bestPrice() : lastPrice;
            BigDecimal liters = value(station.liters());
            BigDecimal spent = value(station.spent());
            BigDecimal avgPrice = liters.signum() > 0
                    ? spent.divide(liters, 3, RoundingMode.HALF_UP)
                    : lastPrice;

            result.add(new StatsDtos.StationStats(
                    station.name() != null ? station.name() : "Sin gasolinera",
                    station.location(),
                    station.fills() != null ? Math.toIntExact(station.fills()) : 0,
                    avgPrice,
                    bestPrice,
                    lastPrice,
                    spent.setScale(2, RoundingMode.HALF_UP),
                    value(station.savings()).setScale(2, RoundingMode.HALF_UP)));
        }

        result.sort(Comparator.comparing(StatsDtos.StationStats::totalSpent).reversed());
        return result;
    }

    private List<StatsDtos.CategoryStat> buildCategories(Long vehicleId) {
        return serviceRecordRepository.categoryAggregates(vehicleId).stream()
                .map(aggregate -> new StatsDtos.CategoryStat(
                        aggregate.category(),
                        value(aggregate.total()).setScale(2, RoundingMode.HALF_UP),
                        aggregate.count() != null ? Math.toIntExact(aggregate.count()) : 0))
                .sorted(Comparator.comparing(StatsDtos.CategoryStat::total).reversed())
                .toList();
    }

    private List<VehicleDtos.ActivityItem> recentActivity(
            List<FuelLog> fuelLogs,
            List<ServiceActivity> services) {
        List<VehicleDtos.ActivityItem> activity = new ArrayList<>();
        for (FuelLog log : fuelLogs) {
            String title = log.getStationName() != null ? "Repostaje en " + log.getStationName() : "Repostaje";
            String subtitle = String.format("%s L · %,d km",
                    log.getLiters().stripTrailingZeros().toPlainString(), log.getOdometer());
            activity.add(new VehicleDtos.ActivityItem(
                    "FUEL", log.getId(), log.getDate(), title, subtitle, log.getTotalCost()));
        }
        for (ServiceActivity record : services) {
            String subtitle = categoryLabel(record.category()) + " · "
                    + (record.performedBy().name().equals("DIY") ? "Por tu cuenta" : "Taller");
            activity.add(new VehicleDtos.ActivityItem(
                    "SERVICE", record.id(), record.date().atTime(LocalTime.NOON),
                    record.title(), subtitle, record.totalCost()));
        }
        activity.sort(Comparator.comparing(VehicleDtos.ActivityItem::date).reversed());
        return activity.stream().limit(RECENT_ACTIVITY).toList();
    }

    private BigDecimal averageConsumption(Long vehicleId, int limit) {
        List<BigDecimal> values = fuelLogRepository
                .findRecentConsumptionPoints(vehicleId, PageRequest.of(0, limit)).stream()
                .map(ConsumptionPointRow::value)
                .filter(Objects::nonNull)
                .toList();
        if (values.isEmpty()) {
            return null;
        }
        BigDecimal sum = values.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        return sum.divide(BigDecimal.valueOf(values.size()), 2, RoundingMode.HALF_UP);
    }

    private BigDecimal lastConsumption(Long vehicleId) {
        return fuelLogRepository
                .findFirstByVehicleIdAndComputedConsumptionIsNotNullOrderByDateDescOdometerDescIdDesc(vehicleId)
                .map(FuelLog::getComputedConsumption)
                .orElse(null);
    }

    private BigDecimal costPerKm(
            Vehicle vehicle,
            Integer minFuelOdometer,
            Integer minServiceOdometer,
            BigDecimal totalSpent) {
        Integer minOdometer = null;
        if (minFuelOdometer != null && minServiceOdometer != null) {
            minOdometer = Math.min(minFuelOdometer, minServiceOdometer);
        } else if (minFuelOdometer != null) {
            minOdometer = minFuelOdometer;
        } else if (minServiceOdometer != null) {
            minOdometer = minServiceOdometer;
        }
        if (minOdometer == null) {
            return null;
        }
        int distance = vehicle.getCurrentOdometer() - minOdometer;
        if (distance <= 0) {
            return null;
        }
        return totalSpent.divide(BigDecimal.valueOf(distance), 3, RoundingMode.HALF_UP);
    }

    private String monthKey(Integer year, Integer month) {
        return String.format("%04d-%02d", year, month);
    }

    private BigDecimal value(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }

    private BigDecimal toBigDecimal(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        return new BigDecimal(value.toString());
    }

    private String categoryLabel(ServiceCategory category) {
        return switch (category) {
            case PREVENTIVE -> "Mantenimiento preventivo";
            case CORRECTIVE -> "Reparación";
            case MODIFICATION -> "Mejora";
            case LEGAL -> "Trámite legal";
        };
    }
}
