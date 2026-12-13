package com.airlinq.notificationservice.service;

import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public class NotificationContent {
    private final String subject;
    private final String body;
}
