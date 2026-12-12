import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { Router } from '@angular/router';
import { catchError, switchMap, throwError } from 'rxjs';
import { environment } from '../../environments/environment';
import { AuthService } from './auth.service';
import { I18nService } from './i18n.service';
import { OfflineStoreService } from './offline-store.service';
import { SessionService } from './session.service';
import { ToastService } from './toast.service';

export const authInterceptor: HttpInterceptorFn = (req, next) => {
  const session = inject(SessionService);
  const auth = inject(AuthService);
  const router = inject(Router);
  const store = inject(OfflineStoreService);
  const toast = inject(ToastService);
  const i18n = inject(I18nService);

  const isApiRequest = req.url.startsWith(environment.apiUrl) || req.url.startsWith('/api/');
  const isEndpoint = (path: string): boolean => req.url.split('?')[0].endsWith(`/auth/${path}`);
  const isRefresh = isEndpoint('refresh');
  const isPublicAuth =
    isEndpoint('login') ||
    isEndpoint('register') ||
    isEndpoint('verify-email') ||
    isEndpoint('resend-verification') ||
    isEndpoint('refresh') ||
    isEndpoint('logout');
  const token = session.token();

  const headers: Record<string, string> = { 'Accept-Language': i18n.locale() };
  if (token && isApiRequest && !isPublicAuth) {
    headers['Authorization'] = `Bearer ${token}`;
  }
  const request = isApiRequest ? req.clone({ setHeaders: headers }) : req;

  const expireSession = (): void => {
    const hadSession = session.token() !== null;
    const userId = session.userId();
    session.clear();
    if (userId !== null) {
      void store.clearResponsesForUser(userId);
    }
    if (hadSession) {
      toast.info(i18n.t('errors.sessionExpired'));
      void router.navigate(['/login']);
    }
  };

  return next(request).pipe(
    catchError((error: unknown) => {
      const isUnauthorized = error instanceof HttpErrorResponse && error.status === 401;
      if (
        !isUnauthorized ||
        !isApiRequest ||
        isPublicAuth ||
        isRefresh ||
        session.token() === null
      ) {
        return throwError(() => error);
      }

      return auth.refresh().pipe(
        switchMap((response) =>
          next(
            req.clone({
              setHeaders: {
                ...headers,
                Authorization: `Bearer ${response.token}`,
              },
            }),
          ),
        ),
        catchError((refreshError: unknown) => {
          expireSession();
          return throwError(() => refreshError);
        }),
      );
    }),
  );
};
