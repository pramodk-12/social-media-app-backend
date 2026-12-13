package com.pramod.user.services.Impl;

import com.mongodb.client.result.UpdateResult;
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
    /**
     * Called for every user.created delivery, and Kafka delivers at least once. A plain save would
     * replace the whole document on a redelivery, wiping the name and bio the user has set since.
     * An upsert with $setOnInsert writes the fields only when it creates the document; when the
     * profile exists it matches and changes nothing.
     */
    public boolean createUser(UserDto dto) {
        Update newProfile = new Update()
                .setOnInsert("username", dto.getUsername())
                .setOnInsert("email", dto.getEmail())
                .setOnInsert("accountStatus", "ACTIVE")
                .setOnInsert("accountCreatedAt", dto.getAccountCreatedAt());
        if (dto.getBio() != null) {
            newProfile.setOnInsert("bio", dto.getBio());
        }
        UpdateResult result = mongo.upsert(Query.query(Criteria.where("id").is(dto.getId())), newProfile, UserEntity.class);
        return result.getUpsertedId() != null;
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
