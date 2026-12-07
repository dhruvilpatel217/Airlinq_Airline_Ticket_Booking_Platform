package com.airlinq.userservice.service.impl;

import com.airlinq.userservice.dto.response.UserResponse;
import com.airlinq.userservice.entity.User;
import com.airlinq.userservice.enums.Role;
import com.airlinq.userservice.exception.ResourceNotFoundException;
import com.airlinq.userservice.mapper.UserMapper;
import com.airlinq.userservice.repository.UserRepository;
import com.airlinq.userservice.service.UserService;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class UserServiceImpl implements UserService {

    private final UserRepository userRepository;
    private final UserMapper userMapper;

    public UserServiceImpl(
            UserRepository userRepository,
            UserMapper userMapper) {

        this.userRepository = userRepository;
        this.userMapper = userMapper;
    }

    @Override
    @Transactional(readOnly = true)
    public UserResponse getProfile(Long userId) {

        User user = userRepository.findById(userId)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "User not found"));

        return userMapper.toResponse(user);
    }

    @Override
    @Transactional(readOnly = true)
    public UserResponse getUserById(
            Long requestedUserId,
            Long currentUserId,
            String currentUserRole) {

        /*
         * SYSTEM_ADMIN can view any user.
         * USER / AIRLINE_OWNER can only view themselves.
         */
        boolean isAdmin =
                Role.SYSTEM_ADMIN.name().equals(currentUserRole);

        boolean isSelf =
                requestedUserId.equals(currentUserId);

        if (!isAdmin && !isSelf) {
            throw new AccessDeniedException(
                    "You do not have permission to access this user");
        }

        User user = userRepository.findById(requestedUserId)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "User not found"));

        return userMapper.toResponse(user);
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserResponse> getAllUsers() {

        return userRepository.findAll()
                .stream()
                .map(userMapper::toResponse)
                .toList();
    }
}