package org.sagebionetworks.identity.broker.service;

/**
 * A refusal with the contract's error body {@code {"code", "reason"}}.
 */
public class BrokerException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public static final String NOT_LINKED = "NOT_LINKED";
	public static final String SYNAPSE_USER_MISMATCH = "SYNAPSE_USER_MISMATCH";
	public static final String PERMISSION_DENIED = "PERMISSION_DENIED";
	public static final String NOT_USER_SIGNED_STORAGE = "NOT_USER_SIGNED_STORAGE";
	public static final String ALREADY_LINKED = "ALREADY_LINKED";
	public static final String INVALID_REQUEST = "INVALID_REQUEST";
	public static final String NOT_FOUND = "NOT_FOUND";
	public static final String UNAUTHORIZED = "UNAUTHORIZED";
	public static final String UPSTREAM_UNAVAILABLE = "UPSTREAM_UNAVAILABLE";
	public static final String AUDIT_FAILED = "AUDIT_FAILED";

	private final int status;
	private final String code;

	public BrokerException(int status, String code, String reason) {
		super(reason);
		this.status = status;
		this.code = code;
	}

	public int getStatus() {
		return status;
	}

	public String getCode() {
		return code;
	}

	public static BrokerException forbidden(String code, String reason) {
		return new BrokerException(403, code, reason);
	}

	public static BrokerException badRequest(String code, String reason) {
		return new BrokerException(400, code, reason);
	}
}
