package com.carhealth.api.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Locale;

/**
 * Guard de arranque: fuera de dev/test no se permite MAIL_ENABLED=false.
 *
 * Sin SMTP no se pueden enviar códigos de verificación y la alternativa
 * (escribirlos en el log) filtraría secretos a los registros de producción.
 */
@Service
@Profile("!dev & !test")
@ConditionalOnProperty(name = "app.mail.enabled", havingValue = "false", matchIfMissing = true)
public class UnconfiguredMailSender implements VerificationEmailSender {

    public UnconfiguredMailSender() {
        throw new IllegalStateException(
                "MAIL_ENABLED=false no está permitido fuera del perfil dev/test. "
                        + "Configura SMTP para evitar filtrar códigos de verificación en los logs.");
    }

    @Override
    public void sendVerificationCode(
            String email,
            String displayName,
            String code,
            Instant expiresAt,
            Locale locale) {
        throw new IllegalStateException("El correo no está configurado.");
    }
}
