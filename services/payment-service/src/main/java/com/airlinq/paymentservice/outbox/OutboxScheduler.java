package com.airlinq.paymentservice.outbox;

import com.airlinq.paymentservice.config.PaymentProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.stereotype.Component;

/** Polls the outbox on a fixed delay. Disabled in tests, which drive OutboxRelay directly. */
@Component
@ConditionalOnProperty(prefix = "payment.outbox", name = "enabled", havingValue = "true", matchIfMissing = true)
public class OutboxScheduler implements SchedulingConfigurer {
    private static final Logger log = LoggerFactory.getLogger(OutboxScheduler.class);

    private final OutboxRelay relay;
    private final PaymentProperties properties;

    public OutboxScheduler(OutboxRelay relay, PaymentProperties properties) {
        this.relay = relay;
        this.properties = properties;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        registrar.addFixedDelayTask(() -> {
            try {
                relay.runOnce();
            } catch (RuntimeException failure) {
                log.error("Outbox relay run failed; will retry next tick", failure);
            }
        }, properties.outbox().interval());
    }
}
