import { describe, expect, it } from 'vitest';
import {
  MAX_CACHE_BYTES,
  MAX_CACHE_ENTRIES,
  MAX_ENTRY_BYTES,
  approximateBytes,
  cacheTtlFor,
  isExcludedCacheUrl,
  sanitizeCacheBody,
  selectEvictions,
  type CacheEntryMeta,
} from './offline-cache-policy';

describe('offline cache policy', () => {
  it('aplica TTL más corto a los datos que cambian más', () => {
    expect(cacheTtlFor('/api/v1/vehicles/1/dashboard')).toBe(2 * 60_000);
    expect(cacheTtlFor('/api/v1/vehicles/1/stats')).toBe(5 * 60_000);
    expect(cacheTtlFor('/api/v1/vehicles')).toBe(30 * 60_000);
    expect(cacheTtlFor('/api/v1/vehicles/1/fuel-logs?limit=20')).toBe(15 * 60_000);
    expect(cacheTtlFor('/api/v1/vehicles/1/service-records')).toBe(15 * 60_000);
  });

  it('excluye fotos, PDFs y autenticación de la caché', () => {
    expect(isExcludedCacheUrl('/api/v1/vehicles/1/photo')).toBe(true);
    expect(isExcludedCacheUrl('/api/v1/vehicles/1/dossier.pdf')).toBe(true);
    expect(isExcludedCacheUrl('/api/v1/auth/me')).toBe(true);
    expect(isExcludedCacheUrl('/api/v1/vehicles/1/fuel-logs')).toBe(false);
  });

  it('elimina photoData en cualquier nivel del cuerpo', () => {
    const sanitized = sanitizeCacheBody({
      id: 1,
      photoData: 'data:image/png;base64,AAAA',
      nested: [{ photoData: 'data:image/png;base64,BBBB', name: 'Taller' }],
    }) as {
      id: number;
      photoData?: string;
      nested: { photoData?: string; name: string }[];
    };

    expect(sanitized.id).toBe(1);
    expect(sanitized.photoData).toBeUndefined();
    expect(sanitized.nested[0].photoData).toBeUndefined();
    expect(sanitized.nested[0].name).toBe('Taller');
  });

  it('no cachea cuerpos que superan el límite por entrada', () => {
    expect(approximateBytes({ payload: 'x'.repeat(MAX_ENTRY_BYTES) })).toBeGreaterThan(
      MAX_ENTRY_BYTES,
    );
  });

  it('borra primero las entradas caducadas', () => {
    const now = 1_000_000;
    const keys = selectEvictions(
      [entry('caducada', 10, now - 1, now - 10), entry('vigente', 10, now + 60_000, now - 5)],
      now,
    );

    expect(keys).toEqual(['caducada']);
  });

  it('expulsa por LRU hasta respetar el presupuesto de tamaño', () => {
    const now = 1_000_000;
    const keys = selectEvictions(
      [
        entry('mas-antigua', 8, now + 60_000, now - 30),
        entry('media', 8, now + 60_000, now - 20),
        entry('reciente', 8, now + 60_000, now - 10),
      ],
      now,
      { maxBytes: 16, maxEntries: 10 },
    );

    expect(keys).toEqual(['mas-antigua']);
  });

  it('expulsa por LRU hasta respetar el número máximo de entradas', () => {
    const now = 1_000_000;
    const keys = selectEvictions(
      [
        entry('primera', 1, now + 60_000, now - 30),
        entry('segunda', 1, now + 60_000, now - 20),
        entry('tercera', 1, now + 60_000, now - 10),
      ],
      now,
      { maxBytes: MAX_CACHE_BYTES, maxEntries: 2 },
    );

    expect(keys).toEqual(['primera']);
  });
});

function entry(
  key: string,
  size: number,
  expiresAt: number,
  lastAccessedAt: number,
): CacheEntryMeta {
  return { key, size, savedAt: lastAccessedAt, lastAccessedAt, expiresAt };
}
