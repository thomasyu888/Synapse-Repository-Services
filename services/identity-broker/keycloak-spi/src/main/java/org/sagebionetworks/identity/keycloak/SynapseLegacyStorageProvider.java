package org.sagebionetworks.identity.keycloak;

import java.util.LinkedHashMap;
import java.util.Map;

import org.jboss.logging.Logger;
import org.keycloak.OAuth2Constants;
import org.keycloak.component.ComponentModel;
import org.keycloak.credential.CredentialInput;
import org.keycloak.credential.CredentialInputValidator;
import org.keycloak.email.EmailException;
import org.keycloak.http.HttpRequest;
import org.keycloak.models.AbstractKeycloakTransaction;
import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserCredentialModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.credential.PasswordCredentialModel;
import org.keycloak.storage.UserStorageProvider;
import org.keycloak.storage.user.ImportedUserValidation;
import org.sagebionetworks.identity.http.BrokerAdminClient;
import org.sagebionetworks.identity.migration.LegacyUserMigrator;
import org.sagebionetworks.identity.migration.MigrationResult;

import jakarta.ws.rs.core.MultivaluedMap;

/**
 * The {@code synapse-legacy} user-storage provider: Keycloak's counterpart of
 * Cognito's user-migration trigger.
 * <p>
 * The snapshot import creates each legacy user locally, with an unverified
 * snapshot email, attribute {@code synapseUserId} and its federation link set
 * to this provider. When such a user signs in with a password, Keycloak asks
 * this provider first. The provider checks the password once through
 * {@link LegacyUserMigrator} and, on success:
 * <ol>
 * <li>clears the federation link, so later sign-ins use only Keycloak's own
 * credential and never call Synapse;</li>
 * <li>stores the password as the user's local credential;</li>
 * <li>marks the email unverified, and has the snapshot address verified: in a
 * browser sign-in, with the {@code VERIFY_EMAIL} required action, which shows
 * Keycloak's page; in a direct-grant (password grant) sign-in, which Keycloak
 * would roll back at a required action, by sending the verification link
 * itself ({@link VerificationEmail}), so that the sign-in completes with
 * {@code email_verified} false until the link is followed;</li>
 * <li>once Keycloak commits the sign-in, records a {@code MIGRATED} audit row
 * with the broker (or logs it).</li>
 * </ol>
 * It never deletes users: {@link #validate} keeps every imported user.
 */
public class SynapseLegacyStorageProvider implements UserStorageProvider, CredentialInputValidator, ImportedUserValidation {

	private static final Logger LOG = Logger.getLogger(SynapseLegacyStorageProvider.class);

	public static final String SYNAPSE_USER_ID_ATTRIBUTE = "synapseUserId";

	private final KeycloakSession session;
	private final ComponentModel model;
	private final LegacyUserMigrator migrator;
	private final BrokerAdminClient broker;
	private final VerificationEmail verificationEmail;

	public SynapseLegacyStorageProvider(KeycloakSession session, ComponentModel model, LegacyUserMigrator migrator,
			BrokerAdminClient broker, VerificationEmail verificationEmail) {
		this.session = session;
		this.model = model;
		this.migrator = migrator;
		this.broker = broker;
		this.verificationEmail = verificationEmail;
	}

	/**
	 * Keep every imported user as it is. Returning null here would make Keycloak
	 * treat the user as invalid and possibly delete it.
	 */
	@Override
	public UserModel validate(RealmModel realm, UserModel user) {
		return user;
	}

	@Override
	public boolean supportsCredentialType(String credentialType) {
		return PasswordCredentialModel.TYPE.equals(credentialType);
	}

	/** A user still linked here has a password, held by legacy Synapse until it migrates. */
	@Override
	public boolean isConfiguredFor(RealmModel realm, UserModel user, String credentialType) {
		return supportsCredentialType(credentialType) && isLinkedHere(user);
	}

	boolean isLinkedHere(UserModel user) {
		return user.getFederationLink() != null && user.getFederationLink().equals(model.getId());
	}

	@Override
	public boolean isValid(RealmModel realm, UserModel user, CredentialInput input) {
		if (!supportsCredentialType(input.getType()) || !(input instanceof UserCredentialModel) || !isLinkedHere(user)) {
			return false;
		}
		String password = input.getChallengeResponse();
		String synapseUserId = user.getFirstAttribute(SYNAPSE_USER_ID_ATTRIBUTE);
		MigrationResult result = migrator.migrate(user.getUsername(), password, synapseUserId);
		if (!result.isMigrated()) {
			LOG.infof("Legacy sign-in refused for %s (synapseUserId %s): %s", user.getUsername(), synapseUserId,
					result.status());
			return false;
		}
		boolean directGrant = isDirectGrant();
		if (directGrant && !sendVerificationEmail(realm, user)) {
			// Nothing has changed: the next sign-in tries the migration, and the email, again.
			return false;
		}
		completeMigration(user, password, directGrant);
		LOG.infof("Migrated legacy user %s (synapseUserId %s) in a %s sign-in; email verification required",
				user.getUsername(), synapseUserId, directGrant ? "direct-grant" : "browser");
		recordMigrationAfterCommit(realm, user, synapseUserId);
		return true;
	}

	/**
	 * Unlink first, so the credential update goes to Keycloak's own password
	 * store rather than back to this provider. A direct grant gets no required
	 * action: Keycloak refuses and rolls back a direct grant that has one.
	 */
	void completeMigration(UserModel user, String password, boolean directGrant) {
		user.setFederationLink(null);
		user.credentialManager().updateCredential(UserCredentialModel.password(password, false));
		user.setEmailVerified(false);
		if (!directGrant) {
			user.addRequiredAction(UserModel.RequiredAction.VERIFY_EMAIL);
		}
	}

	/**
	 * A password grant ({@code grant_type=password} at the token endpoint), as
	 * Synapse's sign-in page sends. A browser sign-in posts Keycloak's own login
	 * form instead.
	 */
	boolean isDirectGrant() {
		HttpRequest request = session.getContext().getHttpRequest();
		if (request == null) {
			return false;
		}
		try {
			MultivaluedMap<String, String> form = request.getDecodedFormParameters();
			return form != null && OAuth2Constants.PASSWORD.equals(form.getFirst(OAuth2Constants.GRANT_TYPE));
		} catch (RuntimeException e) {
			// Not a form post.
			return false;
		}
	}

	boolean sendVerificationEmail(RealmModel realm, UserModel user) {
		ClientModel client = session.getContext().getClient();
		try {
			verificationEmail.send(realm, user, client == null ? null : client.getClientId());
			return true;
		} catch (EmailException | RuntimeException e) {
			LOG.errorf(e, "Could not send %s the email-verification link; the legacy sign-in is refused and nothing is "
					+ "migrated until it can be sent", user.getUsername());
			return false;
		}
	}

	void recordMigrationAfterCommit(RealmModel realm, UserModel user, String synapseUserId) {
		// Keycloak rolls back a sign-in that fails after this provider said yes (a direct grant that meets a
		// required action, for one), which undoes the migration; only a committed migration may be audited.
		String loginSub = user.getId();
		String realmName = realm.getName();
		session.getTransactionManager().enlistAfterCompletion(new AbstractKeycloakTransaction() {
			@Override
			protected void commitImpl() {
				recordMigration(loginSub, synapseUserId, realmName);
			}

			@Override
			protected void rollbackImpl() {
				LOG.infof("Legacy migration of %s (synapseUserId %s) rolled back by Keycloak; not audited", loginSub,
						synapseUserId);
			}
		});
	}

	void recordMigration(String loginSub, String synapseUserId, String realmName) {
		if (broker == null) {
			LOG.infof("AUDIT MIGRATED loginSub=%s synapseUserId=%s realm=%s", loginSub, synapseUserId, realmName);
			return;
		}
		Map<String, Object> row = new LinkedHashMap<>();
		row.put("event", "MIGRATED");
		row.put("loginSub", loginSub);
		row.put("synapseUserId", synapseUserId);
		row.put("outcome", "PASSWORD_MIGRATED");
		try {
			var r = broker.appendAudit(row);
			if (!r.isSuccess()) {
				LOG.warnf("Broker audit for MIGRATED %s answered %d: %s", loginSub, r.status(), r.body());
			}
		} catch (RuntimeException e) {
			LOG.warnf("Broker audit for MIGRATED %s failed (%s); AUDIT MIGRATED loginSub=%s synapseUserId=%s",
					loginSub, e.getMessage(), loginSub, synapseUserId);
		}
	}

	@Override
	public void close() {
		// nothing held
	}
}
