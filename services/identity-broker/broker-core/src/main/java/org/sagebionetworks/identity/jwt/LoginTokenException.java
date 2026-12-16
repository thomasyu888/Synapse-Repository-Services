package org.sagebionetworks.identity.jwt;

/**
 * The login-service token was refused. {@link #getCode()} is the broker's
 * error code; {@link #getHttpStatus()} is 401 for a bad or missing token and
 * 403 for a valid token whose email is not verified yet.
 */
public class LoginTokenException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public static final String MISSING_TOKEN = "MISSING_TOKEN";
	public static final String INVALID_TOKEN = "INVALID_TOKEN";
	public static final String TOKEN_EXPIRED = "TOKEN_EXPIRED";
	public static final String WRONG_ISSUER = "WRONG_ISSUER";
	public static final String WRONG_AUDIENCE = "WRONG_AUDIENCE";
	public static final String WRONG_CLIENT = "WRONG_CLIENT";
	public static final String EMAIL_NOT_VERIFIED = "EMAIL_NOT_VERIFIED";

	private final String code;
	private final String subject;

	public LoginTokenException(String code, String reason) {
		this(code, reason, null);
	}

	public LoginTokenException(String code, String reason, String subject) {
		super(reason);
		this.code = code;
		this.subject = subject;
	}

	public String getCode() {
		return code;
	}

	/** The token's subject when the token itself was genuine (for the audit row), else null. */
	public String getSubject() {
		return subject;
	}

	public int getHttpStatus() {
		return EMAIL_NOT_VERIFIED.equals(code) ? 403 : 401;
	}
}
