package org.sagebionetworks.identity.idp;

/**
 * A login-service user to create from the snapshot: it must prove its legacy
 * Synapse password once, then verify {@code email} (the snapshot's address).
 */
public record LegacyUserSpec(String username, String email, String synapseUserId) {
}
