package org.sagebionetworks.identity.keycloak;

import org.keycloak.email.EmailException;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;

/**
 * Sends a user the link that verifies their email address, outside any browser sign-in: a direct-grant sign-in has no
 * page on which Keycloak could ask for it.
 */
@FunctionalInterface
public interface VerificationEmail {

	/**
	 * @param clientId the client the user signed in with, or null for the realm's own account client
	 */
	void send(RealmModel realm, UserModel user, String clientId) throws EmailException;
}
