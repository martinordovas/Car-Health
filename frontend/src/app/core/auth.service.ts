import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Router } from '@angular/router';
import { Observable, catchError, finalize, map, of, shareReplay, tap, timeout } from 'rxjs';
import { environment } from '../../environments/environment';
import type { AuthResponse, User, VerificationResponse } from './models';
import { OfflineStoreService } from './offline-store.service';
import { SessionService } from './session.service';

@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly http = inject(HttpClient);
  private readonly session = inject(SessionService);
  private readonly store = inject(OfflineStoreService);
  private readonly router = inject(Router);
  private readonly base = `${environment.apiUrl}/auth`;

  private refreshInFlight$: Observable<AuthResponse> | null = null;

  login(email: string, password: string): Observable<AuthResponse> {
    return this.http
      .post<AuthResponse>(`${this.base}/login`, { email, password }, { withCredentials: true })
      .pipe(
        tap((response) => {
          void this.store.clearResponsesForUser(response.user.id);
          this.session.save(response);
        }),
      );
  }

  register(email: string, password: string, displayName: string): Observable<VerificationResponse> {
    return this.http.post<VerificationResponse>(`${this.base}/register`, {
      email,
      password,
      displayName,
    });
  }

  verifyEmail(email: string, code: string): Observable<AuthResponse> {
    return this.http
      .post<AuthResponse>(`${this.base}/verify-email`, { email, code }, { withCredentials: true })
      .pipe(
        tap((response) => {
          void this.store.clearResponsesForUser(response.user.id);
          this.session.save(response);
        }),
      );
  }

  resendVerification(email: string): Observable<VerificationResponse> {
    return this.http.post<VerificationResponse>(`${this.base}/resend-verification`, { email });
  }

  /**
   * Renueva el access token con la cookie HttpOnly. Las llamadas concurrentes
   * comparten la misma petición para no rotar el refresh token dos veces.
   */
  refresh(): Observable<AuthResponse> {
    if (!this.refreshInFlight$) {
      this.refreshInFlight$ = this.http
        .post<AuthResponse>(`${this.base}/refresh`, {}, { withCredentials: true })
        .pipe(
          tap((response) => this.session.save(response)),
          finalize(() => {
            this.refreshInFlight$ = null;
          }),
          shareReplay({ bufferSize: 1, refCount: false }),
        );
    }
    return this.refreshInFlight$;
  }

  restoreSession(): Observable<void> {
    return this.refresh().pipe(
      timeout(5000),
      map(() => undefined),
      catchError(() => of(undefined)),
    );
  }

  updateProfile(displayName: string): Observable<User> {
    return this.http
      .patch<User>(`${this.base}/me`, { displayName })
      .pipe(tap((user) => this.session.updateUser(user)));
  }

  changePassword(currentPassword: string, newPassword: string): Observable<void> {
    return this.http
      .post<void>(`${this.base}/change-password`, { currentPassword, newPassword })
      .pipe(tap(() => this.clearLocalSession(false)));
  }

  logout(redirect = true): void {
    this.http
      .post<void>(`${this.base}/logout`, {}, { withCredentials: true })
      .subscribe({ error: () => undefined });
    this.clearLocalSession(redirect);
  }

  logoutAll(redirect = true): void {
    this.http.post<void>(`${this.base}/logout-all`, {}).subscribe({ error: () => undefined });
    this.clearLocalSession(redirect);
  }

  private clearLocalSession(redirect: boolean): void {
    const userId = this.session.userId();
    this.session.clear();
    if (userId !== null) {
      void this.store.clearResponsesForUser(userId);
    }
    if (redirect) {
      void this.router.navigate(['/login']);
    }
  }
}
