package org.sagebionetworks.identity.idp;

import java.util.Optional;

/**
 * Placeholder for dnt-dev, where Sage's Cognito pool (SAGE_BIONETWORKS) is the
 * login service. It documents the {@code cognito-idp} calls each method will
 * make; none is implemented in the sandbox.
 * <p>
 * Cognito migrates password users differently from Keycloak: they are not
 * created ahead of time. On a user's first sign-in Cognito invokes the
 * user-migration Lambda trigger, which calls {@code LegacyUserMigrator} with
 * the typed user name and password and the snapshot's Synapse id for that user
 * name, and on success returns the snapshot's email with
 * {@code email_verified=false} and {@code finalUserStatus=CONFIRMED},
 * {@code messageAction=SUPPRESS}. Cognito then sends the verification code.
 * Google/ORCID users are created ahead of time, as below.
 */
public class CognitoIdentityProviderAdmin implements IdentityProviderAdmin {

	/**
	 * {@code AdminCreateUser}: UserPoolId, Username = the user name,
	 * UserAttributes {@code email}, {@code email_verified=false},
	 * {@code custom:synapseUserId}; MessageAction = SUPPRESS (no invitation
	 * mail). Returns the user's {@code sub} attribute. Only needed for users who
	 * have an external login; password users arrive through the migration
	 * trigger instead.
	 */
	@Override
	public String createLegacyUser(LegacyUserSpec user) {
		throw new UnsupportedOperationException("Cognito AdminCreateUser: implemented in dnt-dev");
	}

	/**
	 * {@code AdminGetUser} (Username), reading the {@code sub} attribute;
	 * {@code UserNotFoundException} means empty.
	 */
	@Override
	public Optional<String> findUserIdByUsername(String username) {
		throw new UnsupportedOperationException("Cognito AdminGetUser: implemented in dnt-dev");
	}

	/**
	 * {@code AdminLinkProviderForUser}: DestinationUser = {ProviderName:
	 * "Cognito", ProviderAttributeValue: the user name}, SourceUser =
	 * {ProviderName: "Google", ProviderAttributeName: "Cognito_Subject",
	 * ProviderAttributeValue: the Google subject from the snapshot}.
	 */
	@Override
	public void linkFederatedIdentity(String userId, String providerAlias, String providerSubject,
			String providerUserName) {
		throw new UnsupportedOperationException("Cognito AdminLinkProviderForUser: implemented in dnt-dev");
	}
}
