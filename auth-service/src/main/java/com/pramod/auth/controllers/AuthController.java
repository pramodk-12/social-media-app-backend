package com.pramod.auth.controllers;

import com.pramod.auth.dto.AuthResponse;
import com.pramod.auth.dto.LoginRequestDto;
import com.pramod.auth.dto.RefreshRequest;
import com.pramod.auth.dto.RegisterRequestDto;
import com.pramod.auth.dto.RegisterResponse;
import com.pramod.auth.services.AuthService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    @PostMapping("/login")
    public AuthResponse login(@Valid @RequestBody LoginRequestDto request) {
        return authService.login(request);
    }

    /** A new access token and refresh token for a refresh token, which stops working. */
    @PostMapping("/refresh")
    public AuthResponse refresh(@Valid @RequestBody RefreshRequest request) {
        return authService.refresh(request);
    }

    /** Ends the refresh token's session. 204 whether or not the token was valid. */
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@Valid @RequestBody RefreshRequest request) {
        authService.logout(request);
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public RegisterResponse register(@Valid @RequestBody RegisterRequestDto request) {
        return authService.register(request);
    }
}
