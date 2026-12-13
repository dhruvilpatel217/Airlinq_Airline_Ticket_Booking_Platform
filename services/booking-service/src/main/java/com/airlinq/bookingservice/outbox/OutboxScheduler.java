package com.airlinq.bookingservice.outbox;

import com.airlinq.bookingservice.config.BookingProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix = "booking.outbox", name = "enabled", havingValue = "true", matchIfMissing = true)
public class OutboxScheduler implements SchedulingConfigurer {
    private static final Logger log = LoggerFactory.getLogger(OutboxScheduler.class);

    private final OutboxRelay relay;
    private final BookingProperties properties;

    public OutboxScheduler(OutboxRelay relay, BookingProperties properties) {
        this.relay = relay;
        this.properties = properties;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        registrar.addFixedDelayTask(() -> {
            try {
                relay.runOnce();
            } catch (RuntimeException failure) {
                log.error("Booking outbox relay run failed; will retry next tick", failure);
            }
        }, properties.getOutbox().getInterval());
    }
}
