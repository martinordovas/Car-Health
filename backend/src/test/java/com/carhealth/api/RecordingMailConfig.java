package com.carhealth.api;

import com.carhealth.api.service.VerificationEmailSender;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@TestConfiguration
public class RecordingMailConfig {

    @Bean
    @Primary
    RecordingVerificationEmailSender recordingVerificationEmailSender() {
        return new RecordingVerificationEmailSender();
    }

    public static class RecordingVerificationEmailSender implements VerificationEmailSender {

        private final Map<String, String> codes = new ConcurrentHashMap<>();

        @Override
        public void sendVerificationCode(
                String email,
                String displayName,
                String code,
                Instant expiresAt,
                Locale locale) {
            codes.put(email.toLowerCase(Locale.ROOT), code);
        }

        public String codeFor(String email) {
            return codes.get(email.toLowerCase(Locale.ROOT));
        }
    }
}
