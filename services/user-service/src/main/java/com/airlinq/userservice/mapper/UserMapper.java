package com.airlinq.userservice.mapper;

import com.airlinq.userservice.dto.response.UserResponse;
import com.airlinq.userservice.entity.User;
import org.springframework.stereotype.Component;

@Component
public class UserMapper {
//helps in conversion of entity to UserResponse dto
    public UserResponse toResponse(User user) {
        return UserResponse.builder()
                .id(user.getId())
                .name(user.getName())
                .email(user.getEmail())
                .phone(user.getPhone())
                .role(user.getRole())
                .status(user.getStatus())
                .createdAt(user.getCreatedAt())
                .updatedAt(user.getUpdatedAt())
                .build();
    }
}