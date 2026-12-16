package org.sagebionetworks.identity.broker.aws;

/**
 * One AssumeRole call. {@code externalId} is set only for a partner role.
 */
public record SessionRequest(String roleArn, String externalId, String userId, String projectId, String sessionPolicy,
		int durationSeconds) {

	/** {@code u{userId}-p{projectId}} */
	public String roleSessionName() {
		return "u" + userId + "-p" + projectId;
	}

	/** {@code synapse-{userId}} */
	public String sourceIdentity() {
		return "synapse-" + userId;
	}
}
