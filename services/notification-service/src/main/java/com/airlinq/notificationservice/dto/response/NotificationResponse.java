package com.airlinq.notificationservice.dto.response;

import com.airlinq.notificationservice.enums.NotificationChannel;
import com.airlinq.notificationservice.enums.NotificationStatus;
import com.airlinq.notificationservice.enums.NotificationType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class NotificationResponse {

    private Long id;
    private String bookingRef;
    private NotificationType type;
    private NotificationChannel channel;
    private String recipient;
    private String subject;
    private String body;
    private NotificationStatus status;
    private Instant createdAt;
    private Instant sentAt;
}
