package com.carhealth.api.service;

import com.carhealth.api.error.RateLimitException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DossierRateLimiterTest {

    @Test
    void blocksRepeatedRequestsFromTheSameUser() {
        DossierRateLimiter limiter = new DossierRateLimiter(1, 5, 1);
        limiter.acquire(1L);
        try {
            assertThatThrownBy(() -> limiter.acquire(1L))
                    .isInstanceOf(RateLimitException.class);
        } finally {
            limiter.release();
        }
    }

    @Test
    void rejectsNewGenerationWhenAllSlotsAreBusy() {
        DossierRateLimiter limiter = new DossierRateLimiter(10, 5, 1);
        limiter.acquire(1L);
        try {
            assertThatThrownBy(() -> limiter.acquire(2L))
                    .isInstanceOf(RateLimitException.class);
        } finally {
            limiter.release();
        }

        assertThatCode(() -> {
            limiter.acquire(2L);
            limiter.release();
        }).doesNotThrowAnyException();
    }
}
