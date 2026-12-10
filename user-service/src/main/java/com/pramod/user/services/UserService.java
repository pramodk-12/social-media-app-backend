package com.pramod.user.services;

import com.pramod.user.dto.UpdateProfileRequest;
import com.pramod.user.dto.UserDto;
import com.pramod.user.entities.UserEntity;

public interface UserService {
    void createUser(UserDto dto);
    UserEntity getUserById(String id);
    UserEntity getUserByUsername(String username);
    UserEntity updateProfile(String userId, UpdateProfileRequest request);
}
