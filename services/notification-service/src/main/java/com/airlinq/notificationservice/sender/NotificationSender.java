package com.airlinq.notificationservice.sender;

public interface NotificationSender {

    void send(String recipient, String subject, String body);
}
