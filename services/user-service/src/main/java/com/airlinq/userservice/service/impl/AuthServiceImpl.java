package com.airlinq.userservice.service.impl;

import com.airlinq.userservice.dto.request.LoginRequest;
import com.airlinq.userservice.dto.request.SignupRequest;
import com.airlinq.userservice.dto.response.AuthResponse;
import com.airlinq.userservice.dto.response.UserResponse;
import com.airlinq.userservice.entity.User;
import com.airlinq.userservice.enums.Role;
import com.airlinq.userservice.enums.UserStatus;
import com.airlinq.userservice.exception.AccountNotActiveException;
import com.airlinq.userservice.exception.DuplicateResourceException;
import com.airlinq.userservice.exception.InvalidCredentialsException;
import com.airlinq.userservice.mapper.UserMapper;
import com.airlinq.userservice.repository.UserRepository;
import com.airlinq.userservice.security.JwtService;
import com.airlinq.userservice.service.AuthService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthServiceImpl implements AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final UserMapper userMapper;

    @Value("${jwt.expiration-ms}")
    private long expirationMs;

    public AuthServiceImpl(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            UserMapper userMapper) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.userMapper = userMapper;
    }

    @Override
    @Transactional
    public AuthResponse signup(SignupRequest request) {
        String email = request.getEmail().trim().toLowerCase();
        String username = request.getUsername().trim().toLowerCase();

        // 1. Check if email already exists
        if (userRepository.existsByEmail(email)) {
            throw new DuplicateResourceException("An account with this email already exists");
        }

        // 2. Check if username already exists
        if (userRepository.existsByUsername(username)) {
            throw new DuplicateResourceException("This username is already taken");
        }

        if (request.getRole() == Role.SYSTEM_ADMIN) {
            throw new IllegalArgumentException("SYSTEM_ADMIN accounts cannot be created through signup");
        }

        Role role = request.getRole() == null ? Role.USER : request.getRole();

        // 3. Build user entity using the provided username
        User user = User.builder()
                .name(request.getName().trim())
                .username(username)
                .email(email)
                .password(passwordEncoder.encode(request.getPassword()))
                .phone(request.getPhone() != null ? request.getPhone().trim() : null)
                .role(role)
                .status(UserStatus.ACTIVE)
                .build();

        User savedUser = userRepository.save(user);

        String token = jwtService.generateToken(savedUser);
        UserResponse userResponse = userMapper.toResponse(savedUser);

        return AuthResponse.builder()
                .token(token)
                .tokenType("Bearer")
                .expiresIn(expirationMs)
                .user(userResponse)
                .build();
    }

    @Override
    public AuthResponse login(LoginRequest request) {

        // Email and username are both stored lower-case at signup.
        String identifier = request.identifier().trim().toLowerCase();

        // 1. Find user by email (contains '@') or by username. Same error either way, so the
        //    response never reveals which emails/usernames exist.
        User user = (identifier.contains("@")
                ? userRepository.findByEmail(identifier)
                : userRepository.findByUsername(identifier))
                .orElseThrow(() ->
                        new InvalidCredentialsException(
                                "Invalid email/username or password"));

        // 2. Verify password
        if (!passwordEncoder.matches(
                request.getPassword(),
                user.getPassword())) {

            throw new InvalidCredentialsException(
                    "Invalid email/username or password");
        }

        // 3. Check if account is active
        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new AccountNotActiveException(
                    "User account is not active");
        }

        // 4. Generate JWT
        String token = jwtService.generateToken(user);

        // 5. Convert entity to safe response DTO
        UserResponse userResponse = userMapper.toResponse(user);

        return AuthResponse.builder()
                .token(token)
                .tokenType("Bearer")
                .expiresIn(expirationMs)
                .user(userResponse)
                .build();
    }

}