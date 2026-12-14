package com.pramod.follow.entities;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * How many people follow a user and how many they follow. Counting edges instead would cost as much
 * as a celebrity has followers, on every profile view. Kept in step by FollowCounters from the
 * follow events, not by the follow request: a new celebrity gaining followers by the thousand
 * would otherwise make every follow write that one document inside its transaction.
 * <p>
 * A user nobody has followed and who follows nobody has no document; that reads as zero.
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@Document(collection = "follow_counts")
public class FollowCounts {

    @Id
    private String userId;
    private long followers;
    private long following;
}
