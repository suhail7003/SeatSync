package com.seatsync;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Configuration
@EnableScheduling
class ExpiryScheduling {}

@Component
@ConditionalOnProperty(name="seatsync.expiry.enabled", havingValue="true", matchIfMissing=true)
class ExpiryWorker {
    private final ReservationService reservations;
    ExpiryWorker(ReservationService reservations) { this.reservations = reservations; }
    @Scheduled(fixedDelayString="${seatsync.expiry.interval-ms:15000}")
    void expire() { reservations.expireBatch(100); }
}
