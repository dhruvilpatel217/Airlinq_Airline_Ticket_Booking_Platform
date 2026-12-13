package com.airlinq.notificationservice.repository;

import com.airlinq.notificationservice.entity.BookingContact;
import org.springframework.data.jpa.repository.JpaRepository;

public interface BookingContactRepository extends JpaRepository<BookingContact, String> {
}
