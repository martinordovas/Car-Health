const MINUTE = 60_000;

export const MAX_CACHE_BYTES = 20 * 1024 * 1024;
export const MAX_CACHE_ENTRIES = 200;
export const MAX_ENTRY_BYTES = 2 * 1024 * 1024;

export interface CacheBudget {
  maxBytes: number;
  maxEntries: number;
}

export interface CacheEntryMeta {
  key: string;
  size: number;
  savedAt: number;
  lastAccessedAt: number;
  expiresAt: number;
}

const DEFAULT_BUDGET: CacheBudget = {
  maxBytes: MAX_CACHE_BYTES,
  maxEntries: MAX_CACHE_ENTRIES,
};

/**
 * TTL por tipo de respuesta. Los datos que cambian más (dashboard y
 * estadísticas) caducan antes; el garaje y los históricos aguantan más.
 */
export function cacheTtlFor(url: string): number {
  const path = url.split('?')[0];
  if (path.endsWith('/dashboard')) return 2 * MINUTE;
  if (path.endsWith('/stats')) return 5 * MINUTE;
  if (/\/vehicles(?:\/\d+)?$/.test(path)) return 30 * MINUTE;
  if (
    path.endsWith('/fuel-logs') ||
    path.endsWith('/service-records') ||
    path.endsWith('/maintenance-rules')
  ) {
    return 15 * MINUTE;
  }
  return 10 * MINUTE;
}

/**
 * Respuestas que nunca deben guardarse: binarios, PDFs y autenticación.
 */
export function isExcludedCacheUrl(url: string): boolean {
  const path = url.split('?')[0];
  return path.includes('/photo') || path.includes('/dossier.pdf') || path.includes('/auth/');
}

/**
 * Elimina la foto en base64 de las respuestas cacheadas. La foto se sirve
 * aparte y no debe duplicarse en cada copia del vehículo.
 */
export function sanitizeCacheBody(value: unknown): unknown {
  if (Array.isArray(value)) {
    return value.map((item) => sanitizeCacheBody(item));
  }
  if (value !== null && typeof value === 'object') {
    const result: Record<string, unknown> = {};
    for (const [key, item] of Object.entries(value)) {
      if (key === 'photoData') continue;
      result[key] = sanitizeCacheBody(item);
    }
    return result;
  }
  return value;
}

/**
 * Estimación conservadora del espacio que ocupará el valor en IndexedDB.
 * Se usa UTF-16 (2 bytes por carácter); si no se puede serializar, no se cachea.
 */
export function approximateBytes(value: unknown): number {
  try {
    const json = JSON.stringify(value);
    return json == null ? 0 : json.length * 2;
  } catch {
    return Number.POSITIVE_INFINITY;
  }
}

/**
 * Devuelve las claves que deben borrarse: primero las caducadas y después las
 * menos usadas recientemente (LRU) hasta cumplir el presupuesto.
 */
export function selectEvictions(
  entries: CacheEntryMeta[],
  now = Date.now(),
  budget: CacheBudget = DEFAULT_BUDGET,
): string[] {
  const alive = entries.filter((entry) => entry.expiresAt > now);
  const evicted = new Set(
    entries.filter((entry) => entry.expiresAt <= now).map((entry) => entry.key),
  );

  let bytes = alive.reduce((sum, entry) => sum + Math.max(0, entry.size), 0);
  let count = alive.length;
  const oldestFirst = [...alive].sort((a, b) => a.lastAccessedAt - b.lastAccessedAt);

  for (const entry of oldestFirst) {
    if (bytes <= budget.maxBytes && count <= budget.maxEntries) break;
    evicted.add(entry.key);
    bytes -= Math.max(0, entry.size);
    count--;
  }
  return [...evicted];
}
