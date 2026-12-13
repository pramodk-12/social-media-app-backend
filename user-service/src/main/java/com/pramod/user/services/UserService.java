package com.pramod.user.services;

import com.pramod.user.dto.UpdateProfileRequest;
import com.pramod.user.dto.UserDto;
import com.pramod.user.entities.UserEntity;

public interface UserService {
    /** Creates the profile if it does not exist yet; returns false, changing nothing, if it does. */
    boolean createUser(UserDto dto);
    UserEntity getUserById(String id);
    UserEntity getUserByUsername(String username);
    UserEntity updateProfile(String userId, UpdateProfileRequest request);
}
