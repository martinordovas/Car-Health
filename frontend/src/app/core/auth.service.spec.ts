import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { AuthService } from './auth.service';
import { OfflineStoreService } from './offline-store.service';
import { SessionService } from './session.service';

describe('AuthService cache cleanup', () => {
  let service: AuthService;
  let http: HttpTestingController;
  let store: { clearResponsesForUser: ReturnType<typeof vi.fn> };

  beforeEach(() => {
    localStorage.clear();
    store = { clearResponsesForUser: vi.fn().mockResolvedValue(undefined) };
    TestBed.configureTestingModule({
      providers: [
        AuthService,
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
        { provide: OfflineStoreService, useValue: store },
      ],
    });
    service = TestBed.inject(AuthService);
    http = TestBed.inject(HttpTestingController);
  });

  it('limpia solo la caché del usuario que cierra sesión', () => {
    const session = TestBed.inject(SessionService);
    session.save(authResponse(7));

    service.logout(false);

    const request = http.expectOne((req) => req.url.endsWith('/auth/logout'));
    request.flush({});

    expect(store.clearResponsesForUser).toHaveBeenCalledWith(7);
    expect(session.user()).toBeNull();
  });

  it('limpia la caché previa del usuario al iniciar sesión', () => {
    service.login('driver@carhealth.test', 'password123').subscribe();

    const request = http.expectOne((req) => req.url.endsWith('/auth/login'));
    request.flush(authResponse(12));

    expect(store.clearResponsesForUser).toHaveBeenCalledWith(12);
  });
});

function authResponse(userId: number) {
  return {
    token: 'access-token',
    expiresInSeconds: 900,
    user: {
      id: userId,
      email: 'driver@carhealth.test',
      displayName: 'Driver',
      createdAt: '2026-01-01T00:00:00Z',
    },
  };
}
