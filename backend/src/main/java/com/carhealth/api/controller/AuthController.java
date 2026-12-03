package com.carhealth.api.controller;

import com.carhealth.api.dto.AuthDtos;
import com.carhealth.api.security.AuthUser;
import com.carhealth.api.service.AuthCookieService;
import com.carhealth.api.service.AuthRequestGuard;
import com.carhealth.api.service.AuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.Locale;

@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Autenticación", description = "Registro, login, sesiones y perfil del usuario")
public class AuthController {

    private final AuthService authService;
    private final AuthCookieService cookieService;
    private final AuthRequestGuard requestGuard;

    public AuthController(
            AuthService authService,
            AuthCookieService cookieService,
            AuthRequestGuard requestGuard) {
        this.authService = authService;
        this.cookieService = cookieService;
        this.requestGuard = requestGuard;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Crear una cuenta y enviar el código de verificación por correo")
    public AuthDtos.VerificationResponse register(
            @Valid @RequestBody AuthDtos.RegisterRequest request,
            Locale locale) {
        return authService.register(request, locale);
    }

    @PostMapping("/verify-email")
    @Operation(summary = "Verificar el correo con el código recibido")
    public AuthDtos.AuthResponse verifyEmail(
            @Valid @RequestBody AuthDtos.VerifyEmailRequest request,
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse) {
        AuthService.Session session = authService.verifyEmail(
                request, clientIp(httpRequest), userAgent(httpRequest));
        sendRefreshCookie(httpResponse, session.refreshToken());
        return session.response();
    }

    @PostMapping("/resend-verification")
    @Operation(summary = "Volver a enviar el código de verificación")
    public AuthDtos.VerificationResponse resendVerification(
            @Valid @RequestBody AuthDtos.ResendVerificationRequest request,
            Locale locale) {
        return authService.resendVerification(request.email(), locale);
    }

    @PostMapping("/login")
    @Operation(summary = "Iniciar sesión y obtener un token de acceso")
    public AuthDtos.AuthResponse login(
            @Valid @RequestBody AuthDtos.LoginRequest request,
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse) {
        AuthService.Session session = authService.login(
                request, clientIp(httpRequest), userAgent(httpRequest));
        sendRefreshCookie(httpResponse, session.refreshToken());
        return session.response();
    }

    @PostMapping("/refresh")
    @Operation(summary = "Renovar el token de acceso con la cookie de refresco")
    public AuthDtos.AuthResponse refresh(
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse) {
        requestGuard.ensureAllowedOrigin(httpRequest);
        AuthService.Session session = authService.refresh(
                cookieService.read(httpRequest), clientIp(httpRequest), userAgent(httpRequest));
        sendRefreshCookie(httpResponse, session.refreshToken());
        return session.response();
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Cerrar la sesión actual y revocar su refresh token")
    public void logout(HttpServletRequest httpRequest, HttpServletResponse httpResponse) {
        requestGuard.ensureAllowedOrigin(httpRequest);
        authService.logout(
                cookieService.read(httpRequest), clientIp(httpRequest), userAgent(httpRequest));
        httpResponse.addHeader(HttpHeaders.SET_COOKIE, cookieService.clear().toString());
    }

    @PostMapping("/logout-all")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Cerrar todas las sesiones del usuario e invalidar sus tokens")
    public void logoutAll(
            @AuthenticationPrincipal AuthUser user,
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse) {
        authService.logoutAll(user.id(), clientIp(httpRequest), userAgent(httpRequest));
        httpResponse.addHeader(HttpHeaders.SET_COOKIE, cookieService.clear().toString());
    }

    @GetMapping("/me")
    @Operation(summary = "Perfil del usuario autenticado")
    public AuthDtos.UserDto me(@AuthenticationPrincipal AuthUser user) {
        return authService.me(user.id());
    }

    @PatchMapping("/me")
    @Operation(summary = "Actualizar el nombre visible")
    public AuthDtos.UserDto updateProfile(
            @AuthenticationPrincipal AuthUser user,
            @Valid @RequestBody AuthDtos.UpdateProfileRequest request) {
        return authService.updateProfile(user.id(), request);
    }

    @PostMapping("/change-password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Cambiar la contraseña e invalidar todas las sesiones")
    public void changePassword(
            @AuthenticationPrincipal AuthUser user,
            @Valid @RequestBody AuthDtos.ChangePasswordRequest request,
            HttpServletRequest httpRequest,
            HttpServletResponse httpResponse) {
        authService.changePassword(
                user.id(), request, clientIp(httpRequest), userAgent(httpRequest));
        httpResponse.addHeader(HttpHeaders.SET_COOKIE, cookieService.clear().toString());
    }

    private void sendRefreshCookie(HttpServletResponse response, String rawToken) {
        response.addHeader(HttpHeaders.SET_COOKIE, cookieService.create(rawToken).toString());
    }

    private String clientIp(HttpServletRequest request) {
        // server.forward-headers-strategy=framework hace que getRemoteAddr()
        // devuelva la IP real cuando la petición llega a través de Caddy.
        return request.getRemoteAddr();
    }

    private String userAgent(HttpServletRequest request) {
        return request.getHeader(HttpHeaders.USER_AGENT);
    }
}
