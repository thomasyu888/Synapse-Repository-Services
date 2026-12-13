package org.sagebionetworks.s3gateway.synapse;

/** Synapse answered with an error status: its HTTP status and the "reason" of its error response. */
public class SynapseApiException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	private final int statusCode;
	private final String reason;

	public SynapseApiException(int statusCode, String reason) {
		this(statusCode, reason, null);
	}

	public SynapseApiException(int statusCode, String reason, Throwable cause) {
		super("Synapse answered " + statusCode + ": " + reason, cause);
		this.statusCode = statusCode;
		this.reason = reason;
	}

	public int getStatusCode() {
		return statusCode;
	}

	/** Synapse's own words, from the "reason" field of its error response (or the response body, if it had none). */
	public String getReason() {
		return reason;
	}

	public boolean isNotFound() {
		return statusCode == 404;
	}

	public boolean isForbidden() {
		return statusCode == 403;
	}

	public boolean isUnauthorized() {
		return statusCode == 401;
	}
}
