package org.sagebionetworks.identity.migration;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;

import org.sagebionetworks.identity.migration.MigrationResult.Status;
import org.sagebionetworks.identity.synapse.SynapseClient;
import org.sagebionetworks.identity.synapse.SynapseClientException;
import org.sagebionetworks.identity.synapse.SynapseUserProfile;

/**
 * Checks a legacy Synapse password once, the way Cognito's user-migration
 * trigger does. The Keycloak SPI calls it now; a Cognito migration Lambda will
 * call the same code in dnt-dev.
 * <p>
 * The expected Synapse user id comes from the frozen snapshot (a login-service
 * user attribute), never from Synapse at sign-in time. So a compromised
 * Synapse can at most confirm a guessed password; it cannot redirect the
 * account, and the email verification that follows goes to the snapshot's
 * address.
 * <p>
 * The Synapse access token obtained here is used for one profile call and then
 * dropped; it is never stored or returned.
 */
public class LegacyUserMigrator {

	private static final Logger LOG = System.getLogger(LegacyUserMigrator.class.getName());

	private final SynapseClient synapse;

	public LegacyUserMigrator(SynapseClient synapse) {
		this.synapse = synapse;
	}

	/**
	 * @param username             what the user typed
	 * @param password             what the user typed
	 * @param expectedSynapseUserId the snapshot's Synapse user id for this login-service user
	 */
	public MigrationResult migrate(String username, String password, String expectedSynapseUserId) {
		if (expectedSynapseUserId == null || expectedSynapseUserId.isBlank()) {
			return MigrationResult.of(Status.NOT_ELIGIBLE, null, "The user has no snapshot Synapse user id");
		}
		if (username == null || username.isBlank() || password == null || password.isEmpty()) {
			return MigrationResult.of(Status.INVALID_CREDENTIALS, expectedSynapseUserId, "Missing user name or password");
		}
		String token;
		try {
			token = synapse.login2(username, password);
		} catch (SynapseClientException e) {
			if (e.isUnavailable()) {
				LOG.log(Level.WARNING, "Synapse login2 unavailable: {0}", e.getMessage());
				return MigrationResult.of(Status.SYNAPSE_UNAVAILABLE, expectedSynapseUserId, e.getMessage());
			}
			if ("TWO_FA_REQUIRED".equals(e.getErrorCode())) {
				return MigrationResult.of(Status.TWO_FACTOR_REQUIRED, expectedSynapseUserId,
						"The Synapse account uses two-factor authentication");
			}
			return MigrationResult.of(Status.INVALID_CREDENTIALS, expectedSynapseUserId, "Synapse refused the password");
		}
		SynapseUserProfile profile;
		try {
			profile = synapse.getMyUserProfile(token);
		} catch (SynapseClientException e) {
			return MigrationResult.of(e.isUnavailable() ? Status.SYNAPSE_UNAVAILABLE : Status.INVALID_CREDENTIALS,
					expectedSynapseUserId, "Synapse userProfile failed: " + e.getMessage());
		}
		if (profile == null || !expectedSynapseUserId.equals(profile.ownerId())) {
			LOG.log(Level.WARNING, "Legacy sign-in for snapshot user {0} returned Synapse user {1}", expectedSynapseUserId,
					profile == null ? null : profile.ownerId());
			return MigrationResult.of(Status.OWNER_MISMATCH, expectedSynapseUserId,
					"Synapse accepted the password for a different user than the snapshot names");
		}
		return MigrationResult.of(Status.MIGRATED, expectedSynapseUserId, "Password confirmed by Synapse");
	}
}
