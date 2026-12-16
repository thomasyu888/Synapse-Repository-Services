package org.sagebionetworks.identity.idp;

import java.util.Optional;

/**
 * The login-service admin calls the snapshot import makes. Keycloak implements
 * it in the sandbox; Cognito will in dnt-dev. The broker and the Synapse
 * backend never hold these admin credentials.
 */
public interface IdentityProviderAdmin {

	/**
	 * Create (or find, when it exists) a user that is linked to the legacy
	 * migration and has an unverified email.
	 *
	 * @return the login-service user id, which is the {@code sub} of its tokens
	 */
	String createLegacyUser(LegacyUserSpec user);

	/** @return the user id for a user name, if the user exists */
	Optional<String> findUserIdByUsername(String username);

	/**
	 * Link an external login (e.g. Google) to a user ahead of time, so the first
	 * sign-in through that provider lands on this user.
	 *
	 * @param providerAlias   the login service's name for the provider, e.g. {@code google}
	 * @param providerSubject the provider's subject for the person (from the snapshot)
	 * @param providerUserName a display name for the link (the provider's user name or email)
	 */
	void linkFederatedIdentity(String userId, String providerAlias, String providerSubject, String providerUserName);
}
