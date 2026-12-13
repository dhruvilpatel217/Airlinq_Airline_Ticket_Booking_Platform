package com.airlinq.bookingservice.service.impl;

import com.airlinq.bookingservice.client.SeatClient;
import com.airlinq.bookingservice.client.dto.SeatCommands;
import com.airlinq.bookingservice.dto.request.ConfirmBookingRequest;
import com.airlinq.bookingservice.dto.response.BookingResponse;
import com.airlinq.bookingservice.dto.response.PaymentViewResponse;
import com.airlinq.bookingservice.entity.Booking;
import com.airlinq.bookingservice.enums.BookingStatus;
import com.airlinq.bookingservice.enums.SeatSyncAction;
import com.airlinq.bookingservice.exception.DownstreamConflictException;
import com.airlinq.bookingservice.exception.RefundRequiredException;
import com.airlinq.bookingservice.exception.ResourceNotFoundException;
import com.airlinq.bookingservice.repository.BookingRepository;
import com.airlinq.bookingservice.service.BookingConfirmationService;
import com.airlinq.bookingservice.service.BookingMapper;
import com.airlinq.bookingservice.service.BookingStateStore;
import com.airlinq.bookingservice.service.SeatSync;
import org.springframework.stereotype.Service;

import java.util.EnumSet;
import java.util.List;

@Service
public class BookingConfirmationServiceImpl implements BookingConfirmationService {
    private static final EnumSet<BookingStatus> CONFIRMABLE = EnumSet.of(BookingStatus.PAYMENT_PENDING, BookingStatus.EXPIRED);

    private final BookingRepository repository;
    private final BookingStateStore stateStore;
    private final SeatSync seatSync;
    private final SeatClient seatClient;

    public BookingConfirmationServiceImpl(BookingRepository repository, BookingStateStore stateStore, SeatSync seatSync,
                                          SeatClient seatClient) {
        this.repository = repository;
        this.stateStore = stateStore;
        this.seatSync = seatSync;
        this.seatClient = seatClient;
    }

    @Override
    public PaymentViewResponse getForPayment(String bookingRef) {
        return BookingMapper.toPaymentView(find(bookingRef));
    }

    @Override
    public BookingResponse confirm(String bookingRef, ConfirmBookingRequest request) {
        Booking booking = find(bookingRef);
        if (booking.getStatus() == BookingStatus.CONFIRMED) return sameOrSecondPayment(booking, request.getPaymentId());
        if (!CONFIRMABLE.contains(booking.getStatus())) {
            throw new RefundRequiredException("BOOKING_NOT_CONFIRMABLE_" + booking.getStatus());
        }
        if (request.getAmount().compareTo(booking.getTotalAmount()) != 0) {
            throw new RefundRequiredException("AMOUNT_MISMATCH");
        }

        if (!secureSeats(booking)) {
            stateStore.markFailed(booking.getId(), CONFIRMABLE, "SEATS_LOST_AFTER_PAYMENT", true, SeatSyncAction.NONE);
            throw new RefundRequiredException("SEATS_LOST_AFTER_PAYMENT");
        }

        if (!stateStore.markConfirmed(booking.getId(), request.getPaymentId())) {
            Booking current = find(bookingRef);
            if (current.getStatus() == BookingStatus.CONFIRMED) return sameOrSecondPayment(current, request.getPaymentId());
            // cancelled while the payment was in flight: give seats back, refund
            stateStore.setSeatSyncAndRequireRefund(current.getId(), SeatSyncAction.CANCEL);
            seatSync.execute(current.getId(), current.getBookingRef(), SeatSyncAction.CANCEL);
            throw new RefundRequiredException("BOOKING_NOT_CONFIRMABLE_" + current.getStatus());
        }
        return BookingMapper.toResponse(find(bookingRef));
    }

    private boolean secureSeats(Booking booking) {
        List<Long> seatIds = booking.seatInstanceIds();
        SeatCommands.Confirm confirm = new SeatCommands.Confirm(booking.getBookingRef(), seatIds);
        try {
            seatClient.confirm(confirm);
            return true;
        } catch (DownstreamConflictException holdLost) {
            try {
                seatClient.hold(new SeatCommands.Hold(booking.getFlightInstanceId(), seatIds,
                        booking.getBookingRef(), booking.getUserId()));
                seatClient.confirm(confirm);
                return true;
            } catch (DownstreamConflictException taken) {
                return false;
            }
        }
    }

    private BookingResponse sameOrSecondPayment(Booking booking, String paymentId) {
        if (paymentId.equals(booking.getPaymentId())) return BookingMapper.toResponse(booking);
        throw new RefundRequiredException("ALREADY_CONFIRMED_BY_ANOTHER_PAYMENT");
    }

    private Booking find(String bookingRef) {
        return repository.findWithPassengersByBookingRef(bookingRef)
                .orElseThrow(() -> new ResourceNotFoundException("BOOKING_NOT_FOUND"));
    }
}
