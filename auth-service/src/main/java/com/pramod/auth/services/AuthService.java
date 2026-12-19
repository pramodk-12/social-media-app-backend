package com.pramod.auth.services;

import com.pramod.auth.dto.AuthResponse;
import com.pramod.auth.dto.LoginRequestDto;
import com.pramod.auth.dto.RefreshRequest;
import com.pramod.auth.dto.RegisterRequestDto;
import com.pramod.auth.dto.RegisterResponse;

public interface AuthService {
    RegisterResponse register(RegisterRequestDto request);
    AuthResponse login(LoginRequestDto request);
    AuthResponse refresh(RefreshRequest request);
    void logout(RefreshRequest request);
}
