import { Injectable } from '@angular/core';
import { openDB, type DBSchema, type IDBPDatabase } from 'idb';
import type { QueuedMutation } from './models';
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

export interface CachedResponse {
  key: string;
  body: unknown;
  savedAt: number;
  lastAccessedAt: number;
  expiresAt: number;
  size: number;
  userId: number | null;
}

export interface CacheStats {
  entries: number;
  bytes: number;
  maxBytes: number;
  maxEntries: number;
}

interface CarHealthDB extends DBSchema {
  responses: {
    key: string;
    value: CachedResponse;
    indexes: { 'by-user': number };
  };
  mutations: {
    key: string;
    value: QueuedMutation;
    indexes: { 'by-user': number };
  };
}

const DB_VERSION = 2;
const DB_NAME = 'carhealth-offline';

@Injectable({ providedIn: 'root' })
export class OfflineStoreService {
  private readonly dbPromise: Promise<IDBPDatabase<CarHealthDB>>;

  constructor() {
    this.dbPromise = openDB<CarHealthDB>(DB_NAME, DB_VERSION, {
      upgrade(db, oldVersion) {
        // La versión 1 guardaba respuestas sin TTL, tamaño ni usuario. Se
        // recrea el almacén para aplicar el nuevo esquema; la cola de
        // mutaciones pendientes se conserva intacta.
        if (oldVersion < 2) {
          if (db.objectStoreNames.contains('responses')) {
            db.deleteObjectStore('responses');
          }
          const responses = db.createObjectStore('responses', { keyPath: 'key' });
          responses.createIndex('by-user', 'userId');
        }
        if (!db.objectStoreNames.contains('mutations')) {
          const store = db.createObjectStore('mutations', { keyPath: 'id' });
          store.createIndex('by-user', 'userId');
        }
      },
    });
    void this.enforceBudget();
  }

  async getResponse(key: string): Promise<CachedResponse | undefined> {
    try {
      const db = await this.dbPromise;
      const tx = db.transaction('responses', 'readwrite');
      const cached = await tx.store.get(key);
      if (!cached) {
        await tx.done;
        return undefined;
      }
      if (!cached.expiresAt || cached.expiresAt <= Date.now()) {
        await tx.store.delete(key);
        await tx.done;
        return undefined;
      }
      cached.lastAccessedAt = Date.now();
      await tx.store.put(cached);
      await tx.done;
      return cached;
    } catch {
      return undefined;
    }
  }

  async putResponse(key: string, url: string, body: unknown, userId: number | null): Promise<void> {
    if (isExcludedCacheUrl(url)) return;
    if (
      typeof Blob !== 'undefined' &&
      (body instanceof Blob || body instanceof ArrayBuffer || ArrayBuffer.isView(body))
    ) {
      return;
    }
    const sanitized = sanitizeCacheBody(body);
    const size = approximateBytes(sanitized);
    if (!Number.isFinite(size) || size > MAX_ENTRY_BYTES) return;

    const now = Date.now();
    const record: CachedResponse = {
      key,
      body: sanitized,
      savedAt: now,
      lastAccessedAt: now,
      expiresAt: now + cacheTtlFor(url),
      size,
      userId,
    };
    try {
      const db = await this.dbPromise;
      const tx = db.transaction('responses', 'readwrite');
      const existing = (await tx.store.getAll()).filter((entry) => entry.key !== key).map(toMeta);
      const evictions = selectEvictions(
        [
          ...existing,
          { key, size, savedAt: now, lastAccessedAt: now, expiresAt: record.expiresAt },
        ],
        now,
      );
      if (evictions.includes(key)) {
        await tx.done;
        return;
      }
      for (const evictedKey of evictions) {
        await tx.store.delete(evictedKey);
      }
      await tx.store.put(record);
      await tx.done;
    } catch {
      // La caché es best-effort.
    }
  }

  async clearResponses(): Promise<void> {
    try {
      const db = await this.dbPromise;
      await db.clear('responses');
    } catch {
      // Ignorar.
    }
  }

  async clearResponsesForUser(userId: number): Promise<void> {
    try {
      const db = await this.dbPromise;
      const tx = db.transaction('responses', 'readwrite');
      const keys = await tx.store.index('by-user').getAllKeys(userId);
      await Promise.all(keys.map((key) => tx.store.delete(key)));
      await tx.done;
    } catch {
      // Ignorar.
    }
  }

  async getCacheStats(): Promise<CacheStats> {
    try {
      await this.enforceBudget();
      const db = await this.dbPromise;
      const all = await db.getAll('responses');
      const now = Date.now();
      const alive = all.filter((entry) => entry.expiresAt > now);
      return {
        entries: alive.length,
        bytes: alive.reduce((sum, entry) => sum + Math.max(0, entry.size), 0),
        maxBytes: MAX_CACHE_BYTES,
        maxEntries: MAX_CACHE_ENTRIES,
      };
    } catch {
      return { entries: 0, bytes: 0, maxBytes: MAX_CACHE_BYTES, maxEntries: MAX_CACHE_ENTRIES };
    }
  }

  async getMutations(): Promise<QueuedMutation[]> {
    try {
      const db = await this.dbPromise;
      return await db.getAll('mutations');
    } catch {
      return [];
    }
  }

  async addMutation(mutation: QueuedMutation): Promise<void> {
    const db = await this.dbPromise;
    await db.put('mutations', mutation);
  }

  async removeMutation(id: string): Promise<void> {
    const db = await this.dbPromise;
    await db.delete('mutations', id);
  }

  async countMutationsForUser(userId: number): Promise<number> {
    try {
      const db = await this.dbPromise;
      return await db.countFromIndex('mutations', 'by-user', userId);
    } catch {
      return 0;
    }
  }

  private async enforceBudget(): Promise<void> {
    try {
      const db = await this.dbPromise;
      const tx = db.transaction('responses', 'readwrite');
      const all = await tx.store.getAll();
      for (const key of selectEvictions(all.map(toMeta))) {
        await tx.store.delete(key);
      }
      await tx.done;
    } catch {
      // Ignorar.
    }
  }
}

function toMeta(entry: CachedResponse): CacheEntryMeta {
  return {
    key: entry.key,
    size: entry.size,
    savedAt: entry.savedAt,
    lastAccessedAt: entry.lastAccessedAt,
    expiresAt: entry.expiresAt,
  };
}
