package org.sagebionetworks.identity.migration;

/**
 * The outcome of one legacy sign-in. Only {@link Status#MIGRATED} lets the
 * login service keep the password; every other status means "refuse".
 */
public record MigrationResult(Status status, String synapseUserId, String reason) {

	public enum Status {
		/** Synapse accepted the password and the token's user is the snapshot's user. */
		MIGRATED,
		/** Synapse refused the user name or password. */
		INVALID_CREDENTIALS,
		/** Synapse accepted the password, but for a different user than the snapshot names. */
		OWNER_MISMATCH,
		/** The Synapse account has two-factor authentication; not supported by this migration. */
		TWO_FACTOR_REQUIRED,
		/** The login-service user carries no snapshot user id, so it is not a legacy user. */
		NOT_ELIGIBLE,
		/** Synapse could not be reached or failed. */
		SYNAPSE_UNAVAILABLE
	}

	public boolean isMigrated() {
		return status == Status.MIGRATED;
	}

	static MigrationResult of(Status status, String synapseUserId, String reason) {
		return new MigrationResult(status, synapseUserId, reason);
	}
}
