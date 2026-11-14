package org.sagebionetworks.repo.manager.oauth;

/**
 * Thrown when an identity provider signs in a user that no Synapse account is bound to yet, and the provider has not
 * verified the user's email: Synapse matches such users to accounts by verified email only.
 */
public class EmailNotVerifiedException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public EmailNotVerifiedException(String message) {
		super(message);
	}

}
