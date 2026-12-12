package com.carhealth.api.service;

import com.carhealth.api.error.ApiException;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.Base64;

/**
 * Codifica el cursor de paginación (fecha, odómetro e id) en Base64 URL para
 * que el cliente no tenga que conocer el formato interno.
 */
public final class CursorCodec {

    private CursorCodec() {
    }

    public static String encode(LocalDateTime date, Integer odometer, Long id) {
        return encode(date.toString(), odometer, id);
    }

    public static String encode(LocalDate date, Integer odometer, Long id) {
        return encode(date.toString(), odometer, id);
    }

    public static FuelCursor decodeFuel(String cursor) {
        String[] parts = decode(cursor);
        try {
            return new FuelCursor(
                    LocalDateTime.parse(parts[0]),
                    Integer.valueOf(parts[1]),
                    Long.valueOf(parts[2]));
        } catch (DateTimeParseException | NumberFormatException ex) {
            throw invalidCursor();
        }
    }

    public static ServiceCursor decodeService(String cursor) {
        String[] parts = decode(cursor);
        try {
            return new ServiceCursor(
                    LocalDate.parse(parts[0]),
                    Integer.valueOf(parts[1]),
                    Long.valueOf(parts[2]));
        } catch (DateTimeParseException | NumberFormatException ex) {
            throw invalidCursor();
        }
    }

    private static String encode(String date, Integer odometer, Long id) {
        String payload = date + "|" + odometer + "|" + id;
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(StandardCharsets.UTF_8));
    }

    private static String[] decode(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            throw invalidCursor();
        }
        try {
            String payload = new String(
                    Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            String[] parts = payload.split("\\|");
            if (parts.length != 3) {
                throw invalidCursor();
            }
            return parts;
        } catch (IllegalArgumentException ex) {
            throw invalidCursor();
        }
    }

    private static ApiException invalidCursor() {
        return ApiException.badRequest("El cursor de paginación no es válido.");
    }

    public record FuelCursor(LocalDateTime date, Integer odometer, Long id) {
    }

    public record ServiceCursor(LocalDate date, Integer odometer, Long id) {
    }
}
