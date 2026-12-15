package org.sagebionetworks.s3gateway.synapse;

/** Whom a token belongs to: the user's principal ID and user name. */
public record UserProfileInfo(String ownerId, String userName) {
}
