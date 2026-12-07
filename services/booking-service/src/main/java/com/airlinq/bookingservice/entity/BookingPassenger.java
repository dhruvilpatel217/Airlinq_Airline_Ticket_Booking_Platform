package com.airlinq.bookingservice.entity;

import com.airlinq.bookingservice.enums.Gender;
import com.airlinq.bookingservice.enums.PassengerType;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;

@Entity
@Table(name = "booking_passengers",
        uniqueConstraints = @UniqueConstraint(name = "uk_passenger_booking_seat", columnNames = {"booking_id", "seat_instance_id"}))
@Getter
@Setter
@NoArgsConstructor
public class BookingPassenger {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "booking_id", nullable = false)
    private Booking booking;

    @Column(nullable = false, length = 50)
    private String firstName;

    @Column(nullable = false, length = 50)
    private String lastName;

    @Column(nullable = false)
    private LocalDate dateOfBirth;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Gender gender;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private PassengerType passengerType;

    @Column(name = "seat_instance_id", nullable = false)
    private Long seatInstanceId;

    @Column(nullable = false, length = 5)
    private String seatNumber;
}
