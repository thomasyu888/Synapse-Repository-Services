package org.sagebionetworks.identity.keycloak;

import java.util.concurrent.TimeUnit;

import org.keycloak.authentication.actiontoken.verifyemail.VerifyEmailActionToken;
import org.keycloak.common.util.Time;
import org.keycloak.email.EmailException;
import org.keycloak.email.EmailTemplateProvider;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.services.resources.LoginActionsService;

import jakarta.ws.rs.core.UriInfo;

/**
 * The email Keycloak's admin API sends for {@code PUT /users/{id}/send-verify-email}: a {@code verify-email} action
 * token bound to no authentication session, so the link works in any browser, and the realm's verification email
 * template, to the user's email (the snapshot's, for a migrating user). Following the link marks the email verified.
 * <p>
 * The link lasts the realm's admin action-token lifespan (12 hours by default) rather than the 5 minutes of a link
 * the user asks for on Keycloak's own page: a direct-grant sign-in cannot ask for another one.
 */
public class KeycloakVerificationEmail implements VerificationEmail {

	private final KeycloakSession session;

	public KeycloakVerificationEmail(KeycloakSession session) {
		this.session = session;
	}

	@Override
	public void send(RealmModel realm, UserModel user, String clientId) throws EmailException {
		int lifespanSeconds = realm.getActionTokenGeneratedByAdminLifespan();
		VerifyEmailActionToken token = new VerifyEmailActionToken(user.getId(), Time.currentTime() + lifespanSeconds,
				null, user.getEmail(), clientId);
		UriInfo uri = session.getContext().getUri();
		String link = LoginActionsService.actionTokenProcessor(uri)
				.queryParam("key", token.serialize(session, realm, uri))
				.build(realm.getName()).toString();
		session.getProvider(EmailTemplateProvider.class).setRealm(realm).setUser(user)
				.sendVerifyEmail(link, TimeUnit.SECONDS.toMinutes(lifespanSeconds));
	}
}
