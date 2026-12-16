package org.sagebionetworks.identity.synapse;

/**
 * Synapse answered with a non-2xx status, or could not be reached (status 0).
 */
public class SynapseClientException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	private final int status;
	private final String errorCode;

	public SynapseClientException(int status, String reason, String errorCode) {
		super(reason);
		this.status = status;
		this.errorCode = errorCode;
	}

	public SynapseClientException(String reason, Throwable cause) {
		super(reason, cause);
		this.status = 0;
		this.errorCode = null;
	}

	/** The HTTP status, or 0 when Synapse could not be reached. */
	public int getStatus() {
		return status;
	}

	/** Synapse's {@code errorCode}, when its error body has one (e.g. TWO_FA_REQUIRED). */
	public String getErrorCode() {
		return errorCode;
	}

	public boolean isUnavailable() {
		return status == 0 || status >= 500;
	}
}
