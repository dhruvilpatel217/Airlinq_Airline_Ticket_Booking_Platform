package com.airlinq.userservice.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.Map;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ApiError {

    private LocalDateTime timestamp;

    private int status;

    private String error;

    private String code;

    private String message;

    private String path;

    private Map<String, String> fieldErrors;
}
//{
//        "timestamp": "2026-09-17T14:40:00",
//        "status": 409,
//        "error": "CONFLICT",
//        "code": "EMAIL_ALREADY_EXISTS",
//        "message": "An account with this email already exists",
//        "path": "/auth/signup"
//}