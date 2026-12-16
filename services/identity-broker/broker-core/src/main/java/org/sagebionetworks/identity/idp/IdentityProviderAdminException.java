package org.sagebionetworks.identity.idp;

public class IdentityProviderAdminException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	private final int status;

	public IdentityProviderAdminException(int status, String message) {
		super(message);
		this.status = status;
	}

	public int getStatus() {
		return status;
	}
}
