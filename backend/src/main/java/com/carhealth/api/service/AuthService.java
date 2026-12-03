package com.carhealth.api.service;

import com.carhealth.api.domain.User;
import com.carhealth.api.dto.AuthDtos;
import com.carhealth.api.error.ApiException;
import com.carhealth.api.error.EmailVerificationRequiredException;
import com.carhealth.api.error.RateLimitException;
import com.carhealth.api.repository.UserRepository;
import com.carhealth.api.security.JwtService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    static final Duration VERIFICATION_CODE_TTL = Duration.ofMinutes(10);
    static final Duration VERIFICATION_RESEND_COOLDOWN = Duration.ofSeconds(60);
    static final int MAX_VERIFICATION_ATTEMPTS = 5;

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final VerificationEmailSender emailSender;
    private final RefreshTokenService refreshTokenService;
    private final LoginRateLimiter rateLimiter;
    private final AuthEventService authEventService;
    private final SecureRandom secureRandom = new SecureRandom();
    private final String dummyPasswordHash;

    public AuthService(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            VerificationEmailSender emailSender,
            RefreshTokenService refreshTokenService,
            LoginRateLimiter rateLimiter,
            AuthEventService authEventService) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.emailSender = emailSender;
        this.refreshTokenService = refreshTokenService;
        this.rateLimiter = rateLimiter;
        this.authEventService = authEventService;
        // Hash de coste equivalente para que un correo inexistente tarde lo mismo
        // que uno existente y no se pueda enumerar por tiempo de respuesta.
        this.dummyPasswordHash = passwordEncoder.encode("dummy-" + UUID.randomUUID());
    }

    @Transactional
    public AuthDtos.VerificationResponse register(AuthDtos.RegisterRequest request, Locale locale) {
        String email = normalizeEmail(request.email());
        if (userRepository.existsByEmailIgnoreCase(email)) {
            throw ApiException.conflict("Ya existe una cuenta con ese correo electrónico.");
        }
        User user = new User(email, passwordEncoder.encode(request.password()), request.displayName().trim());
        userRepository.save(user);
        issueVerificationCode(user, locale);
        return verificationResponse(user);
    }

    @Transactional
    public Session login(AuthDtos.LoginRequest request, String ip, String userAgent) {
        String email = normalizeEmail(request.email());
        try {
            rateLimiter.checkAllowed(ip, email);
        } catch (RateLimitException ex) {
            log.warn("Intento de login bloqueado por rate limit (ip={}, retryAfter={}s)",
                    ip, ex.getRetryAfterSeconds());
            authEventService.record(
                    AuthEventService.LOGIN_BLOCKED, null, email, ip, userAgent,
                    "retryAfter=" + ex.getRetryAfterSeconds());
            throw ex;
        }

        User user = userRepository.findByEmailIgnoreCase(email).orElse(null);
        if (user == null) {
            passwordEncoder.matches(request.password(), dummyPasswordHash);
            rateLimiter.recordFailure(ip, email);
            authEventService.record(AuthEventService.LOGIN_FAILED, null, email, ip, userAgent, "unknown_account");
            throw ApiException.unauthorized("Correo o contraseña incorrectos.");
        }
        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            rateLimiter.recordFailure(ip, email);
            authEventService.record(AuthEventService.LOGIN_FAILED, user.getId(), email, ip, userAgent, "bad_password");
            throw ApiException.unauthorized("Correo o contraseña incorrectos.");
        }
        if (!user.isEmailVerified()) {
            throw new EmailVerificationRequiredException(
                    user.getEmail(),
                    remainingSeconds(user.getEmailVerificationExpiresAt()),
                    resendAfterSeconds(user.getEmailVerificationSentAt()));
        }

        rateLimiter.recordSuccess(ip, email);
        RefreshTokenService.IssuedRefreshToken refreshToken =
                refreshTokenService.issue(user.getId(), null, null, ip, userAgent);
        authEventService.record(AuthEventService.LOGIN_SUCCESS, user.getId(), email, ip, userAgent, null);
        return session(user, refreshToken);
    }

    @Transactional(noRollbackFor = ApiException.class)
    public Session verifyEmail(AuthDtos.VerifyEmailRequest request, String ip, String userAgent) {
        String email = normalizeEmail(request.email());
        User user = userRepository.findByEmailIgnoreCase(email)
                .orElseThrow(() -> invalidVerificationCode(email, null, ip, userAgent));

        if (user.isEmailVerified()) {
            throw ApiException.badRequest("El correo ya está verificado. Inicia sesión.");
        }

        Instant now = Instant.now();
        if (user.getEmailVerificationCodeHash() == null
                || user.getEmailVerificationExpiresAt() == null
                || now.isAfter(user.getEmailVerificationExpiresAt())
                || user.getEmailVerificationAttempts() >= MAX_VERIFICATION_ATTEMPTS) {
            throw invalidVerificationCode(email, user.getId(), ip, userAgent);
        }

        if (!passwordEncoder.matches(request.code().trim(), user.getEmailVerificationCodeHash())) {
            user.setEmailVerificationAttempts(user.getEmailVerificationAttempts() + 1);
            throw invalidVerificationCode(email, user.getId(), ip, userAgent);
        }

        user.setEmailVerified(true);
        clearVerificationCode(user);
        RefreshTokenService.IssuedRefreshToken refreshToken =
                refreshTokenService.issue(user.getId(), null, null, ip, userAgent);
        authEventService.record(AuthEventService.EMAIL_VERIFIED, user.getId(), email, ip, userAgent, null);
        return session(user, refreshToken);
    }

    @Transactional
    public AuthDtos.VerificationResponse resendVerification(String requestedEmail, Locale locale) {
        String email = normalizeEmail(requestedEmail);
        User user = userRepository.findByEmailIgnoreCase(email).orElse(null);

        // Respuesta genérica para no revelar si la cuenta existe.
        if (user == null || user.isEmailVerified()) {
            return genericVerificationResponse(email);
        }

        Instant now = Instant.now();
        if (user.getEmailVerificationSentAt() != null
                && now.isBefore(user.getEmailVerificationSentAt().plus(VERIFICATION_RESEND_COOLDOWN))) {
            throw ApiException.tooManyRequests("Espera un momento antes de pedir otro código.");
        }

        issueVerificationCode(user, locale);
        return verificationResponse(user);
    }

    @Transactional(readOnly = true)
    public AuthDtos.UserDto me(Long userId) {
        return toDto(requireUser(userId));
    }

    @Transactional
    public AuthDtos.UserDto updateProfile(Long userId, AuthDtos.UpdateProfileRequest request) {
        User user = requireUser(userId);
        user.setDisplayName(request.displayName().trim());
        return toDto(user);
    }

    @Transactional
    public void changePassword(
            Long userId,
            AuthDtos.ChangePasswordRequest request,
            String ip,
            String userAgent) {
        User user = requireUser(userId);
        if (!passwordEncoder.matches(request.currentPassword(), user.getPasswordHash())) {
            throw ApiException.badRequest("La contraseña actual no es correcta.");
        }
        user.setPasswordHash(passwordEncoder.encode(request.newPassword()));
        user.incrementTokenVersion();
        refreshTokenService.revokeAllForUser(user.getId(), Instant.now());
        authEventService.record(
                AuthEventService.PASSWORD_CHANGED, user.getId(), user.getEmail(), ip, userAgent, null);
    }

    public Session refresh(String rawRefreshToken, String ip, String userAgent) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw ApiException.unauthorized("La sesión ha caducado. Inicia sesión de nuevo.");
        }
        RefreshTokenService.RotatedRefreshToken rotated = refreshTokenService.rotate(rawRefreshToken, ip, userAgent);
        User user = requireUser(rotated.userId());
        if (!user.isEmailVerified()) {
            refreshTokenService.revokeAllForUser(user.getId(), Instant.now());
            throw ApiException.unauthorized("La sesión ha caducado. Inicia sesión de nuevo.");
        }
        authEventService.record(
                AuthEventService.TOKEN_REFRESHED, user.getId(), user.getEmail(), ip, userAgent, null);
        return session(user, rotated.token());
    }

    public void logout(String rawRefreshToken, String ip, String userAgent) {
        Long userId = refreshTokenService.revoke(rawRefreshToken, Instant.now());
        authEventService.record(AuthEventService.LOGOUT, userId, null, ip, userAgent, null);
    }

    @Transactional
    public void logoutAll(Long userId, String ip, String userAgent) {
        User user = requireUser(userId);
        user.incrementTokenVersion();
        refreshTokenService.revokeAllForUser(user.getId(), Instant.now());
        authEventService.record(
                AuthEventService.LOGOUT_ALL, user.getId(), user.getEmail(), ip, userAgent, null);
    }

    public User requireUser(Long userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> ApiException.unauthorized("La sesión ya no es válida."));
    }

    private Session session(User user, RefreshTokenService.IssuedRefreshToken refreshToken) {
        AuthDtos.AuthResponse response = new AuthDtos.AuthResponse(
                jwtService.generate(user),
                jwtService.getAccessExpirationSeconds(),
                toDto(user));
        return new Session(response, refreshToken.rawToken());
    }

    private void issueVerificationCode(User user, Locale locale) {
        String code = String.format("%06d", secureRandom.nextInt(1_000_000));
        Instant now = Instant.now();
        Instant expiresAt = now.plus(VERIFICATION_CODE_TTL);
        user.setEmailVerified(false);
        user.setEmailVerificationCodeHash(passwordEncoder.encode(code));
        user.setEmailVerificationExpiresAt(expiresAt);
        user.setEmailVerificationSentAt(now);
        user.setEmailVerificationAttempts(0);
        emailSender.sendVerificationCode(user.getEmail(), user.getDisplayName(), code, expiresAt, locale);
    }

    private void clearVerificationCode(User user) {
        user.setEmailVerificationCodeHash(null);
        user.setEmailVerificationExpiresAt(null);
        user.setEmailVerificationSentAt(null);
        user.setEmailVerificationAttempts(0);
    }

    private AuthDtos.VerificationResponse verificationResponse(User user) {
        return new AuthDtos.VerificationResponse(
                user.getEmail(),
                remainingSeconds(user.getEmailVerificationExpiresAt()),
                resendAfterSeconds(user.getEmailVerificationSentAt()),
                true);
    }

    private AuthDtos.VerificationResponse genericVerificationResponse(String email) {
        return new AuthDtos.VerificationResponse(
                email,
                (int) VERIFICATION_CODE_TTL.toSeconds(),
                (int) VERIFICATION_RESEND_COOLDOWN.toSeconds(),
                true);
    }

    private int remainingSeconds(Instant deadline) {
        if (deadline == null) return 0;
        return (int) Math.max(
                0,
                Math.ceil(Duration.between(Instant.now(), deadline).toMillis() / 1000.0));
    }

    private int resendAfterSeconds(Instant sentAt) {
        if (sentAt == null) return 0;
        return remainingSeconds(sentAt.plus(VERIFICATION_RESEND_COOLDOWN));
    }

    private ApiException invalidVerificationCode(String email, Long userId, String ip, String userAgent) {
        authEventService.record(
                AuthEventService.EMAIL_VERIFICATION_FAILED, userId, email, ip, userAgent, null);
        return ApiException.badRequest("El código no es válido o ha caducado.");
    }

    private AuthDtos.UserDto toDto(User user) {
        return new AuthDtos.UserDto(user.getId(), user.getEmail(), user.getDisplayName(), user.getCreatedAt());
    }

    private String normalizeEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    public record Session(AuthDtos.AuthResponse response, String refreshToken) {
    }
}
