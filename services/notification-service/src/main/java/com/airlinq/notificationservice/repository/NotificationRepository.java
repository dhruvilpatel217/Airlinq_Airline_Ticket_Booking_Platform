package com.airlinq.notificationservice.repository;

import com.airlinq.notificationservice.entity.Notification;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface NotificationRepository extends JpaRepository<Notification, Long> {

    Optional<Notification> findByEventId(String eventId);

    List<Notification> findTop50ByUserIdOrderByCreatedAtDescIdDesc(Long userId);
}
