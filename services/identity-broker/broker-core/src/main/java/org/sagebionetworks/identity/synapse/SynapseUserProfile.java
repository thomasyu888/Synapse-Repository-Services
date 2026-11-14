package org.sagebionetworks.identity.synapse;

/** The parts of a Synapse UserProfile the broker reads. */
public record SynapseUserProfile(String ownerId, String userName) {
}
