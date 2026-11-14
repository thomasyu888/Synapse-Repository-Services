package org.sagebionetworks.identity.keycloak;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.keycloak.component.ComponentModel;
import org.keycloak.credential.CredentialInput;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakTransaction;
import org.keycloak.models.KeycloakTransactionManager;
import org.keycloak.models.RealmModel;
import org.keycloak.models.SubjectCredentialManager;
import org.keycloak.models.UserCredentialModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.credential.OTPCredentialModel;
import org.sagebionetworks.identity.http.BrokerAdminClient;
import org.sagebionetworks.identity.http.JsonHttp;
import org.sagebionetworks.identity.migration.LegacyUserMigrator;
import org.sagebionetworks.identity.migration.MigrationResult;

@ExtendWith(MockitoExtension.class)
public class SynapseLegacyStorageProviderTest {

	static final String COMPONENT_ID = "synapse-legacy";

	@Mock
	KeycloakSession session;
	@Mock
	ComponentModel model;
	@Mock
	LegacyUserMigrator migrator;
	@Mock
	BrokerAdminClient broker;
	@Mock
	RealmModel realm;
	@Mock
	UserModel user;
	@Mock
	SubjectCredentialManager credentials;
	@Mock
	KeycloakTransactionManager transactionManager;

	SynapseLegacyStorageProvider provider;

	@BeforeEach
	public void before() {
		lenient().when(model.getId()).thenReturn(COMPONENT_ID);
		lenient().when(user.getFederationLink()).thenReturn(COMPONENT_ID);
		lenient().when(user.getUsername()).thenReturn("researcher");
		lenient().when(user.getId()).thenReturn("kc-uuid-1");
		lenient().when(user.getFirstAttribute("synapseUserId")).thenReturn("3350001");
		lenient().when(user.credentialManager()).thenReturn(credentials);
		lenient().when(session.getTransactionManager()).thenReturn(transactionManager);
		provider = new SynapseLegacyStorageProvider(session, model, migrator, broker);
	}

	@Test
	public void testValidateNeverDeletesImportedUsers() {
		assertSame(user, provider.validate(realm, user));
		verifyNoInteractions(migrator);
	}

	@Test
	public void testPasswordMigrates() {
		when(migrator.migrate("researcher", "sandbox-Pass-123", "3350001"))
				.thenReturn(new MigrationResult(MigrationResult.Status.MIGRATED, "3350001", "ok"));
		when(broker.appendAudit(any())).thenReturn(new JsonHttp.Response(201, "{}", Map.of()));

		assertTrue(provider.isValid(realm, user, UserCredentialModel.password("sandbox-Pass-123")));

		// Unlink before storing the password, so it lands in Keycloak's own store.
		InOrder order = inOrder(user, credentials);
		order.verify(user).setFederationLink(null);
		ArgumentCaptor<CredentialInput> stored = ArgumentCaptor.forClass(CredentialInput.class);
		order.verify(credentials).updateCredential(stored.capture());
		assertEquals("sandbox-Pass-123", stored.getValue().getChallengeResponse());
		assertEquals("password", stored.getValue().getType());
		verify(user).setEmailVerified(false);
		verify(user).addRequiredAction(UserModel.RequiredAction.VERIFY_EMAIL);

		// Audited only once Keycloak commits the sign-in.
		verifyNoInteractions(broker);
		completeKeycloakTransaction(true);

		@SuppressWarnings("unchecked")
		ArgumentCaptor<Map<String, Object>> row = ArgumentCaptor.forClass(Map.class);
		verify(broker).appendAudit(row.capture());
		assertEquals("MIGRATED", row.getValue().get("event"));
		assertEquals("kc-uuid-1", row.getValue().get("loginSub"));
		assertEquals("3350001", row.getValue().get("synapseUserId"));
	}

	@Test
	public void testRolledBackMigrationIsNotAudited() {
		when(migrator.migrate("researcher", "sandbox-Pass-123", "3350001"))
				.thenReturn(new MigrationResult(MigrationResult.Status.MIGRATED, "3350001", "ok"));

		assertTrue(provider.isValid(realm, user, UserCredentialModel.password("sandbox-Pass-123")));
		// Keycloak rolls back a direct-grant sign-in that stops at VERIFY_EMAIL.
		completeKeycloakTransaction(false);

		verifyNoInteractions(broker);
	}

	@Test
	public void testWrongPasswordChangesNothing() {
		when(migrator.migrate("researcher", "wrong", "3350001"))
				.thenReturn(new MigrationResult(MigrationResult.Status.INVALID_CREDENTIALS, "3350001", "no"));

		assertFalse(provider.isValid(realm, user, UserCredentialModel.password("wrong")));

		verify(user, never()).setFederationLink(any());
		verify(user, never()).addRequiredAction(any(UserModel.RequiredAction.class));
		verifyNoInteractions(credentials, broker, transactionManager);
	}

	@Test
	public void testOwnerMismatchChangesNothing() {
		when(migrator.migrate("researcher", "pw", "3350001"))
				.thenReturn(new MigrationResult(MigrationResult.Status.OWNER_MISMATCH, "3350001", "other user"));
		assertFalse(provider.isValid(realm, user, UserCredentialModel.password("pw")));
		verify(user, never()).setFederationLink(any());
	}

	@Test
	public void testMigratedUserNeverCallsSynapse() {
		// After migration the link is gone; Keycloak's own password provider answers.
		when(user.getFederationLink()).thenReturn(null);
		assertFalse(provider.isValid(realm, user, UserCredentialModel.password("sandbox-Pass-123")));
		assertFalse(provider.isConfiguredFor(realm, user, "password"));
		verifyNoInteractions(migrator);
	}

	@Test
	public void testOtherProvidersUsersIgnored() {
		when(user.getFederationLink()).thenReturn("ldap");
		assertFalse(provider.isValid(realm, user, UserCredentialModel.password("pw")));
		verifyNoInteractions(migrator);
	}

	@Test
	public void testOnlyPasswords() {
		assertTrue(provider.supportsCredentialType("password"));
		assertFalse(provider.supportsCredentialType(OTPCredentialModel.TYPE));
		assertTrue(provider.isConfiguredFor(realm, user, "password"));
		assertFalse(provider.isConfiguredFor(realm, user, OTPCredentialModel.TYPE));
	}

	@Test
	public void testAuditFailureDoesNotBlockSignIn() {
		when(migrator.migrate(anyString(), anyString(), anyString()))
				.thenReturn(new MigrationResult(MigrationResult.Status.MIGRATED, "3350001", "ok"));
		when(broker.appendAudit(any())).thenThrow(new java.io.UncheckedIOException(new java.io.IOException("down")));
		assertTrue(provider.isValid(realm, user, UserCredentialModel.password("sandbox-Pass-123")));
		completeKeycloakTransaction(true);
		verify(broker).appendAudit(any());
	}

	@Test
	public void testLogOnlyWithoutBroker() {
		SynapseLegacyStorageProvider logOnly = new SynapseLegacyStorageProvider(session, model, migrator, null);
		when(migrator.migrate(anyString(), anyString(), anyString()))
				.thenReturn(new MigrationResult(MigrationResult.Status.MIGRATED, "3350001", "ok"));
		when(realm.getName()).thenReturn("synapse-id");
		assertTrue(logOnly.isValid(realm, user, UserCredentialModel.password("sandbox-Pass-123")));
		completeKeycloakTransaction(true);
	}

	/** Runs the after-completion transaction the provider enlisted, as Keycloak would. */
	void completeKeycloakTransaction(boolean committed) {
		ArgumentCaptor<KeycloakTransaction> enlisted = ArgumentCaptor.forClass(KeycloakTransaction.class);
		verify(transactionManager).enlistAfterCompletion(enlisted.capture());
		KeycloakTransaction transaction = enlisted.getValue();
		transaction.begin();
		if (committed) {
			transaction.commit();
		} else {
			transaction.rollback();
		}
	}

	@Test
	public void testFactory() {
		SynapseLegacyStorageProviderFactory f = new SynapseLegacyStorageProviderFactory();
		assertEquals("synapse-legacy", f.getId());
		assertEquals(4, f.getConfigProperties().size());
	}

	@Test
	public void testSettingsFromEnvironmentUnlessConfigured() {
		Map<String, String> env = Map.of("BROKER_SYNAPSE_REPO_URL", "http://backend:8080/x/repo/v1", "BROKER_URL",
				"http://identity-broker:8080/identity-broker/v1", "BROKER_ADMIN_PASSWORD", "pw");
		SynapseLegacyStorageProviderFactory f = new SynapseLegacyStorageProviderFactory(env::get);
		when(model.get("synapseRepoUrl")).thenReturn(null);
		when(model.get("brokerUrl")).thenReturn("http://override/v1");
		when(model.get("synapseAuthUrl")).thenReturn("");
		assertEquals("http://backend:8080/x/repo/v1", f.setting(model, "synapseRepoUrl"));
		assertEquals("http://override/v1", f.setting(model, "brokerUrl"));
		assertEquals(null, f.setting(model, "synapseAuthUrl"));
		SynapseLegacyStorageProvider p = f.create(session, model);
		assertTrue(p != null);
	}
}
