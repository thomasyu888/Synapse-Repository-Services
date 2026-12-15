package org.sagebionetworks.s3gateway.launcher;

/** A launcher request that fails: the HTTP status to answer, and the reason to give. */
public class LauncherException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	private final int status;

	public LauncherException(int status, String reason) {
		this(status, reason, null);
	}

	public LauncherException(int status, String reason, Throwable cause) {
		super(reason, cause);
		this.status = status;
	}

	public int status() {
		return status;
	}
}
