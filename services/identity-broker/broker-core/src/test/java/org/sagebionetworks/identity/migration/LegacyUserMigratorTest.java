package org.sagebionetworks.identity.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.identity.migration.MigrationResult.Status;
import org.sagebionetworks.identity.synapse.SynapseClient;
import org.sagebionetworks.identity.synapse.SynapseClientException;
import org.sagebionetworks.identity.synapse.SynapseUserProfile;

@ExtendWith(MockitoExtension.class)
public class LegacyUserMigratorTest {

	@Mock
	SynapseClient synapse;

	@InjectMocks
	LegacyUserMigrator migrator;

	@Test
	public void testSuccess() {
		when(synapse.login2("researcher", "sandbox-Pass-123")).thenReturn("synapse-token");
		when(synapse.getMyUserProfile("synapse-token")).thenReturn(new SynapseUserProfile("3350001", "researcher"));

		MigrationResult r = migrator.migrate("researcher", "sandbox-Pass-123", "3350001");

		assertTrue(r.isMigrated());
		assertEquals(Status.MIGRATED, r.status());
		assertEquals("3350001", r.synapseUserId());
	}

	@Test
	public void testWrongPassword() {
		when(synapse.login2("researcher", "wrong"))
				.thenThrow(new SynapseClientException(401, "The provided username/password combination is incorrect", null));

		MigrationResult r = migrator.migrate("researcher", "wrong", "3350001");

		assertEquals(Status.INVALID_CREDENTIALS, r.status());
		assertFalse(r.isMigrated());
		verify(synapse, never()).getMyUserProfile(any());
	}

	@Test
	public void testOwnerMismatchWithSnapshot() {
		// Synapse (or someone who controls it) accepts the password, but for another
		// user than the one the snapshot bound to this login-service user.
		when(synapse.login2("researcher", "sandbox-Pass-123")).thenReturn("synapse-token");
		when(synapse.getMyUserProfile("synapse-token")).thenReturn(new SynapseUserProfile("3350099", "researcher"));

		MigrationResult r = migrator.migrate("researcher", "sandbox-Pass-123", "3350001");

		assertEquals(Status.OWNER_MISMATCH, r.status());
		assertFalse(r.isMigrated());
	}

	@Test
	public void testTwoFactor() {
		when(synapse.login2("researcher", "pw"))
				.thenThrow(new SynapseClientException(401, "2FA required", "TWO_FA_REQUIRED"));
		assertEquals(Status.TWO_FACTOR_REQUIRED, migrator.migrate("researcher", "pw", "3350001").status());
	}

	@Test
	public void testSynapseUnavailable() {
		when(synapse.login2("researcher", "pw")).thenThrow(new SynapseClientException("connection refused", null));
		assertEquals(Status.SYNAPSE_UNAVAILABLE, migrator.migrate("researcher", "pw", "3350001").status());
	}

	@Test
	public void testProfileFailsAfterLogin() {
		when(synapse.login2("researcher", "pw")).thenReturn("t");
		when(synapse.getMyUserProfile("t")).thenThrow(new SynapseClientException(403, "terms", null));
		assertEquals(Status.INVALID_CREDENTIALS, migrator.migrate("researcher", "pw", "3350001").status());
	}

	@Test
	public void testNotEligibleWithoutSnapshotId() {
		assertEquals(Status.NOT_ELIGIBLE, migrator.migrate("researcher", "pw", null).status());
		assertEquals(Status.NOT_ELIGIBLE, migrator.migrate("researcher", "pw", " ").status());
		verifyNoInteractions(synapse);
	}

	@Test
	public void testEmptyPasswordNeverReachesSynapse() {
		assertEquals(Status.INVALID_CREDENTIALS, migrator.migrate("researcher", "", "3350001").status());
		verifyNoInteractions(synapse);
	}
}
