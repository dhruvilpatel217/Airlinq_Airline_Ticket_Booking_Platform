package com.airlinq.seatservice.scheduler;

import com.airlinq.seatservice.config.SeatProperties;
import com.airlinq.seatservice.enums.SeatStatus;
import com.airlinq.seatservice.repository.SeatInstanceRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;

@Component
@ConditionalOnProperty(prefix = "seat.sweeper", name = "enabled", havingValue = "true", matchIfMissing = true)
public class ExpiredHoldSweeper implements SchedulingConfigurer {
    private static final Logger log = LoggerFactory.getLogger(ExpiredHoldSweeper.class);

    private final SeatInstanceRepository repository;
    private final TransactionTemplate transactionTemplate;
    private final SeatProperties properties;
    private final Clock clock;

    public ExpiredHoldSweeper(SeatInstanceRepository repository, TransactionTemplate transactionTemplate,
                              SeatProperties properties, Clock clock) {
        this.repository = repository;
        this.transactionTemplate = transactionTemplate;
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        registrar.addFixedDelayTask(this::sweep, properties.getSweeper().getInterval());
    }

    public int sweep() {
        Instant cutoff = clock.instant().minus(properties.getSweeper().getGrace());
        Integer released = transactionTemplate.execute(status -> repository.releaseExpiredHolds(
                cutoff, LocalDateTime.now(clock), SeatStatus.HELD, SeatStatus.AVAILABLE));
        if (released != null && released > 0) log.info("Released {} expired seat holds", released);
        return released == null ? 0 : released;
    }
}
