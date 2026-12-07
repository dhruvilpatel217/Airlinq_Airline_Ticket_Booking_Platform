package com.airlinq.userservice.service;

import com.airlinq.userservice.dto.response.UserResponse;

import java.util.List;

public interface UserService {

    UserResponse getProfile(Long userId);

    UserResponse getUserById(Long requestedUserId, Long currentUserId, String currentUserRole);

    List<UserResponse> getAllUsers();
}