import { TestBed } from '@angular/core/testing';
import { beforeEach, describe, expect, it } from 'vitest';
import { SessionService } from './session.service';

describe('SessionService', () => {
  beforeEach(() => {
    localStorage.clear();
    TestBed.resetTestingModule();
  });

  it('mantiene el access token solo en memoria', () => {
    const service = TestBed.inject(SessionService);

    service.save({
      token: 'access-token-en-memoria',
      expiresInSeconds: 900,
      user: {
        id: 1,
        email: 'driver@carhealth.test',
        displayName: 'Driver',
        createdAt: '2026-01-01T00:00:00Z',
      },
    });

    expect(service.token()).toBe('access-token-en-memoria');
    expect(service.isAuthenticated()).toBe(true);
    expect(localStorage.getItem('ch-token')).toBeNull();
    expect(JSON.stringify(localStorage)).not.toContain('access-token-en-memoria');
  });

  it('elimina el token legado de localStorage al arrancar', () => {
    localStorage.setItem('ch-token', 'token-antiguo');

    TestBed.inject(SessionService);

    expect(localStorage.getItem('ch-token')).toBeNull();
  });

  it('limpia el token y el usuario al cerrar sesión', () => {
    const service = TestBed.inject(SessionService);
    service.save({
      token: 'token',
      expiresInSeconds: 900,
      user: {
        id: 1,
        email: 'driver@carhealth.test',
        displayName: 'Driver',
        createdAt: '2026-01-01T00:00:00Z',
      },
    });

    service.clear();

    expect(service.token()).toBeNull();
    expect(service.user()).toBeNull();
    expect(localStorage.getItem('ch-user')).toBeNull();
  });
});
