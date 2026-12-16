package org.sagebionetworks.identity.broker.dao;

import java.time.Instant;

/** A login-service subject bound to one Synapse user. */
public record Binding(String loginSub, String synapseUserId, String source, String snapshotSha256, Instant createdOn) {

	public static final String SOURCE_SNAPSHOT = "SNAPSHOT";
	public static final String SOURCE_PIPELINE = "PIPELINE";
	public static final String SOURCE_LINK = "LINK";
}
