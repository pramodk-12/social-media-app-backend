package com.pramod.user.services.Impl;

import com.pramod.common.exception.ResourceNotFoundException;
import com.pramod.user.dto.UpdateProfileRequest;
import com.pramod.user.dto.UserDto;
import com.pramod.user.entities.UserEntity;
import com.pramod.user.repositories.UserRepository;
import com.pramod.user.services.UserService;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

@Service
public class UserServiceImpl implements UserService {

    private final UserRepository userRepository;
    private final MongoOperations mongo;

    public UserServiceImpl(UserRepository userRepository, MongoOperations mongo) {
        this.userRepository = userRepository;
        this.mongo = mongo;
    }

    @Override
    public void createUser(UserDto dto) {
        UserEntity user = UserEntity.builder()
                .id(dto.getId())
                .username(dto.getUsername())
                .email(dto.getEmail())
                .bio(dto.getBio())
                .accountStatus("ACTIVE")
                .accountCreatedAt(dto.getAccountCreatedAt())
                .build();
        userRepository.save(user);
    }

    @Override
    public UserEntity getUserById(String id) {
        return userRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("User", id));
    }

    @Override
    public UserEntity getUserByUsername(String username) {
        return userRepository.findByUsername(username)
                .orElseThrow(() -> new ResourceNotFoundException("User", username));
    }

    /**
     * One atomic $set of just the fields sent, instead of read-modify-save.
     * save() writes back the whole document as it was read, so a concurrent change to any
     * other field made in between (another request, a replayed event) would be silently
     * overwritten: a lost update.
     */
    @Override
    public UserEntity updateProfile(String userId, UpdateProfileRequest request) {
        Update update = new Update();
        if (request.name() != null) {
            update.set("name", request.name());
        }
        if (request.bio() != null) {
            update.set("bio", request.bio());
        }
        if (update.getUpdateObject().isEmpty()) {
            return getUserById(userId); // nothing to change
        }

        UserEntity updated = mongo.findAndModify(
                Query.query(Criteria.where("id").is(userId)),
                update,
                FindAndModifyOptions.options().returnNew(true),
                UserEntity.class);
        if (updated == null) {
            throw new ResourceNotFoundException("User", userId);
        }
        return updated;
    }
}
