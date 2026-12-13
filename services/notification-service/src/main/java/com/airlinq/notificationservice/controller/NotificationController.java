package com.airlinq.notificationservice.controller;

import com.airlinq.notificationservice.dto.response.NotificationResponse;
import com.airlinq.notificationservice.service.NotificationService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/notifications")
public class NotificationController {
    private final NotificationService notificationService;

    public NotificationController(NotificationService notificationService) { this.notificationService = notificationService; }

    @GetMapping("/my")
    public List<NotificationResponse> myNotifications() { return notificationService.getMyNotifications(); }
}
