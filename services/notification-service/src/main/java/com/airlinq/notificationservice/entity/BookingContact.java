package com.airlinq.notificationservice.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

@Entity
@Table(name = "booking_contacts")
@Getter
@Setter
@NoArgsConstructor
public class BookingContact {
    @Id
    @Column(name = "booking_ref", length = 20)
    private String bookingRef;

    @Column(name = "user_id")
    private Long userId;

    @Column(name = "contact_email", length = 150)
    private String contactEmail;

    @Column(name = "flight_number", length = 10)
    private String flightNumber;

    @Column(name = "departure_utc")
    private Instant departureUtc;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    @PreUpdate
    protected void touch() {
        this.updatedAt = Instant.now();
    }
}
