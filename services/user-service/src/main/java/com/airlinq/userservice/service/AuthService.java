package com.airlinq.userservice.service;

import com.airlinq.userservice.dto.request.LoginRequest;
import com.airlinq.userservice.dto.request.SignupRequest;
import com.airlinq.userservice.dto.response.AuthResponse;

public interface AuthService {

    AuthResponse signup(SignupRequest request);

    AuthResponse login(LoginRequest request);
}