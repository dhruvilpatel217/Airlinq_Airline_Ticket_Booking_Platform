package com.airlinq.seatservice;

import com.airlinq.seatservice.config.SeatProperties;
import com.airlinq.seatservice.dto.request.ConfirmSeatsRequest;
import com.airlinq.seatservice.dto.request.HoldSeatsRequest;
import com.airlinq.seatservice.enums.SeatStatus;
import com.airlinq.seatservice.exception.HoldLostException;
import com.airlinq.seatservice.exception.SeatsUnavailableException;
import com.airlinq.seatservice.repository.SeatInstanceRepository;
import com.airlinq.seatservice.service.impl.SeatHoldServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SeatHoldServiceImplTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);

    private SeatInstanceRepository repository;
    private SeatHoldServiceImpl service;

    @BeforeEach
    void setUp() {
        repository = mock(SeatInstanceRepository.class);
        TransactionTemplate tx = mock(TransactionTemplate.class);
        doAnswer(call -> {
            call.<Consumer<TransactionStatus>>getArgument(0).accept(null);
            return null;
        }).when(tx).executeWithoutResult(any());
        when(tx.execute(any())).thenAnswer(call -> call.<TransactionCallback<?>>getArgument(0).doInTransaction(null));

        SeatProperties properties = new SeatProperties(Duration.ofMinutes(10), 9,
                new SeatProperties.Sweeper(false, Duration.ofSeconds(60), Duration.ofMinutes(5)));
        service = new SeatHoldServiceImpl(repository, tx, properties, CLOCK);
    }

    @Test
    void claimsSeatsInAscendingIdOrderToAvoidDeadlocks() {
        when(repository.tryHold(anyLong(), anyLong(), anyString(), anyLong(), any(), any(), any(), any(), any())).thenReturn(1);

        service.hold(holdRequest(List.of(30L, 10L, 20L, 10L)));   // unsorted, with a duplicate

        InOrder order = inOrder(repository);
        order.verify(repository).tryHold(eq(10L), anyLong(), anyString(), anyLong(), any(), any(), any(), any(), any());
        order.verify(repository).tryHold(eq(20L), anyLong(), anyString(), anyLong(), any(), any(), any(), any(), any());
        order.verify(repository).tryHold(eq(30L), anyLong(), anyString(), anyLong(), any(), any(), any(), any(), any());
        verify(repository, times(3)).tryHold(anyLong(), anyLong(), anyString(), anyLong(), any(), any(), any(), any(), any());
    }

    @Test
    void firstUnavailableSeatAbortsTheWholeHold() {
        when(repository.tryHold(eq(10L), anyLong(), anyString(), anyLong(), any(), any(), any(), any(), any())).thenReturn(1);
        when(repository.tryHold(eq(20L), anyLong(), anyString(), anyLong(), any(), any(), any(), any(), any())).thenReturn(0);

        assertThrows(SeatsUnavailableException.class, () -> service.hold(holdRequest(List.of(10L, 20L, 30L))));
        // Seat 30 is never attempted; seat 10 is undone by the transaction rollback.
        verify(repository, never()).tryHold(eq(30L), anyLong(), anyString(), anyLong(), any(), any(), any(), any(), any());
    }

    @Test
    void tooManySeatsIsRejectedBeforeTouchingTheDatabase() {
        assertThrows(IllegalArgumentException.class,
                () -> service.hold(holdRequest(List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L))));
        verifyNoInteractions(repository);
    }

    @Test
    void confirmFailsWhenAnySeatIsNoLongerOurs() {
        when(repository.confirm(anyCollection(), eq("BKG-123456"), any(), any(), any())).thenReturn(1);
        when(repository.countByIdInAndHoldRefAndStatus(anyCollection(), eq("BKG-123456"), eq(SeatStatus.BOOKED))).thenReturn(1L);

        ConfirmSeatsRequest request = new ConfirmSeatsRequest();
        request.setHoldRef("BKG-123456");
        request.setSeatInstanceIds(List.of(10L, 20L));

        assertThrows(HoldLostException.class, () -> service.confirm(request));
    }

    @Test
    void repeatedConfirmIsIdempotent() {
        // Second call: nothing left to update, but both seats are already BOOKED by this hold.
        when(repository.confirm(anyCollection(), eq("BKG-123456"), any(), any(), any())).thenReturn(0);
        when(repository.countByIdInAndHoldRefAndStatus(anyCollection(), eq("BKG-123456"), eq(SeatStatus.BOOKED))).thenReturn(2L);

        ConfirmSeatsRequest request = new ConfirmSeatsRequest();
        request.setHoldRef("BKG-123456");
        request.setSeatInstanceIds(List.of(10L, 20L));

        assertEquals(0, service.confirm(request).affectedSeats());
    }

    private static HoldSeatsRequest holdRequest(List<Long> ids) {
        HoldSeatsRequest request = new HoldSeatsRequest();
        request.setFlightInstanceId(500L);
        request.setSeatInstanceIds(ids);
        request.setHoldRef("BKG-123456");
        request.setUserId(42L);
        return request;
    }
}
