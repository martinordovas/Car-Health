import { Component, computed, effect, inject, signal, untracked } from '@angular/core';
import { RouterLink } from '@angular/router';
import { finalize } from 'rxjs';
import {
  consumption,
  dateMedium,
  decimal,
  errorMessage,
  km,
  liters as formatLiters,
  money,
  price,
} from '../../core/format';
import { FuelService } from '../../core/fuel.service';
import { localeTag } from '../../core/i18n';
import { I18nService } from '../../core/i18n.service';
import type { FuelLog, FuelTotals } from '../../core/models';
import { OfflineQueueService } from '../../core/offline-queue.service';
import { ToastService } from '../../core/toast.service';
import { VehicleStore } from '../../core/vehicle-store.service';
import { EmptyStateComponent } from '../../shared/empty-state/empty-state';
import { IconComponent } from '../../shared/icon/icon';
import { TranslatePipe } from '../../shared/i18n/translate.pipe';
import { PageHeaderComponent } from '../../shared/page-header/page-header';

interface MonthGroup {
  key: string;
  label: string;
  total: number;
  logs: FuelLog[];
}

@Component({
  selector: 'app-fuel-list-page',
  imports: [RouterLink, IconComponent, PageHeaderComponent, EmptyStateComponent, TranslatePipe],
  templateUrl: './fuel-list-page.html',
})
export class FuelListPageComponent {
  private readonly fuelService = inject(FuelService);
  readonly store = inject(VehicleStore);
  private readonly i18n = inject(I18nService);
  private readonly queue = inject(OfflineQueueService);
  private readonly toast = inject(ToastService);

  readonly vehicleName = computed(
    () => this.store.selected()?.name ?? this.i18n.t('common.yourCar'),
  );
  readonly logs = signal<FuelLog[]>([]);
  readonly summary = signal<FuelTotals | null>(null);
  readonly nextCursor = signal<string | null>(null);
  readonly hasMore = signal(false);
  readonly loading = signal(false);
  readonly loadingMore = signal(false);
  readonly error = signal<string | null>(null);
  private currentVehicleId: number | null = null;

  protected readonly money = money;
  protected readonly price = price;
  protected readonly km = km;
  protected readonly decimal = decimal;
  protected readonly consumption = consumption;
  protected readonly dateMedium = dateMedium;
  protected readonly formatLiters = formatLiters;

  readonly pendingLogs = computed(() => {
    const vehicle = this.store.selected();
    if (!vehicle) return [];
    return this.queue.itemsFor(vehicle.id, 'fuel').map((item) => item.preview as FuelLog);
  });

  readonly displayLogs = computed(() =>
    [...this.pendingLogs(), ...this.logs()].sort((a, b) => b.date.localeCompare(a.date)),
  );

  readonly groups = computed<MonthGroup[]>(() => {
    this.i18n.locale();
    const groups = new Map<string, MonthGroup>();
    const formatter = new Intl.DateTimeFormat(localeTag(this.i18n.locale()), {
      month: 'long',
      year: 'numeric',
    });
    for (const log of this.displayLogs()) {
      const date = new Date(log.date);
      const key = `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}`;
      let group = groups.get(key);
      if (!group) {
        const label = formatter.format(date);
        group = { key, label: label.charAt(0).toUpperCase() + label.slice(1), total: 0, logs: [] };
        groups.set(key, group);
      }
      group.logs.push(log);
      group.total += log.totalCost;
    }
    return [...groups.values()];
  });

  readonly totalSpent = computed(() => {
    const summary = this.summary();
    const server = summary
      ? summary.totalSpent
      : this.logs().reduce((sum, log) => sum + log.totalCost, 0);
    return server + this.pendingLogs().reduce((sum, log) => sum + log.totalCost, 0);
  });
  readonly totalLiters = computed(() => {
    const summary = this.summary();
    const server = summary
      ? summary.totalLiters
      : this.logs().reduce((sum, log) => sum + log.liters, 0);
    return server + this.pendingLogs().reduce((sum, log) => sum + log.liters, 0);
  });
  readonly totalSavings = computed(() => {
    const summary = this.summary();
    const server = summary
      ? summary.totalSavings
      : this.logs().reduce((sum, log) => sum + (log.savings?.savingsAmount ?? 0), 0);
    return (
      server + this.pendingLogs().reduce((sum, log) => sum + (log.savings?.savingsAmount ?? 0), 0)
    );
  });
  readonly fillCount = computed(() => {
    const summary = this.summary();
    return (summary ? summary.fillCount : this.logs().length) + this.pendingLogs().length;
  });
  readonly avgPrice = computed(() => {
    const liters = this.totalLiters();
    return liters > 0 ? this.totalSpent() / liters : null;
  });
  readonly avgConsumption = computed(() => {
    const summary = this.summary();
    if (summary?.avgConsumption != null) return summary.avgConsumption;
    const values = this.displayLogs()
      .map((log) => log.consumption)
      .filter((value): value is number => value !== null && value !== undefined);
    if (!values.length) return null;
    return values.slice(0, 6).reduce((sum, value) => sum + value, 0) / Math.min(values.length, 6);
  });
  readonly pendingCount = computed(
    () => this.queue.itemsFor(this.store.selected()?.id ?? 0, 'fuel').length,
  );

  constructor() {
    effect(() => {
      const vehicle = this.store.selected();
      this.queue.version();
      if (!vehicle) {
        this.logs.set([]);
        return;
      }
      if (vehicle.id === this.currentVehicleId) {
        // Los cambios en la cola ya actualizan la lista mediante displayLogs.
      }
      untracked(() => this.load(vehicle.id));
    });
  }

  load(vehicleId: number, cursor: string | null = null): void {
    this.currentVehicleId = vehicleId;
    if (cursor === null) {
      this.loading.set(true);
      this.summary.set(null);
      this.nextCursor.set(null);
      this.hasMore.set(false);
    } else {
      this.loadingMore.set(true);
    }
    this.error.set(null);
    this.fuelService
      .list(vehicleId, cursor)
      .pipe(
        finalize(() => {
          this.loading.set(false);
          this.loadingMore.set(false);
        }),
      )
      .subscribe({
        next: (page) => {
          if (this.currentVehicleId !== vehicleId) return;
          this.logs.update((logs) => (cursor ? [...logs, ...page.items] : page.items));
          this.summary.set(page.totals);
          this.nextCursor.set(page.nextCursor ?? null);
          this.hasMore.set(page.hasMore);
        },
        error: (error: unknown) => {
          this.error.set(errorMessage(error));
          this.toast.error(errorMessage(error));
        },
      });
  }

  loadMore(): void {
    const vehicleId = this.currentVehicleId;
    const cursor = this.nextCursor();
    if (!vehicleId || !cursor || this.loadingMore()) return;
    this.load(vehicleId, cursor);
  }

  retry(): void {
    if (this.currentVehicleId) this.load(this.currentVehicleId);
  }

  savingsLabel(log: FuelLog): string | null {
    if (!log.savings || log.savings.savingsAmount <= 0) return null;
    return this.i18n.t('fuel.list.savings', { amount: money(log.savings.savingsAmount) });
  }
}
