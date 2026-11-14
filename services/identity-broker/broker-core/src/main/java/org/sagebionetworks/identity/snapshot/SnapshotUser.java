package org.sagebionetworks.identity.snapshot;

import java.util.List;

/**
 * One Synapse individual: id, user name, verified emails (PRINCIPAL_ALIAS
 * USER_EMAIL; the notification email is the primary one) and Google/ORCID
 * bindings (PRINCIPAL_OIDC_BINDING).
 */
public record SnapshotUser(String synapseUserId, String userName, String primaryEmail, List<String> emails,
		List<OidcBinding> oidcBindings) {

	/** An external login: provider is Synapse's OAuthProvider name, e.g. GOOGLE_OAUTH_2_0. */
	public record OidcBinding(String provider, String subject) {
	}
}
