package com.pramod.user.controllers;

import com.pramod.common.exception.ResourceNotFoundException;
import com.pramod.common.security.GatewayHeaders;
import com.pramod.common.web.GlobalExceptionHandler;
import com.pramod.user.config.SecurityConfig;
import com.pramod.user.dto.UpdateProfileRequest;
import com.pramod.user.entities.UserEntity;
import com.pramod.user.repositories.UserRepository;
import com.pramod.user.services.UserService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Web-layer test with the real security config and error handler, so it checks the
 * API contract clients see: status codes, problem bodies and identity handling.
 */
@WebMvcTest(UserController.class)
@Import({SecurityConfig.class, GlobalExceptionHandler.class})
@DisplayName("User Controller - Web Layer Test")
class UserControllerTest {

    private static final String USER_ID = "user-1";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private UserService userService;

    // @EnableMongoRepositories on the application class registers it even in a web slice
    @MockitoBean
    private UserRepository userRepository;

    private static UserEntity user() {
        return UserEntity.builder()
                .id(USER_ID).username("pramod_dev").email("pramod@test.com").bio("Java Developer").build();
    }

    @Test
    void getById_returnsPublicProfileWithoutEmail() throws Exception {
        when(userService.getUserById(USER_ID)).thenReturn(user());

        mockMvc.perform(get("/api/users/" + USER_ID).header(GatewayHeaders.USER_ID, "someone-else"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("pramod_dev"))
                .andExpect(jsonPath("$.email").doesNotExist());
    }

    @Test
    void getById_unknownUser_returns404Problem() throws Exception {
        when(userService.getUserById("missing")).thenThrow(new ResourceNotFoundException("User", "missing"));

        mockMvc.perform(get("/api/users/missing").header(GatewayHeaders.USER_ID, USER_ID))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.title").value("Not Found"))
                .andExpect(jsonPath("$.detail").value("User not found: missing"))
                .andExpect(jsonPath("$.instance").value("/api/users/missing"));
    }

    @Test
    void getMe_returnsOwnProfileWithEmail() throws Exception {
        when(userService.getUserById(USER_ID)).thenReturn(user());

        mockMvc.perform(get("/api/users/me").header(GatewayHeaders.USER_ID, USER_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(USER_ID))
                .andExpect(jsonPath("$.email").value("pramod@test.com"));
    }

    @Test
    void request_withoutGatewayIdentity_returns401Problem() throws Exception {
        mockMvc.perform(get("/api/users/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(401));

        verifyNoInteractions(userService);
    }

    @Test
    void updateMe_updatesOnlyTheCallersProfile() throws Exception {
        when(userService.updateProfile(eq(USER_ID), any())).thenReturn(user());

        mockMvc.perform(patch("/api/users/me")
                        .header(GatewayHeaders.USER_ID, USER_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bio\":\"Java Developer\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bio").value("Java Developer"));

        verify(userService).updateProfile(USER_ID, new UpdateProfileRequest(null, "Java Developer"));
    }

    @Test
    void updateMe_bioTooLong_returns400WithFieldError() throws Exception {
        String tooLong = "x".repeat(161);

        mockMvc.perform(patch("/api/users/me")
                        .header(GatewayHeaders.USER_ID, USER_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bio\":\"" + tooLong + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errors[0].field").value("bio"));

        verify(userService, never()).updateProfile(any(), any());
    }
}
